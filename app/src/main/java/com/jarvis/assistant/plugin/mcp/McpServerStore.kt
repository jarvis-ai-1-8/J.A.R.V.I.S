package com.jarvis.assistant.plugin.mcp

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken
import com.jarvis.assistant.plugin.github.SecureTokenStore
import com.jarvis.assistant.plugin.github.TokenStore
import java.util.UUID

interface McpServerMetadataStore {
    fun read(): String?
    fun write(value: String)
}

class SharedPrefsMcpServerMetadataStore(
    context: Context,
    prefsName: String = "jarvis_mcp_servers"
) : McpServerMetadataStore {
    private val prefs: SharedPreferences =
        context.getSharedPreferences(prefsName, Context.MODE_PRIVATE)

    override fun read(): String? = prefs.getString(KEY_DATA, null)
    override fun write(value: String) { prefs.edit().putString(KEY_DATA, value).apply() }

    companion object {
        private const val KEY_DATA = "mcp_servers_v1"
    }
}

class InMemoryMcpServerMetadataStore(initial: String? = null) : McpServerMetadataStore {
    private var value: String? = initial
    override fun read(): String? = value
    override fun write(value: String) { this.value = value }
}

/**
 * Stores MCP server secrets (bearer tokens, secret header values, secret env values).
 * Metadata store must never contain these values.
 */
class McpSecretStore(
    private val tokenStore: TokenStore
) {
    constructor(context: Context, prefsName: String = "jarvis_mcp_secrets") :
        this(SecureTokenStore(context, prefsName))

    fun putBearerToken(serverId: String, token: String?) = putOrRemove(key(serverId, "auth_bearer"), token)
    fun getBearerToken(serverId: String): String? = tokenStore.getString(key(serverId, "auth_bearer"))

    fun putHeaderSecret(serverId: String, headerName: String, value: String?) =
        putOrRemove(key(serverId, "header_${normalize(headerName)}"), value)
    fun getHeaderSecret(serverId: String, headerName: String): String? =
        tokenStore.getString(key(serverId, "header_${normalize(headerName)}"))

    fun putEnvSecret(serverId: String, name: String, value: String?) =
        putOrRemove(key(serverId, "env_${normalize(name)}"), value)
    fun getEnvSecret(serverId: String, name: String): String? =
        tokenStore.getString(key(serverId, "env_${normalize(name)}"))

    /** OAuth 2.1 token blob (JSON, see [McpOAuthTokenVault]) — encrypted, never in metadata. */
    fun putOAuthTokens(serverId: String, json: String?) = putOrRemove(key(serverId, "oauth_tokens"), json)
    fun getOAuthTokens(serverId: String): String? = tokenStore.getString(key(serverId, "oauth_tokens"))

    fun clearServer(serverId: String, headerNames: Collection<String> = emptyList(), envNames: Collection<String> = emptyList()) {
        tokenStore.remove(key(serverId, "auth_bearer"))
        tokenStore.remove(key(serverId, "oauth_tokens"))
        headerNames.forEach { tokenStore.remove(key(serverId, "header_${normalize(it)}")) }
        envNames.forEach { tokenStore.remove(key(serverId, "env_${normalize(it)}")) }
    }

    private fun putOrRemove(key: String, value: String?) {
        val trimmed = value?.trim().orEmpty()
        if (trimmed.isBlank()) tokenStore.remove(key) else tokenStore.putString(key, trimmed)
    }

    private fun key(serverId: String, suffix: String): String = "mcp.${serverId.trim()}.$suffix"
    private fun normalize(name: String): String = name.trim().lowercase()
}

private data class McpServerStorePayload(
    val schemaVersion: Int = McpServerStore.SCHEMA_VERSION,
    val servers: List<McpServerRecord> = emptyList()
)

private data class McpServerRecord(
    val id: String,
    val name: String,
    val transport: String = McpTransportType.STREAMABLE_HTTP.name,
    val endpoint: String? = null,
    val enabled: Boolean = true,
    val authType: String = McpAuthType.NONE.name,
    // Phase 9: non-secret OAuth metadata (public client id, endpoints, scopes).
    // Tokens themselves never live here — only in the encrypted secret store.
    val oauthClientId: String? = null,
    val oauthAuthorizationUrl: String? = null,
    val oauthTokenUrl: String? = null,
    val oauthScopes: String? = null,
    val headers: List<McpHeaderRecord> = emptyList(),
    val environment: List<McpEnvRecord> = emptyList(),
    val command: String? = null,
    val args: List<String> = emptyList(),
    val timeoutMs: Long = McpServerDefinition.DEFAULT_TIMEOUT_MS,
    val allowLocalhostHttp: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
)

private data class McpHeaderRecord(
    val name: String,
    val value: String? = null,
    val secret: Boolean = false
)

private data class McpEnvRecord(
    val name: String,
    val value: String? = null,
    val secret: Boolean = false
)

class McpServerStore(
    private val metadataStore: McpServerMetadataStore,
    /** Exposed so the manager can build OAuth handles over the same encrypted store. */
    val secretStore: McpSecretStore,
    private val gson: Gson = Gson(),
    private val now: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        const val SCHEMA_VERSION = 1
    }

    @Synchronized
    fun list(): List<McpServerDefinition> = loadPayload().servers.mapNotNull { it.toDefinitionOrNull() }

    @Synchronized
    fun get(serverId: String): McpServerDefinition? = list().find { it.id == serverId }

    @Synchronized
    fun upsert(definition: McpServerDefinition): Result<McpServerDefinition> {
        val normalized = definition.normalized().let {
            val created = if (it.createdAtMs > 0) it.createdAtMs else now()
            it.copy(id = it.id.ifBlank { UUID.randomUUID().toString() }, createdAtMs = created, updatedAtMs = now())
        }
        val validation = normalized.validate()
        if (!validation.ok) {
            return Result.failure(IllegalArgumentException(validation.errors.joinToString(" ")))
        }

        val existing = loadPayload().servers.toMutableList()
        val idx = existing.indexOfFirst { it.id == normalized.id }
        val previous = existing.getOrNull(idx)
        val toSave = normalized.copy(createdAtMs = previous?.createdAtMs?.takeIf { it > 0 } ?: normalized.createdAtMs)

        // Clean up removed secret-bearing entries.
        if (previous != null) {
            val oldSecretHeaders = previous.headers.filter { it.secret }.map { it.name }
            val newSecretHeaders = toSave.headers.filter { it.secret }.map { it.name }.toSet()
            oldSecretHeaders.filterNot { it.lowercase() in newSecretHeaders.map(String::lowercase).toSet() }
                .forEach { secretStore.putHeaderSecret(toSave.id, it, null) }
            val oldSecretEnvs = previous.environment.filter { it.secret }.map { it.name }
            val newSecretEnvs = toSave.environment.filter { it.secret }.map { it.name }.toSet()
            oldSecretEnvs.filterNot { it in newSecretEnvs }.forEach { secretStore.putEnvSecret(toSave.id, it, null) }
        }

        persistSecrets(toSave)
        val record = toSave.toRecord()
        if (idx >= 0) existing[idx] = record else existing.add(record)
        savePayload(McpServerStorePayload(SCHEMA_VERSION, existing.sortedBy { it.name.lowercase() }))
        return Result.success(toSave)
    }

    @Synchronized
    fun delete(serverId: String): Boolean {
        val payload = loadPayload()
        val existing = payload.servers.find { it.id == serverId } ?: return false
        secretStore.clearServer(
            serverId,
            headerNames = existing.headers.filter { it.secret }.map { it.name },
            envNames = existing.environment.filter { it.secret }.map { it.name }
        )
        val remaining = payload.servers.filterNot { it.id == serverId }
        savePayload(payload.copy(servers = remaining))
        return true
    }

    private fun persistSecrets(def: McpServerDefinition) {
        when (def.auth.type) {
            McpAuthType.BEARER_TOKEN -> secretStore.putBearerToken(def.id, def.auth.bearerToken)
            else -> secretStore.putBearerToken(def.id, null)
        }
        def.headers.forEach { h ->
            if (h.secret) secretStore.putHeaderSecret(def.id, h.name, h.value)
            else secretStore.putHeaderSecret(def.id, h.name, null)
        }
        def.environment.forEach { env ->
            if (env.secret) secretStore.putEnvSecret(def.id, env.name, env.value)
            else secretStore.putEnvSecret(def.id, env.name, null)
        }
    }

    private fun McpServerDefinition.toRecord(): McpServerRecord {
        return McpServerRecord(
            id = id,
            name = name,
            transport = transport.name,
            endpoint = endpoint,
            enabled = enabled,
            authType = auth.type.name,
            oauthClientId = auth.oauthClientId?.trim()?.ifBlank { null },
            oauthAuthorizationUrl = auth.oauthAuthorizationUrl?.trim()?.ifBlank { null },
            oauthTokenUrl = auth.oauthTokenUrl?.trim()?.ifBlank { null },
            oauthScopes = auth.oauthScopes?.trim()?.ifBlank { null },
            headers = headers.map { McpHeaderRecord(name = it.name, value = if (it.secret) null else it.value, secret = it.secret) },
            environment = environment.map { McpEnvRecord(name = it.name, value = if (it.secret) null else it.value, secret = it.secret) },
            command = command,
            args = args,
            timeoutMs = timeoutMs,
            allowLocalhostHttp = allowLocalhostHttp,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs
        )
    }

    private fun McpServerRecord.toDefinitionOrNull(): McpServerDefinition? {
        val transportEnum = runCatching { McpTransportType.valueOf(transport) }.getOrNull() ?: return null
        val authTypeEnum = runCatching { McpAuthType.valueOf(authType) }.getOrNull() ?: McpAuthType.NONE
        val headerModels = headers.mapNotNull { rec ->
            val name = rec.name.trim().ifBlank { return@mapNotNull null }
            val value = if (rec.secret) secretStore.getHeaderSecret(id, name).orEmpty() else rec.value.orEmpty()
            McpHeader(name = name, value = value, secret = rec.secret)
        }
        val envModels = environment.mapNotNull { rec ->
            val name = rec.name.trim().ifBlank { return@mapNotNull null }
            val value = if (rec.secret) secretStore.getEnvSecret(id, name).orEmpty() else rec.value.orEmpty()
            McpEnvVar(name = name, value = value, secret = rec.secret)
        }
        val bearer = secretStore.getBearerToken(id)
        return McpServerDefinition(
            id = id,
            name = name,
            transport = transportEnum,
            endpoint = endpoint,
            enabled = enabled,
            auth = McpAuthConfig(
                type = authTypeEnum,
                bearerToken = bearer,
                oauthClientId = oauthClientId,
                oauthAuthorizationUrl = oauthAuthorizationUrl,
                oauthTokenUrl = oauthTokenUrl,
                oauthScopes = oauthScopes
            ),
            headers = headerModels,
            environment = envModels,
            command = command,
            args = args,
            timeoutMs = timeoutMs,
            allowLocalhostHttp = allowLocalhostHttp,
            createdAtMs = createdAtMs,
            updatedAtMs = updatedAtMs
        ).normalized()
    }

    private fun loadPayload(): McpServerStorePayload {
        val raw = metadataStore.read() ?: return McpServerStorePayload()
        return try {
            val type = object : TypeToken<McpServerStorePayload>() {}.type
            val parsed: McpServerStorePayload? = gson.fromJson(raw, type)
            val payload = parsed ?: McpServerStorePayload()
            when {
                payload.schemaVersion <= 0 -> McpServerStorePayload(SCHEMA_VERSION, emptyList())
                payload.schemaVersion > SCHEMA_VERSION -> McpServerStorePayload(SCHEMA_VERSION, emptyList())
                else -> payload
            }
        } catch (_: Exception) {
            McpServerStorePayload()
        }
    }

    private fun savePayload(payload: McpServerStorePayload) {
        metadataStore.write(gson.toJson(payload.copy(schemaVersion = SCHEMA_VERSION)))
    }
}
