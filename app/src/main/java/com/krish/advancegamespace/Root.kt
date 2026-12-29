package com.krish.advancegamespace

object Root {
    val MODULE = "/data/adb/modules/monster_mode"
    val BIN = "$MODULE/bin/monster"

    // Runs one command as root and returns trimmed stdout+stderr. Returns "" if root is denied.
    fun run(cmd: String): String = try {
        val p = ProcessBuilder("su", "-c", cmd).redirectErrorStream(true).start()
        val out = p.inputStream.bufferedReader().readText()
        p.waitFor()
        out.trim()
    } catch (e: Exception) {
        ""
    }
}
