package com.jarvis.assistant.plugin.mcp

import com.google.gson.Gson

/**
 * Reads/writes the OAuth token blob through the existing encrypted [McpSecretStore]
 * (EncryptedSharedPreferences-backed [com.jarvis.assistant.plugin.github.SecureTokenStore]).
 * One JSON blob per server; corrupt payloads are treated as "no authorization".
 */
class McpOAuthTokenVault(
    private val secrets: McpSecretStore,
    private val gson: Gson = Gson(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    fun load(serverId: String): McpOAuthTokenSet? {
        val raw = secrets.getOAuthTokens(serverId) ?: return null
        return try {
            gson.fromJson(raw, McpOAuthTokenSet::class.java)
                ?.takeIf { it.accessToken.isNotBlank() && it.tokenEndpoint.isNotBlank() }
        } catch (_: Exception) {
            null
        }
    }

    fun save(serverId: String, tokens: McpOAuthTokenSet) {
        secrets.putOAuthTokens(serverId, gson.toJson(tokens))
    }

    fun clear(serverId: String) {
        secrets.putOAuthTokens(serverId, null)
    }

    /** Expired when past `expiresAt - skew`; no `expiresAt` means "no expiry known" → not expired. */
    fun isExpired(tokens: McpOAuthTokenSet, skewMs: Long = SKEW_MS): Boolean {
        val expiresAt = tokens.expiresAtMs ?: return false
        return now() >= expiresAt - skewMs
    }

    fun status(serverId: String): McpOAuthStatus {
        val tokens = load(serverId) ?: return McpOAuthStatus(McpOAuthStatusKind.NONE)
        return when {
            !isExpired(tokens) -> McpOAuthStatus(McpOAuthStatusKind.ACTIVE, tokens.expiresAtMs)
            !tokens.refreshToken.isNullOrBlank() ->
                McpOAuthStatus(McpOAuthStatusKind.EXPIRED_REFRESHABLE, tokens.expiresAtMs)
            else -> McpOAuthStatus(McpOAuthStatusKind.EXPIRED, tokens.expiresAtMs)
        }
    }

    companion object {
        /** Refresh this long before actual expiry so a request never races the clock. */
        const val SKEW_MS = 60_000L
    }
}

/**
 * Per-server token lifecycle used on every OAuth request:
 * returns a usable access token, refreshing (with rotation) when expired.
 *
 * Safe refresh-failure handling:
 *  - `invalid_grant` → the authorization is dead: stored credentials are wiped and no
 *    header is sent (the next request fails honestly with 401 instead of looping);
 *  - transient failures → the existing token is still sent (it may remain valid
 *    server-side) and credentials are kept for the next attempt.
 *
 * The returned token is only ever passed to the transport's Authorization header —
 * never to Gemini, logs, history or error messages.
 */
class McpOAuthHandle(
    private val serverId: String,
    private val secrets: McpSecretStore,
    private val oauth: McpOAuthClient,
    private val vault: McpOAuthTokenVault
) {

    /** Access token for the next request, or null when the user must (re)authorize. */
    suspend fun validAccessToken(): String? {
        val tokens = vault.load(serverId) ?: return null
        if (!vault.isExpired(tokens)) return tokens.accessToken
        val refreshToken = tokens.refreshToken
        if (refreshToken.isNullOrBlank()) return null // expired, nothing to refresh with
        return try {
            val (refreshed, _) = oauth.refresh(
                tokenEndpoint = tokens.tokenEndpoint,
                clientId = tokens.clientId,
                refreshToken = refreshToken,
                resource = tokens.resource,
                authorizationServer = tokens.authorizationServer,
                revocationEndpoint = tokens.revocationEndpoint
            )
            val merged = tokens.copy(
                accessToken = refreshed.accessToken,
                refreshToken = refreshed.refreshToken ?: tokens.refreshToken,
                expiresAtMs = refreshed.expiresAtMs,
                scope = refreshed.scope ?: tokens.scope
            )
            vault.save(serverId, merged)
            merged.accessToken
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: McpOAuthAuthorizationInvalidedException) {
            // Dead authorization: clear it so the UI shows "not authorized" immediately.
            vault.clear(serverId)
            null
        } catch (_: Exception) {
            // Transient (or policy-rejected): keep credentials, send the existing token
            // (the server decides) — a refresh problem must never crash the request path.
            tokens.accessToken
        }
    }

    fun status(): McpOAuthStatus = vault.status(serverId)

    /**
     * Disconnect: best-effort revocation (when the provider published a revocation
     * endpoint), then unconditional local credential deletion. Revocation failure never
     * keeps dead credentials on the device.
     *
     * @return a human-readable outcome, already sanitized.
     */
    suspend fun disconnect(): String {
        val tokens = vault.load(serverId)
        var revocationOutcome: String? = null
        if (tokens != null) {
            val endpoint = tokens.revocationEndpoint
            if (!endpoint.isNullOrBlank()) {
                revocationOutcome = try {
                    oauth.revoke(endpoint, tokens.clientId, tokens.refreshToken ?: tokens.accessToken,
                        hint = if (!tokens.refreshToken.isNullOrBlank()) "refresh_token" else "access_token")
                    "revoked"
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    "revocation failed: ${McpSanitizer.sanitizeDetail(e.message.orEmpty(), 120)}"
                }
            }
        }
        vault.clear(serverId)
        return when (revocationOutcome) {
            null -> "disconnected"
            "revoked" -> "disconnected (revoked)"
            else -> "disconnected ($revocationOutcome)"
        }
    }

    /** Test/UI helper: current stored tokens (never display these). */
    fun currentTokens(): McpOAuthTokenSet? = vault.load(serverId)
}
