package com.jarvis.assistant.plugin.github

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.plugin.runtime.PluginActionResult
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive

/**
 * Non-secret GitHub plugin state storage (client ID, cached profile, pending device codes).
 * Access tokens live only in [TokenStore].
 */
interface GitHubLocalStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun getLong(key: String): Long
    fun putLong(key: String, value: Long)
    fun getInt(key: String): Int
    fun putInt(key: String, value: Int)
    fun remove(key: String)
}

class SharedPrefsGitHubLocalStore(
    context: Context,
    prefsName: String
) : GitHubLocalStore {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun getString(key: String): String? = prefs.getString(key, null)

    override fun putString(key: String, value: String) {
        prefs.edit().putString(key, value).apply()
    }

    override fun getLong(key: String): Long = prefs.getLong(key, 0L)

    override fun putLong(key: String, value: Long) {
        prefs.edit().putLong(key, value).apply()
    }

    override fun getInt(key: String): Int = prefs.getInt(key, 0)

    override fun putInt(key: String, value: Int) {
        prefs.edit().putInt(key, value).apply()
    }

    override fun remove(key: String) {
        prefs.edit().remove(key).apply()
    }
}

class InMemoryGitHubLocalStore : GitHubLocalStore {
    private val values = mutableMapOf<String, Any>()

    override fun getString(key: String): String? = values[key] as? String

    override fun putString(key: String, value: String) {
        values[key] = value
    }

    override fun getLong(key: String): Long = (values[key] as? Long) ?: 0L

    override fun putLong(key: String, value: Long) {
        values[key] = value
    }

    override fun getInt(key: String): Int = (values[key] as? Int) ?: 0

    override fun putInt(key: String, value: Int) {
        values[key] = value
    }

    override fun remove(key: String) {
        values.remove(key)
    }
}

/**
 * GitHub plugin auth/connection manager.
 *
 * Uses GitHub OAuth Device Authorization Flow (real OAuth, public client, no client secret).
 * Access tokens are stored in encrypted storage and never logged or exposed to UI/router data.
 */
class GitHubAuthManager internal constructor(
    private val pluginManager: PluginManager,
    private val tokenStore: TokenStore,
    private val api: GitHubApiClient,
    private val localStore: GitHubLocalStore,
    private val configuredClientId: String,
    private val now: () -> Long,
    private val delayFn: suspend (Long) -> Unit,
    private val logger: (String) -> Unit
) {
    private val authorizationLock = Any()
    private var nextAuthorizationId = 0L
    private var activeAuthorizationId = 0L
    private var authorizationCommitted = false

    constructor(
        context: Context,
        pluginManager: PluginManager,
        tokenStore: TokenStore = SecureTokenStore(context),
        api: GitHubApiClient = GitHubApiClient(),
        prefsName: String = "jarvis_github_plugin"
    ) : this(
        pluginManager = pluginManager,
        tokenStore = tokenStore,
        api = api,
        localStore = SharedPrefsGitHubLocalStore(context, prefsName),
        configuredClientId = BuildConfig.GITHUB_OAUTH_CLIENT_ID,
        now = { System.currentTimeMillis() },
        delayFn = { ms -> delay(ms) },
        logger = { message -> Log.w(TAG, message) }
    )

    companion object {
        const val PLUGIN_ID = "github"
        private const val TAG = "GitHubPlugin"
        private const val KEY_ACCESS_TOKEN = "github_access_token"
        private const val KEY_TOKEN_TYPE = "github_token_type"
        private const val KEY_SCOPE = "github_scope"
        private const val KEY_USER_LOGIN = "github_user_login"
        private const val KEY_USER_NAME = "github_user_name"
        private const val KEY_CLIENT_ID = "client_id"
        private const val KEY_SCOPE_OVERRIDE = "scope"
        private const val KEY_PENDING_DEVICE_CODE = "pending_device_code"
        private const val KEY_PENDING_EXPIRES_AT = "pending_device_expires_at"
        private const val KEY_PENDING_INTERVAL = "pending_interval"

        // Least-privilege default for read-only profile + public repo/issue/commit/branch metadata.
        // No write scopes.
        const val DEFAULT_SCOPE = "read:user public_repo"
    }

    fun hasToken(): Boolean = !tokenStore.getString(KEY_ACCESS_TOKEN).isNullOrBlank()

    fun getStoredUserLogin(): String? = localStore.getString(KEY_USER_LOGIN)

    fun getStoredUserName(): String? = localStore.getString(KEY_USER_NAME)

    fun getManualClientId(): String = localStore.getString(KEY_CLIENT_ID).orEmpty().trim()

    fun hasConfiguredClientId(): Boolean = GitHubClientIdValidator.isValid(configuredClientId)

    fun saveClientId(clientId: String): Boolean {
        val normalized = GitHubClientIdValidator.normalize(clientId)
        if (!GitHubClientIdValidator.isValid(normalized)) return false
        localStore.putString(KEY_CLIENT_ID, normalized)
        return true
    }

    fun clearManualClientId() {
        localStore.remove(KEY_CLIENT_ID)
    }

    /** Active client ID: app-configured public ID first, manual Advanced ID only when absent. */
    fun getClientId(): String {
        val configured = GitHubClientIdValidator.normalize(configuredClientId)
        return if (GitHubClientIdValidator.isValid(configured)) configured else getManualClientId()
    }

    fun getScope(): String = localStore.getString(KEY_SCOPE_OVERRIDE)?.ifBlank { DEFAULT_SCOPE } ?: DEFAULT_SCOPE

    fun saveScope(scope: String) {
        localStore.putString(KEY_SCOPE_OVERRIDE, scope.trim())
    }

    fun hasPendingAuthorization(): Boolean = !localStore.getString(KEY_PENDING_DEVICE_CODE).isNullOrBlank()

    fun currentAuthState(): GitHubAuthState {
        val token = tokenStore.getString(KEY_ACCESS_TOKEN)
        if (token.isNullOrBlank()) return GitHubAuthState.Disconnected
        val login = getStoredUserLogin()
        return if (!login.isNullOrBlank()) {
            GitHubAuthState.Connected(GitHubUser(login = login, name = getStoredUserName(), avatarUrl = null, htmlUrl = "https://github.com/$login"))
        } else {
            GitHubAuthState.Checking
        }
    }

    /**
     * Starts device-flow auth. Returns device code info for UI display.
     * Never simulates success; caller must poll.
     */
    fun startDeviceAuth(): Result<GitHubDeviceCode> {
        val clientId = getClientId()
        val validationError = GitHubClientIdValidator.validationError(clientId)
        if (validationError != null) {
            return Result.failure(IllegalArgumentException(validationError))
        }
        return try {
            val code = api.requestDeviceCode(clientId = clientId, scope = getScope())
            synchronized(authorizationLock) {
                nextAuthorizationId += 1
                activeAuthorizationId = nextAuthorizationId
                authorizationCommitted = false
                localStore.putString(KEY_PENDING_DEVICE_CODE, code.deviceCode)
                localStore.putLong(KEY_PENDING_EXPIRES_AT, now() + (code.expiresInSeconds.toLong() * 1000L))
                localStore.putInt(KEY_PENDING_INTERVAL, code.intervalSeconds)
            }
            Result.success(code)
        } catch (e: GitHubApiException) {
            logger("Device auth start failed: ${e.javaClass.simpleName}")
            invalidateAuthorization()
            Result.failure(e)
        } catch (e: Exception) {
            logger("Device auth start failed: ${e.javaClass.simpleName}")
            invalidateAuthorization()
            Result.failure(
                IllegalStateException("GitHub sign-in could not start. Please check your connection and try again.")
            )
        }
    }

    /**
     * Polls GitHub until authorized, denied, expired, cancelled, or timed out.
     * On success, verifies the token with GET /user before storing it and marking connected.
     */
    suspend fun pollForAuthorization(
        deviceCode: GitHubDeviceCode,
        onPending: () -> Unit = {}
    ): Result<GitHubUser> {
        val clientId = getClientId()
        val validationError = GitHubClientIdValidator.validationError(clientId)
        if (validationError != null) {
            invalidateAuthorization()
            return Result.failure(IllegalArgumentException(validationError))
        }
        val authorizationId = synchronized(authorizationLock) { activeAuthorizationId }
        if (authorizationId == 0L) {
            return Result.failure(IllegalStateException("No GitHub authorization is pending."))
        }
        val deadline = now() + (deviceCode.expiresInSeconds.toLong() * 1000L)
        var intervalMs = (deviceCode.intervalSeconds.coerceAtLeast(5) * 1000L)

        while (now() < deadline) {
            if (!isAuthorizationActive(authorizationId)) {
                return Result.failure(IllegalStateException("GitHub authorization is no longer active."))
            }
            onPending()
            try {
                delayFn(intervalMs)
            } catch (e: CancellationException) {
                invalidateAuthorizationIfCurrent(authorizationId)
                throw e
            }
            if (!isAuthorizationActive(authorizationId)) {
                return Result.failure(IllegalStateException("GitHub authorization is no longer active."))
            }
            try {
                val token = api.pollDeviceToken(clientId = clientId, deviceCode = deviceCode.deviceCode)
                currentCoroutineContext().ensureActive()
                if (token == null) {
                    // authorization_pending / slow_down: back off slightly and keep polling.
                    intervalMs = (intervalMs + 1000L).coerceAtMost(15000L)
                    continue
                }

                // Verify before persisting the token: no connected state without GET /user success.
                val user = api.getAuthenticatedUser(token.accessToken)
                currentCoroutineContext().ensureActive()
                val result = commitAuthorizationIfActive(authorizationId, token, user)
                    ?: return Result.failure(IllegalStateException("GitHub authorization is no longer active."))
                if (result is PluginActionResult.Error) {
                    return Result.failure(IllegalStateException(result.message))
                }
                return Result.success(user)
            } catch (e: CancellationException) {
                invalidateAuthorizationIfCurrent(authorizationId)
                throw e
            } catch (e: GitHubApiException) {
                val msg = e.message ?: "GitHub authorization failed."
                if (invalidateAuthorizationIfCurrent(authorizationId)) {
                    clearLocalAuth()
                    pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = msg)
                }
                return Result.failure(e)
            } catch (e: Exception) {
                val msg = if (e is TokenStorageUnavailableException) {
                    e.message ?: "Encrypted token storage is unavailable."
                } else {
                    logger("Authorization failed: ${e.javaClass.simpleName}")
                    "GitHub authorization failed. Please try again."
                }
                if (invalidateAuthorizationIfCurrent(authorizationId)) {
                    clearLocalAuth()
                    pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = msg)
                }
                return Result.failure(if (e is TokenStorageUnavailableException) e else IllegalStateException(msg))
            }
        }

        if (!invalidateAuthorizationIfCurrent(authorizationId)) {
            return Result.failure(IllegalStateException("GitHub authorization is no longer active."))
        }
        val timeoutMessage = "GitHub authorization timed out. Please try again."
        pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = timeoutMessage)
        return Result.failure(IllegalStateException(timeoutMessage))
    }

    /**
     * Cancels a pending device authorization, clears its pending code state, and
     * discards a token if it was committed in a race with cancellation.
     */
    fun cancelAuthorization() {
        synchronized(authorizationLock) {
            activeAuthorizationId = 0L
            clearPending()
            if (authorizationCommitted) {
                authorizationCommitted = false
                clearLocalAuth()
                pluginManager.disconnect(PLUGIN_ID)
            } else {
                authorizationCommitted = false
            }
        }
    }

    fun disconnect() {
        val token = tokenStore.getString(KEY_ACCESS_TOKEN)
        if (!token.isNullOrBlank()) {
            try {
                api.revokeTokenBestEffort(token)
            } catch (_: Exception) {
                // Best effort only; local token deletion is the source of truth.
            }
        }
        synchronized(authorizationLock) {
            activeAuthorizationId = 0L
            authorizationCommitted = false
            clearLocalAuth()
            clearPending()
        }
        pluginManager.disconnect(PLUGIN_ID)
    }

    fun getAccessTokenOrNull(): String? = tokenStore.getString(KEY_ACCESS_TOKEN)

    fun requireAccessToken(): String {
        return getAccessTokenOrNull() ?: throw IllegalStateException("GitHub is not connected.")
    }

    fun fetchProfile(): Result<GitHubUser> {
        return withAuthenticatedToken { token ->
            val user = api.getAuthenticatedUser(token)
            localStore.putString(KEY_USER_LOGIN, user.login)
            localStore.putString(KEY_USER_NAME, user.name ?: user.login)
            val result = pluginManager.applyConnectionResult(PLUGIN_ID, connected = true, accountLabel = user.login)
            if (result is PluginActionResult.Error) {
                throw IllegalStateException(result.message)
            }
            user
        }
    }

    fun listRepos(): Result<List<GitHubRepo>> =
        withAuthenticatedToken { token -> api.listRepositories(token) }

    fun listBranches(owner: String, repo: String): Result<List<GitHubBranch>> =
        withAuthenticatedToken { token -> api.listBranches(token, owner, repo) }

    fun listCommits(owner: String, repo: String): Result<List<GitHubCommit>> =
        withAuthenticatedToken { token -> api.listCommits(token, owner, repo) }

    fun listIssues(owner: String, repo: String): Result<List<GitHubIssue>> =
        withAuthenticatedToken { token -> api.listIssues(token, owner, repo) }

    fun getRepository(owner: String, repo: String): Result<com.jarvis.assistant.plugin.github.GitHubRepoDetails> =
        withAuthenticatedToken { token -> api.getRepository(token, owner, repo) }
    fun searchRepositories(query: String): Result<List<GitHubRepo>> =
        withAuthenticatedToken { token -> api.searchRepositories(token, query) }
    fun createRepository(name: String, description: String?, privateRepo: Boolean): Result<GitHubRepo> =
        withAuthenticatedToken { token -> api.createRepository(token, name, description, privateRepo) }
    fun listContents(owner: String, repo: String, path: String = "", ref: String? = null): Result<List<com.jarvis.assistant.plugin.github.GitHubContentItem>> =
        withAuthenticatedToken { token -> api.listRepoContents(token, owner, repo, path, ref) }
    fun getFile(owner: String, repo: String, path: String, ref: String? = null): Result<com.jarvis.assistant.plugin.github.GitHubContentItem> =
        withAuthenticatedToken { token -> api.getFileContent(token, owner, repo, path, ref) }
    fun putFile(owner: String, repo: String, path: String, message: String, contentBase64: String, branch: String?, sha: String?): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> =
        withAuthenticatedToken { token -> api.createOrUpdateFile(token, owner, repo, path, message, contentBase64, branch, sha) }
    fun createIssue(owner: String, repo: String, title: String, body: String?): Result<GitHubIssue> =
        withAuthenticatedToken { token -> api.createIssue(token, owner, repo, title, body) }
    fun commentIssue(owner: String, repo: String, issueNumber: Int, body: String): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> =
        withAuthenticatedToken { token -> api.commentIssue(token, owner, repo, issueNumber, body) }
    fun updateIssue(owner: String, repo: String, issueNumber: Int, title: String?, body: String?, state: String?): Result<GitHubIssue> =
        withAuthenticatedToken { token -> api.updateIssue(token, owner, repo, issueNumber, title, body, state) }
    fun listPullRequests(owner: String, repo: String, state: String = "open"): Result<List<com.jarvis.assistant.plugin.github.GitHubPullRequest>> =
        withAuthenticatedToken { token -> api.listPullRequests(token, owner, repo, state) }
    fun getPullRequest(owner: String, repo: String, number: Int): Result<com.jarvis.assistant.plugin.github.GitHubPullRequest> =
        withAuthenticatedToken { token -> api.getPullRequest(token, owner, repo, number) }
    fun createPullRequest(owner: String, repo: String, title: String, head: String, base: String, body: String?, draft: Boolean = false): Result<com.jarvis.assistant.plugin.github.GitHubPullRequest> =
        withAuthenticatedToken { token -> api.createPullRequest(token, owner, repo, title, head, base, body, draft) }
    fun commentPullRequest(owner: String, repo: String, number: Int, body: String): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> =
        withAuthenticatedToken { token -> api.commentPullRequest(token, owner, repo, number, body) }
    fun mergePullRequest(owner: String, repo: String, number: Int, method: String = "merge"): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> =
        withAuthenticatedToken { token -> api.mergePullRequest(token, owner, repo, number, method) }
    fun listWorkflows(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubWorkflow>> =
        withAuthenticatedToken { token -> api.listWorkflows(token, owner, repo) }
    fun listWorkflowRuns(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubWorkflowRun>> =
        withAuthenticatedToken { token -> api.listWorkflowRuns(token, owner, repo) }
    fun rerunWorkflow(owner: String, repo: String, runId: Long): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> =
        withAuthenticatedToken { token -> api.rerunWorkflowRun(token, owner, repo, runId) }
    fun cancelWorkflow(owner: String, repo: String, runId: Long): Result<com.jarvis.assistant.plugin.github.GitHubActionResult> =
        withAuthenticatedToken { token -> api.cancelWorkflowRun(token, owner, repo, runId) }
    fun listReleases(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubRelease>> =
        withAuthenticatedToken { token -> api.listReleases(token, owner, repo) }
    fun createRelease(owner: String, repo: String, tagName: String, name: String?, body: String?, draft: Boolean, prerelease: Boolean): Result<com.jarvis.assistant.plugin.github.GitHubRelease> =
        withAuthenticatedToken { token -> api.createRelease(token, owner, repo, tagName, name, body, draft, prerelease) }
    fun listNotifications(): Result<List<com.jarvis.assistant.plugin.github.GitHubNotification>> =
        withAuthenticatedToken { token -> api.listNotifications(token) }
    fun listStarred(): Result<List<GitHubRepo>> =
        withAuthenticatedToken { token -> api.listStarredRepositories(token) }
    fun listOrgs(): Result<List<com.jarvis.assistant.plugin.github.GitHubOrg>> =
        withAuthenticatedToken { token -> api.listOrganizations(token) }
    fun listDependabotAlerts(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubSecurityAlert>> =
        withAuthenticatedToken { token -> api.listDependabotAlerts(token, owner, repo) }
    fun listCodeScanningAlerts(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubSecurityAlert>> =
        withAuthenticatedToken { token -> api.listCodeScanningAlerts(token, owner, repo) }
    fun listSecretScanningAlerts(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubSecurityAlert>> =
        withAuthenticatedToken { token -> api.listSecretScanningAlerts(token, owner, repo) }
    fun rateLimit(): Result<Map<String, Any?>> =
        withAuthenticatedToken { token -> api.getRateLimitStatus(token) }

    private inline fun <T> withAuthenticatedToken(block: (String) -> T): Result<T> {
        val token = tokenStore.getString(KEY_ACCESS_TOKEN)
        if (token.isNullOrBlank()) {
            return Result.failure(IllegalStateException("GitHub is not connected."))
        }
        return try {
            Result.success(block(token))
        } catch (e: GitHubApiException) {
            if (e.code == 401) {
                handleUnauthorized()
            }
            Result.failure(e)
        } catch (e: Exception) {
            logger("GitHub request failed: ${e.javaClass.simpleName}")
            Result.failure(IllegalStateException("GitHub request failed. Please try again."))
        }
    }

    internal fun clearAuthenticationAfterUnauthorized() {
        synchronized(authorizationLock) {
            activeAuthorizationId = 0L
            authorizationCommitted = false
            clearLocalAuth()
            clearPending()
        }
        pluginManager.applyConnectionResult(
            PLUGIN_ID,
            connected = false,
            error = "GitHub authentication expired. Please reconnect."
        )
    }

    private fun handleUnauthorized() {
        clearAuthenticationAfterUnauthorized()
    }

    private fun commitAuthorizationIfActive(
        authorizationId: Long,
        token: GitHubToken,
        user: GitHubUser
    ): PluginActionResult? {
        return synchronized(authorizationLock) {
            if (activeAuthorizationId != authorizationId) {
                return@synchronized null
            }
            tokenStore.putString(KEY_ACCESS_TOKEN, token.accessToken)
            tokenStore.putString(KEY_TOKEN_TYPE, token.tokenType)
            tokenStore.putString(KEY_SCOPE, token.scope)
            localStore.putString(KEY_USER_LOGIN, user.login)
            localStore.putString(KEY_USER_NAME, user.name ?: user.login)
            clearPending()
            activeAuthorizationId = 0L
            val result = pluginManager.applyConnectionResult(
                pluginId = PLUGIN_ID,
                connected = true,
                accountLabel = user.login
            )
            authorizationCommitted = result !is PluginActionResult.Error
            if (result is PluginActionResult.Error) {
                clearLocalAuth()
            }
            result
        }
    }

    private fun isAuthorizationActive(authorizationId: Long): Boolean =
        synchronized(authorizationLock) { activeAuthorizationId == authorizationId }

    private fun invalidateAuthorizationIfCurrent(authorizationId: Long): Boolean {
        return synchronized(authorizationLock) {
            if (activeAuthorizationId != authorizationId) {
                return@synchronized false
            }
            activeAuthorizationId = 0L
            authorizationCommitted = false
            clearPending()
            true
        }
    }

    private fun invalidateAuthorization() {
        synchronized(authorizationLock) {
            activeAuthorizationId = 0L
            authorizationCommitted = false
            clearPending()
        }
    }

    private fun clearLocalAuth() {
        tokenStore.remove(KEY_ACCESS_TOKEN)
        tokenStore.remove(KEY_TOKEN_TYPE)
        tokenStore.remove(KEY_SCOPE)
        localStore.remove(KEY_USER_LOGIN)
        localStore.remove(KEY_USER_NAME)
    }

    private fun clearPending() {
        localStore.remove(KEY_PENDING_DEVICE_CODE)
        localStore.remove(KEY_PENDING_EXPIRES_AT)
        localStore.remove(KEY_PENDING_INTERVAL)
    }
}
