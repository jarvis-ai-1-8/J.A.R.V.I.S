package com.jarvis.app

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MasterInfoAgent {
    private val webAgent = WebInfoAgent()
    private val researchAgent = ResearchAgent()
    private val scraperAgent = DataScraperAgent()

    suspend fun gatherAllInformation(query: String): String = withContext(Dispatchers.IO) {
        val results = StringBuilder()
        results.append("╔══════════════════════════════════════╗\n")
        results.append("║   JARVIS ADVANCED INFO GATHERING    ║\n")
        results.append("╚══════════════════════════════════════╝\n\n")
        
        try {
            results.append(webAgent.gatherComprehensive(query)).append("\n")
        } catch (e: Exception) {
            results.append("Web Agent Error: ${e.message}\n\n")
        }
        
        try {
            results.append(researchAgent.researchTopic(query)).append("\n")
        } catch (e: Exception) {
            results.append("Research Agent Error: ${e.message}\n\n")
        }
        
        try {
            results.append(scraperAgent.gatherData()).append("\n")
        } catch (e: Exception) {
            results.append("Data Agent Error: ${e.message}\n\n")
        }
        
        results.append("=== Gathering Complete ===\n")
        results.append("Powered by Free AI Agents")
        results.toString()
    }

    suspend fun quickSearch(query: String): String = withContext(Dispatchers.IO) {
        webAgent.searchDuckDuckGo(query)
    }
}
