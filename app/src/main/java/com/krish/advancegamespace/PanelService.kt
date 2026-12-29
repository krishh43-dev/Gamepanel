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
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

// Foreground service.
// - Every 2 s: checks root and the focused app. Game from games.tsv in front -> edge bar appears.
// - Edge bar: blue, fades out after 3 s. Swipe left (or tap) wakes it / opens the panel.
// - Panel: live FPS/CPU/GPU + WebUI options (Throttle Core, profiles, boosts, RAM clean, DND, FPS).
//   Close with ✕ or swipe right.
// - Game leaves focus -> bar and panel removed.
class PanelService : Service() {
    companion object {
        private val PKG = Regex("[A-Za-z0-9_.]+")
        private val FOCUS = Regex("\\s([A-Za-z0-9_.]+)/")
        private val WS = Regex("\\s+")
        private const val IGNORE_PKG = "com.android.systemui"
        private const val BIN = "/data/adb/modules/monster_mode/bin/monster"
        private const val BLUE = 0xFF0096FF.toInt()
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
    private var statusView: TextView? = null
    private var fpsGraph: GraphView? = null
    private var cpuGraph: GraphView? = null
    private var gpuGraph: GraphView? = null
    private val seeks = HashMap<String, SeekBar>()
    private val levelTexts = HashMap<String, TextView>()
    private val modeButtons = HashMap<String, Button>()
    private val dragging = HashSet<String>()
    private val pollRunnable = object : Runnable {
        override fun run() {
            refreshState()
            if (panel != null) ui.postDelayed(this, 6000)
        }
    }
    private val fadeStrip = Runnable { strip?.animate()?.alpha(0f)?.setDuration(300)?.start() }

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

    // ---------- notification ----------

    private fun buildNotification(text: String): Notification {
        val b = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, "panel") else Notification.Builder(this)
        return b.setContentTitle("Advance Game Space")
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
        if (fps != null) fpsGraph?.push(fps.toFloat())
        if (cpu != null) cpuGraph?.push(cpu.toFloat())
        if (gpu != null) gpuGraph?.push(gpu.toFloat())
        statusView?.text = "FPS ${fps ?: "-"}   CPU ${cpu?.let { "$it%" } ?: "-"}   GPU ${gpu?.let { "$it%" } ?: "-"}"
    }

    // Edge bar: small blue bar on the right edge. Fades after 3 s, stays touchable.
    private fun showStrip() {
        if (strip == null) {
            val box = FrameLayout(this)
            val bar = View(this)
            bar.background = GradientDrawable().apply {
                setColor(Color.argb(210, 0, 150, 255))
                val r = dp(6).toFloat()
                cornerRadii = floatArrayOf(r, r, 0f, 0f, 0f, 0f, r, r)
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

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.background = GradientDrawable().apply {
            setColor(Color.argb(235, 18, 18, 24))
            cornerRadius = dp(16).toFloat()
            setStroke(dp(1), Color.argb(160, 0, 150, 255))
        }
        root.setPadding(dp(12), dp(10), dp(12), dp(12))

        // Header: title + close (✕). Swipe right here closes too.
        val header = LinearLayout(this)
        header.orientation = LinearLayout.HORIZONTAL
        header.gravity = Gravity.CENTER_VERTICAL
        val title = text("Advance Game Space", 14f, BLUE, true)
        header.addView(title, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        header.addView(button("✕") { closePanel() })
        root.addView(header)

        val status = text("Sampling...", 12f, Color.WHITE, false)
        statusView = status
        root.addView(status)

        val fg = GraphView(this, Color.rgb(0, 230, 118), 165f)
        val cg = GraphView(this, Color.rgb(41, 182, 246), 100f)
        val gg = GraphView(this, Color.rgb(255, 171, 64), 100f)
        fpsGraph = fg; cpuGraph = cg; gpuGraph = gg
        root.addView(text("FPS / CPU / GPU", 10f, Color.LTGRAY, false))
        root.addView(fg, LinearLayout.LayoutParams(-1, dp(28)))
        root.addView(cg, LinearLayout.LayoutParams(-1, dp(28)))
        root.addView(gg, LinearLayout.LayoutParams(-1, dp(28)))

        // Scrollable options (same as WebUI)
        val opts = LinearLayout(this)
        opts.orientation = LinearLayout.VERTICAL
        seeks.clear(); levelTexts.clear(); modeButtons.clear()
        opts.addView(section("Features: slider = level, button = AUTO/ON/OFF"))
        for (f in FEATURES) opts.addView(featureBlock(f))
        opts.addView(section("Throttle Core (Game Mode)"))
        opts.addView(row(
            button("🔥 ON") { act("sh $BIN throttle on", "Throttle Core ON") },
            button("❄️ OFF") { act("sh $BIN throttle off", "Throttle Core OFF") }
        ))
        opts.addView(section("Game profile"))
        opts.addView(row(
            button("🔋 Battery") { act("sh $BIN profile battery", "Profile: Battery Saver") },
            button("⚖️ Balanced") { act("sh $BIN profile balanced", "Profile: Balanced") }
        ))
        opts.addView(row(
            button("🚀 Performance") { act("sh $BIN profile performance", "Profile: Performance") },
            button("🔥 Extreme") { act("sh $BIN profile extreme", "Profile: Extreme") }
        ))
        opts.addView(section("Boosts (all features)"))
        opts.addView(row(
            button("🤖 Auto") { act("sh $BIN all auto", "Auto applied") },
            button("🔥 All ON") { act("sh $BIN all on", "All boosts ON") }
        ))
        opts.addView(row(
            button("❄️ Cool down: all OFF") { act("sh $BIN all off", "All boosts OFF") }
        ))
        opts.addView(section("Clean"))
        opts.addView(row(
            button("🧹 RAM clean") { act("sh $BIN run ram", "RAM clean ho gaya") },
            button("🧨 Deep clean") { act("sh $BIN run deep", "Deep clean ho gaya") }
        ))
        opts.addView(section("Quick"))
        opts.addView(row(
            button("🌙 DND ON") { act("cmd notification set_dnd priority", "DND ON") },
            button("☀️ DND OFF") { act("cmd notification set_dnd off", "DND OFF") }
        ))
        opts.addView(row(
            button("📺 FPS 90") { act("sh $BIN set fps 90", "FPS target 90") },
            button("📺 FPS 120") { act("sh $BIN set fps 120", "FPS target 120") }
        ))

        val scroll = ScrollView(this)
        scroll.addView(opts)
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))

        swipeToClose(header); swipeToClose(title); swipeToClose(status); swipeToClose(fg); swipeToClose(cg); swipeToClose(gg)

        val h = (resources.displayMetrics.heightPixels * 0.82).toInt()
        wm.addView(root, overlayParams(dp(290), h, Gravity.END or Gravity.CENTER_VERTICAL))
        panel = root
        ui.post(pollRunnable)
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
        ui.removeCallbacks(pollRunnable)
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statusView = null
        fpsGraph = null; cpuGraph = null; gpuGraph = null
        wakeStrip()
    }

    private fun hideAll() {
        ui.removeCallbacks(fadeStrip)
        ui.removeCallbacks(pollRunnable)
        panel?.let { runCatching { wm.removeView(it) } }
        panel = null
        statusView = null
        fpsGraph = null; cpuGraph = null; gpuGraph = null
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

    private fun section(label: String): TextView =
        text(label, 11f, BLUE, true).apply { setPadding(0, dp(8), 0, dp(2)) }

    private fun button(label: String, onClick: () -> Unit): Button =
        Button(this).apply {
            text = label
            textSize = 11f
            isAllCaps = false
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
            ui.post {
                Toast.makeText(this, label, Toast.LENGTH_SHORT).show()
                refreshState()
            }
        }.start()
    }

    private fun featureBlock(f: Feature): LinearLayout {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(0, dp(4), 0, dp(4))

        val top = LinearLayout(this)
        top.orientation = LinearLayout.HORIZONTAL
        top.gravity = Gravity.CENTER_VERTICAL
        val name = text(f.label, 12f, Color.WHITE, true)
        val lvl = text("-", 11f, BLUE, false)
        val mode = Button(this).apply {
            text = "AUTO"
            tag = "auto"
            textSize = 10f
            isAllCaps = false
            setOnClickListener { cycleMode(f.key, f.label) }
        }
        top.addView(name, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        top.addView(lvl, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        top.addView(mode, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        val seek = SeekBar(this)
        seek.max = f.levels.size - 1
        seek.progress = 0
        lvl.text = f.levels[0].second
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) lvl.text = f.levels[p].second
            }
            override fun onStartTrackingTouch(sb: SeekBar) { dragging.add(f.key) }
            override fun onStopTrackingTouch(sb: SeekBar) {
                dragging.remove(f.key)
                val (value, shown) = f.levels[sb.progress]
                act("sh $BIN level ${f.key} $value", "${f.label}: $shown")
            }
        })

        box.addView(top)
        box.addView(seek)
        seeks[f.key] = seek
        levelTexts[f.key] = lvl
        modeButtons[f.key] = mode
        return box
    }

    private fun cycleMode(key: String, label: String) {
        val cur = modeButtons[key]?.tag as? String ?: "auto"
        val next = when (cur) { "auto" -> "on"; "on" -> "off"; else -> "auto" }
        act("sh $BIN mode $key $next", "$label mode: ${next.uppercase()}")
    }

    // Reads current levels/modes from the module (same as WebUI poll). Runs off the main thread.
    private fun refreshState() {
        if (panel == null) return
        Thread {
            val st = parseKv(Root.run("sh $BIN status"))
            ui.post { applyState(st) }
        }.start()
    }

    private fun applyState(st: Map<String, String>) {
        for (f in FEATURES) {
            val seek = seeks[f.key] ?: continue
            val idx = f.levels.indexOfFirst { it.first == st["level_${f.key}"] }
            if (f.key !in dragging && idx >= 0) {
                seek.progress = idx
                levelTexts[f.key]?.text = f.levels[idx].second
            }
            val mode = (st["mode_${f.key}"] ?: "auto").lowercase()
            modeButtons[f.key]?.apply { text = mode.uppercase(); tag = mode }
        }
    }

    private fun parseKv(t: String): Map<String, String> {
        val m = HashMap<String, String>()
        for (l in t.lines()) {
            val i = l.indexOf('=')
            if (i > 0) m[l.substring(0, i).trim()] = l.substring(i + 1).trim().removeSurrounding("\"")
        }
        return m
    }
}

// Feature rows: key is the module name, levels are value -> label (same as WebUI LV table).
private class Feature(val key: String, val label: String, val levels: List<Pair<String, String>>)

private val FEATURES = listOf(
    Feature("cpu", "⚡ CPU", listOf("saver" to "Saver", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")),
    Feature("gpu", "🎯 GPU", listOf("saver" to "Saver", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")),
    Feature("thermal", "🌡️ Thermal", listOf("light" to "Light", "normal" to "Normal")),
    Feature("net", "📡 Network", listOf("basic" to "Basic", "balanced" to "Balanced", "full" to "Full")),
    Feature("touch", "👆 Touch", listOf("balanced" to "Balanced", "smooth" to "Smooth", "fast" to "Fast", "max" to "Max", "ultra" to "Ultra"))
)
