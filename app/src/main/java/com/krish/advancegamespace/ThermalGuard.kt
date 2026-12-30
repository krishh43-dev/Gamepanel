package com.krish.advancegamespace

// Event-driven cooling step. Called only when Android reports a battery temperature change
// (ACTION_BATTERY_CHANGED), so there is no polling during a game.
// Level 0 = normal, 1 = soft limit reached (one step down), 2 = hard limit reached (another step down).
// Steps down one level when the phone reaches a limit. Steps back up one level at a time once it cools off.
class ThermalGuard(private val batSoft: Int, private val batHard: Int) {
    @Volatile var level = 0
        private set

    fun reset() {
        level = 0
    }

    // Returns the new level. Changes only when a limit is crossed (or cooled past the hysteresis below).
    fun onTemp(batC: Int): Int {
        val want = when {
            batC >= batHard -> 2
            batC >= batSoft -> 1
            else -> 0
        }
        if (want > level) {
            level = want
        } else if (level > 0 && batC <= batSoft - 3) {
            // Cooled 3 C below the soft limit: give back one step.
            level -= 1
        }
        return level
    }
}
