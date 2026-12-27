package com.jarvis.assistant.plugin.ui

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PluginConnectionUiPolicyTest {

    @Test
    fun githubManageConnectionIsRestoredAndOtherConnectionPluginsRemain() {
        assertTrue(PluginConnectionUiPolicy.shouldShowManageConnectionAction("github", requiresConnection = true))
        assertTrue(PluginConnectionUiPolicy.shouldShowManageConnectionAction("gmail", requiresConnection = true))
        assertTrue(PluginConnectionUiPolicy.shouldShowManageConnectionAction("discord", requiresConnection = true))
    }

    @Test
    fun pluginsWithoutConnectionDoNotShowManageConnection() {
        assertFalse(PluginConnectionUiPolicy.shouldShowManageConnectionAction("github", requiresConnection = false))
        assertFalse(PluginConnectionUiPolicy.shouldShowManageConnectionAction("custom", requiresConnection = false))
    }
}
