package com.jarvis.assistant.plugin.automationhub

object AutomationWorkflowCatalog {

    val GITHUB_TO_GMAIL_DIGEST = HubWorkflowDefinition(
        id = "github_to_gmail_digest",
        name = "GitHub → Gmail digest",
        description = "Fetch recent GitHub commits/issues from a repo and create a Gmail draft summary. Requires explicit Boss confirmation before execution.",
        requiredPluginIds = listOf("github", "gmail"),
        sensitive = true,
        inputs = listOf(
            HubInput("owner", "GitHub owner", "e.g. octocat", required = true),
            HubInput("repo", "GitHub repo", "e.g. hello-world", required = true),
            HubInput("to", "Draft recipient email", "boss@example.com", required = true),
            HubInput("subject", "Draft subject", "GitHub digest", required = false)
        ),
        steps = listOf(
            HubWorkflowStep(
                id = "github_commits",
                title = "Fetch GitHub commits",
                type = HubStepType.GITHUB_FETCH_COMMITS,
                pluginId = "github",
                description = "Read latest commits from the selected repository."
            ),
            HubWorkflowStep(
                id = "gmail_draft",
                title = "Create Gmail draft",
                type = HubStepType.GMAIL_CREATE_DRAFT,
                pluginId = "gmail",
                sensitive = true,
                description = "Create a Gmail draft containing the GitHub summary (does not send)."
            )
        )
    )

    fun all(): List<HubWorkflowDefinition> = listOf(
        GITHUB_TO_GMAIL_DIGEST
    )

    fun findById(id: String): HubWorkflowDefinition? = all().find { it.id == id }
}
