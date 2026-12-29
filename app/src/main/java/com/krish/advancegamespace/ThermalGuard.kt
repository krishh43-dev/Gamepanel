package com.krish.advancegamespace

// Same rules as watcher.sh guard(): a hot reading must repeat 3 times before a step up,
// and a level is held 30 s before it steps down. Level 0 = normal, 1 = soft limit, 2 = hard limit.
class ThermalGuard {
    var level = 0
        private set
    private var heatCount = 0
    private var levelSince = 0L

    fun reset() {
        level = 0
        heatCount = 0
        levelSince = 0L
    }

    fun update(
        batC: Int, socC: Int, nowSec: Long,
        batSoft: Int, batHard: Int, socSoft: Int, socHard: Int
    ): Int {
        var target = 0
        if (batC >= batSoft || socC >= socSoft) target = 1
        if (batC >= batHard || socC >= socHard) target = 2

        if (target > level) {
            heatCount++
            if (heatCount >= 3) {
                level = target
                heatCount = 0
                levelSince = nowSec
            }
        } else {
            heatCount = 0
            if (nowSec - levelSince >= 30) {
                if (level == 2 && batC <= batHard - 2 && socC <= socHard - 6) {
                    level = 1
                    levelSince = nowSec
                } else if (level == 1 && batC <= batSoft - 3 && socC <= socSoft - 8) {
                    level = 0
                    levelSince = nowSec
                }
            }
        }
        return level
    }
}
