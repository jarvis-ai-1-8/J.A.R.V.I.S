package com.jarvis.assistant.plugin.mcp

import android.content.Context
import java.util.concurrent.ConcurrentHashMap

data class McpServerState(
    val definition: McpServerDefinition,
    val status: McpServerStatus = McpServerStatus.DISCONNECTED,
    val lastError: String? = null,
    val lastConnectedAtMs: Long? = null,
    val lastToolCount: Int = 0,
    val discoveredTools: List<McpToolDescriptor> = emptyList()
)

sealed class McpServerActionResult {
    data class Success(val message: String, val state: McpServerState? = null) : McpServerActionResult()
    data class Error(val message: String, val state: McpServerState? = null) : McpServerActionResult()
}

/**
 * Phase 3 MCP server lifecycle manager.
 *
 * - Validates and persists server definitions via [McpServerStore].
 * - Stores secrets via [McpSecretStore] (never in metadata).
 * - Tracks connection status/tool discovery in-memory (process-wide, so every UI/service
 *   instance sees the same connection state).
 * - Manages per-server/per-tool permission policy via [McpPermissionStore].
 *
 * Phase 6: [executeTool] runs a single `tools/call` over the Streamable HTTP transport with a
 * second, defense-in-depth DENY check. It does NOT expose tools to Gemini — that is
 * [McpToolRegistry]'s job — and it does NOT decide ASK/confirmation policy — that is
 * [McpToolExecutor]'s job.
 */
class McpServerManager(
    private val serverStore: McpServerStore,
    private val permissionStore: McpPermissionStore,
    private val now: () -> Long = { System.currentTimeMillis() },
    private val clientFactory: (McpServerDefinition) -> McpClient = { def -> McpClient(def) }
) {
    companion object {
        /**
         * Connection state is a fact about the server, not about one manager instance: the
         * Plugin Center UI and the conversation service create their own managers and must
         * both see CONNECTED servers (otherwise nothing could ever be declared or executed).
         */
        private val runtime = ConcurrentHashMap<String, McpServerState>()
    }

    constructor(context: Context) : this(
        serverStore = McpServerStore(
            metadataStore = SharedPrefsMcpServerMetadataStore(context.applicationContext),
            secretStore = McpSecretStore(context.applicationContext)
        ),
        permissionStore = McpPermissionStore(SharedPrefsMcpPermissionStateStore(context.applicationContext))
    )

    /** Same encrypted secret store the servers write to; used by the OAuth flow (Phase 9). */
    val secretStore: McpSecretStore
        get() = serverStore.secretStore

    @Synchronized
    fun listServers(): List<McpServerState> {
        return serverStore.list().map { def -> stateFor(def) }
    }

    @Synchronized
    fun getServer(serverId: String): McpServerState? {
        val def = serverStore.get(serverId) ?: return null
        return stateFor(def)
    }

    @Synchronized
    fun addServer(definition: McpServerDefinition): McpServerActionResult {
        val normalized = definition.normalized()
        val validation = normalized.validate()
        if (!validation.ok) return McpServerActionResult.Error(validation.errors.joinToString(" "))
        val saved = serverStore.upsert(normalized).getOrElse {
            return McpServerActionResult.Error(it.message ?: "Could not save MCP server.")
        }
        permissionStore.get(saved.id) // ensure default policy exists lazily
        val state = upsertRuntime(saved, status = if (saved.enabled) McpServerStatus.DISCONNECTED else McpServerStatus.DISABLED)
        return McpServerActionResult.Success("MCP server added.", state)
    }

    @Synchronized
    fun updateServer(definition: McpServerDefinition): McpServerActionResult {
        val existing = serverStore.get(definition.id)
            ?: return McpServerActionResult.Error("MCP server not found.")
        val normalized = definition.normalized().copy(id = existing.id, createdAtMs = existing.createdAtMs)
        val validation = normalized.validate()
        if (!validation.ok) return McpServerActionResult.Error(validation.errors.joinToString(" "))
        val saved = serverStore.upsert(normalized).getOrElse {
            return McpServerActionResult.Error(it.message ?: "Could not update MCP server.")
        }
        val current = runtime[saved.id]
        val nextStatus = when {
            !saved.enabled -> McpServerStatus.DISABLED
            current?.status == McpServerStatus.CONNECTED -> McpServerStatus.DISCONNECTED // config changed; require reconnect
            else -> McpServerStatus.DISCONNECTED
        }
        val state = upsertRuntime(
            saved,
            status = nextStatus,
            lastError = null,
            lastConnectedAt = current?.lastConnectedAtMs,
            toolCount = if (nextStatus == McpServerStatus.CONNECTED) current?.lastToolCount ?: 0 else 0,
            tools = if (nextStatus == McpServerStatus.CONNECTED) current?.discoveredTools ?: emptyList() else emptyList()
        )
        return McpServerActionResult.Success("MCP server updated.", state)
    }

    @Synchronized
    fun setServerEnabled(serverId: String, enabled: Boolean): McpServerActionResult {
        val def = serverStore.get(serverId) ?: return McpServerActionResult.Error("MCP server not found.")
        val saved = serverStore.upsert(def.copy(enabled = enabled)).getOrElse {
            return McpServerActionResult.Error(it.message ?: "Could not update MCP server.")
        }
        permissionStore.setServerEnabled(serverId, enabled)
        val state = upsertRuntime(
            saved,
            status = if (enabled) McpServerStatus.DISCONNECTED else McpServerStatus.DISABLED,
            lastError = null,
            lastConnectedAt = runtime[serverId]?.lastConnectedAtMs,
            toolCount = 0,
            tools = emptyList()
        )
        return McpServerActionResult.Success(if (enabled) "MCP server enabled." else "MCP server disabled.", state)
    }

    @Synchronized
    fun disconnectServer(serverId: String): McpServerActionResult {
        val def = serverStore.get(serverId) ?: return McpServerActionResult.Error("MCP server not found.")
        val state = upsertRuntime(
            def,
            status = if (def.enabled) McpServerStatus.DISCONNECTED else McpServerStatus.DISABLED,
            lastError = null,
            lastConnectedAt = runtime[serverId]?.lastConnectedAtMs,
            toolCount = 0,
            tools = emptyList()
        )
        return McpServerActionResult.Success("MCP server disconnected.", state)
    }

    @Synchronized
    fun deleteServer(serverId: String): McpServerActionResult {
        val def = serverStore.get(serverId) ?: return McpServerActionResult.Error("MCP server not found.")
        val removed = serverStore.delete(serverId)
        permissionStore.clearServer(serverId)
        runtime.remove(serverId)
        return if (removed) {
            McpServerActionResult.Success("MCP server deleted.")
        } else {
            McpServerActionResult.Error("MCP server could not be deleted.")
        }
    }

    suspend fun testConnection(serverId: String): McpServerActionResult {
        val def = serverStore.get(serverId) ?: return McpServerActionResult.Error("MCP server not found.")
        if (!def.enabled) {
            val state = upsertRuntime(def, status = McpServerStatus.DISABLED, lastError = "Server is disabled.", toolCount = 0, tools = emptyList())
            return McpServerActionResult.Error("MCP server is disabled.", state)
        }
        upsertRuntime(def, status = McpServerStatus.CONNECTING, lastError = null, lastConnectedAt = runtime[serverId]?.lastConnectedAtMs)

        val result = clientFor(def).connectAndDiscoverTools()
        val state = if (result.ok) {
            upsertRuntime(
                def,
                status = McpServerStatus.CONNECTED,
                lastError = null,
                lastConnectedAt = now(),
                toolCount = result.tools.size,
                tools = result.tools
            )
        } else {
            upsertRuntime(
                def,
                status = if (result.status == McpServerStatus.DISABLED) McpServerStatus.DISABLED else McpServerStatus.ERROR,
                lastError = sanitizeStatusMessage(result.message),
                lastConnectedAt = runtime[serverId]?.lastConnectedAtMs,
                toolCount = 0,
                tools = emptyList()
            )
        }
        return if (result.ok) {
            McpServerActionResult.Success(result.message ?: "Connected.", state)
        } else {
            McpServerActionResult.Error(result.message ?: "Connection failed.", state)
        }
    }

    suspend fun connectServer(serverId: String): McpServerActionResult = testConnection(serverId)

    fun getPermissionPolicy(serverId: String): McpServerPermissionPolicy = permissionStore.get(serverId)

    fun setToolPermission(serverId: String, toolName: String, permission: McpToolPermission, descriptor: McpToolDescriptor? = null): McpServerPermissionPolicy {
        val resolvedDescriptor = descriptor ?: runtime[serverId]?.discoveredTools?.find { it.name == toolName }
        return permissionStore.setToolPermission(serverId, toolName, permission, resolvedDescriptor)
    }

    fun setDefaultToolPermission(serverId: String, permission: McpToolPermission): McpServerPermissionPolicy {
        return permissionStore.setDefaultToolPermission(serverId, permission)
    }

    fun evaluateToolPermission(serverId: String, toolName: String, descriptor: McpToolDescriptor? = null): McpToolPermission {
        val def = serverStore.get(serverId) ?: return McpToolPermission.DENY
        if (!def.enabled) return McpToolPermission.DENY
        val resolvedDescriptor = descriptor ?: runtime[serverId]?.discoveredTools?.find { it.name == toolName }
        return permissionStore.get(serverId).permissionFor(toolName, resolvedDescriptor)
    }

    fun canExecuteTool(serverId: String, toolName: String, descriptor: McpToolDescriptor? = null): Boolean {
        return evaluateToolPermission(serverId, toolName, descriptor) == McpToolPermission.ALLOW
    }

    /**
     * Phase 6: runs one `tools/call` against a connected server over the Streamable HTTP
     * transport. Fails (never throws, except coroutine cancellation) when the server is
     * missing, disabled, not connected, on a non-executable transport, or when the permission
     * policy is DENY — a defense-in-depth check on top of [McpToolExecutor]'s gate.
     */
    suspend fun executeTool(serverId: String, toolName: String, arguments: org.json.JSONObject): Result<McpToolCallResult> {
        if (toolName.isBlank()) {
            return Result.failure(McpSecurityException("Tool name is required."))
        }
        val def = serverStore.get(serverId)
            ?: return Result.failure(McpSecurityException("MCP server not found."))
        if (!def.enabled) {
            return Result.failure(McpSecurityException("MCP server is disabled."))
        }
        if (def.transport != McpTransportType.STREAMABLE_HTTP) {
            return Result.failure(McpTransportException("Transport ${def.transport} is not executable."))
        }
        val state = getServer(serverId)
        if (state?.status != McpServerStatus.CONNECTED) {
            return Result.failure(McpTransportException("MCP server is not connected."))
        }
        if (evaluateToolPermission(serverId, toolName, state.discoveredTools.find { it.name == toolName }) == McpToolPermission.DENY) {
            return Result.failure(McpSecurityException("Tool execution is denied by permission policy."))
        }
        return clientFor(def).callTool(toolName, arguments)
    }

    /**
     * Phase 9: OAuth-protected servers get their client wrapped with a token handle over
     * the same encrypted secret store (refresh/expiry handled per request). Servers with
     * any other auth type get the factory's client untouched — behavior unchanged.
     */
    private fun clientFor(def: McpServerDefinition): McpClient {
        val base = clientFactory(def)
        if (def.auth.type != McpAuthType.OAUTH) return base
        return base.withOAuth(oauthHandleFor(def))
    }

    /** Shared OAuth HTTP client (bounded reads, SSRF-checked DNS) for per-request handles. */
    private val oauthHttp: McpOAuthHttp by lazy { McpOAuthHttp() }

    private fun oauthHandleFor(def: McpServerDefinition): McpOAuthHandle {
        val secrets = serverStore.secretStore
        return McpOAuthHandle(
            serverId = def.id,
            secrets = secrets,
            oauth = McpOAuthClient(oauthHttp),
            vault = McpOAuthTokenVault(secrets)
        )
    }

    private fun stateFor(def: McpServerDefinition): McpServerState {
        val existing = runtime[def.id]
        val status = when {
            !def.enabled -> McpServerStatus.DISABLED
            existing == null -> McpServerStatus.DISCONNECTED
            existing.status == McpServerStatus.DISABLED -> McpServerStatus.DISCONNECTED
            else -> existing.status
        }
        val state = McpServerState(
            definition = def,
            status = status,
            lastError = existing?.lastError,
            lastConnectedAtMs = existing?.lastConnectedAtMs,
            lastToolCount = existing?.lastToolCount ?: 0,
            discoveredTools = existing?.discoveredTools ?: emptyList()
        )
        runtime[def.id] = state
        return state
    }

    @Synchronized
    private fun upsertRuntime(
        def: McpServerDefinition,
        status: McpServerStatus,
        lastError: String? = null,
        lastConnectedAt: Long? = runtime[def.id]?.lastConnectedAtMs,
        toolCount: Int = runtime[def.id]?.lastToolCount ?: 0,
        tools: List<McpToolDescriptor> = runtime[def.id]?.discoveredTools ?: emptyList()
    ): McpServerState {
        val state = McpServerState(
            definition = def,
            status = status,
            lastError = lastError,
            lastConnectedAtMs = lastConnectedAt,
            lastToolCount = toolCount,
            discoveredTools = tools
        )
        runtime[def.id] = state
        return state
    }

    private fun sanitizeStatusMessage(message: String?): String? {
        if (message.isNullOrBlank()) return null
        return message
            .replace(Regex("(?i)(bearer\\s+)[^\\s,;]+"), "$1[REDACTED]")
            .replace(Regex("(?i)(api[_-]?key\\s*[:=]\\s*)[^\\s,;]+"), "$1[REDACTED]")
            .take(300)
    }
}
