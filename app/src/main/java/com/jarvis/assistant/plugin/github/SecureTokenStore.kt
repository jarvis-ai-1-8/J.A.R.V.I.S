package com.jarvis.assistant.plugin.github

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey

interface TokenStore {
    fun getString(key: String): String?
    fun putString(key: String, value: String)
    fun remove(key: String)
    fun clear()
}

/**
 * Encrypted token storage for plugin OAuth credentials.
 * Tokens are never logged.
 *
 * If encrypted storage cannot be initialized, this store fails closed: reads return
 * nothing and writes throw an explicit error. It never silently falls back to
 * plaintext SharedPreferences or in-memory token persistence.
 */
class SecureTokenStore internal constructor(
    private val prefs: SharedPreferences?
) : TokenStore {

    constructor(
        context: Context,
        prefsName: String = "jarvis_plugin_tokens"
    ) : this(createEncryptedPrefsOrNull(context, prefsName))

    /** False when encrypted persistent storage could not be initialized. */
    val isEncryptedStorageAvailable: Boolean get() = prefs != null

    override fun getString(key: String): String? = prefs?.getString(key, null)

    override fun putString(key: String, value: String) {
        val encrypted = prefs ?: throw TokenStorageUnavailableException()
        encrypted.edit().putString(key, value).apply()
    }

    override fun remove(key: String) {
        prefs?.edit()?.remove(key)?.apply()
    }

    override fun clear() {
        prefs?.edit()?.clear()?.apply()
    }

    companion object {
        private fun createEncryptedPrefsOrNull(context: Context, prefsName: String): SharedPreferences? {
            return try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    prefsName,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
                )
            } catch (_: Exception) {
                // Fail closed rather than storing OAuth tokens in plaintext.
                null
            }
        }
    }
}

class TokenStorageUnavailableException :
    IllegalStateException("Encrypted token storage is unavailable. Please unlock your device and try again.")

class InMemoryTokenStore : TokenStore {
    private val map = mutableMapOf<String, String>()
    override fun getString(key: String): String? = map[key]
    override fun putString(key: String, value: String) { map[key] = value }
    override fun remove(key: String) { map.remove(key) }
    override fun clear() { map.clear() }
}
