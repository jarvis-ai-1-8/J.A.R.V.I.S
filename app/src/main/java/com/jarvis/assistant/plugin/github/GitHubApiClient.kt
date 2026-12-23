package com.jarvis.assistant.plugin.github

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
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
