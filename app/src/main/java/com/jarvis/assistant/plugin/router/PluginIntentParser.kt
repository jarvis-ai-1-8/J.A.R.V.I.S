package com.jarvis.assistant.plugin.router

import java.util.Locale

class PluginIntentParser {

    fun parse(text: String): PluginIntent? {
        val raw = text.trim()
        if (raw.isBlank()) return null
        val lower = raw.lowercase(Locale.ROOT)

        // GitHub
        if (mentionsGitHub(lower)) {
            val args = extractCommonArgs(raw).toMutableMap()
            val action = when {
                lower.contains("gh ") || lower.startsWith("gh ") || lower.contains("github cli") -> PluginActions.GITHUB_CLI
                lower.contains("rate limit") -> PluginActions.GITHUB_RATE_LIMIT
                lower.contains("notification") -> PluginActions.GITHUB_LIST_NOTIFICATIONS
                lower.contains("starred") -> PluginActions.GITHUB_LIST_STARRED
                lower.contains("organization") || lower.contains("organisations") || lower.contains("orgs") -> PluginActions.GITHUB_LIST_ORGS
                lower.contains("dependabot") -> PluginActions.GITHUB_LIST_DEPENDABOT_ALERTS
                lower.contains("code scanning") -> PluginActions.GITHUB_LIST_CODE_SCANNING_ALERTS
                lower.contains("secret scanning") -> PluginActions.GITHUB_LIST_SECRET_SCANNING_ALERTS
                lower.contains("rerun") && (lower.contains("workflow") || lower.contains("run")) -> PluginActions.GITHUB_RERUN_WORKFLOW
                lower.contains("cancel") && (lower.contains("workflow") || lower.contains("run")) -> PluginActions.GITHUB_CANCEL_WORKFLOW
                (lower.contains("workflow") || lower.contains("actions")) && (lower.contains("run") || lower.contains("failed") || lower.contains("runs")) -> PluginActions.GITHUB_LIST_WORKFLOW_RUNS
                lower.contains("workflow") && (lower.contains("list") || lower.contains("show")) -> PluginActions.GITHUB_LIST_WORKFLOWS
                lower.contains("create") && lower.contains("release") -> PluginActions.GITHUB_CREATE_RELEASE
                lower.contains("release") -> PluginActions.GITHUB_LIST_RELEASES
                lower.contains("create") && (lower.contains("pull request") || Regex("\\bpr\\b").containsMatchIn(lower)) -> PluginActions.GITHUB_CREATE_PR
                lower.contains("merge") && (lower.contains("pull request") || Regex("\\bpr\\b").containsMatchIn(lower)) -> PluginActions.GITHUB_MERGE_PR
                lower.contains("pull request") || Regex("\\bpr\\b").containsMatchIn(lower) -> PluginActions.GITHUB_LIST_PRS
                lower.contains("create") && lower.contains("issue") -> PluginActions.GITHUB_CREATE_ISSUE
                lower.contains("comment") && lower.contains("issue") -> PluginActions.GITHUB_COMMENT_ISSUE
                lower.contains("close") && lower.contains("issue") -> PluginActions.GITHUB_UPDATE_ISSUE
                lower.contains("issue") -> PluginActions.GITHUB_LIST_ISSUES
                lower.contains("create") && (lower.contains("repo") || lower.contains("repository")) -> PluginActions.GITHUB_CREATE_REPO
                lower.contains("search") && (lower.contains("repo") || lower.contains("repository")) -> PluginActions.GITHUB_SEARCH_REPOS
                lower.contains("file") && (lower.contains("read") || lower.contains("show") || lower.contains("content") || lower.contains("get")) -> PluginActions.GITHUB_GET_FILE
                lower.contains("contents") || (lower.contains("browse") && (lower.contains("repo") || lower.contains("repository"))) -> PluginActions.GITHUB_LIST_CONTENTS
                lower.contains("commit") -> PluginActions.GITHUB_LIST_COMMITS
                lower.contains("branch") -> PluginActions.GITHUB_LIST_BRANCHES
                lower.contains("profile") || lower.contains("who am i") -> PluginActions.GITHUB_PROFILE
                lower.contains("summary") || lower.contains("status") -> PluginActions.GITHUB_REPO_SUMMARY
                lower.contains("repo") || lower.contains("repository") -> PluginActions.GITHUB_LIST_REPOS
                else -> PluginActions.GITHUB_CLI
            }
            if (action == PluginActions.GITHUB_CLI && !args.containsKey("command") && !args.containsKey("raw_command")) {
                args["raw_command"] = raw
            }
            if (action == PluginActions.GITHUB_SEARCH_REPOS && !args.containsKey("query")) {
                args["query"] = raw.substringAfter("search").substringAfter("for").trim().ifBlank { raw }
            }
            val requiresConfirmation = action in setOf(
                PluginActions.GITHUB_CREATE_REPO,
                PluginActions.GITHUB_PUT_FILE,
                PluginActions.GITHUB_CREATE_ISSUE,
                PluginActions.GITHUB_COMMENT_ISSUE,
                PluginActions.GITHUB_UPDATE_ISSUE,
                PluginActions.GITHUB_CREATE_PR,
                PluginActions.GITHUB_COMMENT_PR,
                PluginActions.GITHUB_MERGE_PR,
                PluginActions.GITHUB_RERUN_WORKFLOW,
                PluginActions.GITHUB_CANCEL_WORKFLOW,
                PluginActions.GITHUB_CREATE_RELEASE
            )
            return PluginIntent(action = action, pluginId = "github", sourceText = raw, args = args, requiresConfirmation = requiresConfirmation)
        }

        // Gmail
        if (mentionsGmail(lower) || mentionsEmail(lower)) {
            val action = when {
                lower.contains("send") && (lower.contains("draft") || lower.contains("mail") || lower.contains("email")) -> PluginActions.GMAIL_SEND_EMAIL
                lower.contains("send draft") -> PluginActions.GMAIL_SEND_DRAFT
                lower.contains("draft") -> PluginActions.GMAIL_CREATE_DRAFT
                lower.contains("reply") -> PluginActions.GMAIL_SEND_EMAIL
                lower.contains("search") || lower.contains("find") -> PluginActions.GMAIL_SEARCH
                lower.contains("unread") -> PluginActions.GMAIL_SEARCH
                lower.contains("thread") || lower.contains("conversation") -> PluginActions.GMAIL_LIST_THREADS
                lower.contains("read") && (lower.contains("message") || lower.contains("mail") || lower.contains("email")) -> PluginActions.GMAIL_READ_MESSAGE
                lower.contains("summarize") && (lower.contains("inbox") || lower.contains("mail") || lower.contains("email")) -> PluginActions.GMAIL_LIST_INBOX
                lower.contains("inbox") || lower.contains("latest mail") || lower.contains("latest email") || lower.contains("my emails") -> PluginActions.GMAIL_LIST_INBOX
                lower.contains("profile") || lower.contains("account") -> PluginActions.GMAIL_PROFILE
                else -> PluginActions.GMAIL_LIST_INBOX
            }
            val args = extractCommonArgs(raw).toMutableMap()
            if (action == PluginActions.GMAIL_SEARCH && lower.contains("unread") && !args.containsKey("query")) {
                args["query"] = "is:unread"
            }
            if (action == PluginActions.GMAIL_SEARCH && !args.containsKey("query")) {
                args["query"] = extractSearchQuery(raw)
            }
            val requiresConfirmation = action == PluginActions.GMAIL_SEND_EMAIL || action == PluginActions.GMAIL_SEND_DRAFT
            return PluginIntent(
                action = action,
                pluginId = "gmail",
                sourceText = raw,
                args = args,
                requiresConfirmation = requiresConfirmation
            )
        }

        // Discord
        if (mentionsDiscord(lower)) {
            val action = when {
                lower.contains("list") && lower.contains("server") -> PluginActions.DISCORD_BOT_LIST_GUILDS
                lower.contains("list") && lower.contains("guild") -> PluginActions.DISCORD_BOT_LIST_GUILDS
                lower.contains("list") && lower.contains("channel") -> PluginActions.DISCORD_BOT_LIST_CHANNELS
                (lower.contains("read") || lower.contains("show") || lower.contains("latest")) && lower.contains("message") ->
                    PluginActions.DISCORD_BOT_READ_MESSAGES
                lower.contains("reply") -> PluginActions.DISCORD_BOT_REPLY_MESSAGE
                (lower.contains("react") || lower.contains("reaction")) && lower.contains("remove") ->
                    PluginActions.DISCORD_BOT_REMOVE_REACTION
                lower.contains("react") || lower.contains("reaction") || lower.contains("thumbs") ->
                    PluginActions.DISCORD_BOT_ADD_REACTION
                lower.contains("leave") && (lower.contains("vc") || lower.contains("voice")) ->
                    PluginActions.DISCORD_BOT_VOICE_LEAVE
                (lower.contains("move") || lower.contains("switch")) && (lower.contains("vc") || lower.contains("voice") || lower.contains("channel")) ->
                    PluginActions.DISCORD_BOT_VOICE_MOVE
                lower.contains("join") && (lower.contains("vc") || lower.contains("voice") || lower.contains("channel")) ->
                    PluginActions.DISCORD_BOT_VOICE_JOIN
                lower.contains("voice") && lower.contains("status") -> PluginActions.DISCORD_BOT_VOICE_STATUS
                (lower.contains("send") || lower.contains("post") || lower.contains("announce")) &&
                    (lower.contains("message") || lower.contains("discord") || lower.contains("botghost") || lower.contains("bot")) ->
                    PluginActions.DISCORD_BOT_SEND_MESSAGE
                lower.contains("trigger") || lower.contains("event") || lower.contains("webhook") ->
                    PluginActions.DISCORD_BOT_TRIGGER_EVENT
                lower.contains("profile") || lower.contains("account") || lower.contains("who am i") ->
                    PluginActions.DISCORD_PERSONAL_PROFILE
                lower.contains("backend") && (lower.contains("status") || lower.contains("pair")) ->
                    PluginActions.DISCORD_BOT_BACKEND_STATUS
                lower.contains("bot") && (lower.contains("status") || lower.contains("connect")) ->
                    PluginActions.DISCORD_BOT_STATUS
                lower.contains("status") || lower.contains("connected") ->
                    PluginActions.DISCORD_STATUS
                else -> PluginActions.DISCORD_STATUS
            }
            val args = mutableMapOf<String, String>()
            if (action == PluginActions.DISCORD_BOT_SEND_MESSAGE || action == PluginActions.DISCORD_BOT_SEND_CHANNEL_MESSAGE || action == PluginActions.DISCORD_BOT_REPLY_MESSAGE) {
                extractDiscordMessage(raw)?.let { args["message"] = it }
            }
            extractDiscordIds(raw, args)
            if (action == PluginActions.DISCORD_BOT_ADD_REACTION || action == PluginActions.DISCORD_BOT_REMOVE_REACTION) {
                extractDiscordEmoji(raw)?.let { args["emoji"] = it }
            }
            val needsConfirm = action == PluginActions.DISCORD_BOT_SEND_MESSAGE ||
                action == PluginActions.DISCORD_BOT_TRIGGER_EVENT ||
                action == PluginActions.DISCORD_BOT_SEND_CHANNEL_MESSAGE ||
                action == PluginActions.DISCORD_BOT_REPLY_MESSAGE ||
                action == PluginActions.DISCORD_BOT_ADD_REACTION ||
                action == PluginActions.DISCORD_BOT_REMOVE_REACTION ||
                action == PluginActions.DISCORD_BOT_VOICE_JOIN ||
                action == PluginActions.DISCORD_BOT_VOICE_MOVE ||
                action == PluginActions.DISCORD_BOT_VOICE_LEAVE
            return PluginIntent(
                action = action,
                pluginId = "discord",
                sourceText = raw,
                args = args,
                requiresConfirmation = needsConfirm
            )
        }

        // Plugin status
        if (lower.contains("plugin") && (lower.contains("status") || lower.contains("list") || lower.contains("which"))) {
            return PluginIntent(action = PluginActions.PLUGIN_LIST, sourceText = raw)
        }

        return null
    }

    private fun mentionsGitHub(lower: String): Boolean =
        lower.contains("github") || lower.contains("git hub") || lower.contains("repo") || lower.contains("repository") ||
        lower.contains("commit") || lower.contains("pull request") || lower.contains("issue") ||
        lower.contains("workflow") || lower.contains("release") || lower.contains("dependabot") ||
        lower.contains("code scanning") || lower.contains("secret scanning") || lower.contains("starred") ||
        (lower.contains("notification") && (lower.contains("github") || lower.contains("repo"))) ||
        lower.contains("organization") && lower.contains("github")

    private fun mentionsGmail(lower: String): Boolean =
        lower.contains("gmail") || lower.contains("google mail")

    private fun mentionsEmail(lower: String): Boolean =
        lower.contains("email") || lower.contains("e-mail") || lower.contains("mail") || lower.contains("inbox") || lower.contains("draft")

    private fun mentionsDiscord(lower: String): Boolean =
        lower.contains("discord") || lower.contains("botghost") || lower.contains("bot ghost")

    private fun extractDiscordIds(raw: String, args: MutableMap<String, String>) {
        val guild = Regex("""(?i)\b(?:guild|server)\s*(?:id\s*)?[:#]?\s*(\d{5,25})""").find(raw)?.groupValues?.getOrNull(1)
        val channel = Regex("""(?i)\b(?:channel)\s*(?:id\s*)?[:#]?\s*(\d{5,25})""").find(raw)?.groupValues?.getOrNull(1)
        val message = Regex("""(?i)\b(?:message)\s*(?:id\s*)?[:#]?\s*(\d{5,25})""").find(raw)?.groupValues?.getOrNull(1)
        if (!guild.isNullOrBlank()) args["guild_id"] = guild
        if (!channel.isNullOrBlank()) args["channel_id"] = channel
        if (!message.isNullOrBlank()) args["message_id"] = message
    }

    private fun extractDiscordEmoji(raw: String): String? {
        val m = Regex("""(?i)\b(?:react|reaction)\s+(?:with\s+)?([^\s]{1,64})""").find(raw)?.groupValues?.getOrNull(1)?.trim()
        if (m.isNullOrBlank()) return null
        if (m.equals("with", true) || m.equals("to", true)) return null
        return m
    }

    private fun extractDiscordMessage(raw: String): String? {
        val patterns = listOf("message:", "send:", "post:", "announce:", "say:")
        val lower = raw.lowercase(Locale.ROOT)
        for (p in patterns) {
            val idx = lower.indexOf(p)
            if (idx >= 0) {
                val value = raw.substring(idx + p.length).trim().trim('"', '\'')
                if (value.isNotBlank()) return value.take(1500)
            }
        }
        // Fallback: quoted text
        val quoted = Regex("\"([^\"]{1,1500})\"").find(raw)?.groupValues?.getOrNull(1)
        return quoted?.trim()?.takeIf { it.isNotBlank() }
    }

    private fun extractCommonArgs(raw: String): Map<String, String> {
        val args = mutableMapOf<String, String>()
        // owner/repo pattern
        val repo = Regex("([A-Za-z0-9_.-]+)/([A-Za-z0-9_.-]+)").find(raw)?.value
        if (repo != null && raw.lowercase(Locale.ROOT).contains("github")) {
            args["repo"] = repo
            args["owner"] = repo.substringBefore('/')
            args["repo_name"] = repo.substringAfter('/')
        }
        return args
    }

    private fun extractSearchQuery(raw: String): String {
        val text = raw.trim()
        val fromIdx = text.indexOf(" from ")
        if (fromIdx >= 0) {
            val sender = text.substring(fromIdx + " from ".length).trim()
            return "from:$sender"
        }
        val aboutIdx = text.indexOf(" about ")
        if (aboutIdx >= 0) {
            val topic = text.substring(aboutIdx + " about ".length).trim()
            return topic
        }
        return raw
    }
}
