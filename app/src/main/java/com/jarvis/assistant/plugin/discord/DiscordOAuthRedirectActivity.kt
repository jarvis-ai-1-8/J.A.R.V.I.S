package com.jarvis.assistant.plugin.discord

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * OAuth redirect target for Discord personal-account sign-in.
 * Exported only so the browser can return the authorization code.
 * It forwards the URI to the in-process holder and finishes without logging.
 */
class DiscordOAuthRedirectActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent?.data
        if (uri != null && uri.scheme == "jarvisdiscord" && uri.host == "oauth" && uri.path == "/callback") {
            DiscordOAuthCallbackHolder.complete(uri.toString())
        }
        // Bring dashboard back to front if it exists.
        try {
            val next = Intent(this, DiscordPluginActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            startActivity(next)
        } catch (_: Exception) {
        }
        finish()
    }
}
