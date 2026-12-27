package com.jarvis.assistant.plugin.mcp

import java.net.URI

/**
 * OAuth authorization discovery for MCP servers (Phase 9).
 *
 * Follows the MCP authorization specification and:
 *  - RFC 9728 — protected-resource metadata (`/.well-known/oauth-protected-resource`),
 *    including the `WWW-Authenticate: Resource metadata="..."` hint when present;
 *  - RFC 8414 — authorization-server metadata (with OIDC discovery as fallback);
 *  - the documented fallback of trying the resource origin when no protected-resource
 *    metadata exists;
 *  - manual endpoint configuration (`McpAuthConfig.oauthAuthorizationUrl` /
 *    `oauthTokenUrl`) when the provider does not publish discovery documents.
 *
 * Every endpoint is validated through [McpOAuthPolicy] (https required except loopback,
 * private hosts blocked) before it is ever used, and each candidate authorization server
 * is tried in turn — providers differ, so nothing is assumed about one specific behavior.
 */
class McpOAuthDiscovery(
    private val http: McpOAuthHttpPort,
    private val policy: McpOAuthPolicy = McpOAuthPolicy()
) {

    companion object {
        const val WELL_KNOWN_PROTECTED_RESOURCE = "/.well-known/oauth-protected-resource"
        const val WELL_KNOWN_AUTHORIZATION_SERVER = "/.well-known/oauth-authorization-server"
        const val WELL_KNOWN_OPENID = "/.well-known/openid-configuration"
    }

    /**
     * Resolves usable authorization-server metadata for [resourceUrl].
     *
     * @param wwwAuthenticateResourceMetadata URL from a `WWW-Authenticate` header when the
     *   server has already told us where its protected-resource metadata lives.
     * @throws McpOAuthDiscoveryException when no usable authorization server is found.
     * @throws McpOAuthMetadataException when documents are found but violate requirements.
     */
    suspend fun discover(
        resourceUrl: String,
        wwwAuthenticateResourceMetadata: String? = null
    ): McpAuthorizationServerMetadata {
        val resource = normalizeResource(resourceUrl)
        val candidates = linkedSetOf<String>()

        // 1. Protected-resource metadata (RFC 9728), URL from WWW-Authenticate or well-known.
        val prmUrl = wwwAuthenticateResourceMetadata?.trim()?.ifBlank { null }
            ?: protectedResourceMetadataUrl(resource)
        val prm = prmUrl?.let { url ->
            fetchDocument(url, "protected-resource metadata")?.let { raw ->
                McpProtectedResourceMetadata.fromJson(raw)
            }
        }
        if (prm != null) {
            for (issuer in prm.authorizationServers) candidates += issuer.trim().trimEnd('/')
        }
        // RFC 9728 §4 fallback: no protected-resource metadata → try the resource origin.
        if (candidates.isEmpty()) {
            originOf(resource)?.let { candidates += it }
        }
        if (candidates.isEmpty()) {
            throw McpOAuthDiscoveryException("No authorization server could be discovered for this MCP server.")
        }

        // 2. Authorization-server metadata for each candidate, first usable one wins.
        var lastFailure: Exception? = null
        for (issuer in candidates) {
            try {
                val metadata = discoverForIssuer(issuer)
                policy.validateEndpoint(metadata.authorizationEndpoint)
                policy.validateEndpoint(metadata.tokenEndpoint)
                metadata.registrationEndpoint?.let { policy.validateEndpoint(it) }
                metadata.revocationEndpoint?.let { policy.validateEndpoint(it) }
                requirePkceS256(metadata)
                requireAuthorizationCodeGrant(metadata)
                return metadata
            } catch (e: McpOAuthException) {
                lastFailure = e
            } catch (e: McpException) {
                // A candidate endpoint rejected by the security policy (https/SSRF rules)
                // must not abort discovery of other candidates — and must never be accepted.
                lastFailure = McpOAuthMetadataException(
                    e.message ?: "Candidate authorization server failed the endpoint security policy."
                )
            }
        }
        throw McpOAuthDiscoveryException(
            "No usable authorization server found: ${lastFailure?.message ?: "discovery failed."}"
        )
    }

    /**
     * Builds metadata from manually configured endpoints (no discovery). Used when the
     * provider publishes no metadata documents; endpoints still face full policy validation.
     */
    fun fromManualConfig(
        issuer: String,
        authorizationEndpoint: String,
        tokenEndpoint: String
    ): McpAuthorizationServerMetadata {
        policy.validateEndpoint(authorizationEndpoint)
        policy.validateEndpoint(tokenEndpoint)
        return McpAuthorizationServerMetadata(
            issuer = issuer,
            authorizationEndpoint = authorizationEndpoint,
            tokenEndpoint = tokenEndpoint
        )
    }

    private suspend fun discoverForIssuer(issuer: String): McpAuthorizationServerMetadata {
        val base = issuer.trim().trimEnd('/')
        val asUrl = insertWellKnown(base, WELL_KNOWN_AUTHORIZATION_SERVER)
        val asDoc = fetchDocument(asUrl, "authorization-server metadata")
        if (asDoc != null) {
            val metadata = McpAuthorizationServerMetadata.fromJson(asDoc)
            // RFC 8414 §3.3: the issuer in the document must be the issuer we asked.
            if (normalizeIssuer(metadata.issuer) != normalizeIssuer(base)) {
                throw McpOAuthMetadataException(
                    "Authorization-server metadata issuer does not match the discovered issuer."
                )
            }
            return metadata
        }
        // Fallback: OpenID Connect discovery (same insertion rule, OIDC document shape).
        val oidcUrl = insertWellKnown(base, WELL_KNOWN_OPENID)
        val oidcDoc = fetchDocument(oidcUrl, "OpenID discovery document")
            ?: throw McpOAuthDiscoveryException("Authorization server published no metadata document.")
        val metadata = McpAuthorizationServerMetadata.fromJson(oidcDoc)
        if (normalizeIssuer(metadata.issuer) != normalizeIssuer(base)) {
            throw McpOAuthMetadataException(
                "OpenID discovery issuer does not match the discovered issuer."
            )
        }
        return metadata
    }

    /**
     * RFC 8414 §3 well-known insertion: `https://host` → `https://host/.well-known/...`;
     * `https://host/tenant` → `https://host/.well-known/.../tenant`.
     */
    internal fun insertWellKnown(issuerWithoutSlash: String, wellKnown: String): String {
        val uri = URI(issuerWithoutSlash)
        val path = uri.path ?: ""
        val suffix = if (path.isEmpty() || path == "/") "" else path.trimEnd('/')
        return buildString {
            append(uri.scheme).append("://").append(uri.authority)
            append(wellKnown).append(suffix)
        }
    }

    /** RFC 9728 §5 well-known URL for a resource URL. */
    internal fun protectedResourceMetadataUrl(resourceUrl: String): String {
        val uri = URI(resourceUrl)
        val path = uri.path ?: ""
        val suffix = if (path.isEmpty() || path == "/") "" else path
        return buildString {
            append(uri.scheme).append("://").append(uri.authority)
            append(WELL_KNOWN_PROTECTED_RESOURCE).append(suffix)
        }
    }

    /** GETs a JSON document; returns null on 404 (absent document), errors otherwise. */
    private suspend fun fetchDocument(url: String, label: String): String? {
        val response = try {
            http.get(url)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: McpOAuthException) {
            throw McpOAuthDiscoveryException("Could not fetch $label: ${e.message}")
        } catch (e: McpException) {
            throw McpOAuthDiscoveryException("Could not fetch $label: ${e.message}")
        } catch (e: Exception) {
            throw McpOAuthDiscoveryException("Could not fetch $label.")
        }
        return when {
            response.status == 404 -> null
            response.status !in 200..299 ->
                throw McpOAuthDiscoveryException("$label request failed (HTTP ${response.status}).")
            else -> response.body
        }
    }

    private fun requirePkceS256(metadata: McpAuthorizationServerMetadata) {
        val methods = metadata.codeChallengeMethodsSupported ?: return
        if ("S256" !in methods) {
            throw McpOAuthMetadataException(
                "This authorization server does not support PKCE S256, which is required."
            )
        }
    }

    private fun requireAuthorizationCodeGrant(metadata: McpAuthorizationServerMetadata) {
        val grants = metadata.grantTypesSupported ?: return
        if ("authorization_code" !in grants) {
            throw McpOAuthMetadataException(
                "This authorization server does not support the authorization_code grant."
            )
        }
    }

    private fun normalizeIssuer(issuer: String): String = issuer.trim().trimEnd('/')

    private fun normalizeResource(resourceUrl: String): String = resourceUrl.trim().trimEnd('/')

    private fun originOf(url: String): String? {
        return try {
            val uri = URI(url)
            val scheme = uri.scheme?.lowercase() ?: return null
            val host = uri.host ?: return null
            if (scheme != "https" && scheme != "http") return null
            val port = if (uri.port != -1) ":${uri.port}" else ""
            "$scheme://$host$port"
        } catch (_: Exception) {
            null
        }
    }
}
