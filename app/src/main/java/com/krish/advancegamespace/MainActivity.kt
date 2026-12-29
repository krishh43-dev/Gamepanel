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

        col.addView(Ui.text(this, "Advance Game Space", 24f, Ui.TEXT, true))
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
        val tip = Ui.text(this, "Game khulne par right edge par blue bar aayegi. Usse left swipe karein to panel khulega, right swipe se band hoga.", 11f, Ui.SUB)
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
        gcard.addView(Ui.text(this, "Game list me se game chuniye aur launch karein.", 12f, Ui.SUB))
        Ui.stack(gcard, Ui.button(this, "Games kholein") {
            startActivity(Intent(this, GamesActivity::class.java))
        }, this, 0)
        Ui.stack(col, gcard, this)

        // Update
        col.addView(Ui.label(this, "Update"))
        val ucard = Ui.card(this)
        ucard.addView(Ui.text(this, "GitHub release se naya version check karein. App update aur module zip dono yaha se milenge.", 12f, Ui.SUB))
        Ui.stack(ucard, Ui.button(this, "Update check karein") { Updater.check(this) }, this, 0)
        Ui.stack(col, ucard, this)

        // Advanced
        col.addView(Ui.label(this, "Advanced"))
        val acard = Ui.card(this)
        acard.addView(Ui.text(this, "Puri WebUI: sab settings aur diagnostics.", 12f, Ui.SUB))
        Ui.stack(acard, Ui.button(this, "Full WebUI kholein") {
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
        panelHint?.text = if (on) "Chal raha hai. Game khelein to bar dikhegi." else "Band hai. Chalu karne ke liye switch ON karein."
    }

    private fun startPanel() {
        if (!Settings.canDrawOverlays(this)) {
            Toast.makeText(this, "Pehle 'Display over other apps' allow karein", Toast.LENGTH_LONG).show()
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
