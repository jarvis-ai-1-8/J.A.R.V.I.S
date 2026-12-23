package com.jarvis.assistant.network

import com.jarvis.assistant.data.model.GeminiConstants
import java.net.URI
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Resolves and validates the Gemini Live WebSocket endpoint.
 *
 * A custom endpoint is only accepted when it is a well-formed `wss://` URL with
 * a host, no embedded credentials and no fragment. Invalid or blank values fall
 * back to [DEFAULT_ENDPOINT] so a bad setting can never prevent Jarvis from
 * connecting (or send the API key over an insecure/incorrect URL).
 */
object LiveEndpoint {
    const val DEFAULT_ENDPOINT = GeminiConstants.WS_BASE_URL

    /** Returns the normalized custom endpoint, or null when the value is blank/invalid. */
    fun normalizeCustomEndpoint(raw: String?): String? {
        val value = raw?.trim().orEmpty()
        if (value.isEmpty()) return null
        val uri = try {
            URI(value)
        } catch (_: Exception) {
            return null
        }
        if (!uri.scheme.equals("wss", ignoreCase = true)) return null
        if (uri.host.isNullOrBlank()) return null
        if (uri.userInfo != null || uri.fragment != null) return null
        val port = uri.port
        if (port != -1 && port !in 1..65535) return null
        // Normalize the scheme prefix to lowercase while keeping the rest verbatim.
        val schemeLength = uri.scheme?.length ?: return null
        return "wss" + value.substring(schemeLength)
    }

    /** Resolves the saved custom endpoint with a safe fallback to the default Gemini Live URL. */
    fun resolveEndpoint(raw: String?): String = normalizeCustomEndpoint(raw) ?: DEFAULT_ENDPOINT

    /** True for blank (meaning "use default") or a valid `wss://` custom endpoint. */
    fun isValidCustomEndpoint(raw: String?): Boolean {
        val value = raw?.trim().orEmpty()
        return value.isEmpty() || normalizeCustomEndpoint(value) != null
    }

    /** Builds the WebSocket URL with the API key appended as an encoded query parameter. */
    fun buildWebSocketUrl(customEndpoint: String?, apiKey: String): String {
        val base = resolveEndpoint(customEndpoint).trimEnd('?', '&')
        val separator = if (base.contains('?')) '&' else '?'
        val encodedKey = URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
        return "$base$separator" + "key=" + encodedKey
    }
}
