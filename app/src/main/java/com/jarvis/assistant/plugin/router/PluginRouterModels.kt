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

    // Expanded GitHub (API-backed, safe/confirm-gated where needed)
    const val GITHUB_GET_REPO = "github.get_repo"
    const val GITHUB_SEARCH_REPOS = "github.search_repos"
    const val GITHUB_CREATE_REPO = "github.create_repo"
    const val GITHUB_LIST_CONTENTS = "github.list_contents"
    const val GITHUB_GET_FILE = "github.get_file"
    const val GITHUB_PUT_FILE = "github.put_file"
    const val GITHUB_CREATE_ISSUE = "github.create_issue"
    const val GITHUB_COMMENT_ISSUE = "github.comment_issue"
    const val GITHUB_UPDATE_ISSUE = "github.update_issue"
    const val GITHUB_LIST_PRS = "github.list_prs"
    const val GITHUB_GET_PR = "github.get_pr"
    const val GITHUB_CREATE_PR = "github.create_pr"
    const val GITHUB_COMMENT_PR = "github.comment_pr"
    const val GITHUB_MERGE_PR = "github.merge_pr"
    const val GITHUB_LIST_WORKFLOWS = "github.list_workflows"
    const val GITHUB_LIST_WORKFLOW_RUNS = "github.list_workflow_runs"
    const val GITHUB_RERUN_WORKFLOW = "github.rerun_workflow"
    const val GITHUB_CANCEL_WORKFLOW = "github.cancel_workflow"
    const val GITHUB_LIST_RELEASES = "github.list_releases"
    const val GITHUB_CREATE_RELEASE = "github.create_release"
    const val GITHUB_LIST_NOTIFICATIONS = "github.list_notifications"
    const val GITHUB_LIST_STARRED = "github.list_starred"
    const val GITHUB_LIST_ORGS = "github.list_orgs"
    const val GITHUB_LIST_DEPENDABOT_ALERTS = "github.list_dependabot_alerts"
    const val GITHUB_LIST_CODE_SCANNING_ALERTS = "github.list_code_scanning_alerts"
    const val GITHUB_LIST_SECRET_SCANNING_ALERTS = "github.list_secret_scanning_alerts"
    const val GITHUB_RATE_LIMIT = "github.rate_limit"

    const val GMAIL_PROFILE = "gmail.get_profile"
    const val GMAIL_LIST_INBOX = "gmail.list_inbox"
    const val GMAIL_SEARCH = "gmail.search"
    const val GMAIL_READ_MESSAGE = "gmail.read_message"
    const val GMAIL_LIST_THREADS = "gmail.list_threads"
    const val GMAIL_CREATE_DRAFT = "gmail.create_draft"
    const val GMAIL_UPDATE_DRAFT = "gmail.update_draft"
    const val GMAIL_SEND_DRAFT = "gmail.send_draft"
    const val GMAIL_SEND_EMAIL = "gmail.send_email"

    const val DISCORD_STATUS = "discord.status"
    const val DISCORD_PERSONAL_PROFILE = "discord.personal_profile"
    const val DISCORD_BOT_STATUS = "discord.bot_status"
    const val DISCORD_BOT_TRIGGER_EVENT = "discord.bot_trigger_event"
    const val DISCORD_BOT_SEND_MESSAGE = "discord.bot_send_message"
    const val DISCORD_BOT_BACKEND_STATUS = "discord.bot_backend_status"
    const val DISCORD_BOT_LIST_GUILDS = "discord.bot_list_guilds"
    const val DISCORD_BOT_LIST_CHANNELS = "discord.bot_list_channels"
    const val DISCORD_BOT_SEND_CHANNEL_MESSAGE = "discord.bot_send_channel_message"
    const val DISCORD_BOT_READ_MESSAGES = "discord.bot_read_messages"
    const val DISCORD_BOT_REPLY_MESSAGE = "discord.bot_reply_message"
    const val DISCORD_BOT_ADD_REACTION = "discord.bot_add_reaction"
    const val DISCORD_BOT_REMOVE_REACTION = "discord.bot_remove_reaction"
    const val DISCORD_BOT_VOICE_JOIN = "discord.bot_voice_join"
    const val DISCORD_BOT_VOICE_MOVE = "discord.bot_voice_move"
    const val DISCORD_BOT_VOICE_LEAVE = "discord.bot_voice_leave"
    const val DISCORD_BOT_VOICE_STATUS = "discord.bot_voice_status"

    const val PLUGIN_LIST = "plugin.list"
    const val PLUGIN_STATUS = "plugin.status"
}
