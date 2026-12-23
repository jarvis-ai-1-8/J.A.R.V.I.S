package com.jarvis.assistant.plugin.router

import java.util.Locale

class PluginIntentParser {

    fun parse(text: String): PluginIntent? {
        val raw = text.trim()
        if (raw.isBlank()) return null
        val lower = raw.lowercase(Locale.ROOT)

        // Multi-plugin
        if (mentionsGitHub(lower) && mentionsGmail(lower) &&
            (lower.contains("compare") || lower.contains("match") || lower.contains("cross") || lower.contains("both"))) {
            return PluginIntent(
                action = "plugin.multi.github_gmail_compare",
                sourceText = raw,
                args = extractCommonArgs(raw)
            )
        }

        // GitHub
        if (mentionsGitHub(lower)) {
            val action = when {
                lower.contains("commit") -> PluginActions.GITHUB_LIST_COMMITS
                lower.contains("issue") -> PluginActions.GITHUB_LIST_ISSUES
                lower.contains("branch") -> PluginActions.GITHUB_LIST_BRANCHES
                lower.contains("repo") || lower.contains("repository") -> PluginActions.GITHUB_LIST_REPOS
                lower.contains("profile") || lower.contains("account") || lower.contains("who am i") -> PluginActions.GITHUB_PROFILE
                lower.contains("summary") || lower.contains("status") -> PluginActions.GITHUB_REPO_SUMMARY
                else -> PluginActions.GITHUB_LIST_REPOS
            }
            return PluginIntent(action = action, pluginId = "github", sourceText = raw, args = extractCommonArgs(raw))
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

        // Plugin status
        if (lower.contains("plugin") && (lower.contains("status") || lower.contains("list") || lower.contains("which"))) {
            return PluginIntent(action = PluginActions.PLUGIN_LIST, sourceText = raw)
        }

        return null
    }

    private fun mentionsGitHub(lower: String): Boolean =
        lower.contains("github") || lower.contains("git hub") || lower.contains("repo") || lower.contains("repository") || lower.contains("commit") || lower.contains("pull request") || lower.contains("issue")

    private fun mentionsGmail(lower: String): Boolean =
        lower.contains("gmail") || lower.contains("google mail")

    private fun mentionsEmail(lower: String): Boolean =
        lower.contains("email") || lower.contains("e-mail") || lower.contains("mail") || lower.contains("inbox") || lower.contains("draft")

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
