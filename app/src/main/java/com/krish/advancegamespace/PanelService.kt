package com.krish.advancegamespace

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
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
// - Edge bar: blue, fades after 3 s. Swipe left (or tap) wakes it and opens the panel.
// - Panel: live FPS/CPU/GPU stats, Performance and Tools tabs (see Controls.kt).
//   Close with ✕ or swipe right.
// - Game leaves focus -> bar and panel removed.
class PanelService : Service() {
    companion object {
        private val PKG = Regex("[A-Za-z0-9_.]+")
        private val FOCUS = Regex("\\s([A-Za-z0-9_.]+)/")
        private val WS = Regex("\\s+")
        private const val IGNORE_PKG = "com.android.systemui"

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
    private var prevCpuTotal = -1L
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
    private val fadeStrip = Runnable { strip?.animate()?.alpha(0f)?.setDuration(300)?.start() }
    private var statusLine: TextView? = null

    // Graph history: kept while the game runs, so closing and reopening the panel does not clear the graphs.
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
                tick++
                if (gamePkg != null) sampleOnce()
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
            if (fg != gamePkg) {
                gamePkg = fg
                gameLayer = findLayer(fg)
                prevCpuTotal = -1; prevCpuIdle = -1; prevGpuBusy = -1; prevGpuTotal = -1
                ui.post { showStrip() }
            }
        } else if (gamePkg != null) {
            gamePkg = null
            gameLayer = null
            ui.post { hideAll() }
        }
    }

    private fun findLayer(pkg: String): String? {
        val out = Root.run("dumpsys SurfaceFlinger --list | grep -m1 '$pkg'")
        return out.lines().firstOrNull()?.trim()?.takeIf { it.isNotEmpty() && !it.contains('\'') }
    }

    private fun sampleOnce() {
        val layer = gameLayer
        val latency = if (layer != null) "dumpsys SurfaceFlinger --latency '$layer' | head -n 300" else "true"
        val out = Root.run("head -n 1 /proc/stat; echo ---; cat /sys/class/kgsl/kgsl-3d0/gpubusy 2>/dev/null; echo ---; $latency")
        val parts = out.split("---")
        val cpu = parseCpu(parts.getOrNull(0).orEmpty())
        val gpu = parseGpu(parts.getOrNull(1).orEmpty())
        val fps = if (layer != null) parseFps(parts.getOrNull(2).orEmpty()) else null
        ui.post { onSample(fps, cpu, gpu) }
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

    // kgsl gpubusy: "busy total" (cumulative counters)
    private fun parseGpu(s: String): Int? {
        val f = s.trim().split(WS)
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
    // FPS = presented frames in the last second.
    private fun parseFps(s: String): Int? {
        val times = ArrayList<Long>()
        for (line in s.lines()) {
            val f = line.trim().split(WS)
            if (f.size != 3) continue
            val t = f[2].toLongOrNull() ?: continue
            if (t <= 0L || t == Long.MAX_VALUE) continue
            times.add(t)
        }
        if (times.size < 2) return 0
        val last = times.max()
        return times.count { it > last - 1_000_000_000L }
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

    private fun onSample(fps: Int?, cpu: Int?, gpu: Int?) {
        addHist(histFps, fps)
        addHist(histCpu, cpu)
        addHist(histGpu, gpu)
        statFps?.set(fps, fps?.toString() ?: "-")
        statCpu?.set(cpu, cpu?.let { "$it%" } ?: "-")
        statGpu?.set(gpu, gpu?.let { "$it%" } ?: "-")
        statusLine?.text = when {
            fps == null && cpu == null && gpu == null -> "Collecting data... keep playing"
            cpu == null || gpu == null -> "CPU/GPU data partly missing (GPU: ${if (gpu == null) "not readable" else "ok"})"
            else -> "Live data OK"
        }
    }

    private fun addHist(q: ArrayDeque<Float>, v: Int?) {
        if (v == null) return
        q.addLast(v.toFloat())
        while (q.size > 120) q.removeFirst()
    }

    // Edge bar: thin blue bar on the right edge. Fades after 3 s but stays touchable.
    private fun showStrip() {
        if (strip == null) {
            // New game session: start fresh graphs.
            histFps.clear(); histCpu.clear(); histGpu.clear()
            val box = FrameLayout(this)
            val bar = View(this)
            bar.background = Ui.bg(this, Ui.ACCENT, 6).apply {
                alpha = 210
            }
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

    private fun openPanel() {
        if (panel != null) return
        ui.removeCallbacks(fadeStrip)

        val c = Controls(this)
        controls = c

        val root = Ui.column(this)
        root.background = Ui.bg(this, 0xF2121419.toInt(), 22, 0x33FFFFFF)
        root.setPadding(dp(14), dp(12), dp(14), dp(12))

        // Header: title + close. Swipe right here closes too.
        val header = Ui.row(this)
        header.addView(Ui.text(this, "Game panel", 16f, Ui.TEXT, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(Ui.iconButton(this, "✕") { closePanel() })
        root.addView(header, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Live stats
        val stats = Ui.row(this)
        val sFps = Stat(this, "FPS", Ui.GREEN, 165f)
        val sCpu = Stat(this, "CPU", Ui.ACCENT, 100f)
        val sGpu = Stat(this, "GPU", Ui.ORANGE, 100f)
        sFps.load(histFps); sCpu.load(histCpu); sGpu.load(histGpu)
        statFps = sFps; statCpu = sCpu; statGpu = sGpu
        for (s in listOf(sFps, sCpu, sGpu)) {
            stats.addView(s.view, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                setMargins(0, 0, dp(6), 0)
            })
        }
        root.addView(stats, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(10)
            bottomMargin = dp(6)
        })

        val sl = Ui.text(this, "Starting...", 10f, Ui.SUB)
        statusLine = sl
        root.addView(sl, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // Tabs + pages
        val perf = ScrollView(this)
        perf.addView(c.performancePage())
        val tools = ScrollView(this)
        tools.addView(c.toolsPage())
        tools.visibility = View.GONE

        val pages = FrameLayout(this)
        pages.addView(perf, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))
        pages.addView(tools, FrameLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT))

        val tabs = Tabs(this, listOf("Performance", "Tools")) { i ->
            perf.visibility = if (i == 0) View.VISIBLE else View.GONE
            tools.visibility = if (i == 1) View.VISIBLE else View.GONE
        }
        root.addView(tabs.view, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        root.addView(pages, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))

        swipeToClose(header)
        swipeToClose(stats)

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

    private fun closePanel() {
        controls?.stop()
        controls = null
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statFps = null; statCpu = null; statGpu = null
        statusLine = null
        wakeStrip()
    }

    private fun hideAll() {
        ui.removeCallbacks(fadeStrip)
        controls?.stop()
        controls = null
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statFps = null; statCpu = null; statGpu = null
        statusLine = null
        strip?.let { runCatching { wm.removeView(it) } }
        strip = null
    }
}
