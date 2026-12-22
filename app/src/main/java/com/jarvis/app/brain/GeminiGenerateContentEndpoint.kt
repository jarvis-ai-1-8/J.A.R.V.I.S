package com.jarvis.app.brain

import com.jarvis.app.data.model.GeminiConstants
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

/**
 * Builds validated Gemini REST `generateContent` URLs.
 *
 * Gemini Live WebSocket models use the `models/...` form and are only valid for
 * BidiGenerateContent. The REST endpoint below accepts a bare model id after a
 * single `models/` path segment. Model ids are therefore normalized, Live-only
 * or unsupported selections fall back to a REST-compatible model, and the API
 * key is URL-encoded so malformed settings cannot corrupt the URL.
 */
object GeminiGenerateContentEndpoint {
    const val BASE_URL = "https://generativelanguage.googleapis.com/v1beta"

    private val MODEL_ID_PATTERN = Regex("^[A-Za-z0-9][A-Za-z0-9._-]*$")

    private val liveModelIds: Set<String> =
        GeminiConstants.SUPPORTED_LIVE_MODELS.mapNotNull(::normalizeModelId).toSet()

    /** Returns a bare model id (a single leading `models/` prefix is removed) or null when malformed. */
    fun normalizeModelId(raw: String?): String? {
        var id = raw?.trim().orEmpty()
        while (id.startsWith("models/")) {
            id = id.removePrefix("models/")
        }
        id = id.removeSuffix(":generateContent")
        return id.takeIf { it.isNotEmpty() && MODEL_ID_PATTERN.matches(it) }
    }

    fun isLiveModel(raw: String?): Boolean {
        val normalized = normalizeModelId(raw) ?: return false
        return normalized in liveModelIds || normalized.contains("-live", ignoreCase = true)
    }

    /** Resolves a model compatible with the REST generateContent endpoint. */
    fun resolveGenerateContentModel(raw: String?): String {
        val normalized = normalizeModelId(raw)
            ?: return GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL
        if (isLiveModel(normalized)) return GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL
        return normalized.takeIf { it in GeminiConstants.SUPPORTED_GENERATE_CONTENT_MODELS }
            ?: GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL
    }

    fun buildGenerateContentUrl(model: String?, apiKey: String): String {
        val resolvedModel = resolveGenerateContentModel(model)
        return "$BASE_URL/models/$resolvedModel:generateContent?key=${encodeApiKey(apiKey)}"
    }

    /** URL for the REST model-list endpoint used by the Settings connection test. */
    fun buildModelsUrl(apiKey: String): String =
        "$BASE_URL/models?key=${encodeApiKey(apiKey)}"

    private fun encodeApiKey(apiKey: String): String =
        URLEncoder.encode(apiKey, StandardCharsets.UTF_8.name())
}
