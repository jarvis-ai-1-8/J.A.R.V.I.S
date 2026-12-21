package com.jarvis.app
import kotlin.random.Random
class RandomGenerator {
    fun randomInt(min: Int, max: Int) = Random.nextInt(min, max + 1)
    fun randomString(length: Int): String {
        val chars = ('A'..'Z') + ('a'..'z') + ('0'..'9')
        return (1..length).map { chars.random() }.joinToString("")
    }
    fun coinFlip() = if (Random.nextBoolean()) "Heads" else "Tails"
    fun diceRoll() = Random.nextInt(1, 7)
}
