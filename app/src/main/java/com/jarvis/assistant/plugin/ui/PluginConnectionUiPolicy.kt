package com.jarvis.assistant.plugin.ui

object PluginConnectionUiPolicy {
    fun shouldShowManageConnectionAction(pluginId: String, requiresConnection: Boolean): Boolean {
        return requiresConnection
    }
}
