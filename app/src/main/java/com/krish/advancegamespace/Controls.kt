package com.krish.advancegamespace

import android.content.Context
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

private class Feature(val key: String, val label: String, val levels: List<Pair<String, String>>)

private val FEATURES = listOf(
    Feature("cpu", "CPU", listOf("saver" to "Saver", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")),
    Feature("gpu", "GPU", listOf("saver" to "Saver", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")),
    Feature("thermal", "Thermal", listOf("light" to "Light", "normal" to "Normal")),
    Feature("net", "Network", listOf("basic" to "Basic", "balanced" to "Balanced", "full" to "Full")),
    Feature("touch", "Touch", listOf("balanced" to "Balanced", "smooth" to "Smooth", "fast" to "Fast", "max" to "Max", "ultra" to "Ultra"))
)

// Performance and Tools pages, used by the app and the floating panel.
// A control keeps the value you chose for 4 s, so the status poll does not move it back.
class Controls(private val ctx: Context, private val onMonitorChange: (Boolean) -> Unit = {}) {
    private val main = Handler(Looper.getMainLooper())
    private var polling = false
    private var syncing = false
    private var syncingMonitor = false

    private val holds = HashMap<String, Long>()

    private var profile: Segmented? = null
    private var profileNow: TextView? = null
    private var fpsSeg: Segmented? = null
    private var throttleSwitch: Switch? = null
    private var engineText: TextView? = null
    private var tGame: Tile? = null
    private var tDnd: Tile? = null
    private var t120: Tile? = null
    private var rawText: TextView? = null

    // Refresh the user picked (90/120). Kept across profile taps, because the module's profile resets refresh to auto.
    private var chosenHz: String? = null
    // Profile the user tapped, shown while the module says custom (profile levels + kept refresh).
    private var profileLabel: String? = null
    private var fpsNote: TextView? = null

    private var throttleOn = false
    private var dndOn = false
    private var fps120 = false

    private val seeks = HashMap<String, SeekBar>()
    private val levelTexts = HashMap<String, TextView>()
    private val modeChips = HashMap<String, TextView>()
    private val dragging = HashSet<String>()

    private val pollTask = object : Runnable {
        override fun run() {
            if (!polling) return
            refresh()
            main.postDelayed(this, 15000)
        }
    }

    fun start() {
        if (polling) return
        polling = true
        main.post(pollTask)
    }

    fun stop() {
        polling = false
        main.removeCallbacks(pollTask)
    }

    private fun hold(key: String) {
        holds[key] = System.currentTimeMillis() + 4000L
    }

    private fun held(key: String): Boolean = (holds[key] ?: 0L) > System.currentTimeMillis()

    // Runs the module command. Shows the module's answer when it refuses, and drops the hold so the UI shows the real value.
    // expect: text the module's output must contain, otherwise the change is reported as not applied.
    private fun exec(cmd: String, label: String, key: String? = null, expect: String? = null) {
        if (key != null) hold(key)
        if (cmd.contains(" level ") || cmd.contains(" mode ") || cmd.contains(" all ")) profileLabel = null
        Thread {
            val out = Root.run(cmd).trim()
            main.post {
                val failed = out.contains("bad") || out.contains("denied") || out.contains("not found") ||
                    (expect != null && !out.contains(expect))
                if (failed) {
                    if (key != null) holds.remove(key)
                    Toast.makeText(ctx, "Not applied. Module said: ${out.take(300).ifBlank { "(no output)" }}", Toast.LENGTH_LONG).show()
                } else {
                    Toast.makeText(ctx, label, Toast.LENGTH_SHORT).show()
                }
                main.postDelayed({ refresh() }, 1200)
            }
        }.start()
    }

    // FPS check: the focused game's SurfaceFlinger layers and how many frames each one reports.
    private fun showFpsCheck() {
        rawText?.text = "Checking FPS layers..."
        Thread {
            val t = Root.run(
                "fg=\$(dumpsys window | grep -m1 mCurrentFocus | grep -o '[A-Za-z0-9_.]*/' | head -n 1 | tr -d /); " +
                "echo focus=\$fg; " +
                "for n in \$(dumpsys SurfaceFlinger --list | grep -o \"[^ {}]*\$fg[^ {}]*\" | sort -u | head -n 8); do " +
                "echo \"layer=\$n frames=\$(dumpsys SurfaceFlinger --latency \"\$n\" | awk 'NF==3 && \$3>0' | wc -l)\"; done; " +
                "echo '--- timestats:'; dumpsys SurfaceFlinger --timestats -enable >/dev/null 2>&1; sleep 3; dumpsys SurfaceFlinger --timestats -dump | head -n 60; dumpsys SurfaceFlinger --timestats -disable >/dev/null 2>&1"
            ).trim()
            main.post { rawText?.text = t.ifBlank { "No output. Open a game first, then tap again." } }
        }.start()
    }

    // Raw module output (status + stats) for checking exactly what the module reports.
    private fun showRaw() {
        rawText?.text = "Reading..."
        Thread {
            val t = Root.run("sh ${Root.BIN} status; sh ${Root.BIN} stats; echo '--- log:'; tail -n 12 /data/adb/monster/log 2>/dev/null").trim()
            main.post { rawText?.text = t.ifBlank { "No output. Root may be denied for this app." } }
        }.start()
    }

    fun refresh() {
        Thread {
            val st = parseKv(Root.run("sh ${Root.BIN} status; sh ${Root.BIN} stats; echo zen=\$(settings get global zen_mode)"))
            main.post { apply(st) }
        }.start()
    }

    // ---------- actions (optimistic: UI changes now, module gets the command) ----------

    private fun setProfile(v: String) {
        profile?.select(v)
        profileNow?.text = "Current: $v"
        profileLabel = v
        val hz = chosenHz
        if (hz != null) {
            // The profile sets refresh to auto, so put the picked refresh back right after it.
            hold("fps")
            exec("sh ${Root.BIN} profile $v; sh ${Root.BIN} set fps $hz", "Profile: $v, refresh kept at $hz Hz", "profile")
        } else {
            exec("sh ${Root.BIN} profile $v", "Profile: $v", "profile")
        }
    }

    private fun setThrottle(on: Boolean) {
        throttleOn = on
        syncing = true
        throttleSwitch?.isChecked = on
        syncing = false
        tGame?.set(on)
        exec("sh ${Root.BIN} throttle ${if (on) "on" else "off"}", "Throttle Core ${if (on) "ON" else "OFF"}", "throttle")
    }

    private fun setDnd(on: Boolean) {
        dndOn = on
        tDnd?.set(on)
        exec(if (on) "cmd notification set_dnd priority" else "cmd notification set_dnd off",
            if (on) "Do not disturb ON" else "Do not disturb OFF", "zen")
    }

    private fun setFps(hz: String) {
        fps120 = hz == "120"
        chosenHz = hz
        t120?.set(fps120)
        fpsSeg?.select(hz)
        // Reads fps back from the module, so a value that did not stick is reported instead of shown as set.
        // Throttle Core ON makes the module force fps=auto, so a pick cannot show until it is OFF.
        if (throttleOn) {
            exec("sh ${Root.BIN} set fps $hz", "Saved $hz Hz. Throttle Core is ON, so refresh uses Auto until you turn it OFF", "fps")
        } else {
            exec("sh ${Root.BIN} set fps $hz; sh ${Root.BIN} status | grep -m1 '^fps='", "Refresh $hz Hz set", "fps", "fps=$hz")
        }
    }

    private fun cycleMode(key: String, label: String) {
        val cur = modeChips[key]?.tag as? String ?: "auto"
        val next = when (cur) {
            "auto" -> "on"
            "on" -> "off"
            else -> "auto"
        }
        modeChips[key]?.apply {
            text = next.uppercase()
            tag = next
        }
        exec("sh ${Root.BIN} mode $key $next", "$label: ${next.uppercase()}", "mode_$key")
    }

    // ---------- Pages (the app tabs and the floating panel use these same pieces) ----------

    // Live monitor: FPS, CPU and GPU graphs with session stats. OFF = no sampling.
    fun monitorCard(): LinearLayout {
        val mc = Ui.card(ctx)
        val mrow = Ui.row(ctx)
        mrow.addView(Ui.textCol(ctx, "Live monitor", "FPS, CPU and GPU graphs with session stats. OFF = no sampling."),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val msw = Ui.switchView(ctx) { on ->
            if (!syncingMonitor) {
                Monitor.setOn(ctx, on)
                onMonitorChange(on)
                Toast.makeText(ctx, if (on) "Live monitor ON" else "Live monitor OFF", Toast.LENGTH_SHORT).show()
            }
        }
        syncingMonitor = true
        msw.isChecked = Monitor.isOn(ctx)
        syncingMonitor = false
        mrow.addView(msw)
        mc.addView(mrow)
        return mc
    }

    // Game profile, Game mode (Throttle Core and refresh), per-feature levels and quick clean.
    fun tuneSection(): LinearLayout {
        val page = Ui.column(ctx)

        page.addView(Ui.label(ctx, "Game profile"))
        val seg = Segmented(ctx, listOf("battery" to "Battery", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")) { v ->
            setProfile(v)
        }
        profile = seg
        Ui.stack(page, seg, ctx, 6)
        val pn = Ui.text(ctx, "Current: -", 12f, Ui.SUB)
        profileNow = pn
        Ui.stack(page, pn, ctx)

        page.addView(Ui.label(ctx, "Game mode"))
        val gm = Ui.card(ctx)
        val gmRow = Ui.row(ctx)
        gmRow.addView(Ui.textCol(ctx, "Throttle Core", "CPU and GPU boost, only while gaming"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Ui.switchView(ctx) { on -> if (!syncing) setThrottle(on) }
        throttleSwitch = sw
        gmRow.addView(sw)
        gm.addView(gmRow)
        gm.addView(Ui.text(ctx, "Screen refresh rate", 14f, Ui.TEXT, true).apply {
            setPadding(0, Ui.dp(ctx, 14), 0, Ui.dp(ctx, 8))
        })
        val fs = Segmented(ctx, listOf("90" to "90 Hz", "120" to "120 Hz")) { v -> setFps(v) }
        fpsSeg = fs
        gm.addView(fs)
        val fn = Ui.text(ctx, "", 11f, Ui.SUB)
        fn.setPadding(0, Ui.dp(ctx, 8), 0, 0)
        fpsNote = fn
        gm.addView(fn)
        Ui.stack(page, gm, ctx)

        page.addView(Ui.label(ctx, "Levels: drag slider, tap chip for mode"))
        val lv = Ui.card(ctx)
        for (f in FEATURES) lv.addView(featureRow(f))
        Ui.stack(page, lv, ctx)

        page.addView(Ui.label(ctx, "Quick"))
        Ui.grid(ctx, page, listOf(
            Tile(ctx, "RAM clean", "Safe", Ui.GREEN) { exec("sh ${Root.BIN} run ram", "RAM cleaned") },
            Tile(ctx, "Deep clean", "Drop caches", Ui.ORANGE) { exec("sh ${Root.BIN} run deep", "Deep clean done") }
        ))
        return page
    }

    // Quick switches for games: Throttle Core, Do not disturb, 120 Hz, and the all-features row.
    fun gameSection(): LinearLayout {
        val page = Ui.column(ctx)
        val tg = Tile(ctx, "Game mode", "Throttle Core", Ui.GREEN) { setThrottle(!throttleOn) }
        val td = Tile(ctx, "Do not disturb", "Silence alerts", Ui.PURPLE) { setDnd(!dndOn) }
        val t1 = Tile(ctx, "120 Hz", "Smooth screen", Ui.CYAN) { setFps(if (fps120) "90" else "120") }
        tGame = tg
        tDnd = td
        t120 = t1
        Ui.grid(ctx, page, listOf(tg, td, t1))
        Ui.grid(ctx, page, listOf(
            Tile(ctx, "Auto", "All features", Ui.ACCENT) { exec("sh ${Root.BIN} all auto", "Auto applied") },
            Tile(ctx, "All boosts", "Max", Ui.ORANGE) { exec("sh ${Root.BIN} all on", "All boosts ON") },
            Tile(ctx, "Cool down", "All OFF", Ui.PINK) { exec("sh ${Root.BIN} all off", "All boosts OFF") }
        ))
        return page
    }

    // Module state and diagnostics: raw module output and the FPS layer check.
    fun diagSection(): LinearLayout {
        val page = Ui.column(ctx)
        val eng = Ui.text(ctx, "Module watcher: checking...", 12f, Ui.SUB, true)
        engineText = eng
        Ui.stack(page, eng, ctx, 4)
        Ui.grid(ctx, page, listOf(
            Tile(ctx, "Read status", "Raw module output", Ui.SUB) { showRaw() },
            Tile(ctx, "FPS check", "Layers + frames", Ui.CYAN) { showFpsCheck() }
        ))
        val raw = Ui.text(ctx, "Tap Read status to see what the module reports.", 10f, Ui.SUB)
        raw.typeface = android.graphics.Typeface.MONOSPACE
        raw.setTextIsSelectable(true)
        rawText = raw
        Ui.stack(page, Ui.card(ctx).apply { addView(raw) }, ctx, 0)
        return page
    }

    // Used by the floating panel: monitor, then tune.
    fun performancePage(): LinearLayout {
        val page = Ui.column(ctx)
        Ui.stack(page, monitorCard(), ctx)
        page.addView(tuneSection())
        return page
    }

    private fun featureRow(f: Feature): LinearLayout {
        val box = Ui.column(ctx)
        box.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6))

        val top = Ui.row(ctx)
        top.addView(Ui.text(ctx, f.label, 13f, Ui.TEXT, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val lvl = Ui.text(ctx, "-", 12f, Ui.CYAN, true)
        top.addView(lvl)
        val chip = Ui.chip(ctx, "AUTO") { cycleMode(f.key, f.label) }
        top.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(ctx, 10)
        })
        box.addView(top)

        val seek = SeekBar(ctx)
        seek.max = f.levels.size - 1
        seek.progressTintList = ColorStateList.valueOf(Ui.CYAN)
        seek.progressBackgroundTintList = ColorStateList.valueOf(Ui.TRACK)
        seek.thumbTintList = ColorStateList.valueOf(Ui.ACCENT)
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser) lvl.text = f.levels[p].second
            }
            override fun onStartTrackingTouch(sb: SeekBar) {
                dragging.add(f.key)
            }
            override fun onStopTrackingTouch(sb: SeekBar) {
                dragging.remove(f.key)
                val (value, shown) = f.levels[sb.progress]
                lvl.text = shown
                exec("sh ${Root.BIN} level ${f.key} $value", "${f.label}: $shown", "level_${f.key}")
            }
        })
        box.addView(seek)

        seeks[f.key] = seek
        levelTexts[f.key] = lvl
        modeChips[f.key] = chip
        return box
    }

    // Used by the floating panel: quick switches, then diagnostics.
    fun toolsPage(): LinearLayout {
        val page = Ui.column(ctx)
        page.addView(gameSection())
        page.addView(diagSection())
        return page
    }

    // ---------- state from the module ----------

    private fun apply(st: Map<String, String>) {
        syncing = true
        if (!held("throttle")) {
            throttleOn = st["throttle"] == "1"
            throttleSwitch?.isChecked = throttleOn
            tGame?.set(throttleOn)
        }
        if (!held("zen")) {
            dndOn = (st["zen"] ?: "0") != "0"
            tDnd?.set(dndOn)
        }
        if (!held("fps")) {
            val f = st["fps"]
            if (f == "90" || f == "120") chosenHz = f
            fps120 = f == "120"
            t120?.set(fps120)
            fpsSeg?.select(if (f == "90" || f == "120") f else null)
        }
        if (!held("profile")) {
            val p = st["profile"]
            val shown = if (p == "custom" && profileLabel != null) profileLabel else p
            profile?.select(shown)
            profileNow?.text = "Current: ${shown ?: "-"}"
        }
        syncing = false

        fpsNote?.text = if (throttleOn)
            "Throttle Core is ON: refresh is forced to Auto (your display max). Turn Throttle Core OFF to pick 90 or 120 Hz."
        else "Pick 90 or 120 Hz. It is saved and used during games."

        val d = st["daemon"]
        engineText?.text = when (d) {
            "1" -> "Module watcher: running"
            "0" -> "Module watcher: off. The app detects games itself."
            else -> "Module watcher: unknown"
        }

        for (f in FEATURES) {
            val seek = seeks[f.key] ?: continue
            if (!held("level_${f.key}") && f.key !in dragging) {
                val idx = f.levels.indexOfFirst { it.first == st["level_${f.key}"] }
                if (idx >= 0) {
                    seek.progress = idx
                    levelTexts[f.key]?.text = f.levels[idx].second
                }
            }
            if (!held("mode_${f.key}")) {
                val mode = (st["mode_${f.key}"] ?: "auto").lowercase()
                modeChips[f.key]?.apply {
                    text = mode.uppercase()
                    tag = mode
                }
            }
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
