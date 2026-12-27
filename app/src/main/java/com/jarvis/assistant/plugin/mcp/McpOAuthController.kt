package com.jarvis.assistant.plugin.mcp

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * End-to-end OAuth authorization orchestration for the Plugin Center UI (Phase 9):
 *
 * discovery (or manual endpoints) → dynamic client registration when no client id is
 * configured → PKCE S256 + state → Custom Tab → await redirect → validate → code
 * exchange → encrypted storage.
 *
 * Result messages are sanitized display text; tokens/codes never leave this class except
 * into [McpOAuthTokenVault] (encrypted) or the transport's Authorization header.
 */
class McpOAuthController(
    private val context: Context,
    private val manager: McpServerManager,
    private val http: McpOAuthHttpPort = McpOAuthHttp(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {

    companion object {
        /** How long the browser tab may stay open before the attempt is abandoned. */
        const val AUTH_TIMEOUT_MS = 300_000L
    }

    private val policy = McpOAuthPolicy()
    private val discovery = McpOAuthDiscovery(http, policy)
    private val oauthClient = McpOAuthClient(http, policy, now)

    /**
     * Runs the full authorization flow. Returns a sanitized human-readable outcome;
     * on success the tokens are stored encrypted and the server definition may carry a
     * newly registered client id.
     */
    suspend fun authorize(def: McpServerDefinition): String = withContext(Dispatchers.IO) {
        try {
            authorizeInner(def)
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nothing in the flow may crash the app: any surprise becomes a sanitized message.
            fail(e.message ?: "Authorization failed.")
        }
    }

    private suspend fun authorizeInner(def: McpServerDefinition): String {
        val resource = def.endpoint
            ?: return fail("This server has no endpoint to authorize against.")

        // 1. Metadata: manual config wins; otherwise discovery.
        val metadata = try {
            val manualAuth = def.auth.oauthAuthorizationUrl?.trim().orEmpty()
            val manualToken = def.auth.oauthTokenUrl?.trim().orEmpty()
            if (manualAuth.isNotBlank() && manualToken.isNotBlank()) {
                discovery.fromManualConfig(
                    issuer = originOf(manualAuth),
                    authorizationEndpoint = manualAuth,
                    tokenEndpoint = manualToken
                )
            } else {
                discovery.discover(resource)
            }
        } catch (e: McpOAuthException) {
            return fail(e.message ?: "Could not discover authorization metadata.")
        }

        // 2. Client id: configured, or dynamically registered as a public client.
        var clientId = def.auth.oauthClientId?.trim().orEmpty()
        if (clientId.isBlank()) {
            clientId = try {
                oauthClient.registerPublicClient(metadata)
            } catch (e: McpOAuthException) {
                return fail(e.message ?: "Could not register a client.")
            }
            // Persist the registered client id (metadata only — never a secret).
            val updated = def.copy(auth = def.auth.copy(oauthClientId = clientId))
            val saved = manager.updateServer(updated)
            if (saved is McpServerActionResult.Error) {
                return fail(saved.message ?: "Could not save the registered client id.")
            }
        }

        // 3. PKCE + state (memory only), build the request, open the Custom Tab.
        val verifier = McpPkce.createVerifier()
        val challenge = McpPkce.challengeS256(verifier)
        val state = McpPkce.createState()
        val authorizationUrl = try {
            oauthClient.buildAuthorizationRequest(
                metadata = metadata,
                clientId = clientId,
                resource = resource,
                scopes = def.auth.oauthScopes?.split(Regex("\\s+"))?.filter { it.isNotBlank() }.orEmpty(),
                state = state,
                codeChallenge = challenge
            )
        } catch (e: McpOAuthException) {
            return fail(e.message ?: "Could not build the authorization request.")
        }

        val deferred = McpOAuthCoordinator.begin(state, McpOAuthClient.REDIRECT_URI)
        val opened = McpOAuthBrowser.launch(context, Uri.parse(authorizationUrl))
        if (!opened) {
            McpOAuthCoordinator.cancel()
            return fail("No browser is available to complete authorization.")
        }

        // 4. Await the redirect (or timeout/cancel).
        val callback = withTimeoutOrNull(AUTH_TIMEOUT_MS) { deferred.await() }
        if (callback == null) {
            McpOAuthCoordinator.cancel()
            return fail("Authorization was cancelled or timed out. Nothing was saved.")
        }

        // 5. Validate redirect + state, then exchange the code for tokens.
        val result = oauthClient.parseCallback(callback, state)
        return when (result) {
            is McpOAuthCallbackResult.Rejected -> fail(result.reason)
            is McpOAuthCallbackResult.Denied ->
                fail("Authorization was not granted (${result.error})." +
                    (result.description?.let { " $it" } ?: ""))
            is McpOAuthCallbackResult.Success -> {
                val tokens = try {
                    oauthClient.exchangeCode(
                        metadata = metadata,
                        clientId = clientId,
                        code = result.code,
                        codeVerifier = verifier,
                        resource = resource
                    )
                } catch (e: McpOAuthException) {
                    return fail(e.message ?: "Token exchange failed.")
                }
                val secrets = managerServerSecrets()
                    ?: return fail("Encrypted token storage is unavailable.")
                McpOAuthTokenVault(secrets, now = now).save(def.id, tokens)
                "Authorized. Tokens are stored in encrypted storage."
            }
        }
    }

    /** Disconnect: best-effort revocation, then credential deletion. Sanitized outcome. */
    suspend fun disconnect(def: McpServerDefinition): String = withContext(Dispatchers.IO) {
        try {
            val secrets = managerServerSecrets() ?: return@withContext "Encrypted token storage is unavailable."
            val handle = McpOAuthHandle(def.id, secrets, oauthClient, McpOAuthTokenVault(secrets, now = now))
            handle.disconnect()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            fail(e.message ?: "Disconnect failed.")
        }
    }

    /** Current authorization status for display. */
    fun status(def: McpServerDefinition): McpOAuthStatus {
        val secrets = managerServerSecrets() ?: return McpOAuthStatus(McpOAuthStatusKind.NONE)
        return McpOAuthTokenVault(secrets, now = now).status(def.id)
    }

    private fun managerServerSecrets(): McpSecretStore? =
        runCatching { manager.secretStore }.getOrNull()

    private fun fail(message: String): String =
        McpSanitizer.sanitizeDetail(McpSanitizer.redactSecrets(message), 300)

    private fun originOf(url: String): String = try {
        val uri = java.net.URI(url)
        val scheme = uri.scheme ?: "https"
        val host = uri.host ?: url
        val port = if (uri.port != -1) ":${uri.port}" else ""
        "$scheme://$host$port"
    } catch (_: Exception) {
        url
    }
}
