package com.krish.advancegamespace

import android.app.Activity
import android.app.AlertDialog
import android.app.DownloadManager
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.UnknownHostException
import javax.net.ssl.SSLException

// Checks the latest GitHub Release.
//  - *.apk asset  -> downloaded inside the app and installed
//  - *.zip asset  -> module zip, downloaded to Downloads
object Updater {
    private const val API = "https://api.github.com/repos/krishh43-dev/gamepanel/releases/latest"

    private class Release(val tag: String, val body: String, val apkUrl: String?, val zipUrl: String?)

    fun check(act: Activity) {
        Toast.makeText(act, "Update check ho raha hai...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val rel = fetchLatest()
                act.runOnUiThread {
                    if (isNewer(rel.tag, BuildConfig.VERSION_NAME)) showDialog(act, rel)
                    else Toast.makeText(act, "Aap latest version pe ho (${BuildConfig.VERSION_NAME})", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                act.runOnUiThread { showError(act, explain(e)) }
            }
        }.start()
    }

    private fun fetchLatest(): Release {
        val c = URL(API).openConnection() as HttpURLConnection
        c.setRequestProperty("Accept", "application/vnd.github+json")
        c.setRequestProperty("User-Agent", "AdvanceGameSpace")
        c.connectTimeout = 15000
        c.readTimeout = 15000
        val code = c.responseCode
        if (code == 404) throw IllegalStateException("GitHub par abhi koi release nahi hai. Release banayein (tag v1.0.1) aur APK attach hoga.")
        if (code != 200) throw IllegalStateException("GitHub ne error diya: HTTP $code")
        val json = JSONObject(c.inputStream.bufferedReader().readText())
        val tag = json.optString("tag_name").removePrefix("v")
        var apk: String? = null
        var zip: String? = null
        val assets = json.optJSONArray("assets")
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val a = assets.getJSONObject(i)
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                if (name.endsWith(".apk")) apk = url
                if (name.endsWith(".zip")) zip = url
            }
        }
        return Release(tag, json.optString("body"), apk, zip)
    }

    private fun explain(e: Exception): String = when (e) {
        is UnknownHostException -> "Internet nahi mil raha (DNS fail). Wi-Fi ya mobile data check karein."
        is SocketTimeoutException -> "Connection timeout. Internet slow hai, phir try karein."
        is SSLException -> "Secure connection fail hua. Date/time check karein."
        else -> e.message ?: e.javaClass.simpleName
    }

    private fun showError(act: Activity, msg: String) {
        AlertDialog.Builder(act).setTitle("Update check fail").setMessage(msg).setPositiveButton("OK", null).show()
    }

    private fun isNewer(remote: String, local: String): Boolean {
        val r = remote.split('.').map { it.toIntOrNull() ?: 0 }
        val l = local.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(r.size, l.size)) {
            val a = r.getOrElse(i) { 0 }
            val b = l.getOrElse(i) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun showDialog(act: Activity, rel: Release) {
        val b = AlertDialog.Builder(act)
            .setTitle("Naya version v${rel.tag} mila")
            .setMessage(rel.body.take(800).ifBlank { "Naya update available hai." })
        val apk = rel.apkUrl
        val zip = rel.zipUrl
        if (apk != null) b.setPositiveButton("App update") { _, _ -> installApk(act, apk) }
        if (zip != null) b.setNeutralButton("Module zip") { _, _ -> downloadZip(act, zip) }
        b.setNegativeButton("Baad me", null).show()
    }

    private fun installApk(act: Activity, url: String) {
        if (Build.VERSION.SDK_INT >= 26 && !act.packageManager.canRequestPackageInstalls()) {
            Toast.makeText(act, "Pehle is app ko 'Unknown apps install' ki permission dein", Toast.LENGTH_LONG).show()
            act.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${act.packageName}")))
            return
        }
        Toast.makeText(act, "App update download ho raha hai...", Toast.LENGTH_SHORT).show()
        Thread {
            try {
                val dir = File(act.cacheDir, "updates").apply { mkdirs() }
                val file = File(dir, "app-update.apk")
                download(url, file)
                val uri = FileProvider.getUriForFile(act, "${act.packageName}.fileprovider", file)
                val i = Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, "application/vnd.android.package-archive")
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
                act.runOnUiThread { act.startActivity(i) }
            } catch (e: Exception) {
                act.runOnUiThread { showError(act, "APK download fail: ${explain(e)}") }
            }
        }.start()
    }

    private fun downloadZip(act: Activity, url: String) {
        val dm = act.getSystemService(DownloadManager::class.java)
        val name = Uri.parse(url).lastPathSegment ?: "module.zip"
        val req = DownloadManager.Request(Uri.parse(url))
            .setTitle(name)
            .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, name)
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
        dm.enqueue(req)
        Toast.makeText(act, "Module zip Downloads me aa raha hai. KernelSU/Magisk me install karein.", Toast.LENGTH_LONG).show()
    }

    private fun download(url: String, file: File) {
        val c = URL(url).openConnection() as HttpURLConnection
        c.instanceFollowRedirects = true
        c.connectTimeout = 15000
        c.readTimeout = 60000
        if (c.responseCode != 200) throw IllegalStateException("HTTP ${c.responseCode}")
        c.inputStream.use { input -> file.outputStream().use { input.copyTo(it) } }
    }
}
