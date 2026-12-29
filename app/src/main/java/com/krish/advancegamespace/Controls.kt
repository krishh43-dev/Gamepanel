package com.krish.advancegamespace

import android.content.Context
import android.content.res.ColorStateList
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

// Feature rows: key = module name, levels = value -> label (same as WebUI).
private class Feature(val key: String, val label: String, val levels: List<Pair<String, String>>)

private val FEATURES = listOf(
    Feature("cpu", "CPU", listOf("saver" to "Saver", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")),
    Feature("gpu", "GPU", listOf("saver" to "Saver", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")),
    Feature("thermal", "Thermal", listOf("light" to "Light", "normal" to "Normal")),
    Feature("net", "Network", listOf("basic" to "Basic", "balanced" to "Balanced", "full" to "Full")),
    Feature("touch", "Touch", listOf("balanced" to "Balanced", "smooth" to "Smooth", "fast" to "Fast", "max" to "Max", "ultra" to "Ultra"))
)

// Performance and Tools pages. Used by both the app and the floating panel.
// Reads module status every 6 s while started.
class Controls(private val ctx: Context) {
    private val main = Handler(Looper.getMainLooper())
    private var polling = false
    private var syncing = false

    private var profile: Segmented? = null
    private var fpsSeg: Segmented? = null
    private var throttleSwitch: Switch? = null
    private var tGame: Tile? = null
    private var tDnd: Tile? = null
    private var t120: Tile? = null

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
            main.postDelayed(this, 6000)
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

    private fun exec(cmd: String, label: String) {
        Thread {
            Root.run(cmd)
            main.post {
                Toast.makeText(ctx, label, Toast.LENGTH_SHORT).show()
                refresh()
            }
        }.start()
    }

    fun refresh() {
        Thread {
            val st = parseKv(Root.run("sh ${Root.BIN} status; echo zen=\$(settings get global zen_mode)"))
            main.post { apply(st) }
        }.start()
    }

    // ---------- Performance page ----------

    fun performancePage(): LinearLayout {
        val page = Ui.column(ctx)

        page.addView(Ui.label(ctx, "Game profile"))
        val seg = Segmented(ctx, listOf("battery" to "Battery", "balanced" to "Balanced", "performance" to "Perf", "extreme" to "Extreme")) { v ->
            exec("sh ${Root.BIN} profile $v", "Profile: $v")
        }
        profile = seg
        Ui.stack(page, seg, ctx)

        page.addView(Ui.label(ctx, "Game mode"))
        val gm = Ui.card(ctx)
        val gmRow = Ui.row(ctx)
        gmRow.addView(Ui.textCol(ctx, "Throttle Core", "CPU aur GPU boost, sirf game ke waqt"),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Ui.switchView(ctx) { on ->
            if (!syncing) exec("sh ${Root.BIN} throttle ${if (on) "on" else "off"}", "Throttle Core ${if (on) "ON" else "OFF"}")
        }
        throttleSwitch = sw
        gmRow.addView(sw)
        gm.addView(gmRow)

        gm.addView(Ui.text(ctx, "Screen refresh rate", 14f, Ui.TEXT, true).apply {
            setPadding(0, Ui.dp(ctx, 14), 0, Ui.dp(ctx, 8))
        })
        val fs = Segmented(ctx, listOf("90" to "90 Hz", "120" to "120 Hz")) { v ->
            exec("sh ${Root.BIN} set fps $v", "FPS target $v Hz")
        }
        fpsSeg = fs
        gm.addView(fs)
        Ui.stack(page, gm, ctx)

        page.addView(Ui.label(ctx, "Levels: slider se level, chip se mode"))
        val lv = Ui.card(ctx)
        for (f in FEATURES) lv.addView(featureRow(f))
        Ui.stack(page, lv, ctx)

        page.addView(Ui.label(ctx, "Quick"))
        Ui.grid(ctx, page, listOf(
            Tile(ctx, "RAM clean", "Safe") { exec("sh ${Root.BIN} run ram", "RAM clean ho gaya") },
            Tile(ctx, "Deep clean", "Cache drop") { exec("sh ${Root.BIN} run deep", "Deep clean ho gaya") }
        ))
        return page
    }

    private fun featureRow(f: Feature): LinearLayout {
        val box = Ui.column(ctx)
        box.setPadding(0, Ui.dp(ctx, 6), 0, Ui.dp(ctx, 6))

        val top = Ui.row(ctx)
        top.addView(Ui.text(ctx, f.label, 13f, Ui.TEXT, true),
            LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val lvl = Ui.text(ctx, "-", 12f, Ui.ACCENT, true)
        top.addView(lvl)
        val chip = Ui.chip(ctx, "AUTO") { cycleMode(f.key, f.label) }
        top.addView(chip, LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dp(ctx, 10)
        })
        box.addView(top)

        val seek = SeekBar(ctx)
        seek.max = f.levels.size - 1
        seek.progressTintList = ColorStateList.valueOf(Ui.ACCENT)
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
                exec("sh ${Root.BIN} level ${f.key} $value", "${f.label}: $shown")
            }
        })
        box.addView(seek)

        seeks[f.key] = seek
        levelTexts[f.key] = lvl
        modeChips[f.key] = chip
        return box
    }

    private fun cycleMode(key: String, label: String) {
        val cur = modeChips[key]?.tag as? String ?: "auto"
        val next = when (cur) {
            "auto" -> "on"
            "on" -> "off"
            else -> "auto"
        }
        exec("sh ${Root.BIN} mode $key $next", "$label: ${next.uppercase()}")
    }

    // ---------- Tools page ----------

    fun toolsPage(): LinearLayout {
        val page = Ui.column(ctx)
        val bin = Root.BIN

        val tg = Tile(ctx, "Game mode", "Throttle Core") {
            exec(if (throttleOn) "sh $bin throttle off" else "sh $bin throttle on", if (throttleOn) "Game mode OFF" else "Game mode ON")
        }
        val td = Tile(ctx, "Do not disturb", "Alerts band") {
            exec(if (dndOn) "cmd notification set_dnd off" else "cmd notification set_dnd priority", if (dndOn) "DND OFF" else "DND ON")
        }
        val t1 = Tile(ctx, "120 Hz", "Smooth screen") {
            exec(if (fps120) "sh $bin set fps 90" else "sh $bin set fps 120", if (fps120) "90 Hz" else "120 Hz")
        }
        tGame = tg; tDnd = td; t120 = t1
        Ui.grid(ctx, page, listOf(tg, td, t1))

        Ui.grid(ctx, page, listOf(
            Tile(ctx, "Auto", "Sab features") { exec("sh $bin all auto", "Auto applied") },
            Tile(ctx, "All boosts", "Max") { exec("sh $bin all on", "All boosts ON") },
            Tile(ctx, "Cool down", "Sab OFF") { exec("sh $bin all off", "All boosts OFF") }
        ))
        Ui.grid(ctx, page, listOf(
            Tile(ctx, "Refresh", "Status padho") { refresh() }
        ))
        return page
    }

    // ---------- state ----------

    private fun apply(st: Map<String, String>) {
        syncing = true
        throttleOn = st["throttle"] == "1"
        throttleSwitch?.isChecked = throttleOn
        tGame?.set(throttleOn)

        dndOn = (st["zen"] ?: "0") != "0"
        tDnd?.set(dndOn)

        val fps = st["fps"] ?: ""
        fps120 = fps == "120"
        t120?.set(fps120)
        fpsSeg?.select(if (fps == "90" || fps == "120") fps else null)

        profile?.select(st["profile"])
        syncing = false

        for (f in FEATURES) {
            val seek = seeks[f.key] ?: continue
            val idx = f.levels.indexOfFirst { it.first == st["level_${f.key}"] }
            if (f.key !in dragging && idx >= 0) {
                seek.progress = idx
                levelTexts[f.key]?.text = f.levels[idx].second
            }
            val mode = (st["mode_${f.key}"] ?: "auto").lowercase()
            modeChips[f.key]?.apply {
                text = mode.uppercase()
                tag = mode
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
