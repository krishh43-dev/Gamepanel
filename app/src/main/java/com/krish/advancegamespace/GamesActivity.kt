package com.krish.advancegamespace

import android.app.Activity
import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.ListView
import android.widget.Toast

class GamesActivity : Activity() {
    private data class Game(val name: String, val pkg: String)
    private val games = ArrayList<Game>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        try {
            assets.open("games.tsv").bufferedReader().useLines { lines ->
                lines.forEach { l ->
                    val p = l.split('\t')
                    if (p.size >= 2 && !l.startsWith("#")) games.add(Game(p[0].trim(), p[1].trim()))
                }
            }
        } catch (e: Exception) { }

        val list = ListView(this)
        val labels = games.map { g -> g.name + (if (isInstalled(g.pkg)) "" else "  (not installed)") }
        list.adapter = ArrayAdapter(this, android.R.layout.simple_list_item_1, labels)
        list.setOnItemClickListener { _, _, pos, _ ->
            val g = games[pos]
            val i = packageManager.getLaunchIntentForPackage(g.pkg)
            if (i == null) Toast.makeText(this, "This game is not installed", Toast.LENGTH_SHORT).show()
            else startActivity(i)
        }
        setContentView(list)
    }

    private fun isInstalled(pkg: String): Boolean = try {
        packageManager.getPackageInfo(pkg, 0)
        true
    } catch (e: Exception) {
        false
    }
}
