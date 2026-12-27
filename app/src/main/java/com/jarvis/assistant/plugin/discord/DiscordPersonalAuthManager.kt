package com.jarvis.assistant.plugin.discord

import android.content.Context
import java.net.URI
import java.util.Base64

import com.google.gson.Gson
import com.google.gson.JsonObject
import com.jarvis.assistant.plugin.github.SecureTokenStore
import com.jarvis.assistant.plugin.github.TokenStore
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.TimeUnit

class DiscordAuthException(message: String, val code: Int? = null) : IOException(message)

/**
 * Discord personal-account OAuth2 Authorization Code + PKCE S256.
 *
 * Public client only: no client secret is stored or sent.
 * Tokens are stored encrypted. State and PKCE verifier are kept only in memory.
 */
class DiscordPersonalAuthManager internal constructor(
    private val tokenStore: TokenStore,
    private val localStore: DiscordLocalStore,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build(),
    private val gson: Gson = Gson(),
    private val now: () -> Long = { System.currentTimeMillis() },
    private val authorizeUrl: String = AUTHORIZE_URL,
    private val tokenUrl: String = TOKEN_URL,
    private val revokeUrl: String = REVOKE_URL,
    private val userUrl: String = USER_URL
) {
    constructor(
        context: Context,
        tokenStore: TokenStore = SecureTokenStore(context, "jarvis_discord_personal_tokens"),
        prefsName: String = "jarvis_discord_personal",
        http: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .callTimeout(30, TimeUnit.SECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .build(),
        gson: Gson = Gson(),
        now: () -> Long = { System.currentTimeMillis() },
        authorizeUrl: String = AUTHORIZE_URL,
        tokenUrl: String = TOKEN_URL,
        revokeUrl: String = REVOKE_URL,
        userUrl: String = USER_URL
    ) : this(
        tokenStore = tokenStore,
        localStore = SharedPrefsDiscordLocalStore(context, prefsName),
        http = http,
        gson = gson,
        now = now,
        authorizeUrl = authorizeUrl,
        tokenUrl = tokenUrl,
        revokeUrl = revokeUrl,
        userUrl = userUrl
    )
    companion object {
        const val PLUGIN_ID = "discord"
        const val AUTHORIZE_URL = "https://discord.com/oauth2/authorize"
        const val TOKEN_URL = "https://discord.com/api/oauth2/token"
        const val REVOKE_URL = "https://discord.com/api/oauth2/token/revoke"
        const val USER_URL = "https://discord.com/api/users/@me"
        const val REDIRECT_URI = "jarvisdiscord://oauth/callback"
        const val DEFAULT_SCOPE = "identify"
        private val ALLOWED_SCOPES = setOf("identify", "email", "guilds")

        private const val KEY_ACCESS = "discord_access_token"
        private const val KEY_REFRESH = "discord_refresh_token"
        private const val KEY_TYPE = "discord_token_type"
        private const val KEY_SCOPE = "discord_scope"
        private const val KEY_EXPIRES_AT = "discord_expires_at"
        private const val KEY_USER_ID = "discord_user_id"
        private const val KEY_USERNAME = "discord_username"
        private const val KEY_GLOBAL_NAME = "discord_global_name"
        private const val KEY_AVATAR = "discord_avatar_url"
        private const val KEY_CLIENT_ID = "discord_client_id"

        fun normalizeScopes(raw: String?): String {
            val parts = raw.orEmpty().split(Regex("\\s+")).map { it.trim().lowercase(Locale.ROOT) }
                .filter { it.isNotBlank() }
            val filtered = parts.filter { it in ALLOWED_SCOPES }.ifEmpty { listOf("identify") }
            // Always include identify (required for profile) and keep stable order.
            val set = linkedSetOf<String>()
            set.add("identify")
            filtered.forEach { set.add(it) }
            return set.joinToString(" ")
        }

        fun isRedirectUriAllowed(uri: String): Boolean = uri.trim() == REDIRECT_URI
    }


    @Volatile private var pendingState: String? = null
    @Volatile private var pendingVerifier: String? = null
    @Volatile private var pendingCreatedAtMs: Long = 0L

    fun getClientId(): String = localStore.getString(KEY_CLIENT_ID).orEmpty().trim()
    fun saveClientId(clientId: String) {
        localStore.putString(KEY_CLIENT_ID, clientId.trim())
    }

    fun configuredScope(): String = normalizeScopes(localStore.getString("scope") ?: DEFAULT_SCOPE)
    fun saveScope(scope: String) { localStore.putString("scope", normalizeScopes(scope)) }

    fun hasToken(): Boolean = !tokenStore.getString(KEY_ACCESS).isNullOrBlank()

    fun isConnected(): Boolean = hasToken() && getStoredProfile() != null

    fun getStoredProfile(): DiscordUserProfile? {
        val id = localStore.getString(KEY_USER_ID) ?: return null
        val username = localStore.getString(KEY_USERNAME) ?: return null
        return DiscordUserProfile(
            id = id,
            username = username,
            globalName = localStore.getString(KEY_GLOBAL_NAME),
            avatarUrl = localStore.getString(KEY_AVATAR)
        )
    }

    fun getGrantedScopes(): String = tokenStore.getString(KEY_SCOPE).orEmpty()

    fun getConnectionStatusText(): String {
        val p = getStoredProfile() ?: return "Not connected."
        val scopes = getGrantedScopes().ifBlank { "unknown" }
        return "Connected as ${p.displayName()} (scopes: $scopes)."
    }

    fun beginAuthorization(): Result<String> {
        val clientId = getClientId()
        if (clientId.isBlank()) return Result.failure(IllegalArgumentException("Discord application client ID is required."))
        if (!clientId.matches(Regex("^[0-9]{10,30}$"))) {
            return Result.failure(IllegalArgumentException("Discord client ID must be a numeric application ID."))
        }
        val verifier = createVerifier()
        val challenge = challengeS256(verifier)
        val state = createState()
        pendingState = state
        pendingVerifier = verifier
        pendingCreatedAtMs = now()

        val params = linkedMapOf(
            "client_id" to clientId,
            "response_type" to "code",
            "redirect_uri" to REDIRECT_URI,
            "scope" to configuredScope(),
            "state" to state,
            "code_challenge" to challenge,
            "code_challenge_method" to "S256",
            "prompt" to "consent"
        )
        val query = params.entries.joinToString("&") { (k, v) ->
            java.net.URLEncoder.encode(k, "UTF-8") + "=" + java.net.URLEncoder.encode(v, "UTF-8")
        }
        return Result.success("$authorizeUrl?$query")
    }

    fun handleRedirect(uriString: String): Result<DiscordUserProfile> {
        val uri = try { URI(uriString) } catch (_: Exception) { return Result.failure(IllegalStateException("Invalid redirect URI.")) }
        val params = parseQuery(uri.rawQuery)
        val state = params["state"].orEmpty()
        val code = params["code"]
        val error = params["error"]

        val expectedState = pendingState
        val verifier = pendingVerifier
        val createdAt = pendingCreatedAtMs

        // Clear pending state immediately (single-use).
        pendingState = null
        pendingVerifier = null
        pendingCreatedAtMs = 0L

        if (expectedState.isNullOrBlank() || verifier.isNullOrBlank()) {
            return Result.failure(IllegalStateException("No Discord sign-in was in progress."))
        }
        if (createdAt > 0 && now() - createdAt > 10 * 60 * 1000L) {
            return Result.failure(IllegalStateException("Discord sign-in expired. Please try again."))
        }
        if (state.isBlank() || !constantTimeEquals(state, expectedState)) {
            return Result.failure(IllegalStateException("Discord sign-in state mismatch. Please try again."))
        }
        if (!error.isNullOrBlank()) {
            val msg = when (error.lowercase(Locale.ROOT)) {
                "access_denied" -> "Discord authorization was denied."
                else -> "Discord authorization failed."
            }
            return Result.failure(IllegalStateException(msg))
        }
        if (code.isNullOrBlank()) {
            return Result.failure(IllegalStateException("Discord authorization did not return a code."))
        }

        return try {
            val token = exchangeCode(code, verifier)
            persistToken(token)
            val profile = fetchProfile(token.accessToken)
            persistProfile(profile)
            Result.success(profile)
        } catch (e: Exception) {
            clearLocalAuth()
            Result.failure(IllegalStateException(safeMessage(e, "Discord sign-in failed.")))
        }
    }

    fun refreshIfNeeded(): Result<DiscordOAuthToken> {
        val token = readToken() ?: return Result.failure(IllegalStateException("Discord is not connected."))
        if (token.expiresAtMs > now() + 30_000L) return Result.success(token)
        val refresh = token.refreshToken
        if (refresh.isNullOrBlank()) {
            clearLocalAuth()
            return Result.failure(IllegalStateException("Discord session expired. Please reconnect."))
        }
        return try {
            val refreshed = refreshToken(refresh)
            persistToken(refreshed)
            Result.success(refreshed)
        } catch (e: Exception) {
            clearLocalAuth()
            Result.failure(IllegalStateException("Discord session expired. Please reconnect."))
        }
    }

    fun fetchProfileWithValidToken(): Result<DiscordUserProfile> {
        val token = refreshIfNeeded().getOrElse { return Result.failure(it) }
        return try {
            val profile = fetchProfile(token.accessToken)
            persistProfile(profile)
            Result.success(profile)
        } catch (e: DiscordAuthException) {
            if (e.code == 401) clearLocalAuth()
            Result.failure(IllegalStateException(safeMessage(e, "Could not fetch Discord profile.")))
        } catch (e: Exception) {
            Result.failure(IllegalStateException(safeMessage(e, "Could not fetch Discord profile.")))
        }
    }

    fun disconnect() {
        val token = readToken()
        try {
            if (token != null) revokeToken(token.accessToken)
        } catch (_: Exception) {
            // Best effort revocation.
        }
        clearLocalAuth()
    }

    private fun exchangeCode(code: String, verifier: String): DiscordOAuthToken {
        val clientId = getClientId()
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("grant_type", "authorization_code")
            .add("code", code)
            .add("redirect_uri", REDIRECT_URI)
            .add("code_verifier", verifier)
            .build()
        val req = Request.Builder()
            .url(tokenUrl)
            .post(body)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
            if (!resp.isSuccessful) {
                throw DiscordAuthException("Discord token exchange failed.", resp.code)
            }
            return parseToken(json)
        }
    }

    private fun refreshToken(refreshToken: String): DiscordOAuthToken {
        val clientId = getClientId()
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("grant_type", "refresh_token")
            .add("refresh_token", refreshToken)
            .build()
        val req = Request.Builder().url(tokenUrl).post(body).header("Accept", "application/json").build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
            if (!resp.isSuccessful) {
                throw DiscordAuthException("Discord token refresh failed.", resp.code)
            }
            return parseToken(json, fallbackRefresh = refreshToken)
        }
    }

    private fun revokeToken(token: String) {
        val clientId = getClientId()
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("token", token)
            .build()
        val req = Request.Builder().url(revokeUrl).post(body).header("Accept", "application/json").build()
        http.newCall(req).execute().use { /* best effort */ }
    }

    private fun fetchProfile(accessToken: String): DiscordUserProfile {
        val req = Request.Builder()
            .url(userUrl)
            .get()
            .header("Authorization", "Bearer $accessToken")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
            if (!resp.isSuccessful) {
                throw DiscordAuthException("Discord profile request failed.", resp.code)
            }
            val id = json.str("id") ?: throw DiscordAuthException("Discord profile missing id.", resp.code)
            val username = json.str("username") ?: throw DiscordAuthException("Discord profile missing username.", resp.code)
            val globalName = json.str("global_name")
            val avatar = json.str("avatar")
            val avatarUrl = if (!avatar.isNullOrBlank()) {
                "https://cdn.discordapp.com/avatars/$id/$avatar.png"
            } else null
            return DiscordUserProfile(id = id, username = username, globalName = globalName, avatarUrl = avatarUrl)
        }
    }

    private fun parseToken(json: JsonObject, fallbackRefresh: String? = null): DiscordOAuthToken {
        val access = json.str("access_token") ?: throw DiscordAuthException("Discord token response missing access token.")
        val expiresIn = json.long("expires_in") ?: 3600L
        return DiscordOAuthToken(
            accessToken = access,
            refreshToken = json.str("refresh_token") ?: fallbackRefresh,
            tokenType = json.str("token_type") ?: "Bearer",
            scope = json.str("scope").orEmpty(),
            expiresAtMs = now() + (expiresIn * 1000L)
        )
    }

    private fun persistToken(token: DiscordOAuthToken) {
        tokenStore.putString(KEY_ACCESS, token.accessToken)
        if (!token.refreshToken.isNullOrBlank()) tokenStore.putString(KEY_REFRESH, token.refreshToken) else tokenStore.remove(KEY_REFRESH)
        tokenStore.putString(KEY_TYPE, token.tokenType)
        tokenStore.putString(KEY_SCOPE, token.scope)
        localStore.putLong(KEY_EXPIRES_AT, token.expiresAtMs)
    }

    private fun readToken(): DiscordOAuthToken? {
        val access = tokenStore.getString(KEY_ACCESS) ?: return null
        return DiscordOAuthToken(
            accessToken = access,
            refreshToken = tokenStore.getString(KEY_REFRESH),
            tokenType = tokenStore.getString(KEY_TYPE) ?: "Bearer",
            scope = tokenStore.getString(KEY_SCOPE).orEmpty(),
            expiresAtMs = localStore.getLong(KEY_EXPIRES_AT, 0L)
        )
    }

    private fun persistProfile(profile: DiscordUserProfile) {
        localStore.putString(KEY_USER_ID, profile.id)
        localStore.putString(KEY_USERNAME, profile.username)
        profile.globalName?.let { localStore.putString(KEY_GLOBAL_NAME, it) } ?: localStore.remove(KEY_GLOBAL_NAME)
        profile.avatarUrl?.let { localStore.putString(KEY_AVATAR, it) } ?: localStore.remove(KEY_AVATAR)
    }

    private fun clearLocalAuth() {
        try {
            tokenStore.remove(KEY_ACCESS)
            tokenStore.remove(KEY_REFRESH)
            tokenStore.remove(KEY_TYPE)
            tokenStore.remove(KEY_SCOPE)
        } catch (_: Exception) {
        }
        localStore.remove(KEY_EXPIRES_AT)
        localStore.remove(KEY_USER_ID)
        localStore.remove(KEY_USERNAME)
        localStore.remove(KEY_GLOBAL_NAME)
        localStore.remove(KEY_AVATAR)
    }

    private fun safeMessage(e: Exception, fallback: String): String {
        val msg = e.message.orEmpty()
        if (msg.contains("token", ignoreCase = true) && msg.contains("exchange", ignoreCase = true)) return "Discord sign-in failed."
        return when (e) {
            is DiscordAuthException -> fallback
            is IllegalArgumentException -> msg.ifBlank { fallback }
            is IllegalStateException -> msg.ifBlank { fallback }
            else -> fallback
        }
    }

    private fun createVerifier(): String {
        val bytes = ByteArray(64)
        SecureRandom().nextBytes(bytes)
        return base64Url(bytes)
    }

    private fun challengeS256(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64Url(digest)
    }

    private fun createState(): String {
        val bytes = ByteArray(32)
        SecureRandom().nextBytes(bytes)
        return base64Url(bytes)
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)

    private fun parseQuery(raw: String?): Map<String, String> {
        if (raw.isNullOrBlank()) return emptyMap()
        return raw.split("&").mapNotNull { part ->
            val idx = part.indexOf('=')
            if (idx <= 0) null else {
                val k = java.net.URLDecoder.decode(part.substring(0, idx), "UTF-8")
                val v = java.net.URLDecoder.decode(part.substring(idx + 1), "UTF-8")
                k to v
            }
        }.toMap()
    }

    private fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var r = 0
        for (i in a.indices) r = r or (a[i].code xor b[i].code)
        return r == 0
    }

    private fun JsonObject.str(key: String): String? {
        val el = get(key) ?: return null
        if (el.isJsonNull) return null
        return runCatching { el.asString }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
    }

    private fun JsonObject.long(key: String): Long? {
        val el = get(key) ?: return null
        if (el.isJsonNull) return null
        return runCatching { el.asLong }.getOrNull()
    }
}
