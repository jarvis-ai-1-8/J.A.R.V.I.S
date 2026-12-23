package com.jarvis.assistant.plugin.catalog

import com.jarvis.assistant.plugin.model.PluginCapability
import com.jarvis.assistant.plugin.model.PluginConfigField
import com.jarvis.assistant.plugin.model.PluginDefinition

/**
 * Built-in plugin catalog metadata.
 */
object PluginCatalog {

    val GITHUB = PluginDefinition(
        id = "github",
        name = "GitHub",
        description = "Connect GitHub to let JARVIS work with repositories, branches, commits, issues, and pull requests.",
        provider = "GitHub",
        version = "1.0.0",
        requiresConnection = true,
        capabilities = listOf(
            PluginCapability("github.read_repos", "Read repositories", "List and inspect repositories you authorize."),
            PluginCapability("github.read_branches", "Read branches", "List branches for repositories you authorize."),
            PluginCapability("github.read_commits", "Read commits", "Read recent commit history for repositories you authorize."),
            PluginCapability("github.read_issues", "Read issues", "Read issue details and status."),
            PluginCapability("github.read_pull_requests", "Read pull requests", "Read pull request details and review status."),
            PluginCapability("github.cli", "GitHub CLI", "Run validated GitHub CLI repo, issue, pull request, workflow, release, and API operations; mutations require confirmation.")
        ),
        // GitHub account identity is filled automatically after device-flow sign-in.
        configFields = emptyList()
    )

    val GMAIL = PluginDefinition(
        id = "gmail",
        name = "Gmail",
        description = "Connect Gmail to let JARVIS read, search, draft, and send/reply to emails you authorize.",
        provider = "Google",
        version = "1.0.0",
        requiresConnection = true,
        capabilities = listOf(
            PluginCapability("gmail.read_messages", "Read messages", "Read inbox messages and conversation threads."),
            PluginCapability("gmail.search_messages", "Search messages", "Search emails using Gmail search queries."),
            PluginCapability("gmail.drafts", "Draft messages", "Create and edit email drafts."),
            PluginCapability("gmail.send", "Send/reply (with confirmation)", "Send or reply only after explicit Boss confirmation.")
        ),
        configFields = listOf(
            PluginConfigField(
                key = "account_email",
                label = "Google account",
                description = "Connected Google account (set automatically after OAuth).",
                required = true
            )
        )
    )

    val GOOGLE_CALENDAR = PluginDefinition(
        id = "google_calendar",
        name = "Google Calendar",
        description = "Connect Google Calendar to let JARVIS view and manage schedule events you authorize.",
        provider = "Google",
        version = "1.0.0",
        requiresConnection = true,
        capabilities = listOf(
            PluginCapability("calendar.read_events", "Read events", "Read upcoming calendar events."),
            PluginCapability("calendar.create_events", "Create events", "Create calendar events you approve."),
            PluginCapability("calendar.availability", "Check availability", "Check busy/free time windows.")
        ),
        configFields = listOf(
            PluginConfigField(
                key = "account_email",
                label = "Google account",
                description = "Google account to connect.",
                required = true
            )
        )
    )

    val GOOGLE_DRIVE = PluginDefinition(
        id = "google_drive",
        name = "Google Drive",
        description = "Connect Google Drive to let JARVIS find and manage files you authorize.",
        provider = "Google",
        version = "1.0.0",
        requiresConnection = true,
        capabilities = listOf(
            PluginCapability("drive.list_files", "List files", "List files and folders you authorize."),
            PluginCapability("drive.search_files", "Search files", "Search Drive files by name or content."),
            PluginCapability("drive.read_metadata", "Read metadata", "Read file metadata and sharing info.")
        ),
        configFields = listOf(
            PluginConfigField(
                key = "account_email",
                label = "Google account",
                description = "Google account to connect.",
                required = true
            )
        )
    )

    fun all(): List<PluginDefinition> = listOf(
        GITHUB,
        GMAIL,
        GOOGLE_CALENDAR,
        GOOGLE_DRIVE
    )

    fun findById(id: String): PluginDefinition? = all().find { it.id == id }
}
