package com.krish.advancegamespace

import kotlin.math.roundToInt
import android.os.SystemClock
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.abs
import java.io.File
import android.app.AppOpsManager
import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.IntentFilter
import android.os.BatteryManager

// Foreground service.
// - Every 2 s: checks root and the focused app. Game from games.tsv in front -> edge bar appears.
// - Live monitor (optional, default OFF): samples FPS/CPU/GPU once per second while a game runs.
// - Session: starts when a game comes to front, ends after 3 s without it. Saved only if monitor was on.
// - Panel: stats, session summary, Performance and Tools tabs. Close with ✕ or swipe right.
class PanelService : Service() {
    companion object {
        private val PKG = Regex("[A-Za-z0-9_.]+")
        private val FOCUS = Regex("\\s([A-Za-z0-9_.]+)/")
        private val WS = Regex("\\s+")
        private const val IGNORE_PKG = "com.android.systemui"
        private const val G = "/sys/class/kgsl/kgsl-3d0"

        // True while the service is running (read by the app screen).
        @Volatile var alive = false
    }

    private lateinit var wm: WindowManager
    private val ui = Handler(Looper.getMainLooper())
    @Volatile private var running = false
    private var worker: Thread? = null
    private val games = HashSet<String>()

    // Worker-thread state
    @Volatile private var gamePkg: String? = null
    private var lastGameSeenMs = 0L
    private var prevCpuTotal = -1L
    private var prevCpuIdle = -1L
    private var prevGpuBusy = -1L
    private var prevGpuTotal = -1L
    private var lastStatus = ""
    // Battery limits from the module config: 44 C soft, 48 C hard. Checked only when Android reports a temperature change.
    private val thermal = ThermalGuard(44, 48)
    @Volatile private var lastBatTemp = -1
    private var timestatsOn = false
    private var prevFrames = -1L
    private var prevFramesMs = 0L
    private var lastFps: Int? = null
    @Volatile private var measureReq = false
    private var gameStartMs = 0L
    private var lateDone = false
    private var boostOn = false
    private var lastUsageFg: String? = null
    private val FPS_EVERY = 5
    private val TOTAL_FRAMES = Regex("totalFrames\\s*=\\s*(\\d+)")

    // Main-thread state
    private var strip: View? = null
    private var panel: View? = null
    private var controls: Controls? = null
    private var statFps: Stat? = null
    private var statCpu: Stat? = null
    private var statGpu: Stat? = null
    private var statusLine: TextView? = null
    private var sumLine: TextView? = null
    private var monitorBox: LinearLayout? = null
    private var offHint: TextView? = null
    private val fadeStrip = Runnable { strip?.animate()?.alpha(0f)?.setDuration(300)?.start() }

    private var session: Session? = null

    // Graph history: kept until the next game starts, so closing and reopening the panel keeps the graphs.
    private val histFps = ArrayDeque<Float>()
    private val histCpu = ArrayDeque<Float>()
    private val histGpu = ArrayDeque<Float>()

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        loadGames()
        installGuard()
        registerReceiver(batteryRx, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    }

    // Event-driven thermal check: Android sends this only when the battery state changes, so nothing polls.
    private val batteryRx = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            val t = i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1)
            if (t < 0) return
            lastBatTemp = t / 10
            if (gamePkg == null) return
            val before = thermal.level
            val lvl = thermal.onTemp(lastBatTemp)
            if (lvl != before) applyThermal(lvl)
        }
    }

    // Root call only when the level really changes, on its own thread so the UI never waits for su.
    private fun applyThermal(lvl: Int) {
        Thread { Root.run("sh ${guardPath()} apply $lvl") }.apply { isDaemon = true; start() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        alive = true
        if (!running) {
            running = true
            worker = Thread { loop() }.apply { isDaemon = true; start() }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        alive = false
        runCatching { unregisterReceiver(batteryRx) }
        worker?.interrupt()
        endSession()
        hideAll()
        super.onDestroy()
    }

    // ---------- notification ----------

    private fun buildNotification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "panel") else Notification.Builder(this)
        return b.setContentTitle("Krish Game Space")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    // Live status in the notification (worker thread only).
    private fun status(text: String) {
        if (text == lastStatus) return
        lastStatus = text
        getSystemService(NotificationManager::class.java).notify(1, buildNotification(text))
    }

    private fun startForegroundCompat() {
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("panel", "Game panel", NotificationManager.IMPORTANCE_LOW))
        }
        val n = buildNotification("Panel running, waiting for a game")
        if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else startForeground(1, n)
    }

    private fun guardPath(): String = File(filesDir, "guard.sh").absolutePath

    // Copies the guard helper from the APK so root can run it.
    private fun installGuard() {
        try {
            assets.open("guard.sh").use { i -> File(filesDir, "guard.sh").outputStream().use { i.copyTo(it) } }
        } catch (e: Exception) { }
    }

    private fun loadGames() {
        try {
            assets.open("games.tsv").bufferedReader().useLines { lines ->
                lines.forEach { l ->
                    if (l.isBlank() || l.startsWith("#")) return@forEach
                    val p = l.split('\t')
                    if (p.size >= 2) {
                        val pkg = p[1].trim()
                        if (PKG.matches(pkg)) games.add(pkg)
                    }
                }
            }
        } catch (e: Exception) { }
    }

    // ---------- worker thread ----------

    private fun loop() {
        var tick = 0
        while (running) {
            try {
                if (FocusTracker.connected) {
                    // Accessibility reports the focused app as an event: no polling, no usage query, no root call.
                    FocusTracker.fg?.let { fg0 ->
                        // ColorOS Game Space (com.oplus.games) can own the focus while a game runs under it.
                        // Then ask the window manager (root, every 3 s, only while no game is active) for the real app.
                        // Same method as the module watcher: the game process with oom_score_adj 0 (top app) starts a game.
                        // Only while no game runs and Game Space is in front (every 6 s, like the module's idle check).
                        // During a game there is no polling: leaving the game shows up as a focus change.
                        var fg = fg0
                        if (fg0 == "com.oplus.games" && gamePkg == null && tick % 6 == 0) {
                            gameByOom()?.let { fg = it }
                        }
                        checkFocus(fg)
                        status(if (gamePkg != null) "Game running: $gamePkg" else "Waiting for a game (now: $fg0)")
                    }
                } else if (hasUsageAccess()) {
                    if (tick % 2 == 0) {
                        val fg = focusedFromUsage()
                        if (fg != null) {
                            checkFocus(fg)
                            status(if (gamePkg != null) "Game running: $gamePkg" else "Waiting for a game (now: $fg)")
                        }
                    }
                } else if (tick % 6 == 0) {
                    // Fallback without Usage access: dumpsys window is heavier, so it runs only every 6 s.
                    if (Root.run("id -u").trim() != "0") {
                        status("Root not granted. Allow Krish Game Space in KernelSU or Magisk")
                    } else {
                        val fg = focusedPackage()
                        if (fg == null) {
                            status("Root OK, but could not read the focused app")
                        } else {
                            checkFocus(fg)
                            status((if (gamePkg != null) "Game running: $gamePkg" else "Waiting for a game (now: $fg)") + " · give Usage access to save battery")
                        }
                    }
                }
                if (gamePkg != null) {
                    // Thermal and touch start after the 45 s loading window, once per game (same as the module's watcher).
                    if (!lateDone && System.currentTimeMillis() - gameStartMs >= 45_000) { lateDone = true; Root.run("sh ${guardPath()} start late ${thermal.level}") }
                    if (Monitor.isOn(this)) sampleTick(tick)
                    if (measureReq) { measureReq = false; measureFps() }
                }
                tick++
            } catch (e: Exception) { }
            try { Thread.sleep(1000) } catch (e: InterruptedException) { break }
        }
    }

    private fun hasUsageAccess(): Boolean {
        val ops = getSystemService(AppOpsManager::class.java) ?: return false
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, android.os.Process.myUid(), packageName) == AppOpsManager.MODE_ALLOWED
    }

    // Last app that came to the front, from usage events (in-process, no shell process).
    private fun focusedFromUsage(): String? {
        val usm = getSystemService(UsageStatsManager::class.java) ?: return lastUsageFg
        val now = System.currentTimeMillis()
        val ev = usm.queryEvents(now - 10_000L, now)
        val e = UsageEvents.Event()
        var last: String? = null
        while (ev.hasNextEvent()) {
            ev.getNextEvent(e)
            if (e.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = e.packageName
        }
        if (last != null) lastUsageFg = last
        return lastUsageFg
    }

    // Finds the running game the way the module watcher does: pidof each game package, then read its oom_score_adj.
    // 0 = top app (a game starts only then). While a game runs, 100-199 (overlay, Game Space bar) still counts as playing.
    private fun gameByOom(): String? {
        val list = games.joinToString(" ")
        val out = Root.run("for p in $list; do for pid in \$(pidof \$p); do o=\$(cat /proc/\$pid/oom_score_adj 2>/dev/null); [ -n \"\$o\" ] && echo \"\$p \$o\"; done; done")
        val inGame = gamePkg != null
        for (line in out.lineSequence()) {
            val f = line.trim().split(WS)
            if (f.size < 2) continue
            val oom = f[1].toIntOrNull() ?: continue
            if (f[0] in games && (oom == 0 || (inGame && oom < 200))) return f[0]
        }
        return null
    }

    private fun focusedPackage(): String? {
        val line = Root.run("dumpsys window | grep -m1 mCurrentFocus")
        return FOCUS.find(line)?.groupValues?.get(1)
    }

    private fun checkFocus(fg: String?) {
        if (fg == null || fg == packageName || fg == IGNORE_PKG) return
        // Game Space (com.oplus.games) in front while a game runs = the game is still running under it. Keeps the session alive without polling.
        if (fg == "com.oplus.games" && gamePkg != null) { lastGameSeenMs = System.currentTimeMillis(); return }
        if (fg in games) {
            lastGameSeenMs = System.currentTimeMillis()
            if (fg != gamePkg) {
                gamePkg = fg
                lastFps = null
                thermal.reset()
                gameStartMs = System.currentTimeMillis(); lateDone = false
                boostOn = true; Root.run("sh ${guardPath()} start early 0")
                // Phone already hot when the game starts: apply the limit now (no waiting for the next temp change).
                if (lastBatTemp >= 0) thermal.onTemp(lastBatTemp).let { if (it > 0) applyThermal(it) }
                prevCpuTotal = -1; prevCpuIdle = -1; prevGpuBusy = -1; prevGpuTotal = -1
                ui.post { startSession(fg); showStrip() }
            }
        } else if (gamePkg != null) {
            // Leave the game only after 8 s away (same as the module's exit_delay). Keyboards and pop-ups do not end it.
            if (System.currentTimeMillis() - lastGameSeenMs >= 8000) {
                lastGameSeenMs = 0L
                gamePkg = null
                lastFps = null
                if (thermal.level > 0) { thermal.reset(); Root.run("sh ${guardPath()} apply 0") }
                if (boostOn) { boostOn = false; Root.run("sh ${guardPath()} stop") }
                if (timestatsOn) {
                    Root.run("dumpsys SurfaceFlinger --timestats -disable >/dev/null 2>&1")
                    timestatsOn = false
                }
                ui.post { endSession(); hideAll() }
            }
        }
    }

    // Once a second while monitoring: CPU and GPU only. Live FPS is off, because its frame dump stalls the game.
    private fun sampleTick(tick: Int) {
        val (cpu, gpu) = sampleCpuGpu(tick)
        ui.post { onSample(null, cpu, gpu) }
    }

    // FPS on request: 10 s of frame counting, then the dump is switched off again. Only runs when the user asks.
    private fun measureFps() {
        Root.run("dumpsys SurfaceFlinger --timestats -enable >/dev/null 2>&1")
        val t0 = readTotalFrames()
        val s0 = SystemClock.elapsedRealtime()
        try { Thread.sleep(10_000) } catch (e: InterruptedException) { }
        val t1 = readTotalFrames()
        val s1 = SystemClock.elapsedRealtime()
        Root.run("dumpsys SurfaceFlinger --timestats -disable >/dev/null 2>&1")
        if (t0 == null || t1 == null || s1 <= s0) {
            ui.post { statusLine?.text = "FPS measure failed (no frame data)" }
            return
        }
        val fps = ((t1 - t0) * 1000.0 / (s1 - s0)).roundToInt().coerceAtLeast(0)
        lastFps = fps
        ui.post { onMeasured(fps) }
    }

    private fun onMeasured(fps: Int) {
        addHist(histFps, fps)
        session?.fps?.add(fps, skipZero = true)
        statFps?.set(fps, fps.toString())
        statusLine?.text = "Measured $fps FPS over 10 s"
        updateSum()
    }

    // Cumulative frame count of the display (timestats "totalFrames", in the legacy section at the top).
    private fun readTotalFrames(): Long? {
        val out = Root.run("dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | head -n 40")
        return TOTAL_FRAMES.find(out)?.groupValues?.get(1)?.toLongOrNull()
    }

    // CPU and GPU from cheap sysfs and proc reads.
    private fun readFile(path: String): String? = try { File(path).readText() } catch (e: Exception) { null }

    // CPU from /proc/stat and GPU from sysfs, read directly (no root process each second).
    // Only if the GPU files are not readable by the app, root reads them every 5 s.
    private fun sampleCpuGpu(tick: Int): Pair<Int?, Int?> {
        val cpu = parseCpu(readFile("/proc/stat")?.lineSequence()?.firstOrNull().orEmpty())
        var pct = readFile("$G/gpu_busy_percentage").orEmpty()
        var raw = readFile("$G/gpubusy").orEmpty()
        if (pct.isBlank() && raw.isBlank()) {
            if (tick % 5 != 0) return Pair(cpu, null)
            val p = Root.run("cat $G/gpu_busy_percentage 2>/dev/null; echo ---; cat $G/gpubusy 2>/dev/null").split("---")
            pct = p.getOrNull(0).orEmpty()
            raw = p.getOrNull(1).orEmpty()
        }
        return Pair(cpu, parseGpu(pct, raw))
    }

    // /proc/stat: cpu user nice system idle iowait irq softirq ...
    private fun parseCpu(s: String): Int? {
        val f = s.trim().split(WS)
        if (f.size < 6 || f[0] != "cpu") return null
        val nums = ArrayList<Long>()
        for (x in f.drop(1)) nums.add(x.toLongOrNull() ?: return null)
        val total = nums.sum()
        val idle = nums[3] + nums[4]
        val pt = prevCpuTotal
        val pi = prevCpuIdle
        prevCpuTotal = total
        prevCpuIdle = idle
        if (pt < 0) return null
        val dt = total - pt
        if (dt <= 0) return null
        return ((dt - (idle - pi)) * 100 / dt).toInt().coerceIn(0, 100)
    }

    // GPU: uses gpu_busy_percentage when the device has it, else the cumulative "busy total" in gpubusy.
    private fun parseGpu(pct: String, raw: String): Int? {
        pct.trim().removeSuffix("%").trim().toIntOrNull()?.let { return it.coerceIn(0, 100) }
        val f = raw.trim().split(WS)
        if (f.size < 2) return null
        val busy = f[0].toLongOrNull() ?: return null
        val total = f[1].toLongOrNull() ?: return null
        val pb = prevGpuBusy
        val pt = prevGpuTotal
        prevGpuBusy = busy
        prevGpuTotal = total
        if (pb < 0) return null
        val dt = total - pt
        if (dt <= 0) return null
        return ((busy - pb) * 100 / dt).toInt().coerceIn(0, 100)
    }

    // ---------- sessions (main thread) ----------

    private fun startSession(pkg: String) {
        endSession()
        histFps.clear(); histCpu.clear(); histGpu.clear()
        session = Session(pkg, System.currentTimeMillis())
        updateSum()
    }

    private fun endSession() {
        val s = session ?: return
        session = null
        s.endMs = System.currentTimeMillis()
        val samples = s.fps.n + s.cpu.n + s.gpu.n
        if (samples > 0 && s.endMs - s.startMs > 5000) SessionStore.append(this, s.toJson())
        updateSum()
    }

    private fun updateSum() {
        val s = session
        sumLine?.text = if (s == null) "" else
            "This session · FPS min ${s.fps.minV() ?: "-"} / avg ${s.fps.avg() ?: "-"} / max ${s.fps.maxV() ?: "-"}" +
            " · CPU avg ${s.cpu.avg() ?: "-"}% · GPU avg ${s.gpu.avg() ?: "-"}%"
    }

    // ---------- main thread: UI ----------

    private fun overlayParams(w: Int, h: Int, g: Int): WindowManager.LayoutParams =
        WindowManager.LayoutParams(
            w, h,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT
        ).also { it.gravity = g }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun onSample(fresh: Int?, cpu: Int?, gpu: Int?) {
        addHist(histFps, fresh)
        addHist(histCpu, cpu)
        addHist(histGpu, gpu)
        session?.let { s ->
            fresh?.let { s.fps.add(it, skipZero = true) }
            cpu?.let { s.cpu.add(it) }
            gpu?.let { s.gpu.add(it) }
        }
        statFps?.set(lastFps, lastFps?.toString() ?: "-")
        statCpu?.set(cpu, cpu?.let { "$it%" } ?: "-")
        statGpu?.set(gpu, gpu?.let { "$it%" } ?: "-")
        val gpuTxt = if (gpu == null) "GPU not readable" else "GPU OK"
        val fpsTxt = if (lastFps == null) "FPS: tap Measure FPS" else "FPS last measured: $lastFps"
        statusLine?.text = "$fpsTxt · CPU ${if (cpu == null) "-" else "OK"} · $gpuTxt"
        updateSum()
    }

    private fun addHist(q: ArrayDeque<Float>, v: Int?) {
        if (v == null) return
        q.addLast(v.toFloat())
        while (q.size > 120) q.removeFirst()
    }

    // Edge bar: thin blue bar on the right edge. Fades after 3 s but stays touchable.
    private fun showStrip() {
        if (strip == null) {
            val box = FrameLayout(this)
            val bar = View(this)
            bar.background = Ui.grad(this, Ui.ACCENT, Ui.PURPLE, 6)
            box.addView(bar, FrameLayout.LayoutParams(dp(10), dp(56), Gravity.END or Gravity.CENTER_VERTICAL))
            var startX = 0f
            box.setOnTouchListener { _, e ->
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { startX = e.rawX; wakeStrip() }
                    MotionEvent.ACTION_UP -> {
                        val dx = startX - e.rawX
                        if (dx > dp(20) || abs(dx) < dp(10)) openPanel()
                    }
                }
                true
            }
            wm.addView(box, overlayParams(dp(24), dp(72), Gravity.END or Gravity.CENTER_VERTICAL))
            strip = box
        }
        wakeStrip()
    }

    private fun wakeStrip() {
        val v = strip ?: return
        v.animate().cancel()
        v.alpha = 1f
        ui.removeCallbacks(fadeStrip)
        ui.postDelayed(fadeStrip, 3000)
    }

    private fun applyMonitor(on: Boolean) {
        monitorBox?.visibility = if (on) View.VISIBLE else View.GONE
        offHint?.visibility = if (on) View.GONE else View.VISIBLE
    }

    private fun openPanel() {
        if (panel != null) return
        ui.removeCallbacks(fadeStrip)

        val c = Controls(this) { on -> ui.post { applyMonitor(on) } }
        controls = c

        val root = Ui.column(this)
        root.background = Ui.grad(this, 0xF21B2442.toInt(), 0xF2101319.toInt(), 22, 0x33FFFFFF)
        root.setPadding(dp(14), dp(12), dp(14), dp(12))

        // Header: title + close. Swipe right here closes too.
        val header = Ui.row(this)
        header.addView(Ui.text(this, "Game panel", 16f, Ui.TEXT, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Ui.iconButton(this, "✕") { closePanel() })
        root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Monitor section (only when Live monitor is ON)
        val mon = Ui.column(this)
        monitorBox = mon
        val stats = Ui.row(this)
        val sFps = Stat(this, "FPS", Ui.GREEN, 165f)
        val sCpu = Stat(this, "CPU", Ui.ACCENT, 100f)
        val sGpu = Stat(this, "GPU", Ui.ORANGE, 100f, autoMin = 20f)
        sFps.load(histFps.toList()); sCpu.load(histCpu.toList()); sGpu.load(histGpu.toList())
        statFps = sFps; statCpu = sCpu; statGpu = sGpu
        for (s in listOf(sFps, sCpu, sGpu)) {
            stats.addView(s.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(6), 0)
            })
        }
        mon.addView(stats, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val sum = Ui.text(this, "", 11f, Ui.CYAN, true)
        sum.setPadding(0, dp(8), 0, 0)
        sumLine = sum
        mon.addView(sum, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val sl = Ui.text(this, "Starting...", 10f, Ui.SUB)
        statusLine = sl
        mon.addView(sl, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val measure = Ui.button(this, "Measure FPS (10 s)") {
            measureReq = true
            statusLine?.text = "Measuring FPS for 10 s, the game may stutter briefly..."
        }
        mon.addView(measure, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(6) })
        mon.setPadding(0, dp(10), 0, dp(6))
        // Everything below the header goes into one scroll area, so nothing gets cut off.
        val body = Ui.column(this)
        body.addView(mon, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val hint = Ui.text(this, "Live monitor is OFF. Turn it on in Performance > Live monitor.", 12f, Ui.SUB)
        hint.setPadding(0, dp(10), 0, dp(10))
        offHint = hint
        body.addView(hint, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        applyMonitor(Monitor.isOn(this))

        // Tabs and the selected page, inside the same scroll area
        val perf = c.performancePage()
        val tools = c.toolsPage()
        tools.visibility = View.GONE
        val tabs = Tabs(this, listOf("Performance", "Tools")) { i ->
            perf.visibility = if (i == 0) View.VISIBLE else View.GONE
            tools.visibility = if (i == 1) View.VISIBLE else View.GONE
        }
        body.addView(tabs.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        body.addView(perf, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        body.addView(tools, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val scroll = ScrollView(this)
        scroll.addView(body, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(scroll, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        // Only the header closes by swipe, so the stats area can scroll normally.
        swipeToClose(header)
        updateSum()

        val screenW = resources.displayMetrics.widthPixels
        val screenH = resources.displayMetrics.heightPixels
        val w = minOf(dp(340), screenW - dp(24))
        val h = (screenH * 0.84).toInt()
        wm.addView(root, overlayParams(w, h, Gravity.END or Gravity.CENTER_VERTICAL))
        panel = root
        c.start()
    }

    // Swipe right (more than 60dp) closes the panel.
    private fun swipeToClose(v: View) {
        var startX = 0f
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> startX = e.rawX
                MotionEvent.ACTION_UP -> if (e.rawX - startX > dp(60)) closePanel()
            }
            true
        }
    }

    private fun clearPanelRefs() {
        controls?.stop()
        controls = null
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statFps = null; statCpu = null; statGpu = null
        statusLine = null
        sumLine = null
        monitorBox = null
        offHint = null
    }

    private fun closePanel() {
        clearPanelRefs()
        wakeStrip()
    }

    private fun hideAll() {
        ui.removeCallbacks(fadeStrip)
        clearPanelRefs()
        strip?.let { runCatching { wm.removeView(it) } }
        strip = null
    }
}
