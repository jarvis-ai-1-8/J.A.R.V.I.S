package com.jarvis.assistant.plugin

import android.content.SharedPreferences
import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import com.jarvis.assistant.plugin.github.SecureTokenStore
import com.jarvis.assistant.plugin.github.TokenStorageUnavailableException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubTokenStoreTest {

    @Test
    fun storesReadsAndDeletesToken() {
        val store = InMemoryTokenStore()
        assertNull(store.getString("github_access_token"))

        store.putString("github_access_token", "token-value")
        store.putString("github_token_type", "bearer")

        assertEquals("token-value", store.getString("github_access_token"))
        assertEquals("bearer", store.getString("github_token_type"))

        store.remove("github_access_token")
        assertNull(store.getString("github_access_token"))
        assertEquals("bearer", store.getString("github_token_type"))
    }

    @Test
    fun clearRemovesAllValues() {
        val store = InMemoryTokenStore()
        store.putString("a", "1")
        store.putString("b", "2")
        store.clear()
        assertNull(store.getString("a"))
        assertNull(store.getString("b"))
    }

    @Test
    fun unavailableEncryptedStorageFailsClosedInsteadOfStoringPlaintext() {
        val store = SecureTokenStore(null as SharedPreferences?)
        assertFalse(store.isEncryptedStorageAvailable)
        assertNull(store.getString("github_access_token"))
        try {
            store.putString("github_access_token", "tok-must-not-persist")
            throw AssertionError("Expected encrypted storage failure")
        } catch (e: TokenStorageUnavailableException) {
            assertTrue(e.message.orEmpty().contains("Encrypted token storage", ignoreCase = true))
            assertFalse(e.message.orEmpty().contains("tok-must-not-persist"))
        }
        assertNull(store.getString("github_access_token"))
        store.remove("github_access_token")
        store.clear()
    }
}
