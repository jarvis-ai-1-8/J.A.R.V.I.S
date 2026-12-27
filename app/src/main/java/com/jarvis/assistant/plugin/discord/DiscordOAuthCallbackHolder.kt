package com.jarvis.assistant.plugin.discord


import kotlinx.coroutines.CompletableDeferred

/**
 * In-process handoff for Discord OAuth redirect. The redirect activity completes this
 * deferred; the dashboard awaits it. No secrets are logged.
 */
object DiscordOAuthCallbackHolder {
    @Volatile
    private var pending: CompletableDeferred<String>? = null

    @Synchronized
    fun begin(): CompletableDeferred<String> {
        pending?.cancel()
        val d = CompletableDeferred<String>()
        pending = d
        return d
    }

    @Synchronized
    fun complete(uri: String) {
        pending?.let { if (!it.isCompleted) it.complete(uri) }
        pending = null
    }

    @Synchronized
    fun cancel() {
        pending?.cancel()
        pending = null
    }
}
