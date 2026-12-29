package com.krish.advancegamespace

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
    private var gamePkg: String? = null
    private var gameLayer: String? = null
    private var misses = 0
    private var zeroStreak = 0
    private var prevCpuTotal = -1L
    private var prevTotalFrames = -1L
    private var prevTotalMs = 0L
    private var timestatsOn = false
    private var prevCpuIdle = -1L
    private var prevGpuBusy = -1L
    private var prevGpuTotal = -1L
    private var lastStatus = ""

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
                if (tick % 2 == 0) {
                    if (Root.run("id -u").trim() != "0") {
                        status("Root not granted. Allow Krish Game Space in KernelSU or Magisk")
                    } else {
                        val fg = focusedPackage()
                        if (fg == null) {
                            status("Root OK, but could not read the focused app")
                        } else {
                            checkFocus(fg)
                            status(if (gamePkg != null) "Game running: $gamePkg" else "Waiting for a game (now: $fg)")
                        }
                    }
                }
                if (gamePkg != null && Monitor.isOn(this)) sampleTick(tick) else stopTimestats()
                tick++
            } catch (e: Exception) { }
            try { Thread.sleep(1000) } catch (e: InterruptedException) { break }
        }
    }

    private fun focusedPackage(): String? {
        val line = Root.run("dumpsys window | grep -m1 mCurrentFocus")
        return FOCUS.find(line)?.groupValues?.get(1)
    }

    private fun checkFocus(fg: String?) {
        if (fg == null || fg == packageName || fg == IGNORE_PKG) return
        if (fg in games) {
            misses = 0
            if (fg != gamePkg) {
                gamePkg = fg
                gameLayer = null
                zeroStreak = 0
                prevCpuTotal = -1; prevCpuIdle = -1; prevGpuBusy = -1; prevGpuTotal = -1
                prevTotalFrames = -1L
                ui.post { startSession(fg); showStrip() }
            }
        } else if (gamePkg != null) {
            // One miss can be a focus flicker, so the game must be gone for 3 checks (~6 s).
            misses++
            if (misses >= 3) {
                misses = 0
                gamePkg = null
                gameLayer = null
                ui.post { endSession(); hideAll() }
            }
        }
    }

    // Picks the SurfaceFlinger layer that actually presents frames (not a background layer).
    private fun findLayer(pkg: String): String? {
        // Only the layer name token: the --list line also has ids like "relativeParentId=..." that --latency rejects.
        // Newest layers are last in the list (their ids are the highest), so keep the last 12 unique names.
        val names = Root.run("dumpsys SurfaceFlinger --list | grep -o '[^ {}]*$pkg[^ {}]*' | awk '!s[\$0]++' | tail -n 12")
            .lines().map { it.trim() }.filter { it.isNotEmpty() && !it.contains('\'') }
        var best: String? = null
        var bestCount = 0
        for (n in names) {
            val c = frameTimes(Root.run("dumpsys SurfaceFlinger --latency '$n' | head -n 300")).size
            if (c > bestCount) {
                bestCount = c
                best = n
            }
        }
        return best ?: names.firstOrNull()
    }

    // While monitoring a game: timestats on (only then), FPS sampled every 2 s to keep the game light.
    private fun sampleTick(tick: Int) {
        if (!timestatsOn) {
            Root.run("dumpsys SurfaceFlinger --timestats -enable")
            timestatsOn = true
            prevTotalFrames = -1L
        }
        if (tick % 2 == 0) sampleOnce()
    }

    private fun stopTimestats() {
        if (timestatsOn) {
            Root.run("dumpsys SurfaceFlinger --timestats -disable")
            timestatsOn = false
        }
    }

    // FPS = SurfaceFlinger frames per second: change of timestats totalFrames over the time between samples.
    private fun sampleOnce(): Int? {
        val out = Root.run(
            "head -n 1 /proc/stat; echo ---; cat $G/gpu_busy_percentage 2>/dev/null; echo ---; " +
            "cat $G/gpubusy 2>/dev/null; echo ---; dumpsys SurfaceFlinger --timestats -dump 2>/dev/null | grep -m1 '^totalFrames'"
        )
        val p = out.split("---")
        val cpu = parseCpu(p.getOrNull(0).orEmpty())
        val gpu = parseGpu(p.getOrNull(1).orEmpty(), p.getOrNull(2).orEmpty())
        val total = Regex("totalFrames\\s*=\\s*(\\d+)").find(p.getOrNull(3).orEmpty())?.groupValues?.get(1)?.toLongOrNull()
        val now = System.currentTimeMillis()
        var fps: Int? = null
        if (total != null) {
            val pt = prevTotalFrames
            val pms = prevTotalMs
            prevTotalFrames = total
            prevTotalMs = now
            if (pt >= 0 && total >= pt && now > pms) {
                fps = ((total - pt) * 1000 / (now - pms)).toInt().coerceIn(0, 500)
            }
        }
        ui.post { onSample(fps, cpu, gpu, null) }
        return fps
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

    // SurfaceFlinger --latency: first line is refresh period, then "desired actual present" (ns).
    private fun frameTimes(s: String): List<Long> {
        val times = ArrayList<Long>()
        for (line in s.lines()) {
            val f = line.trim().split(WS)
            if (f.size != 3) continue
            val t = f[2].toLongOrNull() ?: continue
            if (t <= 0L || t == Long.MAX_VALUE) continue
            times.add(t)
        }
        return times
    }

    // FPS = presented frames in the last second. 0 when the layer shows no new frames.
    private fun parseFps(s: String): Int {
        val times = frameTimes(s)
        if (times.size < 2) return 0
        val last = times.max()
        return times.count { it > last - 1_000_000_000L }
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

    private fun onSample(fps: Int?, cpu: Int?, gpu: Int?, layer: String?) {
        addHist(histFps, fps)
        addHist(histCpu, cpu)
        addHist(histGpu, gpu)
        session?.let { s ->
            fps?.let { s.fps.add(it, skipZero = true) }
            cpu?.let { s.cpu.add(it) }
            gpu?.let { s.gpu.add(it) }
        }
        statFps?.set(fps, fps?.toString() ?: "-")
        statCpu?.set(cpu, cpu?.let { "$it%" } ?: "-")
        statGpu?.set(gpu, gpu?.let { "$it%" } ?: "-")
        statusLine?.text = when {
            fps == null -> "FPS: collecting (first second)... · CPU ${if (cpu == null) "-" else "OK"} · GPU ${if (gpu == null) "not readable" else "OK"}"
            else -> "FPS from SurfaceFlinger frames · CPU ${if (cpu == null) "-" else "OK"} · GPU ${if (gpu == null) "not readable" else "OK"}"
        }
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
        val sGpu = Stat(this, "GPU", Ui.ORANGE, 100f)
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
