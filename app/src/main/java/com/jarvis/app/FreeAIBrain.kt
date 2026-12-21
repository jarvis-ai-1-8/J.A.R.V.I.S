package com.jarvis.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class FreeAIBrain(context: Context) {
    private val client = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val prefs = context.getSharedPreferences("jarvis_prefs", 0)

    suspend fun query(prompt: String): String = withContext(Dispatchers.IO) {
        val geminiKey = prefs.getString("api_key", "") ?: ""
        
        // Try Gemini first if key exists
        if (geminiKey.isNotEmpty() && geminiKey != "YOUR_GEMINI_API_KEY") {
            val result = tryGemini(prompt, geminiKey)
            if (result.isNotEmpty() && !result.startsWith("Error")) return@withContext result
        }
        
        // Try free APIs
        val groqResult = tryGroq(prompt)
        if (groqResult.isNotEmpty()) return@withContext groqResult
        
        val cerebrasResult = tryCerebras(prompt)
        if (cerebrasResult.isNotEmpty()) return@withContext cerebrasResult
        
        val cohereResult = tryCohere(prompt)
        if (cohereResult.isNotEmpty()) return@withContext cohereResult
        
        val huggingfaceResult = tryHuggingFace(prompt)
        if (huggingfaceResult.isNotEmpty()) return@withContext huggingfaceResult
        
        val togetherResult = tryTogether(prompt)
        if (togetherResult.isNotEmpty()) return@withContext togetherResult
        
        tryOllama(prompt)
    }

    private fun tryGemini(prompt: String, key: String): String {
        return try {
            val url = "https://generativelanguage.googleapis.com/v1beta/models/gemini-1.5-flash:generateContent?key=$key"
            val json = JSONObject()
            val contents = JSONObject()
            val parts = JSONObject()
            parts.put("text", prompt)
            contents.put("parts", org.json.JSONArray().put(parts))
            json.put("contents", org.json.JSONArray().put(contents))
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder().url(url).post(body).build()
            val response = client.newCall(request).execute()
            val responseBody = response.body?.string() ?: ""
            val resJson = JSONObject(responseBody)
            resJson.getJSONArray("candidates")
                .getJSONObject(0)
                .getJSONObject("content")
                .getJSONArray("parts")
                .getJSONObject(0)
                .getString("text")
        } catch (e: Exception) {
            "Error: ${e.message}"
        }
    }

    private fun tryGroq(prompt: String): String {
        return try {
            val url = "https://api.groq.com/openai/v1/chat/completions"
            val json = JSONObject()
            json.put("model", "llama-3.1-70b-versatile")
            val messages = org.json.JSONArray()
            val msg = JSONObject()
            msg.put("role", "user")
            msg.put("content", prompt)
            messages.put(msg)
            json.put("messages", messages)
            json.put("max_tokens", 1024)
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer gsk_dummy")
                .post(body)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return ""
            val responseBody = response.body?.string() ?: ""
            val resJson = JSONObject(responseBody)
            resJson.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        } catch (e: Exception) {
            ""
        }
    }

    private fun tryCerebras(prompt: String): String {
        return try {
            val url = "https://api.cerebras.ai/v1/chat/completions"
            val json = JSONObject()
            json.put("model", "llama3.1-8b")
            val messages = org.json.JSONArray()
            val msg = JSONObject()
            msg.put("role", "user")
            msg.put("content", prompt)
            messages.put(msg)
            json.put("messages", messages)
            json.put("max_tokens", 1024)
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .post(body)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return ""
            val responseBody = response.body?.string() ?: ""
            val resJson = JSONObject(responseBody)
            resJson.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        } catch (e: Exception) {
            ""
        }
    }

    private fun tryCohere(prompt: String): String {
        return try {
            val url = "https://api.cohere.ai/v1/generate"
            val json = JSONObject()
            json.put("model", "command")
            json.put("prompt", prompt)
            json.put("max_tokens", 1024)
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .addHeader("Authorization", "Bearer dummy")
                .post(body)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return ""
            val responseBody = response.body?.string() ?: ""
            val resJson = JSONObject(responseBody)
            resJson.getJSONArray("generations")
                .getJSONObject(0)
                .getString("text")
        } catch (e: Exception) {
            ""
        }
    }

    private fun tryHuggingFace(prompt: String): String {
        return try {
            val url = "https://api-inference.huggingface.co/models/mistralai/Mistral-7B-Instruct-v0.2"
            val json = JSONObject()
            json.put("inputs", prompt)
            json.put("parameters", JSONObject().put("max_new_tokens", 512))
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .post(body)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return ""
            val responseBody = response.body?.string() ?: ""
            val arr = org.json.JSONArray(responseBody)
            arr.getJSONObject(0).getString("generated_text")
        } catch (e: Exception) {
            ""
        }
    }

    private fun tryTogether(prompt: String): String {
        return try {
            val url = "https://api.together.xyz/v1/chat/completions"
            val json = JSONObject()
            json.put("model", "meta-llama/Llama-2-7b-chat-hf")
            val messages = org.json.JSONArray()
            val msg = JSONObject()
            msg.put("role", "user")
            msg.put("content", prompt)
            messages.put(msg)
            json.put("messages", messages)
            json.put("max_tokens", 512)
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder()
                .url(url)
                .post(body)
                .build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return ""
            val responseBody = response.body?.string() ?: ""
            val resJson = JSONObject(responseBody)
            resJson.getJSONArray("choices")
                .getJSONObject(0)
                .getJSONObject("message")
                .getString("content")
        } catch (e: Exception) {
            ""
        }
    }

    private fun tryOllama(prompt: String): String {
        return try {
            val url = "http://localhost:11434/api/generate"
            val json = JSONObject()
            json.put("model", "llama2")
            json.put("prompt", prompt)
            json.put("stream", false)
            
            val body = json.toString().toRequestBody("application/json".toMediaType())
            val request = Request.Builder().url(url).post(body).build()
            val response = client.newCall(request).execute()
            if (!response.isSuccessful) return "I apologize, but all AI models are currently unavailable. Please add your Gemini API key in Settings or try again later."
            val responseBody = response.body?.string() ?: ""
            val resJson = JSONObject(responseBody)
            resJson.getString("response")
        } catch (e: Exception) {
            "I'm running in offline mode. Please configure an API key in Settings for full AI capabilities."
        }
    }
}
