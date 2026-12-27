package com.jarvis.assistant.plugin.github

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class GitHubApiException(message: String, val code: Int? = null) : IOException(message)

/**
 * Minimal GitHub API/OAuth client. No tokens are logged or exposed in exceptions.
 */
class GitHubApiClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
    private val gson: Gson = Gson(),
    private val baseApiUrl: String = "https://api.github.com",
    private val baseWebUrl: String = "https://github.com"
) {

    fun requestDeviceCode(clientId: String, scope: String): GitHubDeviceCode {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", scope)
            .build()
        val req = Request.Builder()
            .url("$baseWebUrl/login/device/code")
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", "JarvisAssistant/1.0")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GitHubApiException("GitHub device code request failed (${resp.code}).")
            val json = parseObject(text, "device code")
            val verificationUri = json.str("verification_uri")?.takeIf { it.isNotBlank() }
                ?: json.str("verification_uri_complete")?.takeIf { it.isNotBlank() }
                ?: "https://github.com/login/device"
            return GitHubDeviceCode(
                deviceCode = json.str("device_code")?.takeIf { it.isNotBlank() }
                    ?: throw GitHubApiException("Missing device_code from GitHub."),
                userCode = json.str("user_code")?.takeIf { it.isNotBlank() }
                    ?: throw GitHubApiException("Missing user_code from GitHub."),
                verificationUri = verificationUri,
                expiresInSeconds = (json.int("expires_in") ?: 900).coerceIn(1, 3600),
                intervalSeconds = (json.int("interval") ?: 5).coerceIn(1, 60)
            )
        }
    }

    /**
     * Polls the token endpoint once. Returns token, or null if authorization is still pending.
     * Throws on terminal errors.
     */
    fun pollDeviceToken(clientId: String, deviceCode: String): GitHubToken? {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("device_code", deviceCode)
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .build()
        val req = Request.Builder()
            .url("$baseWebUrl/login/oauth/access_token")
            .post(body)
            .header("Accept", "application/json")
            .header("User-Agent", "JarvisAssistant/1.0")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GitHubApiException("GitHub token request failed (${resp.code}).")
            val json = parseObject(text, "token")
            val error = json.str("error")
            if (error != null) {
                return when (error) {
                    "authorization_pending", "slow_down" -> null
                    "expired_token" -> throw GitHubApiException("GitHub authorization expired. Please try again.")
                    "access_denied" -> throw GitHubApiException("GitHub authorization was denied.")
                    "incorrect_client_credentials" -> throw GitHubApiException("GitHub client ID is invalid.")
                    "unsupported_grant_type" -> throw GitHubApiException("GitHub authorization request is not supported.")
                    else -> throw GitHubApiException("GitHub authorization failed. Please try again.")
                }
            }
            val accessToken = json.str("access_token")?.takeIf { it.isNotBlank() }
                ?: throw GitHubApiException("GitHub returned an invalid token response.")
            return GitHubToken(
                accessToken = accessToken,
                tokenType = json.str("token_type")?.takeIf { it.isNotBlank() } ?: "bearer",
                scope = json.str("scope").orEmpty()
            )
        }
    }

    fun getAuthenticatedUser(token: String): GitHubUser {
        val json = getJson("$baseApiUrl/user", token)
        return GitHubUser(
            login = json.str("login") ?: throw GitHubApiException("Missing GitHub user login."),
            name = json.str("name"),
            avatarUrl = json.str("avatar_url"),
            htmlUrl = json.str("html_url")
        )
    }

    fun listRepositories(token: String, perPage: Int = 30): List<GitHubRepo> {
        val arr = getJsonArray("$baseApiUrl/user/repos?per_page=${perPage.coerceIn(1, 100)}&sort=updated", token)
        return arr.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            val name = obj.str("name") ?: return@mapNotNull null
            val fullName = obj.str("full_name") ?: name
            GitHubRepo(
                id = obj.long("id") ?: 0L,
                name = name,
                fullName = fullName,
                privateRepo = obj.bool("private") ?: false,
                htmlUrl = obj.str("html_url").orEmpty(),
                description = obj.str("description"),
                defaultBranch = obj.str("default_branch")
            )
        }
    }

    fun listBranches(token: String, owner: String, repo: String, perPage: Int = 30): List<GitHubBranch> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/branches?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            GitHubBranch(
                name = obj.str("name") ?: return@mapNotNull null,
                protected = obj.bool("protected") ?: false
            )
        }
    }

    fun listCommits(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubCommit> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/commits?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            val sha = obj.str("sha") ?: return@mapNotNull null
            val commit = obj.obj("commit")
            val author = commit?.obj("author")
            GitHubCommit(
                sha = sha,
                message = commit?.str("message")?.lineSequence()?.firstOrNull().orEmpty(),
                authorName = author?.str("name"),
                date = author?.str("date")
            )
        }
    }

    fun listIssues(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubIssue> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/issues?per_page=${perPage.coerceIn(1, 100)}&state=open", token)
        return arr.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            if (obj.has("pull_request")) return@mapNotNull null // issues endpoint includes PRs
            GitHubIssue(
                number = obj.int("number") ?: return@mapNotNull null,
                title = obj.str("title").orEmpty(),
                state = obj.str("state").orEmpty(),
                htmlUrl = obj.str("html_url").orEmpty(),
                userLogin = obj.obj("user")?.str("login")
            )
        }
    }

    fun revokeTokenBestEffort(token: String) {
        // GitHub token revocation for OAuth Apps requires client auth; we cannot embed a client secret.
        // We securely delete the local token and drop local session state.
        // Kept as explicit no-op hook for future server-assisted revocation.
    }

    // ---------------------- Repository management ----------------------

    fun getRepository(token: String, owner: String, repo: String): GitHubRepoDetails {
        val obj = getJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}", token)
        return GitHubRepoDetails(
            fullName = obj.str("full_name") ?: "$owner/$repo",
            description = obj.str("description"),
            htmlUrl = obj.str("html_url").orEmpty(),
            privateRepo = obj.bool("private") ?: false,
            defaultBranch = obj.str("default_branch"),
            language = obj.str("language"),
            stargazersCount = obj.int("stargazers_count"),
            forksCount = obj.int("forks_count"),
            openIssuesCount = obj.int("open_issues_count")
        )
    }

    fun searchRepositories(token: String, query: String, perPage: Int = 20): List<GitHubRepo> {
        val q = query.trim().ifBlank { "stars:>0" }
        val obj = getJson("$baseApiUrl/search/repositories?q=${enc(q)}&per_page=${perPage.coerceIn(1, 50)}&sort=updated", token)
        val arr = obj.getAsJsonArray("items") ?: JsonArray()
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            val name = o.str("name") ?: return@mapNotNull null
            GitHubRepo(
                id = o.long("id") ?: 0L,
                name = name,
                fullName = o.str("full_name") ?: name,
                privateRepo = o.bool("private") ?: false,
                htmlUrl = o.str("html_url").orEmpty(),
                description = o.str("description"),
                defaultBranch = o.str("default_branch")
            )
        }
    }

    fun createRepository(token: String, name: String, description: String?, privateRepo: Boolean, autoInit: Boolean = false): GitHubRepo {
        val body = JsonObject().apply {
            addProperty("name", name)
            if (!description.isNullOrBlank()) addProperty("description", description)
            addProperty("private", privateRepo)
            addProperty("auto_init", autoInit)
        }
        val obj = postJson("$baseApiUrl/user/repos", token, body)
        val repoName = obj.str("name") ?: name
        return GitHubRepo(
            id = obj.long("id") ?: 0L,
            name = repoName,
            fullName = obj.str("full_name") ?: repoName,
            privateRepo = obj.bool("private") ?: privateRepo,
            htmlUrl = obj.str("html_url").orEmpty(),
            description = obj.str("description"),
            defaultBranch = obj.str("default_branch")
        )
    }

    fun listRepoContents(token: String, owner: String, repo: String, path: String = "", ref: String? = null): List<GitHubContentItem> {
        val base = "$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/contents/${path.trimStart('/').split('/').filter { it.isNotBlank() }.joinToString("/") { enc(it) }}"
        val url = if (ref.isNullOrBlank()) base else "$base?ref=${enc(ref)}"
        val text = getRaw(url, token)
        // Can be object (file) or array (dir)
        return if (text.trimStart().startsWith("[")) {
            val arr = parseArray(text, "contents")
            arr.mapNotNull { el -> parseContentItem(el.asJsonObject ?: return@mapNotNull null) }
        } else {
            val obj = parseObject(text, "content")
            listOfNotNull(parseContentItem(obj))
        }
    }

    fun getFileContent(token: String, owner: String, repo: String, path: String, ref: String? = null): GitHubContentItem {
        val items = listRepoContents(token, owner, repo, path, ref)
        return items.firstOrNull() ?: throw GitHubApiException("GitHub file not found or not accessible.", 404)
    }

    fun createOrUpdateFile(
        token: String,
        owner: String,
        repo: String,
        path: String,
        message: String,
        contentBase64: String,
        branch: String?,
        sha: String?
    ): GitHubActionResult {
        val body = JsonObject().apply {
            addProperty("message", message)
            addProperty("content", contentBase64)
            if (!branch.isNullOrBlank()) addProperty("branch", branch)
            if (!sha.isNullOrBlank()) addProperty("sha", sha)
        }
        val url = "$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/contents/${path.trimStart('/').split('/').filter { it.isNotBlank() }.joinToString("/") { enc(it) }}"
        val obj = putJson(url, token, body)
        val content = obj.obj("content")
        val commit = obj.obj("commit")
        return GitHubActionResult(
            ok = true,
            message = "File saved.",
            data = mapOf(
                "path" to (content?.str("path") ?: path),
                "sha" to content?.str("sha"),
                "commit_sha" to commit?.str("sha"),
                "html_url" to content?.str("html_url")
            )
        )
    }

    fun deleteFile(token: String, owner: String, repo: String, path: String, message: String, sha: String, branch: String?): GitHubActionResult {
        val body = JsonObject().apply {
            addProperty("message", message)
            addProperty("sha", sha)
            if (!branch.isNullOrBlank()) addProperty("branch", branch)
        }
        val url = "$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/contents/${path.trimStart('/').split('/').filter { it.isNotBlank() }.joinToString("/") { enc(it) }}"
        deleteJson(url, token, body)
        return GitHubActionResult(ok = true, message = "File deleted.", data = mapOf("path" to path))
    }

    // ---------------------- Issues ----------------------

    fun createIssue(token: String, owner: String, repo: String, title: String, body: String?, labels: List<String> = emptyList()): GitHubIssue {
        val payload = JsonObject().apply {
            addProperty("title", title)
            if (!body.isNullOrBlank()) addProperty("body", body)
            if (labels.isNotEmpty()) {
                val arr = JsonArray(); labels.forEach { arr.add(it) }; add("labels", arr)
            }
        }
        val obj = postJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/issues", token, payload)
        return parseIssue(obj) ?: throw GitHubApiException("GitHub returned an invalid issue response.")
    }

    fun commentIssue(token: String, owner: String, repo: String, issueNumber: Int, body: String): GitHubActionResult {
        val payload = JsonObject().apply { addProperty("body", body) }
        val obj = postJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/issues/$issueNumber/comments", token, payload)
        return GitHubActionResult(ok = true, message = "Comment posted.", data = mapOf("id" to obj.long("id"), "html_url" to obj.str("html_url")))
    }

    fun updateIssue(token: String, owner: String, repo: String, issueNumber: Int, title: String? = null, body: String? = null, state: String? = null): GitHubIssue {
        val payload = JsonObject().apply {
            if (title != null) addProperty("title", title)
            if (body != null) addProperty("body", body)
            if (state != null) addProperty("state", state)
        }
        val obj = patchJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/issues/$issueNumber", token, payload)
        return parseIssue(obj) ?: throw GitHubApiException("GitHub returned an invalid issue response.")
    }

    // ---------------------- Pull requests ----------------------

    fun listPullRequests(token: String, owner: String, repo: String, state: String = "open", perPage: Int = 20): List<GitHubPullRequest> {
        val safeState = when (state.lowercase()) { "all", "closed", "open" -> state.lowercase() else -> "open" }
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/pulls?state=$safeState&per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el -> parsePullRequest(el.asJsonObject ?: return@mapNotNull null) }
    }

    fun getPullRequest(token: String, owner: String, repo: String, number: Int): GitHubPullRequest {
        val obj = getJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/pulls/$number", token)
        return parsePullRequest(obj) ?: throw GitHubApiException("GitHub returned an invalid pull request response.")
    }

    fun createPullRequest(token: String, owner: String, repo: String, title: String, head: String, base: String, body: String?, draft: Boolean = false): GitHubPullRequest {
        val payload = JsonObject().apply {
            addProperty("title", title)
            addProperty("head", head)
            addProperty("base", base)
            if (!body.isNullOrBlank()) addProperty("body", body)
            addProperty("draft", draft)
        }
        val obj = postJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/pulls", token, payload)
        return parsePullRequest(obj) ?: throw GitHubApiException("GitHub returned an invalid pull request response.")
    }

    fun commentPullRequest(token: String, owner: String, repo: String, number: Int, body: String): GitHubActionResult {
        // PR comments use the issues comments endpoint
        return commentIssue(token, owner, repo, number, body)
    }

    fun mergePullRequest(token: String, owner: String, repo: String, number: Int, mergeMethod: String = "merge", commitTitle: String? = null): GitHubActionResult {
        val safeMethod = when (mergeMethod.lowercase()) { "merge", "squash", "rebase" -> mergeMethod.lowercase() else -> "merge" }
        val payload = JsonObject().apply {
            addProperty("merge_method", safeMethod)
            if (!commitTitle.isNullOrBlank()) addProperty("commit_title", commitTitle)
        }
        val obj = putJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/pulls/$number/merge", token, payload)
        val merged = obj.bool("merged") ?: false
        val msg = obj.str("message") ?: if (merged) "Pull request merged." else "Pull request not merged."
        return GitHubActionResult(ok = merged, message = msg, data = mapOf("merged" to merged, "sha" to obj.str("sha")))
    }

    // ---------------------- Actions ----------------------

    fun listWorkflows(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubWorkflow> {
        val obj = getJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/actions/workflows?per_page=${perPage.coerceIn(1, 100)}", token)
        val arr = obj.getAsJsonArray("workflows") ?: JsonArray()
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            GitHubWorkflow(
                id = o.long("id") ?: return@mapNotNull null,
                name = o.str("name").orEmpty(),
                state = o.str("state").orEmpty(),
                path = o.str("path").orEmpty(),
                htmlUrl = o.str("html_url").orEmpty()
            )
        }
    }

    fun listWorkflowRuns(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubWorkflowRun> {
        val obj = getJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/actions/runs?per_page=${perPage.coerceIn(1, 100)}", token)
        val arr = obj.getAsJsonArray("workflow_runs") ?: JsonArray()
        return arr.mapNotNull { el -> parseWorkflowRun(el.asJsonObject ?: return@mapNotNull null) }
    }

    fun rerunWorkflowRun(token: String, owner: String, repo: String, runId: Long): GitHubActionResult {
        postEmpty("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/rerun", token)
        return GitHubActionResult(ok = true, message = "Workflow rerun requested.", data = mapOf("run_id" to runId))
    }

    fun cancelWorkflowRun(token: String, owner: String, repo: String, runId: Long): GitHubActionResult {
        postEmpty("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/actions/runs/$runId/cancel", token)
        return GitHubActionResult(ok = true, message = "Workflow cancel requested.", data = mapOf("run_id" to runId))
    }

    // ---------------------- Releases ----------------------

    fun listReleases(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubRelease> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/releases?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el -> parseRelease(el.asJsonObject ?: return@mapNotNull null) }
    }

    fun createRelease(token: String, owner: String, repo: String, tagName: String, name: String?, body: String?, draft: Boolean, prerelease: Boolean): GitHubRelease {
        val payload = JsonObject().apply {
            addProperty("tag_name", tagName)
            if (!name.isNullOrBlank()) addProperty("name", name)
            if (!body.isNullOrBlank()) addProperty("body", body)
            addProperty("draft", draft)
            addProperty("prerelease", prerelease)
        }
        val obj = postJson("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/releases", token, payload)
        return parseRelease(obj) ?: throw GitHubApiException("GitHub returned an invalid release response.")
    }

    // ---------------------- Account / org / notifications ----------------------

    fun listNotifications(token: String, perPage: Int = 20): List<GitHubNotification> {
        val arr = getJsonArray("$baseApiUrl/notifications?per_page=${perPage.coerceIn(1, 50)}", token)
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            val subject = o.obj("subject")
            GitHubNotification(
                id = o.str("id") ?: return@mapNotNull null,
                reason = o.str("reason"),
                title = subject?.str("title").orEmpty(),
                repositoryFullName = o.obj("repository")?.str("full_name"),
                type = subject?.str("type"),
                unread = o.bool("unread") ?: false
            )
        }
    }

    fun listStarredRepositories(token: String, perPage: Int = 20): List<GitHubRepo> {
        val arr = getJsonArray("$baseApiUrl/user/starred?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            val name = obj.str("name") ?: return@mapNotNull null
            GitHubRepo(
                id = obj.long("id") ?: 0L,
                name = name,
                fullName = obj.str("full_name") ?: name,
                privateRepo = obj.bool("private") ?: false,
                htmlUrl = obj.str("html_url").orEmpty(),
                description = obj.str("description"),
                defaultBranch = obj.str("default_branch")
            )
        }
    }

    fun listOrganizations(token: String, perPage: Int = 20): List<GitHubOrg> {
        val arr = getJsonArray("$baseApiUrl/user/orgs?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            GitHubOrg(
                login = o.str("login") ?: return@mapNotNull null,
                description = o.str("description"),
                htmlUrl = o.str("html_url") ?: o.str("url")
            )
        }
    }

    fun getRateLimitStatus(token: String): Map<String, Any?> {
        val obj = getJson("$baseApiUrl/rate_limit", token)
        val core = obj.obj("resources")?.obj("core") ?: obj.obj("rate")
        return mapOf(
            "limit" to core?.int("limit"),
            "remaining" to core?.int("remaining"),
            "reset" to core?.long("reset"),
            "used" to core?.int("used")
        )
    }

    // ---------------------- Security (permission-dependent) ----------------------

    fun listDependabotAlerts(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubSecurityAlert> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/dependabot/alerts?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            val advisory = o.obj("security_advisory")
            val vuln = o.obj("security_vulnerability")
            val pkg = vuln?.obj("package")
            GitHubSecurityAlert(
                number = o.int("number") ?: return@mapNotNull null,
                state = o.str("state").orEmpty(),
                severity = advisory?.str("severity") ?: vuln?.str("severity"),
                summary = advisory?.str("summary") ?: "Dependabot alert",
                htmlUrl = o.str("html_url"),
                packageName = pkg?.str("name"),
                ecosystem = pkg?.str("ecosystem")
            )
        }
    }

    fun listCodeScanningAlerts(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubSecurityAlert> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/code-scanning/alerts?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            val rule = o.obj("rule")
            GitHubSecurityAlert(
                number = o.int("number") ?: return@mapNotNull null,
                state = o.str("state").orEmpty(),
                severity = rule?.str("security_severity_level") ?: rule?.str("severity"),
                summary = rule?.str("description") ?: rule?.str("name") ?: "Code scanning alert",
                htmlUrl = o.str("html_url")
            )
        }
    }

    fun listSecretScanningAlerts(token: String, owner: String, repo: String, perPage: Int = 20): List<GitHubSecurityAlert> {
        val arr = getJsonArray("$baseApiUrl/repos/${enc(owner)}/${enc(repo)}/secret-scanning/alerts?per_page=${perPage.coerceIn(1, 100)}", token)
        return arr.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            GitHubSecurityAlert(
                number = o.int("number") ?: return@mapNotNull null,
                state = o.str("state").orEmpty(),
                severity = null,
                summary = o.str("secret_type_display_name") ?: o.str("secret_type") ?: "Secret scanning alert",
                htmlUrl = o.str("html_url")
            )
        }
    }

    // ---------------------- Internal helpers ----------------------

    private fun getJson(url: String, token: String): JsonObject {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "JarvisAssistant/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw GitHubApiException(mapApiError(resp.code), resp.code)
            }
            return parseObject(text, "API")
        }
    }

    private fun getJsonArray(url: String, token: String): JsonArray {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "JarvisAssistant/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw GitHubApiException(mapApiError(resp.code), resp.code)
            }
            return parseArray(text, "API")
        }
    }

    private fun getRaw(url: String, token: String): String {
        val req = Request.Builder()
            .url(url)
            .get()
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "JarvisAssistant/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GitHubApiException(mapApiError(resp.code), resp.code)
            return text
        }
    }

    private fun postJson(url: String, token: String, payload: JsonObject): JsonObject {
        return requestJson("POST", url, token, payload)
    }

    private fun putJson(url: String, token: String, payload: JsonObject): JsonObject {
        return requestJson("PUT", url, token, payload)
    }

    private fun patchJson(url: String, token: String, payload: JsonObject): JsonObject {
        return requestJson("PATCH", url, token, payload)
    }

    private fun deleteJson(url: String, token: String, payload: JsonObject? = null) {
        val bodyStr = payload?.toString()
        val reqBody = if (bodyStr != null) bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()) else null
        val req = Request.Builder()
            .url(url)
            .method("DELETE", reqBody)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "JarvisAssistant/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GitHubApiException(mapApiError(resp.code), resp.code)
            // ignore body
            if (text.isBlank()) return
        }
    }

    private fun postEmpty(url: String, token: String) {
        val reqBody = "{}".toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url(url)
            .post(reqBody)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "JarvisAssistant/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { resp ->
            resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GitHubApiException(mapApiError(resp.code), resp.code)
        }
    }

    private fun requestJson(method: String, url: String, token: String, payload: JsonObject): JsonObject {
        val reqBody = payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType())
        val req = Request.Builder()
            .url(url)
            .method(method, reqBody)
            .header("Accept", "application/vnd.github+json")
            .header("Authorization", "Bearer $token")
            .header("User-Agent", "JarvisAssistant/1.0")
            .header("X-GitHub-Api-Version", "2022-11-28")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GitHubApiException(mapApiError(resp.code), resp.code)
            if (text.isBlank()) return JsonObject()
            return parseObject(text, "API")
        }
    }

    private fun parseIssue(obj: JsonObject): GitHubIssue? {
        val number = obj.int("number") ?: return null
        val labels = obj.getAsJsonArray("labels")?.mapNotNull { el ->
            val o = el.asJsonObject ?: return@mapNotNull null
            o.str("name")
        } ?: emptyList()
        return GitHubIssue(
            number = number,
            title = obj.str("title").orEmpty(),
            state = obj.str("state").orEmpty(),
            htmlUrl = obj.str("html_url").orEmpty(),
            userLogin = obj.obj("user")?.str("login"),
            body = obj.str("body"),
            labels = labels
        )
    }

    private fun parsePullRequest(obj: JsonObject): GitHubPullRequest? {
        val number = obj.int("number") ?: return null
        return GitHubPullRequest(
            number = number,
            title = obj.str("title").orEmpty(),
            state = obj.str("state").orEmpty(),
            htmlUrl = obj.str("html_url").orEmpty(),
            userLogin = obj.obj("user")?.str("login"),
            headRef = obj.obj("head")?.str("ref"),
            baseRef = obj.obj("base")?.str("ref"),
            merged = obj.bool("merged") ?: false,
            draft = obj.bool("draft") ?: false
        )
    }

    private fun parseWorkflowRun(obj: JsonObject): GitHubWorkflowRun? {
        return GitHubWorkflowRun(
            id = obj.long("id") ?: return null,
            name = obj.str("name").orEmpty(),
            status = obj.str("status").orEmpty(),
            conclusion = obj.str("conclusion"),
            htmlUrl = obj.str("html_url").orEmpty(),
            headBranch = obj.str("head_branch"),
            event = obj.str("event")
        )
    }

    private fun parseRelease(obj: JsonObject): GitHubRelease? {
        return GitHubRelease(
            id = obj.long("id") ?: return null,
            tagName = obj.str("tag_name").orEmpty(),
            name = obj.str("name"),
            htmlUrl = obj.str("html_url").orEmpty(),
            draft = obj.bool("draft") ?: false,
            prerelease = obj.bool("prerelease") ?: false,
            authorLogin = obj.obj("author")?.str("login")
        )
    }

    private fun parseContentItem(obj: JsonObject): GitHubContentItem? {
        val name = obj.str("name") ?: return null
        val path = obj.str("path") ?: return null
        val type = obj.str("type") ?: return null
        return GitHubContentItem(
            name = name,
            path = path,
            type = type,
            sha = obj.str("sha"),
            size = obj.long("size"),
            htmlUrl = obj.str("html_url"),
            downloadUrl = obj.str("download_url"),
            contentBase64 = obj.str("content")?.replace("\n", "")?.replace("\r", ""),
            encoding = obj.str("encoding")
        )
    }

    /**
     * Parses JSON without letting parser exceptions carrying response text escape
     * into logs or UI. Authenticated responses can contain a freshly issued token.
     */
    private fun parseObject(text: String, description: String): JsonObject {
        return try {
            gson.fromJson(text, JsonObject::class.java)
                ?: throw GitHubApiException("GitHub returned an invalid $description response.")
        } catch (e: GitHubApiException) {
            throw e
        } catch (_: Exception) {
            throw GitHubApiException("GitHub returned an invalid $description response.")
        }
    }

    private fun parseArray(text: String, description: String): JsonArray {
        return try {
            gson.fromJson(text, JsonArray::class.java)
                ?: throw GitHubApiException("GitHub returned an invalid $description response.")
        } catch (e: GitHubApiException) {
            throw e
        } catch (_: Exception) {
            throw GitHubApiException("GitHub returned an invalid $description response.")
        }
    }

    private fun mapApiError(code: Int): String {
        // Never include response bodies, request headers, or tokens in user-visible errors.
        return when (code) {
            401 -> "GitHub authentication failed. Please reconnect."
            403 -> "GitHub access denied or rate-limited. Check permissions and try again."
            404 -> "GitHub resource not found or not accessible."
            else -> "GitHub API error ($code). Please try again."
        }
    }

    private fun enc(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun JsonObject.str(name: String): String? {
        val el = get(name) ?: return null
        if (el.isJsonNull) return null
        return try { el.asString } catch (_: Exception) { null }
    }

    private fun JsonObject.int(name: String): Int? {
        val el = get(name) ?: return null
        if (el.isJsonNull) return null
        return try { el.asInt } catch (_: Exception) { null }
    }

    private fun JsonObject.long(name: String): Long? {
        val el = get(name) ?: return null
        if (el.isJsonNull) return null
        return try { el.asLong } catch (_: Exception) { null }
    }

    private fun JsonObject.bool(name: String): Boolean? {
        val el = get(name) ?: return null
        if (el.isJsonNull) return null
        return try { el.asBoolean } catch (_: Exception) { null }
    }

    private fun JsonObject.obj(name: String): JsonObject? {
        val el = get(name) ?: return null
        if (!el.isJsonObject) return null
        return el.asJsonObject
    }
}
