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
        description = "Connect GitHub for account access, repositories, issues, pull requests, workflows, releases, and GitHub CLI/MCP operations.",
        provider = "GitHub",
        version = "1.0.0",
        requiresConnection = true,
        capabilities = listOf(
            PluginCapability("github.read_repos", "Read repositories", "List and inspect repositories you authorize."),
            PluginCapability("github.read_branches", "Read branches", "List branches for repositories you authorize."),
            PluginCapability("github.read_commits", "Read commits", "Read recent commit history for repositories you authorize."),
            PluginCapability("github.read_issues", "Read issues", "Read issue details and status."),
            PluginCapability("github.read_pull_requests", "Read pull requests", "Read pull request details and review status."),
            PluginCapability("github.cli", "GitHub CLI", "Run validated GitHub CLI repo, issue, pull request, workflow, release, and API operations; mutations require confirmation."),
            PluginCapability("github.mcp", "GitHub MCP", "Use configured GitHub MCP servers/tools through the shared MCP infrastructure.")
        ),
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

    val DISCORD = PluginDefinition(
        id = "discord",
        name = "Discord",
        description = "Connect a personal Discord account (official OAuth2) and/or a BotGhost-hosted Discord bot webhook.",
        provider = "Discord / BotGhost",
        version = "1.0.0",
        requiresConnection = true,
        capabilities = listOf(
            PluginCapability("discord.personal_profile", "Personal account profile", "Read your Discord profile after official OAuth2 sign-in (identify scope)."),
            PluginCapability("discord.bot_status", "BotGhost status", "Check configured BotGhost webhook connection status."),
            PluginCapability("discord.bot_trigger_event", "Trigger BotGhost event", "Trigger a configured BotGhost webhook event (confirmation required)."),
            PluginCapability("discord.bot_send_message", "Send Discord message via BotGhost", "Send an approved message through a configured BotGhost event (confirmation required).")
        ),
        configFields = emptyList()
    )

    fun all(): List<PluginDefinition> = listOf(
        GITHUB,
        GMAIL,
        GOOGLE_CALENDAR,
        GOOGLE_DRIVE,
        DISCORD
    )

    fun findById(id: String): PluginDefinition? = all().find { it.id == id }
}
