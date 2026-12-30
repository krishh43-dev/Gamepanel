package com.krish.advancegamespace

import android.app.Activity
import android.app.AppOpsManager
import android.app.NotificationManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.Toast

// Setup checklist. Each step turns green when it is done; the first open step is the one to do now.
class SetupPanel(private val act: Activity) {
    val view: LinearLayout = Ui.column(act)
    private val main = Handler(Looper.getMainLooper())
    private var rootOk: Boolean? = null
    private var moduleInstalled: Boolean? = null
    private var moduleDisabled: Boolean? = null

    private class Step(
        val title: String,
        val why: String,
        val optional: Boolean,
        val done: () -> Boolean?,
        val label: String,
        val onTap: () -> Unit
    )

    private fun steps(): List<Step> = listOf(
        Step("Root (KernelSU)",
            "Needed for root commands in Game Mode. KernelSU shows a popup the first time. Tap Allow.", false,
            { rootOk }, "Allow root") { checkRoot() },
        Step("Display over other apps",
            "Needed to show the floating panel and the game bar.", false,
            { Settings.canDrawOverlays(act) }, "Open permission") {
            open(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, "package:${act.packageName}")
        },
        Step("Accessibility service",
            "Detects game start and exit instantly. It does not read screen content.", false,
            { accessibilityOn() }, "Open Accessibility") { open(Settings.ACTION_ACCESSIBILITY_SETTINGS, null) },
        Step("Notifications",
            "Shows the panel-running notification.", false,
            { notificationsOn() }, "Open notifications") { appNotifications() },
        Step("Module installed",
            "The monster_mode module must be installed in KernelSU.", false,
            { moduleInstalled }, "Open KernelSU") { openKernelSu() },
        Step("Module DISABLED in KernelSU",
            "Keep the module installed but DISABLED in KernelSU. Do not uninstall it, or the app commands will fail.", false,
            { moduleDisabled }, "Open KernelSU") { openKernelSu() },
        Step("Usage access",
            "Backup only. Not needed when Accessibility is on.", true,
            { usageOn() }, "Open usage access") { open(Settings.ACTION_USAGE_ACCESS_SETTINGS, null) },
        Step("Battery: Unrestricted",
            "Stops the system from closing the app during games. Set Krish Game Space to Unrestricted.", true,
            { batteryOk() }, "Open battery") { open(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS, null) }
    )

    // One root call for the root and module checks. Runs on a background thread.
    fun refresh() {
        Thread {
            val out = Root.run(
                "id -u; [ -d ${Root.MODULE} ] && echo 1 || echo 0; [ -f ${Root.MODULE}/disable ] && echo 1 || echo 0"
            ).lines().map { it.trim() }
            val r = out.getOrNull(0) == "0"
            val inst = out.getOrNull(1) == "1"
            val dis = out.getOrNull(2) == "1"
            main.post {
                rootOk = r
                moduleInstalled = inst
                moduleDisabled = inst && dis
                render()
            }
        }.start()
    }

    private fun checkRoot() {
        Thread {
            val ok = Root.run("id -u").trim() == "0"
            main.post {
                if (!ok) Toast.makeText(act, "Root not granted. Allow Krish Game Space in KernelSU.", Toast.LENGTH_LONG).show()
                refresh()
            }
        }.start()
    }

    private fun render() {
        view.removeAllViews()
        val list = steps()
        val required = list.filter { !it.optional }
        val reqDone = required.count { it.done() == true }
        val current = list.firstOrNull { it.done() != true }

        val top = Ui.card(act)
        if (reqDone == required.size) {
            top.background = Ui.grad(act, Ui.GREEN, Ui.ACCENT, 18)
            top.addView(Ui.text(act, "All set", 18f, Color.WHITE, true))
            top.addView(Ui.text(act, "Required steps done. Play a game, then turn on the floating panel to see the bar.", 12f, Color.WHITE))
        } else {
            top.addView(Ui.text(act, "Setup: $reqDone of ${required.size} required done", 16f, Ui.TEXT, true))
            top.addView(Ui.text(act, "Do the steps one by one. Each finished step gets a green tick.", 12f, Ui.SUB))
        }
        Ui.stack(view, top, act, 12)

        val note = Ui.card(act)
        note.background = Ui.bg(act, Ui.CARD_ALT, 18, Ui.withAlpha(Ui.ORANGE, 0x88))
        note.addView(Ui.text(act, "monster_mode module", 13f, Ui.ORANGE, true))
        note.addView(Ui.text(act, "KernelSU needs the module, but it must stay DISABLED. Do not uninstall the module.", 12f, Ui.TEXT))
        Ui.stack(view, note, act, 12)

        for ((i, s) in list.withIndex()) {
            Ui.stack(view, stepView(i, s, s === current), act, 10)
        }
    }

    private fun stepView(i: Int, s: Step, current: Boolean): LinearLayout {
        val ok = s.done() == true
        val card = Ui.card(act)
        val top = Ui.row(act)
        val glyph = Ui.text(act, if (ok) "✓" else "${i + 1}", 13f, Color.WHITE, true).apply {
            gravity = Gravity.CENTER
            background = Ui.bg(act, if (ok) Ui.GREEN else Ui.TRACK, 14)
            minWidth = Ui.dp(act, 28)
            minHeight = Ui.dp(act, 28)
        }
        top.addView(glyph)
        val txt = Ui.column(act)
        txt.setPadding(Ui.dp(act, 10), 0, 0, 0)
        val name = if (s.optional) "${s.title}  (optional)" else s.title
        txt.addView(Ui.text(act, name, 14f, if (ok) Ui.GREEN else Ui.TEXT, true))
        txt.addView(Ui.text(act, if (ok) "Done" else s.why, 11f, Ui.SUB))
        top.addView(txt, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(top)
        if (ok) card.background = Ui.bg(act, Ui.CARD, 18, Ui.withAlpha(Ui.GREEN, 0x88))
        if (!ok && current) {
            val b = Ui.button(act, s.label) { s.onTap() }
            card.addView(b, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dp(act, 10)
            })
        }
        if (!ok && !current) card.alpha = 0.6f
        return card
    }

    private fun open(action: String, uri: String?) {
        try {
            val i = Intent(action)
            if (uri != null) i.data = Uri.parse(uri)
            act.startActivity(i)
        } catch (e: Exception) {
            Toast.makeText(act, "Settings screen could not open", Toast.LENGTH_SHORT).show()
        }
    }

    private fun appNotifications() {
        try {
            act.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, act.packageName))
        } catch (e: Exception) {
            Toast.makeText(act, "Settings screen could not open", Toast.LENGTH_SHORT).show()
        }
    }

    private fun openKernelSu() {
        val i = act.packageManager.getLaunchIntentForPackage("me.weishu.kernelsu")
        if (i == null) Toast.makeText(act, "KernelSU app not found. Disable the module in KernelSU.", Toast.LENGTH_LONG).show()
        else act.startActivity(i)
    }

    private fun accessibilityOn(): Boolean {
        val s = Settings.Secure.getString(act.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: return false
        val me = ComponentName(act.packageName, "${act.packageName}.AccessService").flattenToString()
        return s.split(':').any { it.equals(me, ignoreCase = true) }
    }

    private fun notificationsOn(): Boolean =
        act.getSystemService(NotificationManager::class.java)?.areNotificationsEnabled() == true

    private fun usageOn(): Boolean {
        val ops = act.getSystemService(AppOpsManager::class.java) ?: return false
        return ops.checkOpNoThrow(AppOpsManager.OPSTR_GET_USAGE_STATS, Process.myUid(), act.packageName) == AppOpsManager.MODE_ALLOWED
    }

    private fun batteryOk(): Boolean =
        act.getSystemService(PowerManager::class.java)?.isIgnoringBatteryOptimizations(act.packageName) == true
}
