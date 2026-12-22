package com.jarvis.app.brain

import android.content.Context
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.jarvis.app.data.preferences.AppPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

data class BrainResponse(
    val answer: String,
    val confidence: Float = 0.9f
)

interface Brain {
    suspend fun think(query: String, systemPrompt: String = ""): BrainResponse
}

class GeminiBrain(private val context: Context) : Brain {
    companion object {
        private val sharedClient: OkHttpClient = OkHttpClient.Builder()
            .connectTimeout(60, TimeUnit.SECONDS)
            .readTimeout(60, TimeUnit.SECONDS)
            .writeTimeout(60, TimeUnit.SECONDS)
            .build()
    }

    private val client = sharedClient
    private val gson = Gson()
    private val prefs = AppPreferences(context.applicationContext)

    override suspend fun think(query: String, systemPrompt: String): BrainResponse = withContext(Dispatchers.IO) {
        val apiKey = prefs.apiKey.trim()
        if (apiKey.isBlank()) {
            return@withContext BrainResponse(answer = "Gemini API key not set. Please add it in Settings.", confidence = 0.0f)
        }

        val model = prefs.aiModel
        val url = GeminiGenerateContentEndpoint.buildGenerateContentUrl(model, apiKey)

        val contents = JsonArray()
        val contentObj = JsonObject()
        contentObj.addProperty("role", "user")
        val parts = JsonArray()
        val part = JsonObject()
        part.addProperty("text", query)
        parts.add(part)
        contentObj.add("parts", parts)
        contents.add(contentObj)

        val body = JsonObject()
        if (systemPrompt.isNotBlank()) {
            val systemInstruction = JsonObject()
            val sysParts = JsonArray()
            val sysPart = JsonObject()
            sysPart.addProperty("text", systemPrompt)
            sysParts.add(sysPart)
            systemInstruction.add("parts", sysParts)
            body.add("systemInstruction", systemInstruction)
        }
        body.add("contents", contents)

        val generationConfig = JsonObject()
        generationConfig.addProperty("temperature", 0.7)
        generationConfig.addProperty("maxOutputTokens", 2048)
        body.add("generationConfig", generationConfig)

        val mediaType = "application/json; charset=utf-8".toMediaType()
        val requestBody = gson.toJson(body).toRequestBody(mediaType)
        val request = Request.Builder().url(url).post(requestBody).build()

        try {
            client.newCall(request).execute().use { response ->
                val responseBody = response.body?.string() ?: ""
                if (!response.isSuccessful) {
                    BrainResponse(answer = "Error: ${response.code} ${response.message}", confidence = 0.0f)
                } else {
                    val json = gson.fromJson(responseBody, JsonObject::class.java)
                    val candidates = json?.getAsJsonArray("candidates")
                    if (candidates == null || candidates.size() == 0) {
                        BrainResponse(answer = "No response from Gemini.", confidence = 0.0f)
                    } else {
                        val candidate = candidates[0].asJsonObject
                        val content = candidate.getAsJsonObject("content")
                        val partsArr = content?.getAsJsonArray("parts")
                        val text = if (partsArr != null && partsArr.size() > 0) {
                            partsArr[0].asJsonObject.get("text")?.asString ?: ""
                        } else {
                            ""
                        }
                        BrainResponse(answer = text.ifBlank { "Empty response." }, confidence = 0.95f)
                    }
                }
            }
        } catch (e: Exception) {
            BrainResponse(answer = "Brain error: ${e.message}", confidence = 0.0f)
        }
    }
}
