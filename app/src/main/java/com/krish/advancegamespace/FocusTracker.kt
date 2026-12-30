package com.krish.advancegamespace

// Shared state between AccessService (event thread) and PanelService (worker thread).
// Plain volatile fields: reading them costs nothing, no root call and no Java process.
object FocusTracker {
    @Volatile var connected = false
    @Volatile var fg: String? = null
}
