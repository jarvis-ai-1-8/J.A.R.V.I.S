package com.jarvis.app

import android.content.Context
import android.os.Build
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import java.util.Locale
import java.util.UUID

class VoiceManager(context: Context) {
    private var tts: TextToSpeech? = null
    private var isReady = false

    init {
        tts = TextToSpeech(context) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val result = tts?.setLanguage(Locale.US)
                isReady = result != TextToSpeech.LANG_MISSING_DATA && result != TextToSpeech.LANG_NOT_SUPPORTED
                if (isReady) {
                    // Default Jarvis voice tone for all local TTS output.
                    tts?.setSpeechRate(0.92f)
                    tts?.setPitch(0.86f)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                        val preferred = tts?.voices?.firstOrNull { voice ->
                            !voice.isNetworkConnectionRequired &&
                                voice.locale?.language.equals(Locale.ENGLISH.language, ignoreCase = true) &&
                                (voice.name.contains("male", ignoreCase = true) ||
                                    voice.name.contains("en-gb", ignoreCase = true) ||
                                    voice.name.contains("en-us", ignoreCase = true))
                        } ?: tts?.voices?.firstOrNull { voice ->
                            !voice.isNetworkConnectionRequired &&
                                voice.locale?.language.equals(Locale.ENGLISH.language, ignoreCase = true)
                        }
                        preferred?.let { tts?.voice = it }
                    }
                }
            }
        }
    }

    fun speak(text: String) {
        if (isReady && !text.isBlank()) {
            val cleanText = text
                .replace("...", ".")
                .replace("!!", "!")
                .replace("??", "?")
                .take(4000)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                val utteranceId = UUID.randomUUID().toString()
                tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, utteranceId)
            } else {
                @Suppress("DEPRECATION")
                tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null)
            }
        }
    }

    fun speakNatural(text: String) {
        if (!isReady || text.isBlank()) return
        // Add natural pauses
        val naturalText = text
            .replace(". ", "... ")
            .replace(", ", ",, ")
            .replace("!", "! ")
            .replace("?", "? ")
        speak(naturalText)
    }

    fun setSpeed(rate: Float) {
        if (isReady) {
            tts?.setSpeechRate(rate.coerceIn(0.5f, 1.5f))
        }
    }

    fun setPitch(pitch: Float) {
        if (isReady) {
            tts?.setPitch(pitch.coerceIn(0.8f, 1.2f))
        }
    }

    fun shutdown() {
        tts?.stop()
        tts?.shutdown()
    }
}
