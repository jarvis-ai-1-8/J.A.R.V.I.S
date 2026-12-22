package com.jarvis.app.ui.home

/**
 * Pure tab-selection policy for [MainActivity]. Kept free of Android APIs so
 * rotation/config recreation can be covered by JVM unit tests.
 */
internal object MainTabState {
    const val KEY_CURRENT_TAB = "jarvis_current_tab"

    // Must match MainActivity.TAB_* constants.
    const val TAB_HOME = 0
    const val TAB_CHAT = 1
    const val TAB_SETTINGS = 2
    const val TAB_UPDATES = 3

    fun normalize(tab: Int): Int = when (tab) {
        TAB_CHAT, TAB_SETTINGS, TAB_UPDATES -> tab
        else -> TAB_HOME
    }

    fun restore(savedTab: Int?): Int = savedTab?.let(::normalize) ?: TAB_HOME

    fun tag(tab: Int): String = when (normalize(tab)) {
        TAB_CHAT -> "tab_chat"
        TAB_SETTINGS -> "tab_settings"
        TAB_UPDATES -> "tab_updates"
        else -> "tab_home"
    }
}
