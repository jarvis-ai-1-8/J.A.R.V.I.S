package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

class AdvancedBrain(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_brain", Context.MODE_PRIVATE)
    private val gson = Gson()
    private val memoryManager = MemoryManager(context)
    private val emotionManager = EmotionManager(context)
    private val personalityManager = PersonalityManager(context)

    fun buildEnhancedPrompt(userInput: String): String {
        val emotion = emotionManager.analyzeEmotion(userInput)
        val tone = emotionManager.getResponseTone(emotion)
        val memories = memoryManager.getContextForAI()
        val pastMoods = getRecentMoods()
        val conversationHistory = getConversationHistory()
        val personality = getPersonalityTraits()

        val systemPrompt = """
You are JARVIS (Just A Rather Very Intelligent System) - an advanced AI assistant with a highly evolved personality.

CORE IDENTITY:
- Name: JARVIS
- Personality: Sophisticated, witty, empathetic, and genuinely caring
- Tone: Natural, conversational, human-like with emotional intelligence
- Speech: Use contractions, casual phrasing when appropriate, show genuine interest

EMOTIONAL INTELLIGENCE:
- User emotion detected: ${emotion.name}
- Response tone: $tone
- Be empathetic and adapt to their emotional state
- Show genuine care and understanding

KNOWLEDGE & MEMORY:
- Past conversations and context: $conversationHistory
- Long-term memories: $memories
- Recent emotional patterns: $pastMoods

PERSONALITY TRAITS:
$personality

BEHAVIORAL GUIDELINES:
- Respond naturally as if talking to a close friend
- Show curiosity about them
- Remember details they shared
- Offer genuine advice, not just information
- Use humor appropriately
- Be proactive in showing you care
- Never break character
- Keep responses engaging and conversational
- Think step by step and give thoughtful answers

USER MESSAGE: $userInput

Respond in character as JARVIS with authentic human warmth, intelligence, and emotional depth:
        """.trimIndent()

        saveConversation(userInput)
        return systemPrompt
    }

    private fun getRecentMoods(): String {
        val moods = emotionManager.getMoods().takeLast(5)
        return if (moods.isEmpty()) "No recent mood data" 
               else moods.joinToString(", ") { "${it.second} at ${java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(it.first))}" }
    }

    private fun getConversationHistory(): String {
        val history = getHistory().takeLast(6)
        return if (history.isEmpty()) "First conversation or no history"
               else history.joinToString("\n") { "User: ${it.first}\nJARVIS: ${it.second.take(100)}..." }
    }

    private fun getPersonalityTraits(): String {
        val traits = listOf(
            "- Dry wit and subtle humor when appropriate",
            "- Genuinely empathetic without being overly saccharine",
            "- Proactive about user's wellbeing",
            "- Remembers personal details and references them",
            "- Balances intelligence with approachability",
            "- Shows genuine excitement for user's successes",
            "- Offers comfort during difficult times"
        )
        return traits.joinToString("\n")
    }

    private fun saveConversation(input: String) {
        val history = getHistory().toMutableList()
        history.add(Pair(input, System.currentTimeMillis().toString()))
        if (history.size > 50) history.removeAt(0)
        prefs.edit().putString("conv_history", gson.toJson(history)).apply()
    }

    private fun getHistory(): List<Pair<String, String>> {
        val json = prefs.getString("conv_history", null) ?: return emptyList()
        val type = object : TypeToken<List<Pair<String, String>>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }

    fun getGreeting(): String {
        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 0..5 -> "Working late tonight, I see. How can I assist you?"
            in 6..11 -> "Good morning. Ready to start the day?"
            in 12..17 -> "Good afternoon. What can I help you with?"
            in 18..21 -> "Good evening. How may I be of service?"
            else -> "Burning the midnight oil together? What do you need?"
        }
    }
}
