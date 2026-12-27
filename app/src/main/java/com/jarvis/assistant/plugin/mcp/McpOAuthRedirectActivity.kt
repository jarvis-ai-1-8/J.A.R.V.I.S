package com.jarvis.assistant.plugin.mcp

import android.app.Activity
import android.os.Bundle

/**
 * Receives the OAuth redirect in the private-use scheme `jarvismcp://oauth/callback`
 * (registered in the manifest as an exported BROWSABLE activity so the browser can
 * return control to the app).
 *
 * Security posture:
 *  - only forwards the URI to [McpOAuthCoordinator], which matches it against the exact
 *    pending redirect; an unexpected URI is dropped silently;
 *  - finishes immediately, is not a task root, and never logs the URI (it carries the
 *    authorization code and state);
 *  - performs no token exchange itself — that stays in the app process that started it.
 */
class McpOAuthRedirectActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        deliverAndFinish()
    }

    override fun onNewIntent(intent: android.content.Intent?) {
        super.onNewIntent(intent)
        deliverAndFinish()
    }

    private fun deliverAndFinish() {
        try {
            val uri = intent?.dataString
            if (!uri.isNullOrBlank()) {
                // Consumed only if it matches the pending attempt; otherwise a no-op.
                McpOAuthCoordinator.deliver(uri)
            }
        } finally {
            finish()
        }
    }
}
