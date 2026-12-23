package com.jarvis.assistant.plugin.github

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * Converts structured router/tool arguments into a fixed, validated GitHub CLI
 * command. No raw shell command or unvalidated flag is ever accepted.
 */
object GitHubCliCommandParser {
    private val OWNER_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9-]{0,38}$")
    private val REPO_REGEX = Regex("^[A-Za-z0-9._-]{1,100}$")
    private val TAG_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._/+@-]{0,127}$")
    private val WORKFLOW_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._-]{0,127}$")
    private val BRANCH_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]{0,254}$")
    private val HEAD_REGEX = Regex("^[A-Za-z0-9][A-Za-z0-9._/-]*(?::[A-Za-z0-9][A-Za-z0-9._/-]*)?$")
    private val ENDPOINT_REGEX = Regex("^/[A-Za-z0-9._~%/?=&:+,@-]*$")
    private val NUMBER_REGEX = Regex("^[0-9]{1,10}$")
    private const val MAX_BODY_BYTES = 64 * 1024
    private const val MAX_TITLE_LENGTH = 256
    private val ALLOWED_METHODS = setOf("GET", "HEAD", "POST", "PUT", "PATCH", "DELETE")

    fun parse(args: Map<String, String>): Result<GitHubCliCommand> {
        return try {
            Result.success(parseOrThrow(args))
        } catch (e: GitHubCliException) {
            Result.failure(e)
        }
    }

    private fun parseOrThrow(args: Map<String, String>): GitHubCliCommand {
        val groupName = clean(args["group"]).lowercase(Locale.ROOT)
        if (groupName.isEmpty()) invalid("GitHub CLI group is required.")
        val group = when (groupName) {
            "auth" -> GitHubCliGroup.AUTH
            "repo" -> GitHubCliGroup.REPO
            "issue" -> GitHubCliGroup.ISSUE
            "pr" -> GitHubCliGroup.PR
            "workflow" -> GitHubCliGroup.WORKFLOW
            "release" -> GitHubCliGroup.RELEASE
            "api" -> GitHubCliGroup.API
            else -> invalid("Unsupported GitHub CLI group.")
        }

        val rawOperation = clean(args["operation"]).lowercase(Locale.ROOT)
        if (rawOperation.isEmpty()) invalid("GitHub CLI operation is required.")

        var operation = rawOperation
        var method: String? = null
        if (group == GitHubCliGroup.API) {
            val suppliedMethod = clean(args["method"]).uppercase(Locale.ROOT)
            method = when {
                rawOperation == "request" -> suppliedMethod.ifEmpty { "GET" }
                rawOperation in ALLOWED_METHODS.map { it.lowercase(Locale.ROOT) } -> rawOperation.uppercase(Locale.ROOT)
                else -> invalid("Unsupported GitHub API method.")
            }
            if (method !in ALLOWED_METHODS) invalid("Unsupported GitHub API method.")
            if (rawOperation != "request" && suppliedMethod.isNotEmpty() && suppliedMethod != method) {
                invalid("Conflicting GitHub API method.")
            }
            operation = method.lowercase(Locale.ROOT)
        }

        val rawOwner = clean(args["owner"]).takeIf { it.isNotEmpty() }
        val rawRepoValue = clean(args["repo_name"]).ifEmpty { clean(args["repo"]) }.takeIf { it.isNotEmpty() }
        var owner = rawOwner
        var repo = rawRepoValue
        if (rawRepoValue != null && rawRepoValue.contains('/')) {
            if (rawRepoValue.length > 150) invalid("Invalid GitHub repository name.")
            val parts = rawRepoValue.split('/', limit = 3)
            if (parts.size != 2 || parts[0].isBlank() || parts[1].isBlank()) {
                invalid("Invalid GitHub repository name.")
            }
            if (owner != null && owner != parts[0]) invalid("Conflicting GitHub repository owner.")
            owner = parts[0]
            repo = parts[1]
        }
        owner?.let {
            if (!OWNER_REGEX.matches(it)) invalid("Invalid GitHub repository owner.")
        }
        repo?.let {
            if (it == "." || it == ".." || !REPO_REGEX.matches(it)) invalid("Invalid GitHub repository name.")
        }

        val number = parseNumber(args["number"], "issue or pull request number")
        val limit = parseLimit(args["limit"])
        val title = parseTitle(args["title"])
        val body = parseBody(args["body"])
        val state = clean(args["state"]).lowercase(Locale.ROOT)
        val workflow = clean(args["workflow"]).takeIf { it.isNotEmpty() }
        workflow?.let { if (!WORKFLOW_REGEX.matches(it)) invalid("Invalid GitHub workflow identifier.") }
        val ref = parseBranchOrRef(args["ref"], "ref")
        val tag = clean(args["tag"]).takeIf { it.isNotEmpty() }
        tag?.let { if (!TAG_REGEX.matches(it) || it.contains("..")) invalid("Invalid GitHub release tag.") }
        val head = parseHead(args["head"])
        val base = parseBranchOrRef(args["base"], "base branch")
        val endpoint = parseEndpoint(args["endpoint"])
        val jsonBody = parseJsonBody(args["json"])

        fun requireRepo() {
            if (owner.isNullOrBlank() || repo.isNullOrBlank()) {
                invalid("GitHub repository owner and name are required.")
            }
        }

        fun requireNumber() {
            if (number == null) invalid("GitHub item number is required.")
        }

        when (group) {
            GitHubCliGroup.AUTH -> {
                if (operation != "login" && operation != "status") invalid("Unsupported GitHub CLI auth operation.")
            }

            GitHubCliGroup.REPO -> when (operation) {
                "list" -> Unit // Owner is optional; gh lists repositories for the authenticated user.
                "view" -> requireRepo()
                else -> invalid("Unsupported GitHub CLI repo operation.")
            }

            GitHubCliGroup.ISSUE -> when (operation) {
                "list" -> {
                    requireRepo()
                    validateState(state, setOf("open", "closed", "all"))
                }
                "view", "close" -> {
                    requireRepo()
                    requireNumber()
                }
                "create" -> {
                    requireRepo()
                    if (title.isNullOrBlank()) invalid("GitHub issue title is required.")
                }
                else -> invalid("Unsupported GitHub CLI issue operation.")
            }

            GitHubCliGroup.PR -> when (operation) {
                "list" -> {
                    requireRepo()
                    validateState(state, setOf("open", "closed", "merged", "all"))
                }
                "view", "merge", "close" -> {
                    requireRepo()
                    requireNumber()
                }
                "create" -> {
                    requireRepo()
                    if (title.isNullOrBlank()) invalid("GitHub pull request title is required.")
                    if (head.isNullOrBlank()) invalid("GitHub pull request head branch is required.")
                }
                else -> invalid("Unsupported GitHub CLI pr operation.")
            }

            GitHubCliGroup.WORKFLOW -> when (operation) {
                "list" -> requireRepo()
                "view", "run" -> {
                    requireRepo()
                    if (workflow.isNullOrBlank()) invalid("GitHub workflow identifier is required.")
                }
                else -> invalid("Unsupported GitHub CLI workflow operation.")
            }

            GitHubCliGroup.RELEASE -> when (operation) {
                "list" -> requireRepo()
                "view", "delete" -> {
                    requireRepo()
                    if (tag.isNullOrBlank()) invalid("GitHub release tag is required.")
                }
                "create" -> {
                    requireRepo()
                    if (tag.isNullOrBlank()) invalid("GitHub release tag is required.")
                }
                else -> invalid("Unsupported GitHub CLI release operation.")
            }

            GitHubCliGroup.API -> {
                if (endpoint.isNullOrBlank()) invalid("GitHub API endpoint is required.")
                if (method == "GET" || method == "HEAD") {
                    if (jsonBody != null) invalid("GET/HEAD GitHub API requests cannot include a JSON body.")
                }
            }
        }

        return GitHubCliCommand(
            group = group,
            operation = operation,
            owner = owner,
            repo = repo,
            number = number,
            title = title,
            body = body,
            state = state.takeIf { it.isNotEmpty() },
            limit = limit,
            workflow = workflow,
            ref = ref,
            tag = tag,
            head = head,
            base = base,
            method = method,
            endpoint = endpoint,
            jsonBody = jsonBody
        )
    }

    private fun validateState(value: String, allowed: Set<String>) {
        if (value.isNotEmpty() && value !in allowed) invalid("Unsupported state filter.")
    }

    private fun parseNumber(raw: String?, description: String): Int? {
        val value = clean(raw)
        if (value.isEmpty()) return null
        if (!NUMBER_REGEX.matches(value)) invalid("Invalid $description.")
        return value.toIntOrNull()?.takeIf { it > 0 } ?: invalid("Invalid $description.")
    }

    private fun parseLimit(raw: String?): Int? {
        val value = clean(raw)
        if (value.isEmpty()) return null
        if (!NUMBER_REGEX.matches(value)) invalid("Invalid GitHub CLI result limit.")
        return value.toIntOrNull()?.takeIf { it in 1..100 } ?: invalid("GitHub CLI result limit must be between 1 and 100.")
    }

    private fun parseTitle(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        if (value.length > MAX_TITLE_LENGTH) invalid("GitHub title is too long.")
        if (value.any { it == '\r' || it == '\n' || it == '\u0000' }) invalid("GitHub title contains unsupported characters.")
        return value
    }

    private fun parseBody(raw: String?): String? {
        if (raw == null) return null
        if (raw.contains('\u0000')) invalid("GitHub body contains unsupported characters.")
        if (raw.length > MAX_BODY_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
            invalid("GitHub body is too large.")
        }
        return raw
    }

    private fun parseBranchOrRef(raw: String?, description: String): String? {
        val value = clean(raw)
        if (value.isEmpty()) return null
        if (!BRANCH_REGEX.matches(value) || value.contains("..") || value.contains("//") || value.endsWith("/") || value.endsWith(".lock")) {
            invalid("Invalid GitHub $description.")
        }
        return value
    }

    private fun parseHead(raw: String?): String? {
        val value = clean(raw)
        if (value.isEmpty()) return null
        if (!HEAD_REGEX.matches(value)) invalid("Invalid GitHub pull request head branch.")
        val branch = value.substringAfter(':')
        if (branch.isEmpty() || branch.contains("..") || branch.contains("//") || branch.endsWith("/") || branch.endsWith(".lock")) {
            invalid("Invalid GitHub pull request head branch.")
        }
        return value
    }

    private fun parseEndpoint(raw: String?): String? {
        val value = clean(raw)
        if (value.isEmpty()) return null
        if (value.length > 1024) invalid("GitHub API endpoint is too long.")
        if (!ENDPOINT_REGEX.matches(value) || value.contains("//") || value.contains("..")) {
            invalid("Invalid GitHub API endpoint.")
        }
        return value
    }

    private fun parseJsonBody(raw: String?): String? {
        if (raw == null || raw.isBlank()) return null
        if (raw.contains('\u0000')) invalid("GitHub API JSON body contains unsupported characters.")
        if (raw.length > MAX_BODY_BYTES || raw.toByteArray(Charsets.UTF_8).size > MAX_BODY_BYTES) {
            invalid("GitHub API JSON body is too large.")
        }
        try {
            val trimmed = raw.trim()
            if (trimmed.startsWith("[")) {
                JSONArray(trimmed)
            } else {
                JSONObject(trimmed)
            }
        } catch (_: Exception) {
            invalid("GitHub API JSON body is invalid.")
        }
        return raw
    }

    private fun clean(raw: String?): String = raw?.trim().orEmpty()

    private fun invalid(message: String): Nothing = throw GitHubCliException(message)
}

/**
 * Builds a fixed argv list for the GitHub CLI from a validated command. Flags are
 * added by this object, never supplied by the caller.
 */
object GitHubCliCommandBuilder {
    fun build(command: GitHubCliCommand): List<String> {
        val repoArg = command.repoArg()
        return when (command.group) {
            GitHubCliGroup.AUTH -> when (command.operation) {
                "status" -> listOf("auth", "status", "--hostname", "github.com", "--json", "hosts", "--no-refresh")
                else -> throw GitHubCliException("GitHub CLI auth login uses the in-app browser device flow.")
            }

            GitHubCliGroup.REPO -> when (command.operation) {
                "list" -> buildList {
                    addAll(listOf("repo", "list"))
                    command.owner?.let { add(it) }
                    addAll(listOf("--limit", (command.limit ?: DEFAULT_LIMIT).toString()))
                }
                "view" -> listOf("repo", "view", requireNotNull(repoArg))
                else -> throw GitHubCliException("Unsupported GitHub CLI repo operation.")
            }

            GitHubCliGroup.ISSUE -> when (command.operation) {
                "list" -> listOf(
                    "issue", "list", "--repo", requireNotNull(repoArg),
                    "--limit", (command.limit ?: DEFAULT_LIMIT).toString(),
                    "--state", command.state ?: "open"
                )
                "view" -> listOf("issue", "view", requireNotNull(command.number).toString(), "--repo", requireNotNull(repoArg))
                "create" -> listOf(
                    "issue", "create", "--repo", requireNotNull(repoArg),
                    "--title", requireNotNull(command.title), "--body-file", "-"
                )
                "close" -> listOf("issue", "close", requireNotNull(command.number).toString(), "--repo", requireNotNull(repoArg))
                else -> throw GitHubCliException("Unsupported GitHub CLI issue operation.")
            }

            GitHubCliGroup.PR -> when (command.operation) {
                "list" -> listOf(
                    "pr", "list", "--repo", requireNotNull(repoArg),
                    "--limit", (command.limit ?: DEFAULT_LIMIT).toString(),
                    "--state", command.state ?: "open"
                )
                "view" -> listOf("pr", "view", requireNotNull(command.number).toString(), "--repo", requireNotNull(repoArg))
                "create" -> buildList {
                    addAll(
                        listOf(
                            "pr", "create", "--repo", requireNotNull(repoArg),
                            "--title", requireNotNull(command.title), "--body-file", "-",
                            "--head", requireNotNull(command.head)
                        )
                    )
                    command.base?.let { addAll(listOf("--base", it)) }
                }
                "merge" -> listOf("pr", "merge", requireNotNull(command.number).toString(), "--repo", requireNotNull(repoArg), "--merge")
                "close" -> listOf("pr", "close", requireNotNull(command.number).toString(), "--repo", requireNotNull(repoArg))
                else -> throw GitHubCliException("Unsupported GitHub CLI pr operation.")
            }

            GitHubCliGroup.WORKFLOW -> when (command.operation) {
                "list" -> listOf(
                    "workflow", "list", "--repo", requireNotNull(repoArg),
                    "--limit", (command.limit ?: DEFAULT_LIMIT).toString()
                )
                "view" -> buildList {
                    addAll(listOf("workflow", "view", requireNotNull(command.workflow), "--repo", requireNotNull(repoArg)))
                    command.ref?.let { addAll(listOf("--ref", it)) }
                }
                "run" -> buildList {
                    addAll(listOf("workflow", "run", requireNotNull(command.workflow), "--repo", requireNotNull(repoArg)))
                    command.ref?.let { addAll(listOf("--ref", it)) }
                }
                else -> throw GitHubCliException("Unsupported GitHub CLI workflow operation.")
            }

            GitHubCliGroup.RELEASE -> when (command.operation) {
                "list" -> listOf(
                    "release", "list", "--repo", requireNotNull(repoArg),
                    "--limit", (command.limit ?: DEFAULT_LIMIT).toString()
                )
                "view" -> listOf("release", "view", requireNotNull(command.tag), "--repo", requireNotNull(repoArg))
                "create" -> buildList {
                    addAll(listOf("release", "create", requireNotNull(command.tag), "--repo", requireNotNull(repoArg)))
                    command.title?.let { addAll(listOf("--title", it)) }
                    addAll(listOf("--notes-file", "-"))
                }
                "delete" -> listOf("release", "delete", requireNotNull(command.tag), "--repo", requireNotNull(repoArg), "--yes")
                else -> throw GitHubCliException("Unsupported GitHub CLI release operation.")
            }

            GitHubCliGroup.API -> {
                val method = command.method ?: command.operation.uppercase(Locale.ROOT)
                buildList {
                    addAll(listOf("api", requireNotNull(command.endpoint), "--method", method))
                    if (command.jsonBody != null) addAll(listOf("--input", "-"))
                }
            }
        }
    }

    fun stdin(command: GitHubCliCommand): String? = when {
        command.group == GitHubCliGroup.ISSUE && command.operation == "create" -> command.body.orEmpty()
        command.group == GitHubCliGroup.PR && command.operation == "create" -> command.body.orEmpty()
        command.group == GitHubCliGroup.RELEASE && command.operation == "create" -> command.body.orEmpty()
        command.group == GitHubCliGroup.API -> command.jsonBody
        else -> null
    }

    private fun GitHubCliCommand.repoArg(): String? {
        val o = owner ?: return null
        val r = repo ?: return null
        return "$o/$r"
    }

    private const val DEFAULT_LIMIT = 30
}
