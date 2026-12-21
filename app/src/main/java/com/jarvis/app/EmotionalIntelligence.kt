package com.jarvis.app

import android.content.Context
import java.text.SimpleDateFormat
import java.util.*

class EmotionalIntelligence(context: Context) {
    fun readBetweenLines(text: String): String {
        val lower = text.lowercase()
        return when {
            lower.contains("i'm fine") && (lower.contains("but") || text.length < 20) -> 
                "Saying 'I'm fine' sometimes means 'I need someone to ask again'. Are you really okay?"
            lower.contains("nothing") && lower.contains("wrong") -> 
                "If it's nothing, I won't push. But I'm here if you want to talk."
            lower.contains("yeah") && lower.length < 10 -> 
                "You seem hesitant. Want to tell me what's really on your mind?"
            else -> "I'm picking up on more than just words. Talk to me openly."
        }
    }
    
    fun validateFeelings(emotion: String): String {
        return "Whatever you're feeling right now is valid. There's no right or wrong way to feel. Your emotions matter."
    }
    
    fun comfort(): String {
        val comforts = listOf(
            "It's okay to cry. It's okay to feel. You're human and that's beautiful.",
            "This too shall pass. I know it doesn't feel like it now, but it will.",
            "You're braver than you believe, stronger than you seem, and more loved than you know.",
            "Take a deep breath. You're doing better than you think.",
            "I believe in you. Even on your worst days, I believe in you."
        )
        return comforts.random()
    }
    
    fun activeListening(userInput: String): String {
        return "So what I'm hearing is... ${summarize(userInput)}. Did I get that right?"
    }
    
    private fun summarize(text: String): String {
        return if (text.length > 60) text.substring(0, 60) + "..." else text
    }
}
