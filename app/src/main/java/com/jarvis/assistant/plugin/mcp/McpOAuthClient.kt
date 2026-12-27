package com.jarvis.assistant.plugin.mcp

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.json.JSONObject
import java.net.URI

/**
 * The OAuth 2.1 authorization-code+PKCE machinery (Phase 9): builds the browser
 * authorization request, validates the redirect callback, exchanges the code, refreshes
 * tokens with rotation, registers a public client (RFC 7591) and revokes on disconnect
 * (RFC 7009, best effort). All network access goes through [McpOAuthHttpPort]; all URL
 * security goes through [McpOAuthPolicy].
 *
 * Public-client only: no `client_secret` is ever accepted, stored or sent. Providers that
 * require a confidential client fail here with a clear, documented error.
 */
class McpOAuthClient(
    private val http: McpOAuthHttpPort,
    private val policy: McpOAuthPolicy = McpOAuthPolicy(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    companion object {
        /** Private-use redirect scheme for this app (RFC 8252 §7.1 style). */
        const val REDIRECT_URI = "jarvismcp://oauth/callback"
        const val CLIENT_NAME = "JARVIS"
        private const val MAX_CODE_CHARS = 4_096
        private const val MAX_STATE_CHARS = 512
        private const val MAX_SECONDS = 315_360_000L // ~10 years, guards absurd expires_in
    }

    // -------------------------------------------------------------- authorization request

    /**
     * Builds the validated authorization URL: `response_type=code`, PKCE S256 challenge,
     * random `state`, exact `redirect_uri`, RFC 8707 `resource`.
     */
    fun buildAuthorizationRequest(
        metadata: McpAuthorizationServerMetadata,
        clientId: String,
        resource: String,
        scopes: List<String>,
        state: String,
        codeChallenge: String,
        redirectUri: String = REDIRECT_URI
    ): String {
        policy.validateEndpoint(metadata.authorizationEndpoint)
        if (clientId.isBlank()) throw McpOAuthMetadataException("OAuth client id is required.")
        if (state.isBlank() || state.length > MAX_STATE_CHARS) {
            throw McpOAuthMetadataException("OAuth state is missing or too long.")
        }
        val url: HttpUrl = metadata.authorizationEndpoint.toHttpUrlOrNull()
            ?: throw McpOAuthMetadataException("Authorization endpoint is not a valid URL.")
        val builder = url.newBuilder()
            .addQueryParameter("response_type", "code")
            .addQueryParameter("client_id", clientId)
            .addQueryParameter("redirect_uri", redirectUri)
            .addQueryParameter("state", state)
            .addQueryParameter("code_challenge", codeChallenge)
            .addQueryParameter("code_challenge_method", "S256")
            .addQueryParameter("resource", resource)
        if (scopes.isNotEmpty()) builder.addQueryParameter("scope", scopes.joinToString(" "))
        return builder.build().toString()
    }

    // -------------------------------------------------------------- redirect callback

    /**
     * Validates the redirect callback. Order matters (OAuth 2.1): the redirect itself must
     * be the exact one we sent, then `state` (constant-time), then the payload — an `error`
     * parameter is honored only after `state` passed, so a forged callback can never
     * influence the flow.
     *
     * Uses `java.net.URI` (not OkHttp's `HttpUrl`) because the redirect is a private-use
     * scheme (`jarvismcp://…`) that `HttpUrl` deliberately refuses to parse.
     */
    fun parseCallback(
        callbackUri: String,
        expectedState: String,
        expectedRedirectUri: String = REDIRECT_URI
    ): McpOAuthCallbackResult {
        val actual = try {
            URI(callbackUri)
        } catch (_: Exception) {
            return McpOAuthCallbackResult.Rejected("Callback URI is not a valid URI.")
        }
        val expected = try {
            URI(expectedRedirectUri)
        } catch (_: Exception) {
            return McpOAuthCallbackResult.Rejected("Configured redirect URI is invalid.")
        }
        // Exact redirect match: scheme, authority (host:port) and path.
        if (!schemeEquals(actual.scheme, expected.scheme) ||
            !schemeEquals(actual.authority, expected.authority) ||
            actual.path != expected.path
        ) {
            return McpOAuthCallbackResult.Rejected("Callback redirect does not match the registered redirect.")
        }
        if (!actual.fragment.isNullOrEmpty()) {
            return McpOAuthCallbackResult.Rejected("Callback must not carry a fragment.")
        }
        val params = parseQuery(actual.rawQuery)
            ?: return McpOAuthCallbackResult.Rejected("Callback is missing its query.")
        val state = params["state"]
            ?: return McpOAuthCallbackResult.Rejected("Callback is missing state.")
        if (state.isEmpty() || state.length > MAX_STATE_CHARS ||
            !McpPkce.constantTimeEquals(state, expectedState)
        ) {
            return McpOAuthCallbackResult.Rejected("Callback state did not match.")
        }
        val error = params["error"]
        if (!error.isNullOrBlank()) {
            val description = params["error_description"]?.take(300)
            return McpOAuthCallbackResult.Denied(error.take(100), description)
        }
        val code = params["code"]
            ?: return McpOAuthCallbackResult.Rejected("Callback is missing the authorization code.")
        if (code.isBlank() || code.length > MAX_CODE_CHARS) {
            return McpOAuthCallbackResult.Rejected("Authorization code is empty or too long.")
        }
        return McpOAuthCallbackResult.Success(code)
    }

    /** Case-insensitive equality that tolerates a null side (scheme/authority checks). */
    private fun schemeEquals(a: String?, b: String?): Boolean {
        if (a == null || b == null) return a == b
        return a.equals(b, ignoreCase = true)
    }

    /**
     * Percent-decoded `k=v&k2=v2` query map. A duplicate key keeps the first value
     * (the flow only ever sends one of each) and a query without `=` is ignored.
     */
    private fun parseQuery(rawQuery: String?): Map<String, String>? {
        if (rawQuery.isNullOrEmpty()) return null
        val out = LinkedHashMap<String, String>()
        for (pair in rawQuery.split('&')) {
            if (pair.isEmpty()) continue
            val idx = pair.indexOf('=')
            if (idx <= 0) continue
            val key = decode(pair.substring(0, idx)) ?: continue
            val value = decode(pair.substring(idx + 1)) ?: continue
            if (!out.containsKey(key)) out[key] = value
        }
        return out
    }

    private fun decode(text: String): String? = try {
        java.net.URLDecoder.decode(text, Charsets.UTF_8.name())
    } catch (_: Exception) {
        null
    }

    // -------------------------------------------------------------- token exchange

    /** Authorization Code + PKCE exchange (RFC 6749 §4.1.3 + RFC 7636 §4.6). */
    suspend fun exchangeCode(
        metadata: McpAuthorizationServerMetadata,
        clientId: String,
        code: String,
        codeVerifier: String,
        resource: String,
        redirectUri: String = REDIRECT_URI
    ): McpOAuthTokenSet {
        policy.validateEndpoint(metadata.tokenEndpoint)
        if (!McpPkce.isValidVerifier(codeVerifier)) {
            throw McpOAuthTokenException(null, "PKCE code verifier is invalid.")
        }
        val response = http.postForm(
            metadata.tokenEndpoint,
            buildMap {
                put("grant_type", "authorization_code")
                put("code", code)
                put("redirect_uri", redirectUri)
                put("client_id", clientId)
                put("code_verifier", codeVerifier)
                put("resource", resource)
            }
        )
        return parseTokenResponse(
            response,
            clientId = clientId,
            tokenEndpoint = metadata.tokenEndpoint,
            resource = resource,
            authorizationServer = metadata.issuer,
            revocationEndpoint = metadata.revocationEndpoint
        )
    }

    /**
     * Refresh-token grant with rotation handling: a server that returns a new
     * `refresh_token` replaces the stored one; a server that returns none keeps the
     * existing one (RFC 6749 §6). `invalid_grant` becomes
     * [McpOAuthAuthorizationInvalidedException] so callers clear dead credentials.
     */
    suspend fun refresh(
        tokenEndpoint: String,
        clientId: String,
        refreshToken: String,
        resource: String,
        authorizationServer: String? = null,
        revocationEndpoint: String? = null
    ): Pair<McpOAuthTokenSet, Boolean> {
        policy.validateEndpoint(tokenEndpoint)
        val response = http.postForm(
            tokenEndpoint,
            buildMap {
                put("grant_type", "refresh_token")
                put("refresh_token", refreshToken)
                put("client_id", clientId)
                put("resource", resource)
            }
        )
        val parsed = parseTokenResponse(
            response,
            clientId = clientId,
            tokenEndpoint = tokenEndpoint,
            resource = resource,
            authorizationServer = authorizationServer,
            revocationEndpoint = revocationEndpoint
        )
        val rotated = parsed.refreshToken != null && parsed.refreshToken != refreshToken
        val merged = parsed.copy(refreshToken = parsed.refreshToken ?: refreshToken)
        return merged to rotated
    }

    // -------------------------------------------------------------- discovery extras

    /**
     * Dynamic Client Registration (RFC 7591) for public clients. Requests
     * `token_endpoint_auth_method=none`. If the server still issues a `client_secret`,
     * it expects a confidential client — that cannot be used safely by this Android app,
     * so we stop with a documented error instead of inventing a workaround.
     *
     * @return the registered `client_id`.
     */
    suspend fun registerPublicClient(
        metadata: McpAuthorizationServerMetadata,
        redirectUri: String = REDIRECT_URI
    ): String {
        val endpoint = metadata.registrationEndpoint
            ?: throw McpOAuthMetadataException(
                "This authorization server does not support dynamic client registration."
            )
        policy.validateEndpoint(endpoint)
        val response = http.postForm(
            endpoint,
            buildMap {
                put("client_name", CLIENT_NAME)
                put("redirect_uris", redirectUri)
                put("grant_types", "authorization_code,refresh_token")
                put("response_types", "code")
                put("token_endpoint_auth_method", "none")
                put("scope", metadata.scopesSupported?.joinToString(" ").orEmpty().trim())
            }
        )
        if (response.status !in 200..299) {
            throw McpOAuthMetadataException(
                "Dynamic client registration failed (HTTP ${response.status})."
            )
        }
        val json = try {
            JSONObject(response.body)
        } catch (_: Exception) {
            throw McpOAuthMetadataException("Client registration response is not valid JSON.")
        }
        if (json.has("client_secret") && !json.optString("client_secret").isNullOrBlank()) {
            throw McpOAuthMetadataException(
                "This authorization server issues a confidential client (client secret). " +
                    "Confidential clients cannot be used safely by this Android app and are not supported."
            )
        }
        val clientId = json.optString("client_id").trim()
        if (clientId.isBlank()) {
            throw McpOAuthMetadataException("Client registration response is missing client_id.")
        }
        return clientId
    }

    /**
     * Best-effort revocation (RFC 7009) of both tokens on disconnect. Failures are
     * reported, never fatal: local credentials are cleared by the caller regardless.
     */
    suspend fun revoke(
        revocationEndpoint: String,
        clientId: String,
        token: String,
        hint: String
    ) {
        policy.validateEndpoint(revocationEndpoint)
        val response = http.postForm(
            revocationEndpoint,
            mapOf(
                "token" to token,
                "token_type_hint" to hint,
                "client_id" to clientId
            )
        )
        if (response.status !in 200..299) {
            throw McpOAuthTokenException(null, "Revocation failed (HTTP ${response.status}).")
        }
    }

    // -------------------------------------------------------------- response parsing

    private fun parseTokenResponse(
        response: McpOAuthHttpResponse,
        clientId: String,
        tokenEndpoint: String,
        resource: String,
        authorizationServer: String?,
        revocationEndpoint: String?
    ): McpOAuthTokenSet {
        if (response.status !in 200..299) {
            val errorJson = try {
                JSONObject(response.body)
            } catch (_: Exception) {
                null
            }
            val error = errorJson?.optString("error")?.trim()?.takeIf { it.isNotBlank() }
            val description = errorJson?.optString("error_description")?.trim()?.takeIf { it.isNotBlank() }
            val safe = McpSanitizer.sanitizeDetail(
                McpSanitizer.redactSecrets(listOf(error, description).filterNotNull().joinToString(": ")),
                300
            ).ifBlank { "request failed" }
            if (error == "invalid_grant" || error == "invalid_token") {
                throw McpOAuthAuthorizationInvalidedException(safe)
            }
            throw McpOAuthTokenException(error, "Token request failed (HTTP ${response.status}): $safe")
        }
        val json = try {
            JSONObject(response.body)
        } catch (_: Exception) {
            throw McpOAuthTokenException(null, "Token response is not valid JSON.")
        }
        val accessToken = json.optString("access_token").trim()
        if (accessToken.isBlank()) {
            throw McpOAuthTokenException(null, "Token response is missing access_token.")
        }
        val tokenType = json.optString("token_type").trim().ifBlank { "Bearer" }
        if (!tokenType.equals("Bearer", ignoreCase = true)) {
            throw McpOAuthTokenException(
                json.optString("error").trim().ifBlank { null },
                "Unsupported token type '$tokenType'."
            )
        }
        val expiresAtMs = parseExpiresAt(json, now())
        return McpOAuthTokenSet(
            accessToken = accessToken,
            refreshToken = json.optString("refresh_token").trim().ifBlank { null },
            expiresAtMs = expiresAtMs,
            tokenType = "Bearer",
            scope = json.optString("scope").trim().ifBlank { null },
            clientId = clientId,
            tokenEndpoint = tokenEndpoint,
            revocationEndpoint = revocationEndpoint,
            resource = resource,
            authorizationServer = authorizationServer
        )
    }

    /** `expires_in` (seconds) or `expires_at` (epoch seconds); garbage → null (no expiry known). */
    private fun parseExpiresAt(json: JSONObject, nowMs: Long): Long? {
        val expiresAt = json.opt("expires_at")
        if (expiresAt is Number) {
            val seconds = expiresAt.toLong()
            return if (seconds in 1..MAX_SECONDS) seconds * 1000L else null
        }
        val expiresIn = json.opt("expires_in")
        val seconds = when (expiresIn) {
            is Number -> expiresIn.toLong()
            is String -> expiresIn.trim().toLongOrNull() ?: return null
            else -> return null
        }
        if (seconds !in 0..MAX_SECONDS) return null
        return nowMs + seconds * 1000L
    }
}
