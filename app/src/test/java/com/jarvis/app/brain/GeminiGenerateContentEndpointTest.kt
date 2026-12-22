package com.jarvis.app.brain

import com.jarvis.app.data.model.GeminiConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiGenerateContentEndpointTest {

    @Test
    fun generateContentUrlUsesSingleModelsSegment() {
        val url = GeminiGenerateContentEndpoint.buildGenerateContentUrl(
            GeminiConstants.MODEL_GENERATE_CONTENT_FLASH,
            "abc123"
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=abc123",
            url
        )
        assertFalse(url.contains("models/models/"))
    }

    @Test
    fun prefixedAndDuplicatePrefixedModelIdsAreNormalized() {
        val prefixed = GeminiGenerateContentEndpoint.buildGenerateContentUrl(
            "models/gemini-2.5-flash",
            "key"
        )
        val duplicate = GeminiGenerateContentEndpoint.buildGenerateContentUrl(
            "models/models/gemini-2.5-flash",
            "key"
        )
        val expected = "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=key"
        assertEquals(expected, prefixed)
        assertEquals(expected, duplicate)
        assertFalse(duplicate.contains("models/models/"))
    }

    @Test
    fun liveOnlyAndUnsupportedModelsFallBackToGenerateContentModel() {
        val expected = "https://generativelanguage.googleapis.com/v1beta/models/" +
            "${GeminiConstants.MODEL_GENERATE_CONTENT_FLASH}:generateContent?key=key"
        val models = listOf(
            GeminiConstants.MODEL_3_1_FLASH,
            GeminiConstants.MODEL_3_8_LIVE,
            GeminiConstants.MODEL_3_1_FLASH_AGENT,
            "gemini-3.1-flash-live-preview",
            "not a valid model!",
            "",
            null
        )
        models.forEach { model ->
            assertEquals("Model $model", expected, GeminiGenerateContentEndpoint.buildGenerateContentUrl(model, "key"))
        }
    }

    @Test
    fun apiKeyIsUrlEncodedInEndpointUrls() {
        val expectedKey = "abc%2Bdef%2Fghi%26j%3Dk"
        val contentUrl = GeminiGenerateContentEndpoint.buildGenerateContentUrl(
            GeminiConstants.MODEL_GENERATE_CONTENT_FLASH,
            "abc+def/ghi&j=k"
        )
        val modelsUrl = GeminiGenerateContentEndpoint.buildModelsUrl("abc+def/ghi&j=k")
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:generateContent?key=$expectedKey",
            contentUrl
        )
        assertEquals(
            "https://generativelanguage.googleapis.com/v1beta/models?key=$expectedKey",
            modelsUrl
        )
        assertTrue(modelsUrl.startsWith("https://"))
    }

    @Test
    fun normalizeModelIdStripsDuplicateModelsPrefixAndGenerateContentSuffix() {
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId(null))
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId(""))
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId("   "))
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId("not a valid model!"))
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId("-bad"))
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId("bad model"))
        assertNull(GeminiGenerateContentEndpoint.normalizeModelId("/leading"))
        assertEquals("gemini-2.5-flash", GeminiGenerateContentEndpoint.normalizeModelId("gemini-2.5-flash"))
        assertEquals("gemini-2.5-flash", GeminiGenerateContentEndpoint.normalizeModelId("gemini-2.5-flash:generateContent"))
        assertEquals("gemini-2.5-flash", GeminiGenerateContentEndpoint.normalizeModelId("models/gemini-2.5-flash"))
        assertEquals("gemini-2.5-flash", GeminiGenerateContentEndpoint.normalizeModelId("models/gemini-2.5-flash:generateContent"))
        assertEquals("gemini-2.5-flash", GeminiGenerateContentEndpoint.normalizeModelId("models/models/gemini-2.5-flash"))
    }

    @Test
    fun liveModelsAreRecognized() {
        assertTrue(GeminiGenerateContentEndpoint.isLiveModel(GeminiConstants.MODEL_3_1_FLASH))
        assertTrue(GeminiGenerateContentEndpoint.isLiveModel(GeminiConstants.MODEL_3_8_LIVE))
        assertTrue(GeminiGenerateContentEndpoint.isLiveModel(GeminiConstants.MODEL_3_1_FLASH_AGENT))
        assertTrue(GeminiGenerateContentEndpoint.isLiveModel("models/gemini-3.1-flash-live-preview"))
        assertFalse(GeminiGenerateContentEndpoint.isLiveModel(GeminiConstants.MODEL_GENERATE_CONTENT_FLASH))
        assertFalse(GeminiGenerateContentEndpoint.isLiveModel(null))
        assertFalse(GeminiGenerateContentEndpoint.isLiveModel("not a model"))
    }

    @Test
    fun resolveGenerateContentModelSeparatesLiveFromRestModels() {
        assertEquals(GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL, GeminiGenerateContentEndpoint.resolveGenerateContentModel(null))
        assertEquals(GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL, GeminiGenerateContentEndpoint.resolveGenerateContentModel(""))
        assertEquals(GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL, GeminiGenerateContentEndpoint.resolveGenerateContentModel(GeminiConstants.MODEL_3_1_FLASH))
        assertEquals(GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL, GeminiGenerateContentEndpoint.resolveGenerateContentModel(GeminiConstants.MODEL_3_8_LIVE))
        assertEquals(GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL, GeminiGenerateContentEndpoint.resolveGenerateContentModel(GeminiConstants.MODEL_3_1_FLASH_AGENT))
        assertEquals(GeminiConstants.MODEL_GENERATE_CONTENT_FLASH, GeminiGenerateContentEndpoint.resolveGenerateContentModel(GeminiConstants.MODEL_GENERATE_CONTENT_FLASH))
        assertEquals(GeminiConstants.DEFAULT_GENERATE_CONTENT_MODEL, GeminiGenerateContentEndpoint.resolveGenerateContentModel("gemini-9.9-flash"))
    }
}
