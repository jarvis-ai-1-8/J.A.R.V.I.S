package com.jarvis.assistant.plugin.mcp

import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors

/**
 * Deterministic loopback-only HTTP/1.1 fixture for MCP integration tests.
 *
 * Binds to 127.0.0.1 on an ephemeral port, serves one request per connection and never
 * touches the internet. Handlers are plain functions over [MiniHttpRequest]; responses are
 * [MiniHttpResponse]. Set [MiniHttpResponse.disconnect] to close the connection without
 * writing a response (simulates a server dying mid-request).
 */
internal data class MiniHttpRequest(
    val method: String,
    val path: String,
    val headers: Map<String, String>,
    val body: String
)

internal data class MiniHttpResponse(
    val status: Int,
    val contentType: String,
    val body: String,
    val headers: Map<String, String> = emptyMap(),
    /** Close the socket without sending any response bytes (server vanished mid-request). */
    val disconnect: Boolean = false
)

internal class MiniHttpServer(private val handler: (MiniHttpRequest) -> MiniHttpResponse) {
    private val serverSocket = ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
    private val executor = Executors.newCachedThreadPool()

    fun start() {
        executor.execute {
            while (!serverSocket.isClosed) {
                try {
                    val socket = serverSocket.accept()
                    executor.execute { handle(socket) }
                } catch (_: Exception) {
                    break
                }
            }
        }
    }

    fun url(path: String): String = "http://127.0.0.1:${serverSocket.localPort}$path"

    fun close() {
        try { serverSocket.close() } catch (_: Exception) {}
        executor.shutdownNow()
    }

    private fun handle(socket: Socket) {
        socket.use { s ->
            s.soTimeout = 5000
            val input = BufferedInputStream(s.getInputStream())
            val output = BufferedOutputStream(s.getOutputStream())
            val requestLine = readLine(input) ?: return
            val parts = requestLine.split(" ")
            val method = parts.getOrNull(0).orEmpty()
            val path = parts.getOrNull(1).orEmpty()
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = readLine(input) ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) {
                    headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                }
            }
            val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (contentLength > 0) {
                val bytes = ByteArray(contentLength)
                var read = 0
                while (read < contentLength) {
                    val n = input.read(bytes, read, contentLength - read)
                    if (n <= 0) break
                    read += n
                }
                String(bytes, 0, read, Charsets.UTF_8)
            } else ""
            val response = try {
                handler(MiniHttpRequest(method, path, headers, body))
            } catch (e: Exception) {
                MiniHttpResponse(500, "text/plain", e.message.orEmpty())
            }
            if (response.disconnect) return // socket.use closes it without a response
            val bodyBytes = response.body.toByteArray(Charsets.UTF_8)
            val reason = reasonPhrase(response.status)
            val sb = StringBuilder()
            sb.append("HTTP/1.1 ${response.status} $reason\r\n")
            sb.append("Content-Type: ${response.contentType}\r\n")
            sb.append("Content-Length: ${bodyBytes.size}\r\n")
            sb.append("Connection: close\r\n")
            for ((k, v) in response.headers) sb.append("$k: $v\r\n")
            sb.append("\r\n")
            output.write(sb.toString().toByteArray(Charsets.UTF_8))
            output.write(bodyBytes)
            output.flush()
        }
    }

    private fun reasonPhrase(status: Int): String = when (status) {
        200 -> "OK"
        202 -> "Accepted"
        204 -> "No Content"
        301 -> "Moved Permanently"
        302 -> "Found"
        303 -> "See Other"
        307 -> "Temporary Redirect"
        308 -> "Permanent Redirect"
        400 -> "Bad Request"
        401 -> "Unauthorized"
        403 -> "Forbidden"
        404 -> "Not Found"
        409 -> "Conflict"
        413 -> "Payload Too Large"
        429 -> "Too Many Requests"
        431 -> "Request Header Fields Too Large"
        500 -> "Internal Server Error"
        502 -> "Bad Gateway"
        503 -> "Service Unavailable"
        504 -> "Gateway Timeout"
        else -> "OK"
    }

    private fun readLine(input: BufferedInputStream): String? {
        val bytes = java.io.ByteArrayOutputStream()
        while (true) {
            val b = input.read()
            if (b == -1) {
                if (bytes.size() == 0) return null
                break
            }
            if (b == '\n'.code) break
            if (b != '\r'.code) bytes.write(b)
        }
        return bytes.toString(Charsets.UTF_8.name())
    }
}
