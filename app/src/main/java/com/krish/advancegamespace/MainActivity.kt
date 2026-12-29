package com.krish.advancegamespace

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast

class MainActivity : Activity() {
    private var controls: Controls? = null
    private var panelSwitch: Switch? = null
    private var panelHint: TextView? = null
    private var syncingPanel = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val c = Controls(this)
        controls = c

        val col = Ui.column(this)
        col.setPadding(Ui.dp(this, 16), Ui.dp(this, 20), Ui.dp(this, 16), Ui.dp(this, 28))

        col.addView(Ui.text(this, "Krish Game Space", 24f, Ui.TEXT, true))
        col.addView(Ui.text(this, "Krish Advance Game Mode  •  v${BuildConfig.VERSION_NAME}", 12f, Ui.SUB))

        // Floating panel switch
        val pcard = Ui.card(this)
        val prow = Ui.row(this)
        val ptext = Ui.column(this)
        ptext.addView(Ui.text(this, "Floating panel", 14f, Ui.TEXT, true))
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

        // Performance and tools (same controls as the panel)
        col.addView(Ui.label(this, "Performance"))
        Ui.stack(col, c.performancePage(), this, 0)
        col.addView(Ui.label(this, "Tools"))
        Ui.stack(col, c.toolsPage(), this, 0)

        // Games
        col.addView(Ui.label(this, "Games"))
        val gcard = Ui.card(this)
        gcard.addView(Ui.text(this, "Pick a game from the list and launch it.", 12f, Ui.SUB))
        Ui.stack(gcard, Ui.button(this, "Open games") {
            startActivity(Intent(this, GamesActivity::class.java))
        }, this, 0)
        Ui.stack(col, gcard, this)

        // Update
        col.addView(Ui.label(this, "Update"))
        val ucard = Ui.card(this)
        ucard.addView(Ui.text(this, "Check GitHub releases for a new app or module version. Both download from here.", 12f, Ui.SUB))
        Ui.stack(ucard, Ui.button(this, "Check for update") { Updater.check(this) }, this, 0)
        Ui.stack(col, ucard, this)

        // Advanced
        col.addView(Ui.label(this, "Advanced"))
        val acard = Ui.card(this)
        acard.addView(Ui.text(this, "Full module WebUI with all settings and diagnostics.", 12f, Ui.SUB))
        Ui.stack(acard, Ui.button(this, "Open full WebUI") {
            startActivity(Intent(this, WebUiActivity::class.java))
        }, this, 0)
        Ui.stack(col, acard, this)

        val scroll = ScrollView(this)
        scroll.addView(col)
        setContentView(scroll)

        if (Build.VERSION.SDK_INT >= 33) requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 1)
    }

    override fun onResume() {
        super.onResume()
        controls?.start()
        syncPanel()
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
}
