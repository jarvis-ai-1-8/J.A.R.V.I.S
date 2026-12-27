package com.jarvis.assistant.plugin.mcp

import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

data class McpJsonRpcError(
    val code: Int,
    val message: String,
    val data: Any? = null
)

sealed class McpJsonRpcMessage {
    data class Request(val id: Long, val method: String, val params: JSONObject?) : McpJsonRpcMessage()
    data class Notification(val method: String, val params: JSONObject?) : McpJsonRpcMessage()
    data class Response(
        val id: Any?,
        val result: JSONObject? = null,
        val resultArray: JSONArray? = null,
        val resultValue: Any? = null,
        val error: McpJsonRpcError? = null
    ) : McpJsonRpcMessage() {
        val isError: Boolean get() = error != null
    }
}

class McpJsonRpcCodec(
    private val idGenerator: AtomicLong = AtomicLong(1L)
) {
    fun nextId(): Long = idGenerator.getAndIncrement()

    fun buildRequest(method: String, params: JSONObject? = null, id: Long = nextId()): JSONObject {
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            put("id", id)
            put("method", method)
            if (params != null) put("params", params)
        }
    }

    fun buildNotification(method: String, params: JSONObject? = null): JSONObject {
        return JSONObject().apply {
            put("jsonrpc", "2.0")
            put("method", method)
            if (params != null) put("params", params)
        }
    }

    fun parseMessage(raw: String): McpJsonRpcMessage {
        val json = try {
            JSONObject(raw)
        } catch (e: Exception) {
            throw McpProtocolException("Invalid JSON-RPC message.", cause = e)
        }
        return parseMessage(json)
    }

    fun parseMessage(json: JSONObject): McpJsonRpcMessage {
        val jsonrpc = json.optString("jsonrpc")
        if (jsonrpc != "2.0") throw McpProtocolException("Unsupported JSON-RPC version.")
        val method = json.optString("method").takeIf { it.isNotBlank() }
        val hasId = json.has("id")
        val params = json.optJSONObject("params")

        if (method != null && !hasId) {
            return McpJsonRpcMessage.Notification(method, params)
        }
        if (method != null && hasId) {
            return McpJsonRpcMessage.Request(
                id = json.optLong("id"),
                method = method,
                params = params
            )
        }
        if (hasId && (json.has("result") || json.has("error"))) {
            val errorObj = json.optJSONObject("error")
            val err = errorObj?.let {
                McpJsonRpcError(
                    code = it.optInt("code"),
                    message = it.optString("message").ifBlank { "Unknown JSON-RPC error" },
                    data = it.opt("data")
                )
            }
            val resultObj = json.optJSONObject("result")
            val resultArr = json.optJSONArray("result")
            val resultVal = if (resultObj == null && resultArr == null) json.opt("result") else null
            return McpJsonRpcMessage.Response(
                id = json.opt("id"),
                result = resultObj,
                resultArray = resultArr,
                resultValue = resultVal,
                error = err
            )
        }
        throw McpProtocolException("Unrecognized JSON-RPC message.")
    }

    fun isResponseForId(message: McpJsonRpcMessage.Response, expectedId: Long): Boolean {
        val id = message.id ?: return false
        return when (id) {
            is Number -> id.toLong() == expectedId
            is String -> id.toLongOrNull() == expectedId
            else -> false
        }
    }
}

open class McpException(message: String, cause: Throwable? = null) : Exception(message, cause)
class McpProtocolException(message: String, cause: Throwable? = null) : McpException(message, cause)
class McpTransportException(message: String, cause: Throwable? = null) : McpException(message, cause)
class McpRemoteException(val code: Int, message: String) : McpException("MCP error $code: $message")
class McpTimeoutException(message: String = "MCP request timed out.") : McpException(message)
class McpCancelledException(message: String = "MCP request cancelled.") : McpException(message)
class McpSecurityException(message: String) : McpException(message)
