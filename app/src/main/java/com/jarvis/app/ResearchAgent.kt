package com.jarvis.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class ResearchAgent {
    suspend fun searchGitHub(query: String): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://api.github.com/search/repositories?q=${java.net.URLEncoder.encode(query, "UTF-8")}&sort=stars&order=desc&per_page=3")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "Jarvis-AI")
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val items = json.getJSONArray("items")
            val sb = StringBuilder("GitHub Repos:\n")
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val name = item.optString("full_name", "")
                val desc = item.optString("description", "")
                val stars = item.optInt("stargazers_count", 0)
                sb.append("- $name ($stars stars): $desc\n")
            }
            sb.toString()
        } catch (e: Exception) {
            "GitHub: ${e.message}"
        }
    }

    suspend fun searchStackOverflow(query: String): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://api.stackexchange.com/2.3/search/advanced?order=desc&sort=relevance&q=${java.net.URLEncoder.encode(query, "UTF-8")}&site=stackoverflow&pagesize=3")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val items = json.getJSONArray("items")
            val sb = StringBuilder("StackOverflow:\n")
            for (i in 0 until items.length()) {
                val item = items.getJSONObject(i)
                val title = item.optString("title", "")
                val link = item.optString("link", "")
                sb.append("- $title\n  $link\n")
            }
            sb.toString()
        } catch (e: Exception) {
            "StackOverflow: ${e.message}"
        }
    }

    suspend fun researchTopic(query: String): String = withContext(Dispatchers.IO) {
        val results = StringBuilder()
        results.append("=== Research Agent Report ===\n\n")
        try { results.append(searchGitHub(query)).append("\n\n") } catch (e: Exception) {}
        try { results.append(searchStackOverflow(query)).append("\n\n") } catch (e: Exception) {}
        results.toString()
    }
}
