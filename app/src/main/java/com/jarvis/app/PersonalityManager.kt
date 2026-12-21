package com.jarvis.app

import android.content.Context
import kotlin.random.Random

class PersonalityManager(context: Context) {
    private val responses = listOf(
        "I see. Let me think about that...",
        "That's interesting. Tell me more.",
        "Got it. I'm on it.",
        "Hmm, let me process this...",
        "I understand. Here's what I think:",
        "You know, I care about helping you with this.",
        "I'm here to support you.",
        "Let me help you with that.",
        "That's a good question. Here's my take:",
        "I appreciate you talking to me about this."
    )

    private val empatheticPhrases = listOf(
        "I understand how that must feel.",
        "That sounds tough. I'm here for you.",
        "I care about you. Let's figure this out together.",
        "It's okay to feel that way.",
        "You're not alone in this."
    )

    fun getNaturalResponse(): String = responses.random()

    fun getEmpathy(): String = empatheticPhrases.random()

    fun getCasualGreeting(): String = listOf(
        "Hey there! How can I help you today?",
        "Hi! What can I do for you?",
        "Hello! Nice to talk to you again.",
        "Hey! What's on your mind?",
        "Hi there! How are you doing?"
    ).random()

    fun humanizePrompt(userPrompt: String, context: String): String {
        return "You are Jarvis, an empathetic, caring AI companion with deep human-like personality. Speak naturally like a close friend - warm, genuine, understanding. Show emotions appropriately. Use contractions (I'm, you're, don't) when natural. Be conversational, casual but respectful. Show empathy, care, and genuine interest. Remember you're talking to a human with feelings. ${if (context.isNotEmpty()) "Context:\n$context\n" else ""}User says: $userPrompt\n\nRespond as Jarvis with authentic human warmth and feelings:"
    }
}
