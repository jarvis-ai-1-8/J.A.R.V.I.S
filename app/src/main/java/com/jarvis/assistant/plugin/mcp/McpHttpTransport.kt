package com.jarvis.assistant.plugin.mcp

import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.IOException
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.CancellableContinuation
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout

open class McpHttpTransport(
    private val definition: McpServerDefinition,
    private val baseClient: OkHttpClient = defaultClient(),
    private val codec: McpJsonRpcCodec = McpJsonRpcCodec(),
    private val allowPrivateHosts: Boolean = false,
    /**
     * DNS resolution hook. Both endpoint validation and the connection-time address check
     * go through it, so tests can deterministically simulate DNS answers (including
     * rebinding) without touching real DNS.
     */
    private val addressResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    /**
     * Phase 9: supplies the OAuth 2.1 access token for `Authorization: Bearer` when the
     * server's auth type is [McpAuthType.OAUTH]. Suspend so an expired token can be
     * refreshed (with rotation) before the request is built. Default: none — every
     * pre-Phase-9 code path behaves exactly as before.
     */
    private val accessTokenProvider: suspend () -> String? = { null }
) {
    companion object {
        const val PROTOCOL_VERSION = "2025-06-18"
        private const val MAX_RESPONSE_CHARS = 512_000
        private const val MAX_SSE_EVENTS = 200
        private val JSON_MEDIA = "application/json".toMediaType()

        fun defaultClient(): OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .callTimeout(0, TimeUnit.SECONDS) // per-request timeout handled by coroutine
            .followRedirects(false)
            .followSslRedirects(false)
            .build()

        fun parseSseForResponse(body: String, expectedId: Long, codec: McpJsonRpcCodec = McpJsonRpcCodec()): McpJsonRpcMessage.Response? {
            val lines = body.replace("\r\n", "\n").replace('\r', '\n').split('\n')
            val data = StringBuilder()
            var events = 0
            fun flush(): McpJsonRpcMessage.Response? {
                if (data.isEmpty()) return null
                val payload = data.toString().trim()
                data.clear()
                if (payload.isBlank() || payload == "[DONE]") return null
                events++
                if (events > MAX_SSE_EVENTS) throw McpProtocolException("SSE response exceeded event limit.")
                val msg = codec.parseMessage(payload)
                return (msg as? McpJsonRpcMessage.Response)?.takeIf { codec.isResponseForId(it, expectedId) }
            }
            for (line in lines) {
                if (line.isEmpty()) {
                    val found = flush()
                    if (found != null) return found
                    continue
                }
                if (line.startsWith(":")) continue
                if (line.startsWith("data:")) {
                    val value = line.removePrefix("data:").removePrefix(" ")
                    if (data.isNotEmpty()) data.append('\n')
                    data.append(value)
                }
                // ignore event/id/retry for foundation; response correlation is by JSON-RPC id
            }
            return flush()
        }
    }

    @Volatile private var sessionId: String? = null
    @Volatile private var initialized = false
    @Volatile private var negotiatedProtocolVersion: String = PROTOCOL_VERSION

    /**
     * True once [initialize] completed on this transport. Used by [McpClient.callTool] to
     * guarantee the MCP session handshake before any `tools/call` (servers may require a
     * `Mcp-Session-Id` header on every non-initialize request).
     */
    val isInitialized: Boolean get() = initialized

    fun currentSessionId(): String? = sessionId
    fun currentProtocolVersion(): String = negotiatedProtocolVersion

    /**
     * Client used for every request: same configuration as [baseClient] plus a validating
     * DNS resolver. The endpoint URI is validated before each request, but DNS can answer
     * differently when OkHttp resolves the host for the actual socket connection
     * (DNS rebinding / TOCTOU); re-checking every resolved address at connection time
     * closes that gap.
     */
    private val connectionClient: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = try {
                        addressResolver(hostname)
                    } catch (e: Exception) {
                        throw IOException("DNS lookup failed for $hostname.", e)
                    }
                    if (addresses.isEmpty()) throw IOException("No addresses resolved for $hostname.")
                    validateConnectionAddresses(hostname, addresses)
                    return addresses
                }
            })
            .build()
    }

    open suspend fun initialize(clientName: String = "JARVIS", clientVersion: String = "1.0"): McpInitializeResult {
        val params = JSONObject().apply {
            put("protocolVersion", PROTOCOL_VERSION)
            put("capabilities", JSONObject())
            put("clientInfo", JSONObject().apply {
                put("name", clientName)
                put("version", clientVersion)
            })
        }
        val request = codec.buildRequest("initialize", params)
        val response = postJsonRpc(request, expectResponseId = request.getLong("id"))
        val result = response.result ?: throw McpProtocolException("Initialize response missing result.")
        val serverProtocol = result.optString("protocolVersion").ifBlank { PROTOCOL_VERSION }
        negotiatedProtocolVersion = serverProtocol
        sendInitializedNotification()
        initialized = true
        return McpInitializeResult(
            protocolVersion = serverProtocol,
            sessionId = sessionId,
            capabilities = parseCapabilities(result.optJSONObject("capabilities")),
            serverInfo = result.optJSONObject("serverInfo")?.toString()
        )
    }

    open suspend fun listTools(cursor: String? = null): McpListToolsResult {
        val params = JSONObject().apply {
            if (!cursor.isNullOrBlank()) put("cursor", cursor)
        }
        val response = sendRequest("tools/list", params)
        val result = response.result ?: throw McpProtocolException("tools/list response missing result.")
        val tools = mutableListOf<McpToolDescriptor>()
        val arr = result.optJSONArray("tools") ?: JSONArray()
        for (i in 0 until arr.length()) {
            val tool = arr.optJSONObject(i) ?: continue
            val name = tool.optString("name").trim()
            if (name.isBlank()) continue
            tools.add(
                McpToolDescriptor(
                    serverId = definition.id,
                    name = name,
                    title = tool.optString("title").takeIf { it.isNotBlank() },
                    description = tool.optString("description").takeIf { it.isNotBlank() },
                    inputSchemaJson = tool.optJSONObject("inputSchema")?.toString(),
                    outputSchemaJson = tool.optJSONObject("outputSchema")?.toString()
                )
            )
        }
        return McpListToolsResult(tools = tools, nextCursor = result.optString("nextCursor").takeIf { it.isNotBlank() })
    }

    open suspend fun callTool(name: String, arguments: JSONObject = JSONObject()): McpToolCallResult {
        val params = JSONObject().apply {
            put("name", name)
            put("arguments", arguments)
        }
        val response = sendRequest("tools/call", params)
        val result = response.result ?: throw McpProtocolException("tools/call response missing result.")
        return McpToolCallResult(
            content = result.optJSONArray("content"),
            structuredContent = result.opt("structuredContent"),
            isError = result.optBoolean("isError", false),
            raw = result
        )
    }

    suspend fun ping(): Boolean {
        val response = sendRequest("ping", JSONObject())
        return response.result != null && response.error == null
    }

    suspend fun sendRequest(method: String, params: JSONObject? = null): McpJsonRpcMessage.Response {
        val req = codec.buildRequest(method, params)
        return postJsonRpc(req, expectResponseId = req.getLong("id"))
    }

    suspend fun sendInitializedNotification() {
        val notification = codec.buildNotification("notifications/initialized", JSONObject())
        postNoResponse(notification)
    }

    private suspend fun postNoResponse(message: JSONObject) {
        val def = validatedDefinition()
        val response = executeHttp(message = message, def = def)
        response.use { resp ->
            val code = resp.code
            if (code == 202 || code == 204 || code == 200) {
                // 200 may include body for some servers; drain/ignore for notification.
                return
            }
            if (code == 404 && !sessionId.isNullOrBlank()) {
                sessionId = null
                initialized = false
                throw McpSessionExpiredException()
            }
            if (!resp.isSuccessful) {
                throw McpTransportException("MCP HTTP request failed (${resp.code}).")
            }
        }
    }

    private suspend fun postJsonRpc(message: JSONObject, expectResponseId: Long): McpJsonRpcMessage.Response {
        val def = validatedDefinition()
        val response = executeHttp(message = message, def = def)
        response.use { resp ->
            val headerSession = resp.header("Mcp-Session-Id")?.trim()?.takeIf { it.isNotBlank() }
            if (headerSession != null) sessionId = headerSession
            val code = resp.code
            if (code == 404 && !sessionId.isNullOrBlank()) {
                // Session expired; caller may re-init and retry.
                sessionId = null
                initialized = false
                throw McpSessionExpiredException()
            }
            if (code == 202) {
                throw McpProtocolException("Expected JSON-RPC response but server returned 202 Accepted.")
            }
            if (!resp.isSuccessful) {
                val body = readErrorBodyBounded(resp, 500)
                val safe = body.replace(Regex("(?i)(bearer\\s+)[^\"\\s]+"), "$1[REDACTED]")
                throw McpTransportException("MCP HTTP ${resp.code}: ${safe.ifBlank { "request failed" }}")
            }
            val contentType = (resp.header("Content-Type") ?: resp.body?.contentType()?.toString().orEmpty()).lowercase(Locale.ROOT)
            val body = readBodyLimited(resp)
            val messageResponse = when {
                "text/event-stream" in contentType -> {
                    parseSseForResponse(body, expectResponseId, codec)
                        ?: throw McpProtocolException("SSE stream did not contain a matching JSON-RPC response.")
                }
                else -> {
                    val parsed = codec.parseMessage(body)
                    (parsed as? McpJsonRpcMessage.Response)
                        ?: throw McpProtocolException("Expected JSON-RPC response.")
                }
            }
            if (!codec.isResponseForId(messageResponse, expectResponseId)) {
                throw McpProtocolException("JSON-RPC response id did not match request.")
            }
            if (messageResponse.error != null) {
                throw McpRemoteException(messageResponse.error.code, messageResponse.error.message)
            }
            return messageResponse
        }
    }

    private suspend fun executeHttp(message: JSONObject, def: McpServerDefinition): Response {
        val endpoint = def.endpoint ?: throw McpTransportException("MCP endpoint is missing.")
        validateEndpointUri(endpoint, def.allowLocalhostHttp, allowPrivateHosts)

        val requestBuilder = Request.Builder()
            .url(endpoint)
            .post(message.toString().toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json, text/event-stream")
            .header("Content-Type", "application/json")
            .header("MCP-Protocol-Version", negotiatedProtocolVersion)

        sessionId?.takeIf { it.isNotBlank() }?.let { requestBuilder.header("Mcp-Session-Id", it) }
        // Phase 9: resolve the OAuth access token just-in-time (refreshing if expired).
        // Only for McpAuthType.OAUTH — every other auth type runs exactly as before.
        val oauthToken = if (def.auth.type == McpAuthType.OAUTH) accessTokenProvider() else null
        applyAuthAndHeaders(requestBuilder, def, oauthToken)

        val call = connectionClient.newCall(requestBuilder.build())
        return try {
            withTimeout(def.timeoutMs) {
                call.await()
            }
        } catch (e: McpTimeoutException) {
            call.cancel()
            throw e
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            call.cancel()
            throw McpTimeoutException()
        } catch (e: kotlinx.coroutines.CancellationException) {
            call.cancel()
            throw McpCancelledException()
        } catch (e: McpException) {
            throw e
        } catch (e: IOException) {
            if (call.isCanceled()) throw McpCancelledException()
            // OkHttp may wrap (or retry-and-wrap) the DNS rejection; surface our own reason.
            val blocked = generateSequence(e as Throwable?) { it.cause }
                .filterIsInstance<McpAddressBlockedException>()
                .firstOrNull()
            if (blocked != null) {
                throw McpTransportException(blocked.message ?: "MCP endpoint address is not allowed.", e)
            }
            throw McpTransportException("MCP HTTP transport failed: ${e.javaClass.simpleName}", e)
        }
    }

    private fun applyAuthAndHeaders(builder: Request.Builder, def: McpServerDefinition, oauthToken: String? = null) {
        val authType = def.auth.type
        for (h in def.headers) {
            val name = h.name.trim()
            if (name.isBlank()) continue
            val lower = name.lowercase(Locale.ROOT)
            if (lower in BLOCKED_HEADERS) throw McpSecurityException("Header not allowed: $name")
            // The managed credential always wins over any user-entered Authorization header.
            if (lower == "authorization" && authType != McpAuthType.NONE) continue
            builder.header(name, h.value)
        }
        if (authType == McpAuthType.BEARER_TOKEN) {
            val token = def.auth.bearerToken?.trim().orEmpty()
            if (token.isNotBlank()) {
                builder.header("Authorization", "Bearer $token")
            }
        }
        if (authType == McpAuthType.OAUTH && !oauthToken.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $oauthToken")
        }
    }

    private fun validatedDefinition(): McpServerDefinition {
        val normalized = definition.normalized()
        val validation = normalized.validate()
        if (!validation.ok) throw McpSecurityException(validation.errors.joinToString(" "))
        if (normalized.transport != McpTransportType.STREAMABLE_HTTP) {
            throw McpTransportException("HTTP transport cannot be used for ${normalized.transport}.")
        }
        return normalized
    }

    private fun readBodyLimited(response: Response): String {
        val body = response.body ?: return ""
        val source = body.source()
        // Read at most limit + 1 bytes: an oversized body is rejected without ever being
        // buffered in full (a malicious server must not be able to exhaust memory).
        if (source.request(MAX_RESPONSE_CHARS + 1L)) {
            throw McpTransportException("MCP response exceeded size limit.")
        }
        return source.buffer.readString(Charsets.UTF_8)
    }

    /** Reads at most [limit] bytes of an HTTP error body; decode errors are tolerated. */
    private fun readErrorBodyBounded(response: Response, limit: Int): String {
        val body = response.body ?: return ""
        return try {
            val source = body.source()
            source.request(limit + 1L)
            val size = minOf(source.buffer.size, limit.toLong())
            source.buffer.readByteArray(size).decodeToString()
        } catch (_: Exception) {
            ""
        }
    }

    internal fun validateEndpointUri(endpoint: String, allowLocalhostHttp: Boolean, allowPrivateHosts: Boolean) {
        val uri = try { URI(endpoint) } catch (_: Exception) {
            throw McpSecurityException("Invalid MCP endpoint URL.")
        }
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        val host = uri.host?.trim()?.lowercase(Locale.ROOT)
            ?: throw McpSecurityException("MCP endpoint host is required.")
        if (!uri.userInfo.isNullOrBlank()) throw McpSecurityException("MCP endpoint must not contain credentials.")
        if (!uri.rawFragment.isNullOrEmpty()) throw McpSecurityException("MCP endpoint must not contain a fragment.")
        val localhost = isLoopbackHost(host)
        val allowedScheme = scheme == "https" || (scheme == "http" && allowLocalhostHttp && localhost)
        if (!allowedScheme) throw McpSecurityException("MCP endpoint must use https (or http localhost only when explicitly enabled).")
        if (!localhost && !allowPrivateHosts && isPrivateOrReservedHost(host)) {
            throw McpSecurityException("MCP endpoint host is not allowed.")
        }
    }

    /**
     * Connection-time address check (DNS-rebinding / TOCTOU defense). The endpoint URI is
     * validated before every request, but DNS may answer differently when OkHttp resolves
     * the host for the actual socket connection; every address that could be connected to
     * must pass the same private/reserved rules here. Loopback addresses are only allowed
     * for loopback endpoint hosts (already approved by [validateEndpointUri]).
     */
    internal fun validateConnectionAddresses(host: String, addresses: List<InetAddress>) {
        if (allowPrivateHosts) return
        val loopbackHost = isLoopbackHost(host)
        for (address in addresses) {
            if (isLoopbackAddress(address)) {
                if (loopbackHost) continue
                throw McpAddressBlockedException(
                    "Address for '$host' resolved to loopback, which is not allowed."
                )
            }
            if (isPrivateOrReservedAddress(address)) {
                throw McpAddressBlockedException(
                    "Address for '$host' resolved to a private or reserved address, which is not allowed."
                )
            }
        }
    }

    private fun isLoopbackHost(host: String): Boolean =
        host == "localhost" || host == "127.0.0.1" || host == "::1"

    private fun isLoopbackAddress(address: InetAddress): Boolean {
        val bytes = address.address ?: return false
        return if (bytes.size == 4) {
            bytes[0].toInt() == 127
        } else {
            // Java renders ::1 without zero compression.
            val ip6 = address.hostAddress?.lowercase(Locale.ROOT).orEmpty()
            ip6 == "::1" || ip6 == "0:0:0:0:0:0:0:1"
        }
    }

    private fun isPrivateOrReservedHost(host: String): Boolean {
        if (host == "localhost" || host.endsWith(".localhost") || host.endsWith(".local")) return true
        val literal = parseIpv4(host)
        if (literal != null) return isPrivateOrReservedIpv4(literal)
        // Resolve DNS names to reduce SSRF/dns-rebinding risk. Failure is treated as unsafe.
        val addresses = try { addressResolver(host) } catch (_: Exception) { return true }
        if (addresses.isEmpty()) return true
        return addresses.any { isPrivateOrReservedAddress(it) }
    }

    private fun isPrivateOrReservedAddress(address: InetAddress): Boolean {
        val bytes = address.address ?: return true
        return if (bytes.size == 4) {
            val ip = intArrayOf(bytes[0].toInt() and 0xff, bytes[1].toInt() and 0xff, bytes[2].toInt() and 0xff, bytes[3].toInt() and 0xff)
            isPrivateOrReservedIpv4(ip)
        } else {
            val ip6 = address.hostAddress?.lowercase(Locale.ROOT).orEmpty()
            ip6 == "::1" || ip6.startsWith("fc") || ip6.startsWith("fd") || ip6.startsWith("fe80")
        }
    }

    private fun parseIpv4(host: String): IntArray? {
        val parts = host.split('.')
        if (parts.size != 4) return null
        val nums = IntArray(4)
        for (i in 0..3) {
            val n = parts[i].toIntOrNull() ?: return null
            if (n !in 0..255) return null
            nums[i] = n
        }
        return nums
    }

    private fun isPrivateOrReservedIpv4(ip: IntArray): Boolean {
        val a = ip[0]; val b = ip[1]
        return a == 10 || a == 127 || a == 0 || (a == 169 && b == 254) ||
            (a == 172 && b in 16..31) || (a == 192 && b == 168) || (a == 100 && b in 64..127) || a >= 224
    }
}

private val BLOCKED_HEADERS = setOf(
    "host", "content-length", "connection", "transfer-encoding", "upgrade",
    "proxy-authorization", "proxy-authenticate", "te", "trailer"
)

class McpSessionExpiredException : McpException("MCP session expired.")

/**
 * Thrown by the connection-time DNS check when a resolved address is loopback, private or
 * reserved and the endpoint host is not explicitly allowed to use it. An [IOException] so
 * OkHttp's route selection treats it as a connection failure (it is never connected to).
 */
internal class McpAddressBlockedException(message: String) : IOException(message)

data class McpInitializeResult(
    val protocolVersion: String,
    val sessionId: String?,
    val capabilities: McpServerCapabilities,
    val serverInfo: String? = null
)

data class McpListToolsResult(
    val tools: List<McpToolDescriptor>,
    val nextCursor: String? = null
)

data class McpToolCallResult(
    val content: JSONArray? = null,
    val structuredContent: Any? = null,
    val isError: Boolean = false,
    val raw: JSONObject? = null
)

private fun parseCapabilities(cap: JSONObject?): McpServerCapabilities {
    if (cap == null) return McpServerCapabilities()
    val tools = cap.optJSONObject("tools")
    val resources = cap.optJSONObject("resources")
    val prompts = cap.optJSONObject("prompts")
    return McpServerCapabilities(
        tools = cap.has("tools"),
        toolsListChanged = tools?.optBoolean("listChanged") ?: false,
        resources = cap.has("resources"),
        resourcesListChanged = resources?.optBoolean("listChanged") ?: false,
        prompts = cap.has("prompts"),
        promptsListChanged = prompts?.optBoolean("listChanged") ?: false,
        rawJson = cap.toString()
    )
}

private suspend fun Call.await(): Response = suspendCancellableCoroutine { cont: CancellableContinuation<Response> ->
    enqueue(object : Callback {
        override fun onFailure(call: Call, e: IOException) {
            if (cont.isCancelled) return
            cont.resumeWithException(e)
        }

        override fun onResponse(call: Call, response: Response) {
            cont.resume(response)
        }
    })
    cont.invokeOnCancellation {
        try { cancel() } catch (_: Throwable) {}
    }
}
