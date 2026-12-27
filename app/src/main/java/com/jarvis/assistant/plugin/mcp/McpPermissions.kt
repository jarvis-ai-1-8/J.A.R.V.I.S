package com.jarvis.assistant.plugin.mcp

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import java.util.Locale

enum class McpToolPermission {
    ALLOW,
    ASK,
    DENY
}

data class McpToolPolicy(
    val toolName: String,
    val permission: McpToolPermission = McpToolPermission.ASK
)

data class McpServerPermissionPolicy(
    val serverId: String,
    val serverEnabled: Boolean = true,
    val defaultToolPermission: McpToolPermission = McpToolPermission.ASK,
    val toolPolicies: Map<String, McpToolPermission> = emptyMap(),
    val updatedAtMs: Long = 0L
) {
    fun permissionFor(toolName: String, descriptor: McpToolDescriptor? = null): McpToolPermission {
        if (!serverEnabled) return McpToolPermission.DENY
        val explicit = toolPolicies[toolName]
        if (explicit != null) {
            // Safety: destructive/sensitive tools must never silently become allowed.
            return if (explicit == McpToolPermission.ALLOW && isSensitiveTool(toolName, descriptor)) {
                McpToolPermission.ASK
            } else {
                explicit
            }
        }
        return if (isSensitiveTool(toolName, descriptor)) McpToolPermission.ASK else defaultToolPermission
    }
}

interface McpPermissionStateStore {
    fun read(): String?
    fun write(value: String)
}

class SharedPrefsMcpPermissionStateStore(
    context: Context,
    prefsName: String = "jarvis_mcp_permissions"
) : McpPermissionStateStore {
    private val prefs: SharedPreferences = context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)
    override fun read(): String? = prefs.getString(KEY, null)
    override fun write(value: String) { prefs.edit().putString(KEY, value).apply() }
    companion object { private const val KEY = "mcp_permissions_v1" }
}

class InMemoryMcpPermissionStateStore(initial: String? = null) : McpPermissionStateStore {
    private var value: String? = initial
    override fun read(): String? = value
    override fun write(value: String) { this.value = value }
}

private data class McpPermissionPayload(
    val schemaVersion: Int = McpPermissionStore.SCHEMA_VERSION,
    val servers: List<McpServerPermissionPolicy> = emptyList()
)

class McpPermissionStore(
    private val store: McpPermissionStateStore,
    private val gson: Gson = Gson(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    companion object { const val SCHEMA_VERSION = 1 }

    @Synchronized
    fun get(serverId: String): McpServerPermissionPolicy {
        return load().servers.find { it.serverId == serverId }
            ?: McpServerPermissionPolicy(serverId = serverId)
    }

    @Synchronized
    fun setServerEnabled(serverId: String, enabled: Boolean): McpServerPermissionPolicy {
        val current = get(serverId)
        return save(current.copy(serverEnabled = enabled, updatedAtMs = now()))
    }

    @Synchronized
    fun setDefaultToolPermission(serverId: String, permission: McpToolPermission): McpServerPermissionPolicy {
        // Unknown tools default to ASK. Never default to ALLOW.
        val safe = if (permission == McpToolPermission.ALLOW) McpToolPermission.ASK else permission
        val current = get(serverId)
        return save(current.copy(defaultToolPermission = safe, updatedAtMs = now()))
    }

    @Synchronized
    fun setToolPermission(serverId: String, toolName: String, permission: McpToolPermission, descriptor: McpToolDescriptor? = null): McpServerPermissionPolicy {
        val normalizedName = toolName.trim()
        require(normalizedName.isNotBlank()) { "Tool name is required." }
        val safePermission = if (permission == McpToolPermission.ALLOW && isSensitiveTool(normalizedName, descriptor)) {
            McpToolPermission.ASK
        } else {
            permission
        }
        val current = get(serverId)
        val updated = current.toolPolicies.toMutableMap()
        updated[normalizedName] = safePermission
        return save(current.copy(toolPolicies = updated, updatedAtMs = now()))
    }

    @Synchronized
    fun removeToolPermission(serverId: String, toolName: String): McpServerPermissionPolicy {
        val current = get(serverId)
        val updated = current.toolPolicies.toMutableMap()
        updated.remove(toolName)
        return save(current.copy(toolPolicies = updated, updatedAtMs = now()))
    }

    @Synchronized
    fun clearServer(serverId: String) {
        val payload = load()
        savePayload(payload.copy(servers = payload.servers.filterNot { it.serverId == serverId }))
    }

    @Synchronized
    fun list(): List<McpServerPermissionPolicy> = load().servers

    private fun save(policy: McpServerPermissionPolicy): McpServerPermissionPolicy {
        val payload = load()
        val others = payload.servers.filterNot { it.serverId == policy.serverId }
        savePayload(payload.copy(servers = (others + policy).sortedBy { it.serverId }))
        return policy
    }

    private fun load(): McpPermissionPayload {
        val raw = store.read() ?: return McpPermissionPayload()
        return try {
            val type = object : TypeToken<McpPermissionPayload>() {}.type
            val parsed: McpPermissionPayload? = gson.fromJson(raw, type)
            val payload = parsed ?: McpPermissionPayload()
            if (payload.schemaVersion != SCHEMA_VERSION) McpPermissionPayload() else payload
        } catch (_: Exception) {
            McpPermissionPayload()
        }
    }

    private fun savePayload(payload: McpPermissionPayload) {
        store.write(gson.toJson(payload.copy(schemaVersion = SCHEMA_VERSION)))
    }
}

fun isSensitiveTool(toolName: String, descriptor: McpToolDescriptor? = null): Boolean {
    val haystack = buildString {
        append(toolName)
        append(' ')
        append(descriptor?.title.orEmpty())
        append(' ')
        append(descriptor?.description.orEmpty())
    }.lowercase(Locale.ROOT)

    val sensitiveTokens = listOf(
        "delete", "remove", "drop", "destroy", "wipe", "erase",
        "send", "post", "publish", "email", "message", "notify",
        "write", "update", "edit", "patch", "put", "create", "insert", "upload",
        "execute", "run", "shell", "command", "terminal", "install",
        "pay", "purchase", "buy", "transfer", "invoice", "billing",
        "admin", "permission", "grant", "revoke", "token", "secret", "password",
        "share", "invite"
    )
    return sensitiveTokens.any { token -> haystack.contains(token) }
}
