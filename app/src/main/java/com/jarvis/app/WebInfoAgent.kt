package com.jarvis.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class WebInfoAgent {
    suspend fun searchWikipedia(query: String): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://en.wikipedia.org/api/rest_v1/page/summary/${query.replace(" ", "_")}")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Jarvis-AI")
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val title = json.optString("title", "")
            val extract = json.optString("extract", "No info found")
            "Wikipedia - $title:\n$extract"
        } catch (e: Exception) {
            "Wikipedia: ${e.message}"
        }
    }

    suspend fun searchDuckDuckGo(query: String): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://api.duckduckgo.com/?q=${java.net.URLEncoder.encode(query, "UTF-8")}&format=json&no_redirect=1&no_html=1")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val abstract = json.optString("AbstractText", "")
            if (abstract.isNotEmpty()) {
                "DuckDuckGo:\n$abstract"
            } else {
                val answer = json.optString("Answer", "No direct answer")
                "DuckDuckGo: $answer"
            }
        } catch (e: Exception) {
            "DuckDuckGo: ${e.message}"
        }
    }

    suspend fun getNews(): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://hn.algolia.com/api/v1/search?tags=front_page&hitsPerPage=5")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val hits = json.getJSONArray("hits")
            val sb = StringBuilder("Hacker News Top:\n")
            for (i in 0 until hits.length()) {
                val hit = hits.getJSONObject(i)
                val title = hit.optString("title", "")
                sb.append("- $title\n")
            }
            sb.toString()
        } catch (e: Exception) {
            "News: ${e.message}"
        }
    }

    suspend fun gatherComprehensive(query: String): String = withContext(Dispatchers.IO) {
        val results = StringBuilder()
        results.append("=== Information Gathered by Jarvis Agents ===\n\n")
        try {
            results.append(searchWikipedia(query)).append("\n\n")
        } catch (e: Exception) {}
        try {
            results.append(searchDuckDuckGo(query)).append("\n\n")
        } catch (e: Exception) {}
        results.toString()
    }
}
