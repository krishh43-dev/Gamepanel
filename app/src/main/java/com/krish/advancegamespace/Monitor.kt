package com.krish.advancegamespace

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

// Min / max / average of one metric during a session.
class Acc {
    var min = Int.MAX_VALUE
    var max = 0
    var sum = 0L
    var n = 0

    fun add(v: Int, skipZero: Boolean = false) {
        if (skipZero && v <= 0) return
        if (v < min) min = v
        if (v > max) max = v
        sum += v
        n++
    }

    fun avg(): Int? = if (n == 0) null else (sum / n).toInt()
    fun minV(): Int? = if (n == 0) null else min
    fun maxV(): Int? = if (n == 0) null else max
}

// One game session: FPS (0 = no frames ignored), CPU and GPU.
class Session(val pkg: String, val startMs: Long) {
    val fps = Acc()
    val cpu = Acc()
    val gpu = Acc()
    var endMs = 0L

    fun toJson(): JSONObject = JSONObject()
        .put("pkg", pkg)
        .put("start", startMs)
        .put("end", endMs)
        .putN("fpsMin", fps.minV()).putN("fpsAvg", fps.avg()).putN("fpsMax", fps.maxV())
        .putN("cpuAvg", cpu.avg()).putN("cpuMax", cpu.maxV())
        .putN("gpuAvg", gpu.avg()).putN("gpuMax", gpu.maxV())

    private fun JSONObject.putN(k: String, v: Int?): JSONObject = put(k, v ?: JSONObject.NULL)
}

// Keeps the last 30 sessions in the app's private folder.
object SessionStore {
    private const val FILE = "sessions.json"

    @Synchronized
    fun load(ctx: Context): List<JSONObject> = try {
        val a = JSONArray(File(ctx.filesDir, FILE).readText())
        (0 until a.length()).map { a.getJSONObject(it) }
    } catch (e: Exception) {
        emptyList()
    }

    @Synchronized
    fun append(ctx: Context, s: JSONObject) {
        val arr = JSONArray()
        arr.put(s)
        for (o in load(ctx).take(29)) arr.put(o)
        File(ctx.filesDir, FILE).writeText(arr.toString())
    }

    @Synchronized
    fun clear(ctx: Context) {
        File(ctx.filesDir, FILE).delete()
    }
}

object Monitor {
    private const val PREFS = "krish_gs"

    fun isOn(c: Context): Boolean =
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("monitor", false)

    fun setOn(c: Context, on: Boolean) {
        c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("monitor", on).apply()
    }

    fun gameName(c: Context, pkg: String): String {
        val lines = try {
            c.assets.open("games.tsv").bufferedReader().readLines()
        } catch (e: Exception) {
            emptyList()
        }
        for (l in lines) {
            val p = l.split('\t')
            if (p.size >= 2 && p[1].trim() == pkg) return p[0].trim()
        }
        return pkg
    }
}
