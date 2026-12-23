package com.jarvis.assistant.plugin.gmail

import android.content.Context
import android.util.Log
import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import com.jarvis.assistant.plugin.github.SecureTokenStore
import com.jarvis.assistant.plugin.github.TokenStore
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.delay

/**
 * Gmail plugin auth/connection manager (Phase 2B).
 *
 * Uses Google OAuth 2.0 Device Authorization Flow (real OAuth, public client).
 * Client ID is user-provided (not hardcoded). No client secret is stored.
 * Tokens are stored encrypted and never logged.
 */
class GmailAuthManager(
    private val context: Context,
    private val pluginManager: PluginManager,
    private val tokenStore: TokenStore = SecureTokenStore(context, "jarvis_gmail_tokens"),
    private val api: GoogleGmailApiClient = GoogleGmailApiClient(),
    private val prefsName: String = "jarvis_gmail_plugin"
) {
    companion object {
        const val PLUGIN_ID = "gmail"
        private const val TAG = "GmailPlugin"
        private const val KEY_ACCESS_TOKEN = "gmail_access_token"
        private const val KEY_REFRESH_TOKEN = "gmail_refresh_token"
        private const val KEY_TOKEN_TYPE = "gmail_token_type"
        private const val KEY_SCOPE = "gmail_scope"
        private const val KEY_EXPIRES_AT = "gmail_expires_at"
        private const val KEY_EMAIL = "gmail_email"
        private const val KEY_NAME = "gmail_name"

        // Least-privilege scope set.
        // https://www.googleapis.com/auth/gmail.modify is the minimum sufficient Gmail scope:
        // it covers read (messages.get/list, threads.list), compose/send/reply/forward
        // (messages.send, drafts.create/update/send) and label management
        // (messages.modify, used for setRead/archive/moveToInbox).
        const val DEFAULT_SCOPE =
            "openid email profile https://www.googleapis.com/auth/gmail.modify"
        private val REQUIRED_SCOPES = setOf(
            "openid",
            "email",
            "profile",
            "https://www.googleapis.com/auth/gmail.modify"
        )

        fun hasRequiredScopes(granted: String?): Boolean {
            if (granted.isNullOrBlank()) return false
            val grantedSet = granted.split(Regex("\\s+")).toSet()
            return REQUIRED_SCOPES.all { it in grantedSet }
        }
    }

    private val prefs = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    fun hasToken(): Boolean {
        val access = tokenStore.getString(KEY_ACCESS_TOKEN)
        if (access.isNullOrBlank()) return false
        if (tokenStore.getString(KEY_REFRESH_TOKEN).isNullOrBlank()) return false
        // Never assume an old token has the required scopes; tokens granted
        // without them are treated as not connected so the user can reconnect.
        return hasRequiredScopes(tokenStore.getString(KEY_SCOPE))
    }

    fun getStoredEmail(): String? = prefs.getString(KEY_EMAIL, null)
    fun getStoredName(): String? = prefs.getString(KEY_NAME, null)

    fun getClientId(): String = prefs.getString("client_id", "").orEmpty().trim()
    fun saveClientId(clientId: String) { prefs.edit().putString("client_id", clientId.trim()).apply() }

    fun getScope(): String = prefs.getString("scope", DEFAULT_SCOPE)?.ifBlank { DEFAULT_SCOPE } ?: DEFAULT_SCOPE

    fun startDeviceAuth(): Result<GoogleDeviceCode> {
        val clientId = getClientId()
        if (clientId.isBlank()) {
            return Result.failure(IllegalArgumentException("Google OAuth Client ID is required. Enter your Google OAuth client ID (TV/Limited-input or installed app public client) first."))
        }
        return try {
            val code = api.requestDeviceCode(clientId = clientId, scope = getScope())
            Result.success(code)
        } catch (e: Exception) {
            Log.w(TAG, "Device auth start failed: ${e.message}")
            Result.failure(e)
        }
    }

    suspend fun pollForAuthorization(
        deviceCode: GoogleDeviceCode,
        onPending: () -> Unit = {}
    ): Result<GoogleUserInfo> {
        val clientId = getClientId()
        if (clientId.isBlank()) return Result.failure(IllegalArgumentException("Missing Google Client ID."))
        val deadline = System.currentTimeMillis() + (deviceCode.expiresInSeconds * 1000L)
        var intervalMs = (deviceCode.intervalSeconds.coerceAtLeast(5) * 1000L)
        while (System.currentTimeMillis() < deadline) {
            onPending()
            delay(intervalMs)
            try {
                val token = api.pollDeviceToken(clientId = clientId, deviceCode = deviceCode.deviceCode)
                if (token == null) {
                    intervalMs = (intervalMs + 1000L).coerceAtMost(15000L)
                    continue
                }
                persistToken(token)
                val user = api.getUserInfo(token.accessToken)
                prefs.edit().putString(KEY_EMAIL, user.email).putString(KEY_NAME, user.name ?: user.email).apply()
                pluginManager.applyConnectionResult(PLUGIN_ID, connected = true, accountLabel = user.email)
                return Result.success(user)
            } catch (e: GmailApiException) {
                val msg = e.message.orEmpty()
                if (msg.contains("slow_down", ignoreCase = true)) {
                    intervalMs += 5000L
                    continue
                }
                clearLocalAuth()
                pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = msg)
                return Result.failure(e)
            } catch (e: Exception) {
                clearLocalAuth()
                pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = e.message)
                return Result.failure(e)
            }
        }
        return Result.failure(IllegalStateException("Google authorization timed out. Please try again."))
    }

    fun disconnect() {
        revokeStoredAuthorization()
        clearLocalAuth()
        pluginManager.disconnect(PLUGIN_ID)
    }

    private fun revokeStoredAuthorization() {
        val refresh = tokenStore.getString(KEY_REFRESH_TOKEN)
        val access = tokenStore.getString(KEY_ACCESS_TOKEN)
        val clientId = getClientId()
        if (refresh.isNullOrBlank() && access.isNullOrBlank()) return
        val token = refresh ?: access
        if (token.isNullOrBlank()) return
        try {
            api.revokeAccessToken(clientId.ifBlank { null }, token)
        } catch (_: Exception) {
            // Revocation is best-effort; local tokens are removed regardless.
        }
    }

    fun getValidAccessToken(): String {
        val token = tokenStore.getString(KEY_ACCESS_TOKEN)
        val expiresAt = prefs.getLong(KEY_EXPIRES_AT, 0L)
        val now = System.currentTimeMillis()
        if (!token.isNullOrBlank() && expiresAt > now + 30_000L) {
            ensureScopePermissions()
            return token
        }
        val refresh = tokenStore.getString(KEY_REFRESH_TOKEN)
        if (refresh.isNullOrBlank()) {
            clearLocalAuth()
            pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = "Gmail session expired. Please reconnect.")
            throw GmailApiException("Gmail session expired. Please reconnect.", 401)
        }
        val clientId = getClientId()
        if (clientId.isBlank()) {
            throw GmailApiException("Missing Google Client ID for token refresh.", 401)
        }
        val refreshed = api.refreshAccessToken(clientId, refresh)
        persistToken(refreshed)
        ensureScopePermissions()
        return refreshed.accessToken
    }

    private fun ensureScopePermissions() {
        val scope = tokenStore.getString(KEY_SCOPE)
        if (!hasRequiredScopes(scope)) {
            clearLocalAuth()
            pluginManager.applyConnectionResult(
                PLUGIN_ID,
                connected = false,
                error = "Gmail session was granted insufficient permissions. Please reconnect."
            )
            throw GmailApiException(
                "Gmail session was granted insufficient permissions. Please reconnect.",
                401
            )
        }
    }

    fun fetchProfile(): Result<GoogleUserInfo> {
        return try {
            val user = api.getUserInfo(getValidAccessToken())
            prefs.edit().putString(KEY_EMAIL, user.email).putString(KEY_NAME, user.name ?: user.email).apply()
            pluginManager.applyConnectionResult(PLUGIN_ID, connected = true, accountLabel = user.email)
            Result.success(user)
        } catch (e: Exception) {
            Log.w(TAG, "Profile fetch failed: ${e.message}")
            if (e is GmailApiException && e.code == 401) {
                clearLocalAuth()
                pluginManager.applyConnectionResult(PLUGIN_ID, connected = false, error = "Gmail authentication expired.")
            }
            Result.failure(e)
        }
    }

    fun listInbox(maxResults: Int = 10): Result<List<GmailMessageSummary>> = runCatching {
        api.listMessages(getValidAccessToken(), query = "in:inbox", maxResults = maxResults)
    }

    fun listThreads(query: String? = null, maxResults: Int = 10): Result<List<GmailThreadSummary>> = runCatching {
        api.listThreads(getValidAccessToken(), query = query, maxResults = maxResults)
    }

    fun search(query: String, maxResults: Int = 10): Result<List<GmailMessageSummary>> = runCatching {
        api.listMessages(getValidAccessToken(), query = query, maxResults = maxResults)
    }

    fun listUnread(maxResults: Int = 10): Result<List<GmailMessageSummary>> = runCatching {
        api.listMessages(getValidAccessToken(), query = "is:unread", maxResults = maxResults)
    }

    fun setRead(messageId: String, read: Boolean): Result<Unit> = runCatching {
        api.setRead(getValidAccessToken(), messageId, read)
        Unit
    }

    fun archive(messageId: String): Result<Unit> = runCatching {
        api.archive(getValidAccessToken(), messageId)
        Unit
    }

    fun moveToInbox(messageId: String): Result<Unit> = runCatching {
        api.moveToInbox(getValidAccessToken(), messageId)
        Unit
    }

    fun reply(messageId: String, to: String, subject: String? = null, body: String? = null): Result<GmailMessageDetail> = runCatching {
        api.replyTo(getValidAccessToken(), messageId, to, subject, body)
    }

    fun forward(messageId: String, to: String, subject: String? = null, body: String? = null): Result<GmailMessageDetail> = runCatching {
        api.forward(getValidAccessToken(), messageId, to, subject, body)
    }

    fun getMessage(messageId: String): Result<GmailMessageDetail> = runCatching {
        api.getMessage(getValidAccessToken(), messageId)
    }

    fun createDraft(
        to: String,
        subject: String,
        body: String,
        threadId: String? = null,
        inReplyTo: String? = null,
        references: String? = null
    ): Result<GmailDraft> = runCatching {
        api.createDraft(getValidAccessToken(), to, subject, body, threadId, inReplyTo, references)
    }

    fun updateDraft(
        draftId: String,
        to: String,
        subject: String,
        body: String,
        threadId: String? = null,
        inReplyTo: String? = null,
        references: String? = null
    ): Result<GmailDraft> = runCatching {
        api.updateDraft(getValidAccessToken(), draftId, to, subject, body, threadId, inReplyTo, references)
    }

    fun sendDraft(draftId: String): Result<GmailMessageDetail> = runCatching {
        api.sendDraft(getValidAccessToken(), draftId)
    }

    fun sendMessage(to: String, subject: String, body: String, threadId: String? = null, inReplyTo: String? = null, references: String? = null): Result<GmailMessageDetail> = runCatching {
        api.sendMessage(getValidAccessToken(), to, subject, body, threadId, inReplyTo, references)
    }

    private fun persistToken(token: GoogleToken) {
        tokenStore.putString(KEY_ACCESS_TOKEN, token.accessToken)
        if (!token.refreshToken.isNullOrBlank()) {
            tokenStore.putString(KEY_REFRESH_TOKEN, token.refreshToken)
        }
        tokenStore.putString(KEY_TOKEN_TYPE, token.tokenType)
        tokenStore.putString(KEY_SCOPE, token.scope)
        val expiresAt = System.currentTimeMillis() + (token.expiresInSeconds * 1000L)
        prefs.edit().putLong(KEY_EXPIRES_AT, expiresAt).apply()
    }

    private fun clearLocalAuth() {
        tokenStore.remove(KEY_ACCESS_TOKEN)
        tokenStore.remove(KEY_REFRESH_TOKEN)
        tokenStore.remove(KEY_TOKEN_TYPE)
        tokenStore.remove(KEY_SCOPE)
        prefs.edit()
            .remove(KEY_EXPIRES_AT)
            .remove(KEY_EMAIL)
            .remove(KEY_NAME)
            .apply()
    }
}
