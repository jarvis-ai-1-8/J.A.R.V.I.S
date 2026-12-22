package com.jarvis.app.ui.home

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class MainTabStateTest {

    @Test
    fun validTabsRoundTripThroughSavedStateNormalization() {
        listOf(
            MainTabState.TAB_HOME,
            MainTabState.TAB_CHAT,
            MainTabState.TAB_SETTINGS,
            MainTabState.TAB_UPDATES
        ).forEach { tab ->
            assertEquals(tab, MainTabState.normalize(tab))
            assertEquals(tab, MainTabState.restore(tab))
        }
    }

    @Test
    fun missingOrUnknownTabsFallBackToHome() {
        assertEquals(MainTabState.TAB_HOME, MainTabState.restore(null))
        assertEquals(MainTabState.TAB_HOME, MainTabState.restore(-1))
        assertEquals(MainTabState.TAB_HOME, MainTabState.restore(99))
        assertEquals(MainTabState.TAB_HOME, MainTabState.normalize(-5))
    }

    @Test
    fun eachTabHasDistinctStableFragmentTag() {
        val tabs = listOf(
            MainTabState.TAB_HOME,
            MainTabState.TAB_CHAT,
            MainTabState.TAB_SETTINGS,
            MainTabState.TAB_UPDATES
        )
        val tags = tabs.map(MainTabState::tag)
        assertEquals(tags.size, tags.toSet().size)
        assertEquals("tab_home", MainTabState.tag(MainTabState.TAB_HOME))
        assertEquals("tab_chat", MainTabState.tag(MainTabState.TAB_CHAT))
        assertEquals("tab_settings", MainTabState.tag(MainTabState.TAB_SETTINGS))
        assertEquals("tab_updates", MainTabState.tag(MainTabState.TAB_UPDATES))
        assertNotEquals(MainTabState.tag(MainTabState.TAB_HOME), MainTabState.tag(MainTabState.TAB_CHAT))
    }
}
