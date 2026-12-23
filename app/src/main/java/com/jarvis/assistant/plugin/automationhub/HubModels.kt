package com.jarvis.assistant.plugin.automationhub

enum class HubStepType {
    GITHUB_FETCH_COMMITS,
    GITHUB_FETCH_ISSUES,
    GMAIL_SEARCH,
    GMAIL_CREATE_DRAFT,
    GMAIL_SEND_DRAFT
}

data class HubWorkflowStep(
    val id: String,
    val title: String,
    val type: HubStepType,
    val pluginId: String,
    val requiresConnection: Boolean = true,
    val sensitive: Boolean = false,
    val configKeys: List<String> = emptyList(),
    val description: String = ""
)

data class HubWorkflowDefinition(
    val id: String,
    val name: String,
    val description: String,
    val requiredPluginIds: List<String>,
    val steps: List<HubWorkflowStep>,
    val sensitive: Boolean,
    val inputs: List<HubInput> = emptyList()
)

enum class HubRunStatus {
    PENDING,
    RUNNING,
    WAITING_CONFIRMATION,
    SUCCESS,
    FAILED,
    CANCELLED
}

data class HubStepLog(
    val stepId: String,
    val title: String,
    val status: HubRunStatus,
    val message: String,
    val timestampMs: Long,
    val data: Map<String, Any?> = emptyMap()
)

data class HubRunRecord(
    val runId: String,
    val workflowId: String,
    val workflowName: String,
    val status: HubRunStatus,
    val startedAtMs: Long,
    val finishedAtMs: Long? = null,
    val currentStepIndex: Int = 0,
    val message: String = "",
    val stepLogs: List<HubStepLog> = emptyList(),
    val resultSummary: Map<String, Any?> = emptyMap()
)

data class HubInput(
    val key: String,
    val label: String,
    val hint: String = "",
    val required: Boolean = false
)
