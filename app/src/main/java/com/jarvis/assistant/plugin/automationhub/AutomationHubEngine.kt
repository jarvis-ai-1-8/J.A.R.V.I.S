package com.jarvis.assistant.plugin.automationhub

import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.router.PluginActions
import com.jarvis.assistant.plugin.router.PluginExecutionStatus
import com.jarvis.assistant.plugin.router.PluginIntent
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.router.PluginRouterBackend
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

data class HubRunRequest(
    val workflowId: String,
    val inputs: Map<String, String> = emptyMap(),
    val confirmed: Boolean = false
)

data class HubValidationResult(
    val ok: Boolean,
    val errors: List<String> = emptyList()
)

class AutomationHubEngine(
    private val pluginManager: PluginManager,
    private val router: PluginRouter,
    private val backend: PluginRouterBackend,
    private val logStore: AutomationHubLogStore,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val maxSteps: Int = 10
) {
    private val cancelledRuns = ConcurrentHashMap<String, AtomicBoolean>()

    fun isRunning(runId: String): Boolean = cancelledRuns.containsKey(runId)

    fun cancel(runId: String): Boolean {
        val flag = cancelledRuns[runId] ?: return false
        flag.set(true)
        return true
    }

    fun validate(request: HubRunRequest): HubValidationResult {
        val workflow = AutomationWorkflowCatalog.findById(request.workflowId)
            ?: return HubValidationResult(false, listOf("Unknown workflow: ${request.workflowId}"))
        val errors = mutableListOf<String>()

        if (workflow.steps.isEmpty()) errors.add("Workflow has no steps.")
        if (workflow.steps.size > maxSteps) errors.add("Workflow exceeds maximum allowed steps ($maxSteps).")

        val seen = mutableSetOf<String>()
        for (step in workflow.steps) {
            if (!seen.add(step.id)) errors.add("Duplicate step id: ${step.id}")
            if (step.pluginId.isBlank()) errors.add("Step ${step.id} has no plugin id.")
            // Only known step types are executable. Prevents arbitrary model-generated behavior.
            when (step.type) {
                HubStepType.GITHUB_FETCH_COMMITS,
                HubStepType.GITHUB_FETCH_ISSUES,
                HubStepType.GMAIL_SEARCH,
                HubStepType.GMAIL_CREATE_DRAFT,
                HubStepType.GMAIL_SEND_DRAFT -> Unit
            }
        }

        for (pluginId in workflow.requiredPluginIds.distinct()) {
            val entry = pluginManager.getEntry(pluginId)
            if (entry == null) {
                errors.add("Required plugin not found: $pluginId")
                continue
            }
            if (!entry.state.isInstalled()) errors.add("${entry.definition.name} is not installed.")
            if (!entry.state.isEnabled()) errors.add("${entry.definition.name} is disabled.")
            if (entry.definition.requiresConnection && entry.state.connectionState != PluginConnectionState.CONNECTED) {
                errors.add("${entry.definition.name} is not connected.")
            }
        }

        for (input in workflow.inputs) {
            if (input.required && request.inputs[input.key].isNullOrBlank()) {
                errors.add("Missing required input: ${input.label}")
            }
        }

        return HubValidationResult(errors.isEmpty(), errors)
    }

    suspend fun run(request: HubRunRequest): HubRunRecord {
        val workflow = AutomationWorkflowCatalog.findById(request.workflowId)
            ?: return recordFailure(
                runId = "invalid-${now()}",
                workflowId = request.workflowId,
                workflowName = request.workflowId,
                message = "Unknown workflow: ${request.workflowId}",
                logs = emptyList(),
                startedAt = now()
            )

        val runId = UUID.randomUUID().toString()
        val startedAt = now()
        val cancelFlag = AtomicBoolean(false)
        cancelledRuns[runId] = cancelFlag

        try {
            val validation = validate(request)
            if (!validation.ok) {
                return recordFailure(runId, workflow.id, workflow.name, validation.errors.joinToString(" "), emptyList(), startedAt)
            }

            if (workflow.sensitive && !request.confirmed) {
                val waiting = HubRunRecord(
                    runId = runId,
                    workflowId = workflow.id,
                    workflowName = workflow.name,
                    status = HubRunStatus.WAITING_CONFIRMATION,
                    startedAtMs = startedAt,
                    finishedAtMs = now(),
                    message = "Boss confirmation required before running '${workflow.name}'. This workflow may access external accounts and/or trigger sensitive actions.",
                    stepLogs = emptyList()
                )
                logStore.save(waiting)
                return waiting
            }

            var current = HubRunRecord(
                runId = runId,
                workflowId = workflow.id,
                workflowName = workflow.name,
                status = HubRunStatus.RUNNING,
                startedAtMs = startedAt,
                message = "Running workflow..."
            )
            logStore.save(current)

            val logs = mutableListOf<HubStepLog>()
            val context = mutableMapOf<String, Any?>()
            context["inputs"] = request.inputs

            val steps = workflow.steps.take(maxSteps)
            for ((index, step) in steps.withIndex()) {
                if (cancelFlag.get()) {
                    return recordCancelled(runId, workflow, logs, startedAt, index, "Cancelled by user.")
                }

                current = current.copy(currentStepIndex = index, message = "Running step ${index + 1}/${steps.size}: ${step.title}", stepLogs = logs.toList())
                logStore.save(current)

                val stepResult = executeStep(step, request, context, cancelFlag)
                logs.add(stepResult)

                val failed = stepResult.status == HubRunStatus.FAILED
                val waiting = stepResult.status == HubRunStatus.WAITING_CONFIRMATION
                val cancelled = stepResult.status == HubRunStatus.CANCELLED

                if (cancelled) {
                    return recordCancelled(runId, workflow, logs, startedAt, index, stepResult.message)
                }
                if (waiting) {
                    val rec = HubRunRecord(
                        runId = runId,
                        workflowId = workflow.id,
                        workflowName = workflow.name,
                        status = HubRunStatus.WAITING_CONFIRMATION,
                        startedAtMs = startedAt,
                        finishedAtMs = now(),
                        currentStepIndex = index,
                        message = stepResult.message,
                        stepLogs = logs.toList(),
                        resultSummary = context.filterKeys { it != "inputs" }
                    )
                    logStore.save(rec)
                    return rec
                }
                if (failed) {
                    return recordFailure(runId, workflow.id, workflow.name, stepResult.message, logs, startedAt, index, context)
                }

                // Store only safe structured outputs for later steps.
                context[step.id] = stepResult.data
            }

            val success = HubRunRecord(
                runId = runId,
                workflowId = workflow.id,
                workflowName = workflow.name,
                status = HubRunStatus.SUCCESS,
                startedAtMs = startedAt,
                finishedAtMs = now(),
                currentStepIndex = steps.lastIndex.coerceAtLeast(0),
                message = "Workflow completed successfully.",
                stepLogs = logs.toList(),
                resultSummary = buildSummary(workflow, context)
            )
            logStore.save(success)
            return success
        } catch (e: CancellationException) {
            return recordCancelled(runId, workflow, emptyList(), startedAt, 0, "Workflow cancelled.")
        } catch (e: Exception) {
            return recordFailure(runId, workflow.id, workflow.name, e.message ?: "Workflow failed.", emptyList(), startedAt)
        } finally {
            cancelledRuns.remove(runId)
        }
    }

    private suspend fun executeStep(
        step: HubWorkflowStep,
        request: HubRunRequest,
        context: MutableMap<String, Any?>,
        cancelFlag: AtomicBoolean
    ): HubStepLog = withContext(Dispatchers.IO) {
        if (cancelFlag.get()) {
            return@withContext HubStepLog(step.id, step.title, HubRunStatus.CANCELLED, "Cancelled by user.", now())
        }

        // Re-validate plugin state before each step (prevents stale/unsafe execution).
        val entry = pluginManager.getEntry(step.pluginId)
            ?: return@withContext HubStepLog(step.id, step.title, HubRunStatus.FAILED, "Plugin not found: ${step.pluginId}", now())
        if (!entry.state.isInstalled()) {
            return@withContext HubStepLog(step.id, step.title, HubRunStatus.FAILED, "${entry.definition.name} is not installed.", now())
        }
        if (!entry.state.isEnabled()) {
            return@withContext HubStepLog(step.id, step.title, HubRunStatus.FAILED, "${entry.definition.name} is disabled.", now())
        }
        if (entry.definition.requiresConnection && entry.state.connectionState != PluginConnectionState.CONNECTED) {
            return@withContext HubStepLog(step.id, step.title, HubRunStatus.FAILED, "${entry.definition.name} is not connected.", now())
        }

        val result = when (step.type) {
            HubStepType.GITHUB_FETCH_COMMITS -> {
                val owner = request.inputs["owner"].orEmpty().trim()
                val repo = request.inputs["repo"].orEmpty().trim()
                router.execute(PluginIntent(PluginActions.GITHUB_LIST_COMMITS, "github", mapOf("owner" to owner, "repo_name" to repo)), confirmed = false)
            }
            HubStepType.GITHUB_FETCH_ISSUES -> {
                val owner = request.inputs["owner"].orEmpty().trim()
                val repo = request.inputs["repo"].orEmpty().trim()
                router.execute(PluginIntent(PluginActions.GITHUB_LIST_ISSUES, "github", mapOf("owner" to owner, "repo_name" to repo)), confirmed = false)
            }
            HubStepType.GMAIL_SEARCH -> {
                val query = request.inputs["query"].orEmpty().trim().ifBlank { "is:unread" }
                router.execute(PluginIntent(PluginActions.GMAIL_SEARCH, "gmail", mapOf("query" to query)), confirmed = false)
            }
            HubStepType.GMAIL_CREATE_DRAFT -> {
                val to = request.inputs["to"].orEmpty().trim()
                val subject = request.inputs["subject"].orEmpty().trim().ifBlank { "JARVIS automation summary" }
                val body = buildEmailBody(request, context)
                router.execute(
                    PluginIntent(
                        PluginActions.GMAIL_CREATE_DRAFT,
                        "gmail",
                        mapOf("to" to to, "subject" to subject, "body" to body)
                    ),
                    confirmed = request.confirmed
                )
            }
            HubStepType.GMAIL_SEND_DRAFT -> {
                val draftId = request.inputs["draft_id"].orEmpty().trim()
                router.execute(
                    PluginIntent(PluginActions.GMAIL_SEND_DRAFT, "gmail", mapOf("draft_id" to draftId)),
                    confirmed = request.confirmed
                )
            }
        }

        mapRouterResult(step, result)
    }

    private fun mapRouterResult(step: HubWorkflowStep, result: com.jarvis.assistant.plugin.router.PluginExecutionResult): HubStepLog {
        return when (result.status) {
            PluginExecutionStatus.SUCCESS -> HubStepLog(
                stepId = step.id,
                title = step.title,
                status = HubRunStatus.SUCCESS,
                message = result.message,
                timestampMs = now(),
                data = sanitizeData(result.data)
            )
            PluginExecutionStatus.NEEDS_CONFIRMATION -> HubStepLog(
                stepId = step.id,
                title = step.title,
                status = HubRunStatus.WAITING_CONFIRMATION,
                message = result.confirmationPrompt ?: result.message,
                timestampMs = now(),
                data = sanitizeData(result.data)
            )
            PluginExecutionStatus.TIMEOUT -> HubStepLog(step.id, step.title, HubRunStatus.FAILED, "Timeout: ${result.message}", now(), sanitizeData(result.data))
            PluginExecutionStatus.CANCELLED -> HubStepLog(step.id, step.title, HubRunStatus.CANCELLED, result.message, now(), sanitizeData(result.data))
            PluginExecutionStatus.DISCONNECTED,
            PluginExecutionStatus.DISABLED,
            PluginExecutionStatus.NOT_INSTALLED,
            PluginExecutionStatus.PERMISSION_DENIED,
            PluginExecutionStatus.NOT_FOUND,
            PluginExecutionStatus.INVALID_REQUEST,
            PluginExecutionStatus.ERROR -> HubStepLog(step.id, step.title, HubRunStatus.FAILED, result.message, now(), sanitizeData(result.data))
        }
    }

    private fun sanitizeData(data: Map<String, Any?>): Map<String, Any?> {
        // Never expose tokens/credentials; router already avoids them, but keep an explicit guard.
        val blockedKeys = setOf("token", "access_token", "refresh_token", "api_key", "apikey", "authorization", "password", "secret")
        return data.filterKeys { it.lowercase() !in blockedKeys }
    }

    private fun buildEmailBody(request: HubRunRequest, context: Map<String, Any?>): String {
        val owner = request.inputs["owner"].orEmpty()
        val repo = request.inputs["repo"].orEmpty()
        val commits = ((context["github_commits"] as? Map<*, *>)?.get("commits") as? List<*>)?.take(5).orEmpty()
        val issues = ((context["github_issues"] as? Map<*, *>)?.get("issues") as? List<*>)?.take(5).orEmpty()
        return buildString {
            appendLine("JARVIS Automation Hub summary")
            if (owner.isNotBlank() || repo.isNotBlank()) appendLine("Repository: $owner/$repo")
            appendLine()
            if (commits.isNotEmpty()) {
                appendLine("Recent commits:")
                commits.forEach { item ->
                    val m = item as? Map<*, *> ?: return@forEach
                    appendLine("- ${m["sha"] ?: ""} ${m["message"] ?: ""} (${m["author"] ?: "unknown"})")
                }
                appendLine()
            }
            if (issues.isNotEmpty()) {
                appendLine("Open issues:")
                issues.forEach { item ->
                    val m = item as? Map<*, *> ?: return@forEach
                    appendLine("- #${m["number"] ?: ""} ${m["title"] ?: ""}")
                }
                appendLine()
            }
            if (commits.isEmpty() && issues.isEmpty()) {
                appendLine("No GitHub summary data was available.")
            }
            appendLine()
            appendLine("Generated locally by JARVIS Automation Hub.")
        }.trim()
    }

    private fun buildSummary(workflow: HubWorkflowDefinition, context: Map<String, Any?>): Map<String, Any?> {
        val summary = mutableMapOf<String, Any?>("workflow" to workflow.id)
        if (context.containsKey("github_commits")) summary["github_commits"] = ((context["github_commits"] as? Map<*, *>)?.get("commits") as? List<*>)?.size ?: 0
        if (context.containsKey("github_issues")) summary["github_issues"] = ((context["github_issues"] as? Map<*, *>)?.get("issues") as? List<*>)?.size ?: 0
        if (context.containsKey("gmail_search")) summary["gmail_messages"] = ((context["gmail_search"] as? Map<*, *>)?.get("messages") as? List<*>)?.size ?: 0
        if (context.containsKey("gmail_draft")) summary["draft_created"] = true
        return summary
    }

    private fun recordFailure(
        runId: String,
        workflowId: String,
        workflowName: String,
        message: String,
        logs: List<HubStepLog>,
        startedAt: Long,
        stepIndex: Int = 0,
        context: Map<String, Any?> = emptyMap()
    ): HubRunRecord {
        val rec = HubRunRecord(
            runId = runId,
            workflowId = workflowId,
            workflowName = workflowName,
            status = HubRunStatus.FAILED,
            startedAtMs = startedAt,
            finishedAtMs = now(),
            currentStepIndex = stepIndex,
            message = message,
            stepLogs = logs,
            resultSummary = context.filterKeys { it != "inputs" }
        )
        logStore.save(rec)
        return rec
    }

    private fun recordCancelled(runId: String, workflow: HubWorkflowDefinition, logs: List<HubStepLog>, startedAt: Long, stepIndex: Int, message: String): HubRunRecord {
        val rec = HubRunRecord(
            runId = runId,
            workflowId = workflow.id,
            workflowName = workflow.name,
            status = HubRunStatus.CANCELLED,
            startedAtMs = startedAt,
            finishedAtMs = now(),
            currentStepIndex = stepIndex,
            message = message,
            stepLogs = logs
        )
        logStore.save(rec)
        return rec
    }
}
