package com.krish.advancegamespace

import android.webkit.JavascriptInterface
import android.webkit.WebView
import org.json.JSONObject

// Replaces KernelSU's ksu.exec for the WebUI. The page calls exec(cmd, callbackName).
class Bridge(private val webView: WebView) {
    @JavascriptInterface
    fun exec(cmd: String, cb: String) {
        val safeCb = cb.replace(Regex("[^A-Za-z0-9_]"), "")
        Thread {
            val out = Root.run(cmd)
            val js = "if(window['$safeCb']){window['$safeCb'](0," + JSONObject.quote(out) + ",'')}"
            webView.post { webView.evaluateJavascript(js, null) }
        }.start()
    }
}
