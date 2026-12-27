package com.jarvis.assistant.plugin.mcp

import org.json.JSONObject

/**
 * Minimal MCP client facade for foundation phase.
 * Supports HTTP Streamable transport initialization, tool discovery and tool calls.
 * STDIO managed transport is intentionally not executable in this phase.
 */
class McpClient(
    private val definition: McpServerDefinition,
    private val transport: McpHttpTransport = McpHttpTransport(definition),
    /** Set when this client was wrapped for an OAuth-protected server (Phase 9). */
    val oauthHandle: McpOAuthHandle? = null
) {
    /**
     * Returns a client for the same server whose transport pulls its
     * `Authorization: Bearer` header from [handle] (refreshing expired tokens first).
     * Used by [McpServerManager] only when the server's auth type is [McpAuthType.OAUTH];
     * every other server keeps the untouched default client.
     */
    fun withOAuth(handle: McpOAuthHandle): McpClient =
        McpClient(
            definition,
            McpHttpTransport(definition, accessTokenProvider = { handle.validAccessToken() }),
            handle
        )
    suspend fun connectAndDiscoverTools(): McpConnectionResult {
        val def = definition.normalized()
        val validation = def.validate()
        if (!validation.ok) {
            return McpConnectionResult(false, def.id, McpServerStatus.ERROR, message = validation.errors.joinToString(" "))
        }
        if (!def.enabled) {
            return McpConnectionResult(false, def.id, McpServerStatus.DISABLED, message = "Server is disabled.")
        }
        if (def.transport != McpTransportType.STREAMABLE_HTTP) {
            return McpConnectionResult(false, def.id, McpServerStatus.ERROR, message = "Transport ${def.transport} is not implemented in Phase 2.")
        }

        return try {
            val init = transport.initialize()
            val tools = mutableListOf<McpToolDescriptor>()
            var cursor: String? = null
            var pages = 0
            do {
                val page = transport.listTools(cursor)
                tools.addAll(page.tools)
                cursor = page.nextCursor
                pages++
            } while (!cursor.isNullOrBlank() && pages < 20)
            McpConnectionResult(
                ok = true,
                serverId = def.id,
                status = McpServerStatus.CONNECTED,
                protocolVersion = init.protocolVersion,
                sessionId = init.sessionId,
                capabilities = init.capabilities,
                tools = tools,
                message = "Connected. Discovered ${tools.size} tool(s)."
            )
        } catch (e: McpSessionExpiredException) {
            // One safe reconnect attempt.
            reconnectAndDiscover(def)
        } catch (e: Exception) {
            McpConnectionResult(false, def.id, McpServerStatus.ERROR, message = safeMessage(e))
        }
    }

    suspend fun callTool(name: String, arguments: JSONObject = JSONObject()): Result<McpToolCallResult> {
        val def = definition.normalized()
        val validation = def.validate()
        if (!validation.ok) return Result.failure(McpSecurityException(validation.errors.joinToString(" ")))
        if (def.transport != McpTransportType.STREAMABLE_HTTP) {
            return Result.failure(McpTransportException("Transport ${def.transport} is not implemented in Phase 2."))
        }
        return try {
            // Streamable HTTP servers may require a session (Mcp-Session-Id) on every
            // non-initialize request; always complete the handshake before the first call.
            if (!transport.isInitialized) transport.initialize()
            Result.success(transport.callTool(name, arguments))
        } catch (e: McpSessionExpiredException) {
            try {
                transport.initialize()
                Result.success(transport.callTool(name, arguments))
            } catch (retry: Exception) {
                Result.failure(retry)
            }
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun reconnectAndDiscover(def: McpServerDefinition): McpConnectionResult {
        return try {
            val init = transport.initialize()
            val tools = mutableListOf<McpToolDescriptor>()
            var cursor: String? = null
            var pages = 0
            do {
                val page = transport.listTools(cursor)
                tools.addAll(page.tools)
                cursor = page.nextCursor
                pages++
            } while (!cursor.isNullOrBlank() && pages < 20)
            McpConnectionResult(
                ok = true,
                serverId = def.id,
                status = McpServerStatus.CONNECTED,
                protocolVersion = init.protocolVersion,
                sessionId = init.sessionId,
                capabilities = init.capabilities,
                tools = tools,
                message = "Reconnected. Discovered ${tools.size} tool(s)."
            )
        } catch (e: Exception) {
            McpConnectionResult(false, def.id, McpServerStatus.ERROR, message = safeMessage(e))
        }
    }

    private fun safeMessage(e: Exception): String = when (e) {
        is McpSecurityException -> e.message ?: "MCP security validation failed."
        is McpTimeoutException -> e.message ?: "MCP request timed out."
        is McpCancelledException -> e.message ?: "MCP request cancelled."
        is McpRemoteException -> "MCP server error (${e.code})."
        is McpProtocolException -> "MCP protocol error."
        is McpTransportException -> e.message ?: "MCP transport error."
        is McpException -> e.message ?: "MCP error."
        else -> "MCP request failed."
    }
}
