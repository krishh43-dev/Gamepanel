package com.krish.gamepanel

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
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class PanelService : Service() {

    private val ctl = "/data/adb/modules/gs_zygisk_skeleton/ctl.sh"
    private val ui = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var strip: View? = null
    private var panel: View? = null
    private var output: TextView? = null

    override fun onCreate() {
        super.onCreate()
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        startAsForeground()
        addStrip()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        removePanel()
        strip?.let { wm.removeView(it) }
        strip = null
        super.onDestroy()
    }

    private fun startAsForeground() {
        val channelId = "gamepanel"
        val nm = getSystemService(NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(channelId, "Game Panel", NotificationManager.IMPORTANCE_MIN))
        }
        val builder = if (Build.VERSION.SDK_INT >= 26) Notification.Builder(this, channelId) else Notification.Builder(this)
        val notif: Notification = builder
            .setContentTitle("Game Panel running")
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .build()
        if (Build.VERSION.SDK_INT >= 34) {
            startForeground(1, notif, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        } else {
            startForeground(1, notif)
        }
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun overlayParams(w: Int, h: Int, grav: Int) = WindowManager.LayoutParams(
        w, h,
        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT
    ).apply { gravity = grav }

    // Thin strip on the right edge. A leftward swipe on it opens the panel.
    private fun addStrip() {
        val v = View(this)
        v.setBackgroundColor(Color.argb(60, 0, 180, 255))
        var downX = 0f
        v.setOnTouchListener { _, e ->
            if (e.action == MotionEvent.ACTION_DOWN) downX = e.rawX
            if (e.action == MotionEvent.ACTION_MOVE && downX - e.rawX > dp(50)) showPanel()
            true
        }
        wm.addView(v, overlayParams(dp(18), dp(160), Gravity.END or Gravity.CENTER_VERTICAL))
        strip = v
    }

    private fun showPanel() {
        if (panel != null) return
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setBackgroundColor(Color.argb(230, 20, 20, 24))
        col.setPadding(dp(10), dp(10), dp(10), dp(10))

        val out = TextView(this)
        out.setTextColor(Color.WHITE)
        out.textSize = 12f
        out.text = "Ready"
        output = out
        col.addView(out)

        addButton(col, "Tuning ON") { execRoot("sh $ctl tune-apply") }
        addButton(col, "Tuning OFF") { execRoot("sh $ctl tune-restore") }
        addButton(col, "Refresh 120 Hz") { execRoot("settings put system peak_refresh_rate 120; settings put system min_refresh_rate 120") }
        addButton(col, "Refresh 60 Hz") { execRoot("settings put system peak_refresh_rate 60; settings put system min_refresh_rate 60") }
        addButton(col, "DND ON") { execRoot("cmd notification set_dnd priority") }
        addButton(col, "DND OFF") { execRoot("cmd notification set_dnd off") }
        addButton(col, "Restart watcher") { execRoot("sh $ctl restart") }
        addButton(col, "Close") { removePanel() }

        wm.addView(col, overlayParams(dp(200), WindowManager.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL))
        panel = col
    }

    private fun addButton(parent: LinearLayout, label: String, action: () -> Unit) {
        val b = Button(this)
        b.text = label
        b.setOnClickListener { action() }
        parent.addView(b)
    }

    private fun removePanel() {
        panel?.let { wm.removeView(it) }
        panel = null
        output = null
    }

    // Runs a fixed command as root (KernelSU/Magisk grants it on first use).
    private fun execRoot(cmd: String) {
        output?.text = "Running..."
        Thread {
            val result = try {
                val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
                val text = p.inputStream.bufferedReader().readText()
                p.waitFor()
                text.trim().ifEmpty { "done" }
            } catch (e: Exception) {
                "error: ${e.message}"
            }
            ui.post { output?.text = result.takeLast(400) }
        }.start()
    }
}
