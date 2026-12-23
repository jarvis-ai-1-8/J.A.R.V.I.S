package com.jarvis.assistant.security

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CertificatePinTest {

    private val pin = "AB".repeat(32)

    @Test
    fun emptyPinNeverTrustsAnySigner() {
        assertFalse(isSignerTrusted(listOf(pin), ""))
        assertFalse(isSignerTrusted(listOf(pin), "   \n,,;"))
    }

    @Test
    fun colonSeparatedLowercasePinMatchesSigner() {
        val colonSeparatedLower = pin.chunked(2).joinToString(":").lowercase()
        assertTrue(isSignerTrusted(listOf(pin), colonSeparatedLower))
        assertTrue(isSignerTrusted(listOf(pin.lowercase()), colonSeparatedLower))
    }

    @Test
    fun multiplePinsAreSupported() {
        val other = "CD".repeat(32)
        assertTrue(isSignerTrusted(listOf(pin), "$other, $pin"))
        assertTrue(isSignerTrusted(listOf(pin), "$other\n$pin"))
    }

    @Test
    fun malformedPinIsIgnored() {
        assertFalse(isSignerTrusted(listOf(pin), "AB:CD:EF"))
        assertFalse(isSignerTrusted(listOf(pin), "ZZ".repeat(32)))
        assertFalse(isSignerTrusted(listOf(pin), "$pin-extra"))
    }

    @Test
    fun mismatchedOrMissingSignerIsRejected() {
        assertFalse(isSignerTrusted(emptyList(), pin))
        assertFalse(isSignerTrusted(listOf("CD".repeat(32)), pin))
    }
}
