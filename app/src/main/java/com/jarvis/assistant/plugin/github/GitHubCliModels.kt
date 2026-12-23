package com.jarvis.assistant.plugin.github

/**
 * Availability of the bundled GitHub CLI runtime. The runtime is the Android/ARM64
 * Bionic build shipped in the APK; it is never downloaded or replaced at runtime.
 */
data class GitHubCliRuntimeInfo(
    val available: Boolean,
    val binaryPath: String?,
    val version: String?,
    val abi: String?,
    val error: String?
)

enum class GitHubCliGroup {
    AUTH,
    REPO,
    ISSUE,
    PR,
    WORKFLOW,
    RELEASE,
    API
}

/**
 * Validated, structured GitHub CLI command. Values are only produced by
 * [GitHubCliCommandParser]; the process runner never accepts a raw shell command.
 */
class GitHubCliCommand internal constructor(
    val group: GitHubCliGroup,
    val operation: String,
    val owner: String? = null,
    val repo: String? = null,
    val number: Int? = null,
    val title: String? = null,
    val body: String? = null,
    val state: String? = null,
    val limit: Int? = null,
    val workflow: String? = null,
    val ref: String? = null,
    val tag: String? = null,
    val head: String? = null,
    val base: String? = null,
    val method: String? = null,
    val endpoint: String? = null,
    val jsonBody: String? = null
) {
    val requiresConfirmation: Boolean
        get() = when (group) {
            GitHubCliGroup.AUTH -> false
            GitHubCliGroup.REPO -> false
            GitHubCliGroup.ISSUE -> operation == "create" || operation == "close"
            GitHubCliGroup.PR -> operation == "create" || operation == "merge" || operation == "close"
            GitHubCliGroup.WORKFLOW -> operation == "run"
            GitHubCliGroup.RELEASE -> operation == "create" || operation == "delete"
            GitHubCliGroup.API -> operation != "get" && operation != "head"
        }

    fun confirmationPrompt(): String {
        val target = when {
            !owner.isNullOrBlank() && !repo.isNullOrBlank() -> " on $owner/$repo"
            !endpoint.isNullOrBlank() -> " for $endpoint"
            else -> ""
        }
        val item = when {
            number != null -> " #$number"
            !tag.isNullOrBlank() -> " $tag"
            !workflow.isNullOrBlank() -> " $workflow"
            else -> ""
        }
        val action = "${group.name.lowercase()} $operation$item$target"
        return "Boss confirmation required: run GitHub CLI $action. This action can modify or delete GitHub data. Reply with explicit confirmation first."
    }
}

data class GitHubCliProcessResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val truncated: Boolean = false
)

data class GitHubCliExecution(
    val command: GitHubCliCommand,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val truncated: Boolean = false
)

data class GitHubCliAuthStatus(
    val host: String,
    val login: String,
    val authenticated: Boolean
)

open class GitHubCliException(message: String) : Exception(message)

class GitHubCliRuntimeUnavailableException(message: String) : GitHubCliException(message)

class GitHubCliNotConnectedException : GitHubCliException("GitHub is not connected.")

class GitHubCliUnauthorizedException : GitHubCliException("GitHub authentication expired. Please reconnect.")

class GitHubCliConfirmationRequiredException(val command: GitHubCliCommand) : GitHubCliException(command.confirmationPrompt())

class GitHubCliTimeoutException(val timeoutMs: Long) : GitHubCliException("GitHub CLI command timed out.")
