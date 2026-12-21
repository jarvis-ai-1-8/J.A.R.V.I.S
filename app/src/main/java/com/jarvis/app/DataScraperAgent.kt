package com.jarvis.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.HttpURLConnection
import java.net.URL

class DataScraperAgent {
    suspend fun getWeather(city: String = "London"): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://wttr.in/${city.replace(" ", "+")}?format=3")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            conn.setRequestProperty("User-Agent", "curl")
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            "Weather: $response"
        } catch (e: Exception) {
            "Weather: ${e.message}"
        }
    }

    suspend fun getIPInfo(): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://api.ipify.org?format=json")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val ip = json.optString("ip", "")
            "Public IP: $ip"
        } catch (e: Exception) {
            "IP: ${e.message}"
        }
    }

    suspend fun getRandomFact(): String = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://uselessfacts.jsph.pl/random.json?language=en")
            val conn = url.openConnection() as HttpURLConnection
            conn.requestMethod = "GET"
            val response = BufferedReader(InputStreamReader(conn.inputStream)).readText()
            val json = JSONObject(response)
            val fact = json.optString("text", "")
            "Random Fact: $fact"
        } catch (e: Exception) {
            "Fact: ${e.message}"
        }
    }

    suspend fun gatherData(): String = withContext(Dispatchers.IO) {
        val results = StringBuilder()
        results.append("=== Data Scraper Agent Report ===\n\n")
        try { results.append(getWeather()).append("\n\n") } catch (e: Exception) {}
        try { results.append(getIPInfo()).append("\n\n") } catch (e: Exception) {}
        try { results.append(getRandomFact()).append("\n\n") } catch (e: Exception) {}
        results.toString()
    }
}
