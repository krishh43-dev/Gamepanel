package com.krish.gamepanel

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.setPadding(48, 120, 48, 48)

        val info = TextView(this)
        info.textSize = 16f
        info.text = "Game Panel\nPehle KernelSU me root aur 'Display over other apps' permission dijiye. Phir Start dabaiye. Screen ke right edge par strip hai, wahan se bayen (left) taraf swipe karein."

        val start = Button(this)
        start.text = "Start panel"
        start.setOnClickListener { startPanel() }

        val stop = Button(this)
        stop.text = "Stop panel"
        stop.setOnClickListener { stopService(Intent(this, PanelService::class.java)) }

        box.addView(info)
        box.addView(start)
        box.addView(stop)
        setContentView(box)
    }

    private fun startPanel() {
        if (!Settings.canDrawOverlays(this)) {
            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
            return
        }
        val i = Intent(this, PanelService::class.java)
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i) else startService(i)
    }
}
