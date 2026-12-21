package com.jarvis.app

import android.content.Context
import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.reflect.TypeToken

enum class Emotion {
    NEUTRAL, HAPPY, EXCITED, EMPATHETIC, CONCERNED, CALM, FRIENDLY, SAD, ANGRY
}

class EmotionManager(context: Context) {
    private val prefs: SharedPreferences = context.getSharedPreferences("jarvis_emotion", Context.MODE_PRIVATE)
    private val gson = Gson()

    fun analyzeEmotion(text: String): Emotion {
        val lower = text.lowercase()
        return when {
            lower.contains("happy") || lower.contains("great") || lower.contains("awesome") || lower.contains("love") -> Emotion.HAPPY
            lower.contains("excited") || lower.contains("wow") || lower.contains("amazing") -> Emotion.EXCITED
            lower.contains("sad") || lower.contains("depressed") -> Emotion.SAD
            lower.contains("sorry") || lower.contains("upset") -> Emotion.EMPATHETIC
            lower.contains("worried") || lower.contains("anxious") || lower.contains("stress") -> Emotion.CONCERNED
            lower.contains("thank") || lower.contains("please") -> Emotion.FRIENDLY
            lower.contains("calm") || lower.contains("relax") -> Emotion.CALM
            lower.contains("angry") || lower.contains("mad") || lower.contains("furious") -> Emotion.ANGRY
            else -> Emotion.NEUTRAL
        }
    }

    fun getResponseTone(emotion: Emotion): String {
        return when (emotion) {
            Emotion.HAPPY -> "I'm glad to hear that! "
            Emotion.EXCITED -> "That sounds exciting! "
            Emotion.EMPATHETIC -> "I understand how you feel. I'm here to help. "
            Emotion.CONCERNED -> "I hear you. Let's work through this together. "
            Emotion.FRIENDLY -> "You're welcome! "
            Emotion.CALM -> "Take your time. I'm here for you. "
            Emotion.SAD -> "I understand how you feel. I'm here to help. "
            Emotion.ANGRY -> "I hear you. Let's work through this together. "
            Emotion.NEUTRAL -> ""
        }
    }

    fun saveMood(mood: String) {
        val moods = getMoods().toMutableList()
        moods.add(Pair(System.currentTimeMillis(), mood))
        if (moods.size > 30) moods.removeAt(0)
        prefs.edit().putString("moods", gson.toJson(moods)).apply()
    }

    fun getMoods(): List<Pair<Long, String>> {
        val json = prefs.getString("moods", null) ?: return emptyList()
        val type = object : TypeToken<List<Pair<Long, String>>>() {}.type
        return gson.fromJson(json, type) ?: emptyList()
    }
}
