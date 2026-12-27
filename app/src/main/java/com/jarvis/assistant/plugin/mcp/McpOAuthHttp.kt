package com.jarvis.assistant.plugin.mcp

import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.Dns
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.net.InetAddress
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** One HTTP response from the OAuth HTTP port (body already size-bounded). */
data class McpOAuthHttpResponse(val status: Int, val body: String)

/**
 * The single network seam of the OAuth stack. Production uses [McpOAuthHttp] (OkHttp);
 * tests inject a deterministic fake — no test ever touches the network.
 */
interface McpOAuthHttpPort {
    suspend fun get(url: String): McpOAuthHttpResponse
    suspend fun postForm(url: String, form: Map<String, String>): McpOAuthHttpResponse
}

/**
 * URL/connection policy for every OAuth request.
 *
 * Reuses the exact SSRF/DNS protections built in Phase 7 for MCP requests
 * ([McpHttpTransport.validateEndpointUri] and [McpHttpTransport.validateConnectionAddresses]):
 * https required (plain http only for approved loopback hosts), no credentials/fragments in
 * URLs, private/reserved addresses blocked at resolution time. OAuth endpoints are never
 * allowed to use the private-host escape hatch.
 */
class McpOAuthPolicy(
    private val addressResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() }
) {
    private val transportForPolicy = McpHttpTransport(
        McpServerDefinition(
            id = UUID.randomUUID().toString(),
            name = "oauth-address-policy",
            endpoint = "https://policy.invalid/"
        ),
        addressResolver = addressResolver
    )

    /** Validates an OAuth endpoint URL (metadata, authorize, token, revocation). */
    fun validateEndpoint(url: String) {
        transportForPolicy.validateEndpointUri(url, allowLocalhostHttp = true, allowPrivateHosts = false)
    }

    /** Connection-time address check used by [validatedClient]'s DNS. */
    fun validateAddresses(host: String, addresses: List<InetAddress>) {
        transportForPolicy.validateConnectionAddresses(host, addresses)
    }

    /**
     * OkHttp client whose DNS resolves through [validateAddresses]: even if a hostile
     * metadata document points an endpoint at a private address under a public hostname,
     * the socket connection is blocked exactly like MCP traffic.
     */
    fun validatedClient(): OkHttpClient {
        val base = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .retryOnConnectionFailure(false)
            .build()
        return base.newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = try {
                        addressResolver(hostname)
                    } catch (e: Exception) {
                        throw IOException("DNS lookup failed for $hostname.", e)
                    }
                    if (addresses.isEmpty()) throw IOException("No addresses resolved for $hostname.")
                    validateAddresses(hostname, addresses)
                    return addresses
                }
            })
            .build()
    }
}

/**
 * Production OAuth HTTP: bounded reads, fixed timeouts, JSON/form traffic only.
 * GET bodies are capped at [MAX_GET_BYTES], POST responses at [MAX_POST_BYTES].
 */
class McpOAuthHttp(
    private val policy: McpOAuthPolicy = McpOAuthPolicy()
) : McpOAuthHttpPort {

    companion object {
        internal const val MAX_GET_BYTES = 256_000L // metadata documents
        internal const val MAX_POST_BYTES = 64_000L // token/registration/revocation responses
    }

    private val client: OkHttpClient by lazy { policy.validatedClient() }

    override suspend fun get(url: String): McpOAuthHttpResponse {
        policy.validateEndpoint(url)
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .get()
            .build()
        return execute(request, MAX_GET_BYTES)
    }

    override suspend fun postForm(url: String, form: Map<String, String>): McpOAuthHttpResponse {
        policy.validateEndpoint(url)
        val body = FormBody.Builder().apply {
            for ((k, v) in form) add(k, v)
        }.build()
        val request = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .post(body)
            .build()
        return execute(request, MAX_POST_BYTES)
    }

    private suspend fun execute(request: Request, maxBytes: Long): McpOAuthHttpResponse {
        val call = client.newCall(request)
        val response = try {
            withTimeout(20_000L) { call.awaitResponse() }
        } catch (e: kotlinx.coroutines.TimeoutCancellationException) {
            call.cancel()
            throw McpOAuthException("Authorization server request timed out.")
        } catch (e: IOException) {
            call.cancel()
            throw McpOAuthException("Could not reach the authorization server.", e)
        }
        response.use { resp ->
            val body = readBounded(resp, maxBytes)
            return McpOAuthHttpResponse(resp.code, body)
        }
    }

    /** Reads at most [maxBytes]; an oversized body is an error, never buffered in full. */
    private fun readBounded(response: Response, maxBytes: Long): String {
        val body = response.body ?: return ""
        val source = body.source()
        if (source.request(maxBytes + 1L)) {
            throw McpOAuthException("Authorization server response exceeded the size limit.")
        }
        return source.buffer.readString(Charsets.UTF_8)
    }

    private suspend fun Call.awaitResponse(): Response = suspendCancellableCoroutine { cont ->
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                cont.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                cont.resume(response)
            }
        })
        cont.invokeOnCancellation { cancel() }
    }
}
