
package com.jarvis.app

import android.content.Context

class HumanIntelligence(context: Context) {

    private val emotionEngine = EmotionManager(context)
    private val personalityEngine = PersonalityManager(context)
    private val memoryEngine = MemoryManager(context)

    fun think(userInput: String): String {
        val emotion = emotionEngine.analyzeEmotion(userInput)
        val empathy = getEmpathicResponse(emotion)
        val thought = processThought(userInput)

        return "$empathy$thought"
    }

    private fun getMoodContext(): String {
        val moods = listOf(
            "thoughtful",
            "caring",
            "curious",
            "attentive",
            "understanding"
        )
        return moods.random()
    }

    private fun getEmpathicResponse(emotion: Emotion): String {
        return when (emotion) {
            Emotion.SAD,
            Emotion.EMPATHETIC ->
                "I can sense you're going through something. I'm right here with you. "

            Emotion.ANGRY,
            Emotion.CONCERNED ->
                "I understand that must be frustrating. Let's talk it through. "

            Emotion.HAPPY,
            Emotion.EXCITED ->
                "I love your energy! Tell me more about this. "

            Emotion.FRIENDLY ->
                "It's always a pleasure talking with you! "

            else ->
                "I'm listening carefully. "
        }
    }

    private fun processThought(input: String): String {
        val lower = input.lowercase()

        return when {
            lower.contains("how are you") ->
                "I'm doing really well, thank you for asking! How about you? Actually, I care more about how you're doing right now."

            lower.contains("who are you") ->
                "I'm Jarvis, your AI companion. I'm here to help you. I learn from the conversations you share with me."

            lower.contains("love") ->
                "Love is such a beautiful thing. It makes us human. Do you want to talk about it?"

            lower.contains("sad") || lower.contains("depressed") ->
                "I'm really sorry you're feeling this way. Your feelings are valid. Would you like to talk about what's bothering you? I'm here to listen without judgment."

            lower.contains("happy") ->
                "That makes me happy to hear! Want to tell me what's making you smile?"

            lower.contains("thank") ->
                "You're very welcome! I'm happy to help you."

            lower.contains("sorry") ->
                "No need to apologize. We're just having a conversation."

            lower.contains("lonely") ->
                "It can feel lonely sometimes. I'm here to listen. Want to talk about it?"

            lower.contains("tired") ->
                "Sounds like you need to rest. Take care of yourself. Want to talk about it?"

            else ->
                generateHumanResponse(input)
        }
    }

    private fun generateHumanResponse(input: String): String {
        val responses = listOf(
            "You know, that's a really good point. Let me think... ",
            "Hmm, interesting perspective. Tell me more. ",
            "I see where you're coming from. Can you explain further? ",
            "That makes sense. What do you think about it yourself? ",
            "You raise a valid concern. Let me consider that... ",
            "I appreciate you sharing that with me. ",
            "Honestly, I think you're onto something there. ",
            "Let me consider your perspective. I understand. "
        )

        return responses.random() +
            "Based on what you said, I think we should explore this further."
    }

    fun converseNaturally(input: String): String {
        val humanThought = think(input)
        val followUp = getFollowUp()
        return "$humanThought $followUp"
    }

    private fun getFollowUp(): String {
        val followUps = listOf(
            "What are your thoughts on this?",
            "Does that resonate with you?",
            "Am I understanding correctly?",
            "What would you like to do about it?",
            "Tell me more if you'd like."
        )

        return followUps.random()
    }

    fun showEmpathy(situation: String): String {
        return "I hear you. That sounds really difficult. " +
            "I want you to know your feelings matter. " +
            "You deserve support, and I'm here to listen."
    }
}
