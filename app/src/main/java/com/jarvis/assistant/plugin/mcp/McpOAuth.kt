package com.jarvis.assistant.plugin.mcp

import org.json.JSONObject
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

// ----------------------------------------------------------------------------
// Errors. Every message is sanitized before it reaches UI/logs by the callers
// that display it (McpSanitizer); messages here never contain tokens.
// ----------------------------------------------------------------------------

open class McpOAuthException(message: String, cause: Throwable? = null) : Exception(message, cause)

/** Discovery (protected-resource / authorization-server metadata fetch) failed. */
class McpOAuthDiscoveryException(message: String) : McpOAuthException(message)

/** Metadata parsed but violates the security requirements (http, private host, no PKCE S256...). */
class McpOAuthMetadataException(message: String) : McpOAuthException(message)

/** Token endpoint rejected the request or returned an unusable response. */
class McpOAuthTokenException(val oauthError: String?, message: String) : McpOAuthException(message)

/**
 * The stored authorization is dead (refresh returned `invalid_grant`): callers must clear
 * the stored credentials and ask the user to authorize again. Never retry with these tokens.
 */
class McpOAuthAuthorizationInvalidedException(message: String) : McpOAuthException(message)

// ----------------------------------------------------------------------------
// PKCE (RFC 7636) and OAuth `state` generation/validation.
// ----------------------------------------------------------------------------

object McpPkce {

    /** RFC 7636 §4.1: unreserved characters only, 43..128 chars. */
    private const val MIN_VERIFIER_CHARS = 43
    private const val MAX_VERIFIER_CHARS = 128
    private const val VERIFIER_BYTES = 48 // → 64 base64url chars, comfortably in range
    private const val STATE_BYTES = 32 // → 43 base64url chars

    private val random = SecureRandom()

    /** A fresh cryptographically-random PKCE code verifier (43..128 unreserved chars). */
    fun createVerifier(): String {
        val bytes = ByteArray(VERIFIER_BYTES)
        random.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    /** A fresh cryptographically-random OAuth `state` value. */
    fun createState(): String {
        val bytes = ByteArray(STATE_BYTES)
        random.nextBytes(bytes)
        return base64UrlNoPad(bytes)
    }

    /** S256 challenge: BASE64URL-NO-PAD(SHA-256(ascii(verifier))). RFC 7636 §4.2. */
    fun challengeS256(verifier: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(verifier.toByteArray(Charsets.US_ASCII))
        return base64UrlNoPad(digest)
    }

    fun isValidVerifier(verifier: String): Boolean {
        if (verifier.length !in MIN_VERIFIER_CHARS..MAX_VERIFIER_CHARS) return false
        return verifier.all { it in 'A'..'Z' || it in 'a'..'z' || it in '0'..'9' || it == '-' || it == '.' || it == '_' || it == '~' }
    }

    /** Constant-time `state` comparison (only the length is observable). */
    fun constantTimeEquals(a: String, b: String): Boolean {
        if (a.length != b.length) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].code xor b[i].code)
        return diff == 0
    }

    fun base64UrlNoPad(bytes: ByteArray): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(bytes)
}

// ----------------------------------------------------------------------------
// Discovery models (RFC 9728 protected-resource metadata, RFC 8414 AS metadata).
// ----------------------------------------------------------------------------

/** `/.well-known/oauth-protected-resource` document. */
data class McpProtectedResourceMetadata(
    /** Absolute issuer URLs of authorization servers this resource accepts. */
    val authorizationServers: List<String>,
    val resource: String?
) {
    companion object {
        fun fromJson(raw: String): McpProtectedResourceMetadata {
            val json = try {
                JSONObject(raw)
            } catch (_: Exception) {
                throw McpOAuthMetadataException("Protected-resource metadata is not valid JSON.")
            }
            val servers = mutableListOf<String>()
            val arr = json.optJSONArray("authorization_servers")
            if (arr != null) {
                for (i in 0 until arr.length()) {
                    val v = arr.optString(i).trim()
                    if (v.isNotBlank()) servers += v
                }
            }
            val resource = json.optString("resource").trim().ifBlank { null }
            return McpProtectedResourceMetadata(servers, resource)
        }
    }
}

/** Validated `/.well-known/oauth-authorization-server` (or OIDC discovery) document. */
data class McpAuthorizationServerMetadata(
    val issuer: String,
    val authorizationEndpoint: String,
    val tokenEndpoint: String,
    val registrationEndpoint: String? = null,
    val revocationEndpoint: String? = null,
    /** Null when the server does not advertise it; `"S256"` must be present when advertised. */
    val codeChallengeMethodsSupported: List<String>? = null,
    val grantTypesSupported: List<String>? = null,
    val scopesSupported: List<String>? = null
) {
    companion object {
        fun fromJson(raw: String): McpAuthorizationServerMetadata {
            val json = try {
                JSONObject(raw)
            } catch (_: Exception) {
                throw McpOAuthMetadataException("Authorization-server metadata is not valid JSON.")
            }
            val issuer = json.optString("issuer").trim()
            val authorizationEndpoint = json.optString("authorization_endpoint").trim()
            val tokenEndpoint = json.optString("token_endpoint").trim()
            if (issuer.isBlank()) throw McpOAuthMetadataException("Authorization-server metadata is missing issuer.")
            if (authorizationEndpoint.isBlank()) {
                throw McpOAuthMetadataException("Authorization-server metadata is missing authorization_endpoint.")
            }
            if (tokenEndpoint.isBlank()) {
                throw McpOAuthMetadataException("Authorization-server metadata is missing token_endpoint.")
            }
            for ((label, url) in listOf("issuer" to issuer, "authorization_endpoint" to authorizationEndpoint, "token_endpoint" to tokenEndpoint)) {
                val uri = try {
                    URI(url)
                } catch (_: Exception) {
                    throw McpOAuthMetadataException("$label is not an absolute URI.")
                }
                val scheme = uri.scheme?.lowercase()
                val host = uri.host
                if ((scheme != "https" && scheme != "http") || host.isNullOrBlank()) {
                    throw McpOAuthMetadataException("$label must be an absolute https URI.")
                }
            }
            return McpAuthorizationServerMetadata(
                issuer = issuer,
                authorizationEndpoint = authorizationEndpoint,
                tokenEndpoint = tokenEndpoint,
                registrationEndpoint = json.optString("registration_endpoint").trim().ifBlank { null },
                revocationEndpoint = json.optString("revocation_endpoint").trim().ifBlank { null },
                codeChallengeMethodsSupported = json.stringList("code_challenge_methods_supported"),
                grantTypesSupported = json.stringList("grant_types_supported"),
                scopesSupported = json.stringList("scopes_supported")
            )
        }

        private fun JSONObject.stringList(key: String): List<String>? {
            val arr = optJSONArray(key) ?: return null
            val out = mutableListOf<String>()
            for (i in 0 until arr.length()) {
                val v = arr.optString(i).trim()
                if (v.isNotBlank()) out += v
            }
            return out
        }
    }
}

// ----------------------------------------------------------------------------
// Authorization callback outcome.
// ----------------------------------------------------------------------------

sealed class McpOAuthCallbackResult {
    /** `state` matched and a code is present. */
    data class Success(val code: String) : McpOAuthCallbackResult()

    /** The authorization server reported an error (e.g. user denied consent). */
    data class Denied(val error: String, val description: String?) : McpOAuthCallbackResult()

    /** The callback was not acceptable (wrong redirect, state mismatch, missing code). */
    data class Rejected(val reason: String) : McpOAuthCallbackResult()
}

// ----------------------------------------------------------------------------
// Stored tokens and UI status.
// ----------------------------------------------------------------------------

/**
 * The complete OAuth token state persisted in the encrypted secret store as one JSON blob.
 * [tokenEndpoint]/[clientId]/[resource] travel with the tokens so a refresh can happen
 * without re-running discovery. Never logged, never sent to a model.
 */
data class McpOAuthTokenSet(
    val accessToken: String,
    val refreshToken: String? = null,
    /** Absolute epoch millis of expiry; null when the server gave no usable expiry. */
    val expiresAtMs: Long? = null,
    val tokenType: String = "Bearer",
    val scope: String? = null,
    val clientId: String,
    val tokenEndpoint: String,
    val revocationEndpoint: String? = null,
    val resource: String,
    val authorizationServer: String? = null
)

enum class McpOAuthStatusKind {
    /** No stored authorization. */
    NONE,
    /** Valid (or refreshable-on-demand) authorization. */
    ACTIVE,
    /** Expired but a refresh token exists: the next request refreshes transparently. */
    EXPIRED_REFRESHABLE,
    /** Expired with no way to refresh: the user must authorize again. */
    EXPIRED
}

data class McpOAuthStatus(
    val kind: McpOAuthStatusKind,
    val expiresAtMs: Long? = null
)
