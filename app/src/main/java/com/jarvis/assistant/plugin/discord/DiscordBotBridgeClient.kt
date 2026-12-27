package com.jarvis.assistant.plugin.discord

import com.google.gson.Gson
import com.google.gson.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class DiscordBotBridgeException(message: String, val statusCode: Int? = null) : IOException(message)

open class DiscordBotBridgeClient(
    private val gson: Gson = Gson(),
    private val nowSeconds: () -> Long = { System.currentTimeMillis() / 1000L },
    private val nonceSupplier: () -> String = { UUID.randomUUID().toString() },
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RESPONSE_CHARS = 32_768
    }

    fun normalizeBaseUrl(input: String): String {
        val trimmed = input.trim().removeSuffix("/")
        val uri = try { URI(trimmed) } catch (e: Exception) {
            throw DiscordBotBridgeException("Bridge URL is invalid.")
        }
        val scheme = (uri.scheme ?: "").lowercase(Locale.US)
        if (scheme != "https" && scheme != "http") {
            throw DiscordBotBridgeException("Bridge URL must use https (or http for trusted local testing only).")
        }
        val host = (uri.host ?: "").lowercase(Locale.US)
        if (host.isBlank()) throw DiscordBotBridgeException("Bridge URL host is required.")
        if (!uri.rawUserInfo.isNullOrBlank()) throw DiscordBotBridgeException("Bridge URL must not contain user info.")
        if (!uri.rawQuery.isNullOrBlank()) throw DiscordBotBridgeException("Bridge URL must not contain query parameters.")
        if (!uri.rawFragment.isNullOrBlank()) throw DiscordBotBridgeException("Bridge URL must not contain a fragment.")
        val port = uri.port
        if (port != -1 && (port < 1 || port > 65535)) throw DiscordBotBridgeException("Bridge URL port is invalid.")
        // Keep path prefix if present (no trailing slash).
        val path = (uri.rawPath ?: "").removeSuffix("/")
        return buildString {
            append(scheme).append("://").append(host)
            if (port != -1) append(":").append(port)
            append(path)
        }
    }

    fun pair(baseUrl: String, pairingCode: String): DiscordBridgeDevice {
        val base = normalizeBaseUrl(baseUrl)
        val code = pairingCode.trim()
        if (code.isBlank()) throw DiscordBotBridgeException("Pairing code is required.")
        val body = gson.toJson(mapOf("pairingCode" to code)).toByteArray(Charsets.UTF_8)
        val req = Request.Builder()
            .url("$base/bridge/pair")
            .post(body.toRequestBody(JSON_MEDIA))
            .header("Accept", "application/json")
            .build()
        baseClient.newCall(req).execute().use { resp ->
            val text = resp.body?.string()?.take(MAX_RESPONSE_CHARS).orEmpty()
            if (resp.code != 200) throw DiscordBotBridgeException(safeError(text, resp.code), resp.code)
            val obj = gson.fromJson(text, JsonObject::class.java)
            val deviceId = obj?.get("deviceId")?.asString?.trim().orEmpty()
            val secret = obj?.get("deviceSecret")?.asString?.trim().orEmpty()
            if (deviceId.isBlank() || secret.isBlank()) {
                throw DiscordBotBridgeException("Bridge pairing response was invalid.")
            }
            return DiscordBridgeDevice(deviceId = deviceId, deviceSecret = secret, baseUrl = base)
        }
    }

    fun executeAction(device: DiscordBridgeDevice, action: String, payload: Map<String, Any?> = emptyMap(), timeoutMs: Long = 20_000L): DiscordBotActionResult {
        val requestId = UUID.randomUUID().toString()
        val command = linkedMapOf<String, Any?>(
            "action" to action,
            "payload" to payload
        )
        submitCommand(device, requestId, command)
        val deadline = System.currentTimeMillis() + timeoutMs.coerceIn(1_000L, 60_000L)
        while (System.currentTimeMillis() < deadline) {
            val response = getResponse(device, requestId)
            if (response != null) {
                ack(device, requestId)
                return response
            }
            try { Thread.sleep(350) } catch (_: InterruptedException) { break }
        }
        // best-effort ack to avoid stale pending command buildup
        try { ack(device, requestId) } catch (_: Exception) {}
        throw DiscordBotBridgeException("Discord bot backend did not respond in time.")
    }

    private fun submitCommand(device: DiscordBridgeDevice, requestId: String, command: Map<String, Any?>) {
        val body = gson.toJson(mapOf("requestId" to requestId, "command" to command)).toByteArray(Charsets.UTF_8)
        val resp = signedRequest(device, "POST", "/bridge/commands", body)
        if (resp.first !in 200..299) throw DiscordBotBridgeException(safeError(resp.second, resp.first), resp.first)
    }

    private fun getResponse(device: DiscordBridgeDevice, requestId: String): DiscordBotActionResult? {
        val (code, text) = signedRequest(device, "GET", "/bridge/commands/$requestId/response", ByteArray(0))
        if (code == 404) return null
        if (code !in 200..299) throw DiscordBotBridgeException(safeError(text, code), code)
        val obj = gson.fromJson(text, JsonObject::class.java) ?: return null
        val responseEl = obj.get("response")
        if (responseEl == null || responseEl.isJsonNull) return null
        val r = responseEl.asJsonObject
        val ok = r.get("ok")?.asBoolean == true
        val msg = r.get("message")?.asString.orEmpty().ifBlank { if (ok) "OK." else "Discord bot request failed." }
        val data = mutableMapOf<String, Any?>()
        val dataEl = r.get("data")
        if (dataEl != null && dataEl.isJsonObject) {
            for ((k, v) in dataEl.asJsonObject.entrySet()) {
                data[k] = when {
                    v.isJsonNull -> null
                    v.isJsonPrimitive && v.asJsonPrimitive.isBoolean -> v.asBoolean
                    v.isJsonPrimitive && v.asJsonPrimitive.isNumber -> v.asNumber
                    v.isJsonPrimitive -> v.asString
                    else -> v.toString()
                }
            }
        }
        return DiscordBotActionResult(ok = ok, message = msg, data = data)
    }

    private fun ack(device: DiscordBridgeDevice, requestId: String) {
        signedRequest(device, "POST", "/bridge/commands/$requestId/ack", ByteArray(0))
    }

    fun heartbeat(device: DiscordBridgeDevice): Boolean {
        val (code, _) = signedRequest(device, "POST", "/bridge/heartbeat", ByteArray(0))
        return code in 200..299
    }

    private fun signedRequest(device: DiscordBridgeDevice, method: String, path: String, body: ByteArray): Pair<Int, String> {
        val base = normalizeBaseUrl(device.baseUrl)
        val timestamp = nowSeconds().toString()
        val nonce = nonceSupplier()
        val requestId = UUID.randomUUID().toString()
        val bodyHash = sha256Hex(body)
        val toSign = "$timestamp.$nonce.$bodyHash"
        val signature = hmacSha256Hex(device.deviceSecret, toSign)
        val reqBuilder = Request.Builder()
            .url("$base$path")
            .header("X-Jarvis-Device-Id", device.deviceId)
            .header("X-Jarvis-Timestamp", timestamp)
            .header("X-Jarvis-Nonce", nonce)
            .header("X-Jarvis-Request-Id", requestId)
            .header("X-Jarvis-Signature", signature)
            .header("Accept", "application/json")
        if (method == "GET") {
            reqBuilder.get()
        } else {
            reqBuilder.method(method, body.toRequestBody(JSON_MEDIA))
        }
        baseClient.newCall(reqBuilder.build()).execute().use { resp ->
            val text = resp.body?.string()?.take(MAX_RESPONSE_CHARS).orEmpty()
            return resp.code to text
        }
    }

    private fun safeError(body: String, code: Int): String {
        return try {
            val obj = gson.fromJson(body, JsonObject::class.java)
            val msg = obj?.get("error")?.asString?.trim().orEmpty()
            if (msg.isNotBlank()) "Bridge error ($code): $msg" else "Bridge request failed ($code)."
        } catch (_: Exception) {
            "Bridge request failed ($code)."
        }
    }

    private fun sha256Hex(bytes: ByteArray): String {
        val md = MessageDigest.getInstance("SHA-256")
        return md.digest(bytes).joinToString("") { "%02x".format(it) }
    }

    private fun hmacSha256Hex(secret: String, value: String): String {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(secret.toByteArray(Charsets.UTF_8), "HmacSHA256"))
        return mac.doFinal(value.toByteArray(Charsets.UTF_8)).joinToString("") { "%02x".format(it) }
    }
}
