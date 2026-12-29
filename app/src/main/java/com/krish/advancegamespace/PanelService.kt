package com.krish.advancegamespace

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

// Foreground service: watches the focused app every 2 s. When a game from games.tsv is in front,
// a thin strip appears on the right edge. Swipe left (or tap) on it to open the panel.
// When the game leaves focus, strip and panel are removed.
// While a game is active, samples FPS / CPU / GPU once per second for the live graphs.
class PanelService : Service() {
    companion object {
        private val PKG = Regex("[A-Za-z0-9_.]+")
        private val FOCUS = Regex("\\s([A-Za-z0-9_.]+)/")
        private val WS = Regex("\\s+")
        private const val IGNORE_PKG = "com.android.systemui"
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

    // Main-thread state
    private var strip: View? = null
    private var panel: View? = null
    private var statusView: TextView? = null
    private var fpsGraph: GraphView? = null
    private var cpuGraph: GraphView? = null
    private var gpuGraph: GraphView? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        loadGames()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForegroundCompat()
        if (!running) {
            running = true
            worker = Thread { loop() }.apply { isDaemon = true; start() }
        }
        return START_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        running = false
        worker?.interrupt()
        hideAll()
        super.onDestroy()
    }

    private var lastStatus = ""

    private fun buildNotification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "panel") else Notification.Builder(this)
        return b.setContentTitle("Advance Game Space")
            .setContentText(text)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setOngoing(true)
            .build()
    }

    // Shows live status in the notification (worker thread only). Helps debug root / game detection.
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
        val n = buildNotification("Panel chal raha hai, game ka wait...")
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
                        status("Root nahi mila. KernelSU/Magisk me Advance Game Space ko allow karein")
                    } else {
                        val fg = focusedPackage()
                        if (fg == null) {
                            status("Root OK, lekin focus padh nahi paya")
                        } else {
                            checkFocus(fg)
                            status(if (gamePkg != null) "Game chal raha: $gamePkg" else "Game ka wait... (abhi: $fg)")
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

    // SurfaceFlinger --latency: first line is refresh period, then "desired actual present" in ns.
    // FPS = number of presented frames in the last second.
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
        if (fps != null) fpsGraph?.push(fps.toFloat())
        if (cpu != null) cpuGraph?.push(cpu.toFloat())
        if (gpu != null) gpuGraph?.push(gpu.toFloat())
        statusView?.text = "FPS ${fps ?: "-"}   CPU ${cpu?.let { "$it%" } ?: "-"}   GPU ${gpu?.let { "$it%" } ?: "-"}"
    }

    private fun showStrip() {
        if (strip != null) return
        val v = View(this)
        v.setBackgroundColor(Color.argb(150, 255, 90, 0))
        var startX = 0f
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> startX = e.rawX
                MotionEvent.ACTION_UP -> {
                    val dx = startX - e.rawX
                    if (dx > dp(30) || abs(dx) < dp(10)) openPanel()
                }
            }
            true
        }
        wm.addView(v, overlayParams(dp(22), dp(120), Gravity.END or Gravity.CENTER_VERTICAL))
        strip = v
    }

    private fun openPanel() {
        if (panel != null) return
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setBackgroundColor(Color.argb(210, 20, 20, 24))
        root.setPadding(dp(10), dp(8), dp(10), dp(8))

        val title = text("Advance Game Space", 13f, Color.WHITE, true)
        val status = text("Sampling...", 12f, Color.WHITE, false)
        statusView = status
        val fg = GraphView(this, Color.rgb(0, 230, 118), 165f)
        val cg = GraphView(this, Color.rgb(41, 182, 246), 100f)
        val gg = GraphView(this, Color.rgb(255, 171, 64), 100f)
        fpsGraph = fg; cpuGraph = cg; gpuGraph = gg

        root.addView(title)
        root.addView(status)
        root.addView(text("FPS", 10f, Color.WHITE, false))
        root.addView(fg, LinearLayout.LayoutParams(-1, dp(36)))
        root.addView(text("CPU", 10f, Color.WHITE, false))
        root.addView(cg, LinearLayout.LayoutParams(-1, dp(36)))
        root.addView(text("GPU", 10f, Color.WHITE, false))
        root.addView(gg, LinearLayout.LayoutParams(-1, dp(36)))

        root.addView(row(
            button("Game ON") { act("sh ${Root.BIN} throttle on", "Game mode ON") },
            button("Game OFF") { act("sh ${Root.BIN} throttle off", "Game mode OFF") }
        ))
        root.addView(row(
            button("DND ON") { act("cmd notification set_dnd priority", "DND ON") },
            button("DND OFF") { act("cmd notification set_dnd off", "DND OFF") }
        ))
        root.addView(row(
            button("RAM clean") { act("sh ${Root.BIN} run ram", "RAM clean ho gaya") },
            button("Close") { closePanel() }
        ))

        // Swipe right on the title/status/graphs closes the panel (buttons consume their own touches).
        swipeToClose(title); swipeToClose(status); swipeToClose(fg); swipeToClose(cg); swipeToClose(gg)

        wm.addView(root, overlayParams(dp(260), WindowManager.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        panel = root
    }

    private fun swipeToClose(v: View) {
        var startX = 0f
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> startX = e.rawX
                MotionEvent.ACTION_UP -> if (e.rawX - startX > dp(80)) closePanel()
            }
            true
        }
    }

    private fun closePanel() {
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statusView = null
        fpsGraph = null; cpuGraph = null; gpuGraph = null
    }

    private fun hideAll() {
        closePanel()
        strip?.let { runCatching { wm.removeView(it) } }
        strip = null
    }

    private fun text(s: String, size: Float, color: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = s
            textSize = size
            setTextColor(color)
            if (bold) setTypeface(null, Typeface.BOLD)
        }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 11f
            setOnClickListener { onClick() }
        }

    private fun row(vararg views: View): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            for (v in views) addView(v, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        }

    // Runs a root command off the main thread, then shows a short toast.
    private fun act(cmd: String, label: String) {
        Thread {
            Root.run(cmd)
            ui.post { Toast.makeText(this, label, Toast.LENGTH_SHORT).show() }
        }.start()
    }
}
