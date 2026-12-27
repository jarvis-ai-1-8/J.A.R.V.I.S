package com.jarvis.assistant.plugin.mcp

import java.net.InetAddress

/**
 * Deterministic in-memory [McpOAuthHttpPort] for Phase 9 tests. No network is touched:
 * every GET/POST is recorded and answered from configured handlers.
 */
class FakeOAuthHttp : McpOAuthHttpPort {

    data class Post(val url: String, val form: Map<String, String>)

    val gets = mutableListOf<String>()
    val posts = mutableListOf<Post>()

    /** Per-URL responses; unknown URLs return 404 with an empty body. */
    val responses = mutableMapOf<String, McpOAuthHttpResponse>()

    /** Optional override consulted before [responses] (e.g. to simulate failure/throw). */
    var handler: ((method: String, url: String, form: Map<String, String>?) -> McpOAuthHttpResponse?)? = null

    override suspend fun get(url: String): McpOAuthHttpResponse {
        gets += url
        handler?.invoke("GET", url, null)?.let { return it }
        return responses[url] ?: McpOAuthHttpResponse(404, "")
    }

    override suspend fun postForm(url: String, form: Map<String, String>): McpOAuthHttpResponse {
        posts += Post(url, form)
        handler?.invoke("POST", url, form)?.let { return it }
        return responses[url] ?: McpOAuthHttpResponse(404, "")
    }

    fun respond(url: String, status: Int, body: String) {
        responses[url] = McpOAuthHttpResponse(status, body)
    }
}

/** A public documentation IP (93.184.216.34) returned by the deterministic resolver. */
internal val TEST_PUBLIC_ADDRESS: InetAddress =
    InetAddress.getByAddress(byteArrayOf(93, 184.toByte(), 216.toByte(), 34))

/**
 * OAuth policy whose DNS resolver always answers with [TEST_PUBLIC_ADDRESS] so endpoint
 * validation never touches real DNS in unit tests.
 */
internal fun testOAuthPolicy(): McpOAuthPolicy =
    McpOAuthPolicy { listOf(TEST_PUBLIC_ADDRESS) }
