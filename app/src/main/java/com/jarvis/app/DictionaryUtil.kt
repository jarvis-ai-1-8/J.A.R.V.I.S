package com.jarvis.app
class DictionaryUtil {
    private val dict = mapOf(
        "hello" to "used as a greeting", "world" to "the earth", "ai" to "artificial intelligence",
        "jarvis" to "just a rather very intelligent system", "code" to "program instructions"
    )
    fun lookup(word: String): String = dict[word.lowercase()] ?: "Definition not found"
}
