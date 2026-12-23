package com.jarvis.assistant.plugin.router

import org.json.JSONObject

data class PluginIntent(
    val action: String,
    val pluginId: String? = null,
    val args: Map<String, String> = emptyMap(),
    val sourceText: String = "",
    val requiresConfirmation: Boolean = false
)

data class PluginCapabilityMatch(
    val pluginId: String,
    val capabilityId: String,
    val action: String,
    val enabled: Boolean,
    val connected: Boolean
)

enum class PluginExecutionStatus {
    SUCCESS,
    NEEDS_CONFIRMATION,
    DISCONNECTED,
    DISABLED,
    NOT_INSTALLED,
    PERMISSION_DENIED,
    NOT_FOUND,
    INVALID_REQUEST,
    ERROR,
    TIMEOUT,
    CANCELLED
}

data class PluginExecutionResult(
    val status: PluginExecutionStatus,
    val pluginId: String?,
    val action: String,
    val message: String,
    val data: Map<String, Any?> = emptyMap(),
    val requiresConfirmation: Boolean = false,
    val confirmationPrompt: String? = null
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("status", status.name)
        put("plugin", pluginId ?: JSONObject.NULL)
        put("action", action)
        put("message", message)
        put("requires_confirmation", requiresConfirmation)
        if (confirmationPrompt != null) put("confirmation_prompt", confirmationPrompt)
        if (data.isNotEmpty()) {
            put("data", JSONObject(data))
        }
    }
}

data class PluginExecutionRecord(
    val timestampMs: Long,
    val pluginId: String?,
    val action: String,
    val status: PluginExecutionStatus,
    val summary: String
)

object PluginActions {
    const val GITHUB_PROFILE = "github.get_profile"
    const val GITHUB_LIST_REPOS = "github.list_repos"
    const val GITHUB_LIST_COMMITS = "github.list_commits"
    const val GITHUB_LIST_BRANCHES = "github.list_branches"
    const val GITHUB_LIST_ISSUES = "github.list_issues"
    const val GITHUB_REPO_SUMMARY = "github.repo_summary"
    const val GITHUB_CLI = "github.cli"

    const val GMAIL_PROFILE = "gmail.get_profile"
    const val GMAIL_LIST_INBOX = "gmail.list_inbox"
    const val GMAIL_SEARCH = "gmail.search"
    const val GMAIL_READ_MESSAGE = "gmail.read_message"
    const val GMAIL_LIST_THREADS = "gmail.list_threads"
    const val GMAIL_CREATE_DRAFT = "gmail.create_draft"
    const val GMAIL_UPDATE_DRAFT = "gmail.update_draft"
    const val GMAIL_SEND_DRAFT = "gmail.send_draft"
    const val GMAIL_SEND_EMAIL = "gmail.send_email"

    const val PLUGIN_LIST = "plugin.list"
    const val PLUGIN_STATUS = "plugin.status"
}
