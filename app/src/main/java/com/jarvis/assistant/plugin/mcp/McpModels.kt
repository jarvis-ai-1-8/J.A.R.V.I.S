package com.jarvis.assistant.plugin.mcp

import java.net.URI
import java.util.Locale
import java.util.UUID

enum class McpTransportType {
    STREAMABLE_HTTP,
    STDIO_MANAGED
}

enum class McpServerStatus {
    DISCONNECTED,
    CONNECTING,
    CONNECTED,
    ERROR,
    DISABLED
}

enum class McpAuthType {
    NONE,
    BEARER_TOKEN,
    OAUTH
}

data class McpHeader(
    val name: String,
    val value: String,
    val secret: Boolean = false
)

data class McpAuthConfig(
    val type: McpAuthType = McpAuthType.NONE,
    val bearerToken: String? = null,
    val oauthClientId: String? = null,
    val oauthAuthorizationUrl: String? = null,
    val oauthTokenUrl: String? = null,
    val oauthScopes: String? = null
) {
    fun sanitizedForMetadata(): McpAuthConfig = copy(
        bearerToken = null,
        oauthClientId = oauthClientId?.trim()?.ifBlank { null }
    )
}

data class McpEnvVar(
    val name: String,
    val value: String,
    val secret: Boolean = false
)

data class McpServerDefinition(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val transport: McpTransportType = McpTransportType.STREAMABLE_HTTP,
    val endpoint: String? = null,
    val enabled: Boolean = true,
    val auth: McpAuthConfig = McpAuthConfig(),
    val headers: List<McpHeader> = emptyList(),
    val environment: List<McpEnvVar> = emptyList(),
    val command: String? = null,
    val args: List<String> = emptyList(),
    val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    val allowLocalhostHttp: Boolean = false,
    val createdAtMs: Long = 0L,
    val updatedAtMs: Long = 0L
) {
    companion object {
        const val DEFAULT_TIMEOUT_MS = 30_000L
        const val MIN_TIMEOUT_MS = 1_000L
        const val MAX_TIMEOUT_MS = 120_000L
        const val MAX_NAME_LENGTH = 80
        const val MAX_HEADERS = 20
        const val MAX_ENV_VARS = 30
        const val MAX_ARGS = 20
    }

    fun normalized(): McpServerDefinition = copy(
        id = id.trim(),
        name = name.trim(),
        endpoint = endpoint?.trim(),
        headers = headers.map { it.copy(name = it.name.trim(), value = it.value) }
            .filter { it.name.isNotBlank() },
        environment = environment.map { it.copy(name = it.name.trim(), value = it.value) }.filter { it.name.isNotBlank() },
        command = command?.trim()?.ifBlank { null },
        args = args.map { it.trim() }.filter { it.isNotBlank() },
        timeoutMs = timeoutMs.coerceIn(MIN_TIMEOUT_MS, MAX_TIMEOUT_MS)
    )

    fun validate(): McpValidationResult {
        val def = normalized()
        val errors = mutableListOf<String>()
        if (def.id.isBlank()) errors.add("Server id is required.")
        runCatching { UUID.fromString(def.id) }.onFailure { errors.add("Server id must be a valid UUID.") }
        if (def.name.isBlank()) errors.add("Server name is required.")
        if (def.name.length > MAX_NAME_LENGTH) errors.add("Server name is too long.")
        if (def.timeoutMs !in MIN_TIMEOUT_MS..MAX_TIMEOUT_MS) errors.add("Timeout must be between $MIN_TIMEOUT_MS and $MAX_TIMEOUT_MS ms.")

        when (def.transport) {
            McpTransportType.STREAMABLE_HTTP -> validateHttp(def, errors)
            McpTransportType.STDIO_MANAGED -> validateStdio(def, errors)
        }

        if (def.headers.size > MAX_HEADERS) errors.add("Too many headers.")
        val headerNames = mutableSetOf<String>()
        for (h in def.headers) {
            val name = h.name.trim()
            if (name.isBlank()) errors.add("Header name cannot be blank.")
            if (!HEADER_NAME_REGEX.matches(name)) errors.add("Invalid header name: $name")
            val lower = name.lowercase(Locale.ROOT)
            if (!headerNames.add(lower)) errors.add("Duplicate header: $name")
            if (lower in BLOCKED_HEADERS) errors.add("Header not allowed: $name")
            if (h.value.contains('\n') || h.value.contains('\r')) errors.add("Header value contains invalid characters.")
        }

        if (def.environment.size > MAX_ENV_VARS) errors.add("Too many environment variables.")
        val envNames = mutableSetOf<String>()
        for (env in def.environment) {
            if (!ENV_NAME_REGEX.matches(env.name)) errors.add("Invalid environment variable name: ${env.name}")
            if (!envNames.add(env.name)) errors.add("Duplicate environment variable: ${env.name}")
            if (env.value.contains('\u0000') || env.value.contains('\n') || env.value.contains('\r')) errors.add("Environment value contains invalid characters.")
        }

        if (def.args.size > MAX_ARGS) errors.add("Too many command arguments.")
        if (def.args.any { it.contains('\u0000') }) errors.add("Command argument contains invalid characters.")

        return McpValidationResult(errors.isEmpty(), errors)
    }

    private fun validateHttp(def: McpServerDefinition, errors: MutableList<String>) {
        val endpoint = def.endpoint
        if (endpoint.isNullOrBlank()) {
            errors.add("Endpoint is required for HTTP transport.")
            return
        }
        val uri = try { URI(endpoint) } catch (_: Exception) { null }
        if (uri == null) {
            errors.add("Endpoint must be a valid URL.")
            return
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.lowercase(Locale.ROOT)
        if (scheme != "https" && !(scheme == "http" && def.allowLocalhostHttp && host.isLocalhost())) {
            errors.add("HTTP transport requires https (http is allowed only for localhost when explicitly enabled).")
        }
        if (host.isNullOrBlank()) errors.add("Endpoint host is required.")
        if (!uri.userInfo.isNullOrBlank()) errors.add("Endpoint must not contain credentials.")
        if (!uri.rawFragment.isNullOrEmpty()) errors.add("Endpoint must not contain a fragment.")
        if (host != null && !host.isLocalhost() && host.isPrivateOrReservedHost()) {
            errors.add("Endpoint host is not allowed.")
        }
        if (def.command != null || def.args.isNotEmpty()) {
            errors.add("Command/args are not used for HTTP transport.")
        }
    }

    private fun validateStdio(def: McpServerDefinition, errors: MutableList<String>) {
        // Phase 2 foundation: stdio managed transport is modeled but not executable.
        if (def.command.isNullOrBlank()) errors.add("Managed command is required for STDIO transport.")
        if (!def.endpoint.isNullOrBlank()) errors.add("Endpoint is not used for STDIO transport.")
        if (def.auth.type == McpAuthType.OAUTH) errors.add("OAuth is not supported for STDIO transport.")
    }

    private fun String?.isLocalhost(): Boolean {
        val h = this?.lowercase(Locale.ROOT) ?: return false
        return h == "localhost" || h == "127.0.0.1" || h == "::1"
    }

    private fun String.isPrivateOrReservedHost(): Boolean {
        val host = lowercase(Locale.ROOT)
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true
        val ipv4 = parseIpv4(host) ?: return false
        val (a, b) = ipv4[0] to ipv4[1]
        return a == 10 ||
            a == 127 ||
            a == 0 ||
            (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) ||
            (a == 192 && b == 168) ||
            (a == 100 && b in 64..127) ||
            a >= 224
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val nums = IntArray(4)
        for (i in 0..3) {
            val p = parts[i]
            if (p.isEmpty() || p.any { !it.isDigit() }) return null
            val n = p.toIntOrNull() ?: return null
            if (n !in 0..255) return null
            nums[i] = n
        }
        return nums
    }
}

private val HEADER_NAME_REGEX = Regex("^[A-Za-z0-9!#$%&'*+.^_`|~-]+$")
private val ENV_NAME_REGEX = Regex("^[A-Za-z_][A-Za-z0-9_]*$")
private val BLOCKED_HEADERS = setOf(
    "host", "content-length", "connection", "transfer-encoding", "upgrade",
    "proxy-authorization", "proxy-authenticate", "te", "trailer"
)

data class McpValidationResult(
    val ok: Boolean,
    val errors: List<String> = emptyList()
)

data class McpToolDescriptor(
    val serverId: String,
    val name: String,
    val title: String? = null,
    val description: String? = null,
    val inputSchemaJson: String? = null,
    val outputSchemaJson: String? = null
)

data class McpServerCapabilities(
    val tools: Boolean = false,
    val toolsListChanged: Boolean = false,
    val resources: Boolean = false,
    val resourcesListChanged: Boolean = false,
    val prompts: Boolean = false,
    val promptsListChanged: Boolean = false,
    val rawJson: String? = null
)

data class McpConnectionResult(
    val ok: Boolean,
    val serverId: String,
    val status: McpServerStatus,
    val protocolVersion: String? = null,
    val sessionId: String? = null,
    val capabilities: McpServerCapabilities? = null,
    val tools: List<McpToolDescriptor> = emptyList(),
    val message: String? = null
)
