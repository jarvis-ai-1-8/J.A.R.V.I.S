package com.jarvis.assistant.plugin.mcp

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class McpJsonRpcCodecTest {

    @Test
    fun buildsRequestAndCorrelatesResponse() {
        val codec = McpJsonRpcCodec()
        val req = codec.buildRequest("tools/list", JSONObject().put("cursor", "abc"), id = 7)
        assertEquals("2.0", req.getString("jsonrpc"))
        assertEquals(7L, req.getLong("id"))
        assertEquals("tools/list", req.getString("method"))

        val resp = codec.parseMessage("""{"jsonrpc":"2.0","id":7,"result":{"tools":[]}}""")
        assertTrue(resp is McpJsonRpcMessage.Response)
        val response = resp as McpJsonRpcMessage.Response
        assertTrue(codec.isResponseForId(response, 7))
        assertFalse(codec.isResponseForId(response, 8))
        assertNotNull(response.result)
    }

    @Test
    fun parsesErrorResponse() {
        val codec = McpJsonRpcCodec()
        val msg = codec.parseMessage("""{"jsonrpc":"2.0","id":2,"error":{"code":-32601,"message":"Method not found"}}""")
        val response = msg as McpJsonRpcMessage.Response
        assertTrue(response.isError)
        assertEquals(-32601, response.error?.code)
        assertEquals("Method not found", response.error?.message)
    }

    @Test
    fun parsesNotification() {
        val codec = McpJsonRpcCodec()
        val msg = codec.parseMessage("""{"jsonrpc":"2.0","method":"notifications/tools/list_changed"}""")
        assertTrue(msg is McpJsonRpcMessage.Notification)
        val n = msg as McpJsonRpcMessage.Notification
        assertEquals("notifications/tools/list_changed", n.method)
    }

    @Test
    fun rejectsInvalidJsonRpc() {
        val codec = McpJsonRpcCodec()
        assertThrows<McpProtocolException> { codec.parseMessage("{not json") }
        assertThrows<McpProtocolException> { codec.parseMessage("""{"jsonrpc":"1.0","id":1,"result":{}}""") }
        assertThrows<McpProtocolException> { codec.parseMessage("""{"jsonrpc":"2.0","foo":"bar"}""") }
    }

    @Test
    fun buildNotificationHasNoId() {
        val codec = McpJsonRpcCodec()
        val n = codec.buildNotification("notifications/initialized", JSONObject())
        assertEquals("2.0", n.getString("jsonrpc"))
        assertEquals("notifications/initialized", n.getString("method"))
        assertFalse(n.has("id"))
    }

    private inline fun <reified T : Throwable> assertThrows(block: () -> Unit): T {
        try {
            block()
        } catch (e: Throwable) {
            assertTrue("Expected ${T::class.java.name} but got ${e.javaClass.name}", e is T)
            @Suppress("UNCHECKED_CAST")
            return e as T
        }
        throw AssertionError("Expected ${T::class.java.name}")
    }
}
