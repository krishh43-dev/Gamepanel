package com.krish.advancegamespace

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : Activity() {
    private var controls: Controls? = null
    private var setup: SetupPanel? = null
    private var panelSwitch: Switch? = null
    private var panelHint: TextView? = null
    private var sessionBox: LinearLayout? = null
    private var syncingPanel = false
    private val pages = ArrayList<LinearLayout>()
    private var content: LinearLayout? = null
    private var scroll: ScrollView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = Controls(this)
        controls = c

        val root = Ui.column(this)
        root.setPadding(Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 16), 0)

        // Hero header
        val hero = Ui.column(this)
        hero.background = Ui.grad(this, Ui.PURPLE, Ui.ACCENT, 22)
        hero.setPadding(Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18), Ui.dp(this, 18))
        hero.addView(Ui.text(this, "Krish Game Space", 24f, Color.WHITE, true))
        hero.addView(Ui.text(this, "Krish Advance Game Mode  •  v${BuildConfig.VERSION_NAME}", 12f, 0xDDFFFFFF.toInt()))
        Ui.stack(root, hero, this, 12)

        // Four sections: Setup, Game, Tune, More
        val sp = SetupPanel(this)
        setup = sp
        pages.add(sp.view)
        pages.add(gamePage(c))
        pages.add(c.tuneSection())
        pages.add(morePage(c))
        val tabs = Tabs(this, listOf("Setup", "Game", "Tune", "More")) { i -> showPage(i) }
        Ui.stack(root, tabs.view, this, 6)

        val box = Ui.column(this)
        box.setPadding(0, 0, 0, Ui.dp(this, 28))
        content = box
        val sv = ScrollView(this)
        sv.addView(box)
        scroll = sv
        root.addView(sv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
        showPage(0)
    }

    private fun showPage(i: Int) {
        val box = content ?: return
        box.removeAllViews()
        box.addView(pages[i], LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        scroll?.scrollTo(0, 0)
    }

    // Game: floating panel, quick switches, live monitor, session log, games.
    private fun gamePage(c: Controls): LinearLayout {
        val col = Ui.column(this)

        col.addView(Ui.label(this, "Floating panel"))
        val pcard = Ui.card(this)
        val prow = Ui.row(this)
        val ptext = Ui.column(this)
        ptext.addView(Ui.text(this, "Show panel in games", 14f, Ui.TEXT, true))
        val hint = Ui.text(this, "", 11f, Ui.SUB)
        ptext.addView(hint)
        panelHint = hint
        prow.addView(ptext, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        val sw = Ui.switchView(this) { on ->
            if (!syncingPanel) {
                if (on) startPanel() else stopPanel()
            }
        }
        panelSwitch = sw
        prow.addView(sw)
        pcard.addView(prow)
        val tip = Ui.text(this, "When a game opens, a blue bar appears on the right edge. Swipe it left to open the panel, swipe the panel right to close it.", 11f, Ui.SUB)
        tip.setPadding(0, Ui.dp(this, 10), 0, 0)
        pcard.addView(tip)
        Ui.stack(col, pcard, this)

        col.addView(Ui.label(this, "Quick switches"))
        Ui.stack(col, c.gameSection(), this, 0)

        col.addView(Ui.label(this, "Live monitor"))
        Ui.stack(col, c.monitorCard(), this)

        col.addView(Ui.label(this, "Session log"))
        val lcard = Ui.card(this)
        lcard.addView(Ui.text(this, "Min, average and max FPS, CPU and GPU for each game session. Needs Live monitor ON.", 12f, Ui.SUB))
        val box = Ui.column(this)
        box.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 10))
        sessionBox = box
        lcard.addView(box)
        Ui.stack(lcard, Ui.button(this, "Clear log") {
            SessionStore.clear(this)
            renderSessions()
        }, this, 0)
        Ui.stack(col, lcard, this)

        col.addView(Ui.label(this, "Games"))
        val gcard = Ui.card(this)
        gcard.addView(Ui.text(this, "Pick a game from the list and launch it.", 12f, Ui.SUB))
        Ui.stack(gcard, Ui.button(this, "Open games") {
            startActivity(Intent(this, GamesActivity::class.java))
        }, this, 0)
        Ui.stack(col, gcard, this)
        return col
    }

    // More: engine and diagnostics, update check, full WebUI.
    private fun morePage(c: Controls): LinearLayout {
        val col = Ui.column(this)

        col.addView(Ui.label(this, "Engine and diagnostics"))
        Ui.stack(col, c.diagSection(), this, 0)

        col.addView(Ui.label(this, "Update"))
        val ucard = Ui.card(this)
        ucard.addView(Ui.text(this, "Check GitHub releases for a new app or module version. Both download from here.", 12f, Ui.SUB))
        Ui.stack(ucard, Ui.button(this, "Check for update") { Updater.check(this) }, this, 0)
        Ui.stack(col, ucard, this)

        col.addView(Ui.label(this, "Advanced"))
        val acard = Ui.card(this)
        acard.addView(Ui.text(this, "Full module WebUI with all settings and diagnostics.", 12f, Ui.SUB))
        Ui.stack(acard, Ui.button(this, "Open full WebUI") {
            startActivity(Intent(this, WebUiActivity::class.java))
        }, this, 0)
        Ui.stack(col, acard, this)
        return col
    }

    override fun onResume() {
        super.onResume()
        controls?.start()
        setup?.refresh()
        syncPanel()
        renderSessions()
    }

    override fun onPause() {
        super.onPause()
        controls?.stop()
    }

    private fun syncPanel() {
        val on = PanelService.alive
        syncingPanel = true
        panelSwitch?.isChecked = on
        syncingPanel = false
        panelHint?.text = if (on) "Running. The bar appears when a game opens." else "Off. Turn the switch on to start."
    }

    private fun startPanel() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "First allow 'Display over other apps'", Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val i = Intent(this, PanelService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
        panelHint?.postDelayed({ syncPanel() }, 800)
    }

    private fun stopPanel() {
        stopService(Intent(this, PanelService::class.java))
        panelHint?.postDelayed({ syncPanel() }, 500)
    }

    // ---------- session log ----------

    private fun renderSessions() {
        val box = sessionBox ?: return
        box.removeAllViews()
        val list = SessionStore.load(this)
        if (list.isEmpty()) {
            box.addView(Ui.text(this, "No sessions yet. Turn on Live monitor, then play a game.", 12f, Ui.SUB))
            return
        }
        val fmt = SimpleDateFormat("dd MMM HH:mm", Locale.ENGLISH)
        for (o in list) {
            val item = Ui.column(this)
            item.background = Ui.bg(this, Ui.CARD_ALT, 14, Ui.STROKE)
            item.setPadding(Ui.dp(this, 12), Ui.dp(this, 10), Ui.dp(this, 12), Ui.dp(this, 10))
            val mins = ((o.optLong("end") - o.optLong("start")) / 60000L).coerceAtLeast(0L)
            val name = Monitor.gameName(this, o.optString("pkg"))
            item.addView(Ui.text(this, name, 14f, Ui.TEXT, true))
            item.addView(Ui.text(this, "${fmt.format(Date(o.optLong("start")))}  ·  $mins min", 11f, Ui.SUB))
            item.addView(statLine("FPS", "min ${v(o, "fpsMin")}  ·  avg ${v(o, "fpsAvg")}  ·  max ${v(o, "fpsMax")}", Ui.GREEN))
            item.addView(statLine("CPU", "avg ${v(o, "cpuAvg")}%  ·  max ${v(o, "cpuMax")}%", Ui.ACCENT))
            item.addView(statLine("GPU", "avg ${v(o, "gpuAvg")}%  ·  max ${v(o, "gpuMax")}%", Ui.ORANGE))
            Ui.stack(box, item, this, 8)
        }
    }

    private fun v(o: org.json.JSONObject, k: String): String = if (o.isNull(k)) "-" else o.optInt(k).toString()

    private fun statLine(label: String, text: String, color: Int): LinearLayout {
        val r = Ui.row(this)
        r.setPadding(0, Ui.dp(this, 4), 0, 0)
        r.addView(Ui.text(this, label, 11f, color, true), LinearLayout.LayoutParams(Ui.dp(this, 40), LinearLayout.LayoutParams.WRAP_CONTENT))
        r.addView(Ui.text(this, text, 12f, Ui.TEXT))
        return r
    }
}
