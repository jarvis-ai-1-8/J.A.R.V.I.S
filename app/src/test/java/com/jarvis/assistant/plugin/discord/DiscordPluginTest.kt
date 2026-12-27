package com.jarvis.assistant.plugin.discord

import com.jarvis.assistant.plugin.catalog.PluginCatalog
import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.router.PluginActions
import com.jarvis.assistant.plugin.router.PluginExecutionStatus
import com.jarvis.assistant.plugin.router.PluginIntent
import com.jarvis.assistant.plugin.router.PluginIntentParser
import com.jarvis.assistant.plugin.router.PluginRouter
import com.jarvis.assistant.plugin.router.PluginRouterBackend
import com.jarvis.assistant.plugin.runtime.InMemoryPluginStateStore
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress

class DiscordPluginTest {

    @Test
    fun catalogContainsDiscordPlugin() {
        val def = PluginCatalog.findById("discord")
        assertNotNull(def)
        assertEquals("discord", def?.id)
        assertTrue(def?.requiresConnection == true)
    }

    @Test
    fun webhookValidatorAcceptsOnlyBotghostHttpsWebhook() {
        val client = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("1.1.1.1")) })
        val uri = client.validateWebhookUrl("https://api.botghost.com/webhook/123456789012345678/event_abc")
        assertEquals("api.botghost.com", uri.host)
    }

    @Test
    fun webhookValidatorAcceptsDocumentedTwoAndThreeSegmentFormats() {
        val client = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("1.1.1.1")) })
        val two = client.validateWebhookUrl("https://api.botghost.com/webhook/123456789012345678/event_abc")
        val three = client.validateWebhookUrl("https://api.botghost.com/webhook/seg_one/seg_two/seg_three")
        assertEquals("/webhook/123456789012345678/event_abc", two.path)
        assertEquals("/webhook/seg_one/seg_two/seg_three", three.path)
    }

    @Test
    fun webhookValidatorRejectsUnsafeOrMalformedUrls() {
        val client = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("1.1.1.1")) })
        val bad = listOf(
            "http://api.botghost.com/webhook/1/2",
            "https://evil.example.com/webhook/1/2",
            "https://api.botghost.com/webhook/1/2?token=secret",
            "https://api.botghost.com/webhook/1/2#frag",
            "https://user@api.botghost.com/webhook/1/2",
            "https://api.botghost.com/notwebhook/1/2",
            "https://127.0.0.1/webhook/1/2",
            "javascript:alert(1)",
            "https://api.botghost.com/webhook/onlyone",
            "https://api.botghost.com/webhook/1/2/3/4",
            "https://api.botghost.com/webhook/1//3",
            "https://api.botghost.com/webhook/1/2/",
            "https://api.botghost.com/webhook//2/3",
            "https://api.botghost.com/webhook/1/2/3?x=y",
            "https://api.botghost.com/webhook/1/2/3#frag",
            "https://api.botghost.com/webhook/1/2/3/../4"
        )
        for (url in bad) {
            try {
                client.validateWebhookUrl(url)
                throw AssertionError("should have rejected: $url")
            } catch (_: Exception) {
                // expected
            }
        }
    }

    @Test
    fun webhookValidatorReturnsActionableValidationMessages() {
        val client = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("1.1.1.1")) })
        fun msg(url: String): String = try {
            client.validateWebhookUrl(url)
            error("should reject")
        } catch (e: Exception) { e.message.orEmpty() }
        assertTrue(msg("https://evil.example.com/webhook/1/2").contains("api.botghost.com"))
        val pathMsg = msg("https://api.botghost.com/notwebhook/1/2")
        assertTrue(pathMsg.contains("BotGhost webhook URL"))
        assertFalse(pathMsg.contains("seg_three"))
        assertTrue(msg("http://api.botghost.com/webhook/1/2").contains("https"))
        assertTrue(msg("https://api.botghost.com/webhook/1/2?token=secret").contains("query"))
    }

    @Test
    fun webhookValidatorRejectsPrivateResolvedAddresses() {
        val client = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("127.0.0.1")) })
        try {
            client.triggerEvent(DiscordBotGhostConfig("https://api.botghost.com/webhook/1/2", "key"), emptyList())
            throw AssertionError("should reject private")
        } catch (_: Exception) {
            // expected
        }
    }

    @Test
    fun botGhostManagerAcceptsThreeSegmentSecretAddressWithoutLeakingIt() {
        val pluginManager = PluginManager(InMemoryPluginStateStore())
        pluginManager.install("discord")
        val tokenStore = InMemoryTokenStore()
        val local = InMemoryDiscordLocalStore()
        val realValidator = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("1.1.1.1")) })
        val fakeClient = object : DiscordWebhookApi {
            override fun validateWebhookUrl(url: String): java.net.URI = realValidator.validateWebhookUrl(url)
            override fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable>): DiscordWebhookResult =
                DiscordWebhookResult(true, 200, "ok")
        }
        val mgr = DiscordBotGhostManager(pluginManager, tokenStore, local, fakeClient) { false }
        val save = mgr.saveConfig("https://api.botghost.com/webhook/bot123/event456/TOPSECRETSEGMENT", "secret-key", "Main")
        assertTrue(save.isSuccess)
        val masked = mgr.getMaskedSummary()
        assertEquals("Webhook configured (BotGhost)", masked)
        assertFalse(masked.contains("TOPSECRETSEGMENT"))
        assertFalse(masked.contains("bot123"))
        assertFalse(masked.contains("event456"))
        assertFalse(masked.contains("secret-key"))
        assertFalse(masked.contains("api.botghost.com/webhook/"))
    }

    @Test
    fun saveConfigReturnsActionableErrorWithoutLeakingSecret() {
        val pluginManager = PluginManager(InMemoryPluginStateStore())
        pluginManager.install("discord")
        val tokenStore = InMemoryTokenStore()
        val local = InMemoryDiscordLocalStore()
        val realValidator = DiscordWebhookClient(addressResolver = { listOf(InetAddress.getByName("1.1.1.1")) })
        val fakeClient = object : DiscordWebhookApi {
            override fun validateWebhookUrl(url: String): java.net.URI = realValidator.validateWebhookUrl(url)
            override fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable>): DiscordWebhookResult =
                DiscordWebhookResult(true, 200, "ok")
        }
        val mgr = DiscordBotGhostManager(pluginManager, tokenStore, local, fakeClient) { false }
        val bad = mgr.saveConfig("https://evil.example.com/webhook/123/abc?token=SUPERSECRET", "SUPERSECRETKEY", "x")
        assertTrue(bad.isFailure)
        val msg = bad.exceptionOrNull()?.message.orEmpty()
        assertTrue(msg.contains("api.botghost.com"))
        assertFalse(msg.contains("SUPERSECRET"))
        assertFalse(msg.contains("SUPERSECRETKEY"))
        assertFalse(msg.contains("token=SUPERSECRET"))
    }

    @Test
    fun botGhostManagerDisconnectRemovesSecrets() {
        val pluginManager = PluginManager(InMemoryPluginStateStore())
        pluginManager.install("discord")
        val tokenStore = InMemoryTokenStore()
        val local = InMemoryDiscordLocalStore()
        val fakeClient = object : DiscordWebhookApi {
            override fun validateWebhookUrl(url: String): java.net.URI = java.net.URI(url)
            override fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable>): DiscordWebhookResult =
                DiscordWebhookResult(true, 200, "ok")
        }
        val mgr = DiscordBotGhostManager(pluginManager, tokenStore, local, fakeClient) { false }
        mgr.saveConfig("https://api.botghost.com/webhook/123456789012345678/event_abc", "secret-key", "Main")
        mgr.testAndConnect()
        assertTrue(mgr.isConnected())
        mgr.disconnect()
        assertFalse(mgr.isConnected())
        assertNull(tokenStore.getString("botghost_api_key"))
        assertNull(tokenStore.getString("botghost_webhook_url"))
    }

    @Test
    fun botGhostSendMessageRequiresConfiguredConnection() {
        val pluginManager = PluginManager(InMemoryPluginStateStore())
        pluginManager.install("discord")
        val mgr = DiscordBotGhostManager(
            pluginManager,
            InMemoryTokenStore(),
            InMemoryDiscordLocalStore(),
            object : DiscordWebhookApi {
                override fun validateWebhookUrl(url: String): java.net.URI = java.net.URI(url)
                override fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable>) = DiscordWebhookResult(true, 200, "ok")
            }
        ) { false }
        val result = mgr.sendMessage("hello")
        assertTrue(result.isFailure)
    }

    @Test
    fun botGhostSendMessageUsesExactJarvisMessageVariableContract() {
        val pluginManager = PluginManager(InMemoryPluginStateStore())
        pluginManager.install("discord")
        val tokenStore = InMemoryTokenStore()
        val local = InMemoryDiscordLocalStore()
        var captured: List<DiscordBotGhostVariable> = emptyList()
        val fakeClient = object : DiscordWebhookApi {
            override fun validateWebhookUrl(url: String): java.net.URI = java.net.URI(url)
            override fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable>): DiscordWebhookResult {
                captured = variables
                return DiscordWebhookResult(true, 200, "ok")
            }
        }
        val mgr = DiscordBotGhostManager(pluginManager, tokenStore, local, fakeClient) { false }
        assertTrue(mgr.saveConfig("https://api.botghost.com/webhook/123456789012345678/event_abc", "secret-key", "Main").isSuccess)
        assertTrue(mgr.testAndConnect().isSuccess)

        val result = mgr.sendMessage("hello from jarvis")
        assertTrue(result.isSuccess)
        assertEquals(2, captured.size)
        assertEquals("jarvis_message", captured[0].name)
        assertEquals("{jarvis_message}", captured[0].variable)
        assertEquals("hello from jarvis", captured[0].value)
        assertEquals("jarvis_event", captured[1].name)
        assertEquals("{jarvis_event}", captured[1].variable)
        assertEquals("send_message", captured[1].value)
    }

    @Test
    fun intentParserRecognizesDiscordActionsAndMarksSensitiveOnes() {
        val parser = PluginIntentParser()
        val status = parser.parse("discord status")
        assertEquals(PluginActions.DISCORD_STATUS, status?.action)
        assertFalse(status?.requiresConfirmation == true)

        val send = parser.parse("send discord message: hello team")
        assertEquals(PluginActions.DISCORD_BOT_SEND_MESSAGE, send?.action)
        assertTrue(send?.requiresConfirmation == true)
        assertEquals("hello team", send?.args?.get("message"))

        val trigger = parser.parse("trigger discord botghost event")
        assertEquals(PluginActions.DISCORD_BOT_TRIGGER_EVENT, trigger?.action)
        assertTrue(trigger?.requiresConfirmation == true)
    }

    @Test
    fun routerRequiresConfirmationBeforeBotGhostSend() = runBlocking {
        val backend = FakeDiscordBackend(botConnected = true)
        val router = PluginRouter(backend)
        val result = router.execute(
            PluginIntent(
                action = PluginActions.DISCORD_BOT_SEND_MESSAGE,
                pluginId = "discord",
                args = mapOf("message" to "hello"),
                sourceText = "send discord message: hello",
                requiresConfirmation = true
            ),
            confirmed = false
        )
        assertEquals(PluginExecutionStatus.NEEDS_CONFIRMATION, result.status)
        assertEquals(0, backend.sentMessages.size)

        val confirmed = router.execute(
            PluginIntent(
                action = PluginActions.DISCORD_BOT_SEND_MESSAGE,
                pluginId = "discord",
                args = mapOf("message" to "hello"),
                sourceText = "send discord message: hello",
                requiresConfirmation = true
            ),
            confirmed = true
        )
        assertEquals(PluginExecutionStatus.SUCCESS, confirmed.status)
        assertEquals(listOf("hello"), backend.sentMessages)
    }

    @Test
    fun personalOAuthStateAndPkceArePresentAndCallbackRejectsStateMismatch() {
        val tokenStore = InMemoryTokenStore()
        val local = InMemoryDiscordLocalStore()
        val mgr = DiscordPersonalAuthManager(tokenStore, local)
        mgr.saveClientId("123456789012345678")
        val authUrl = mgr.beginAuthorization().getOrThrow()
        assertTrue(authUrl.contains("code_challenge="))
        assertTrue(authUrl.contains("code_challenge_method=S256"))
        assertTrue(authUrl.contains("state="))
        assertTrue(authUrl.contains("client_id=123456789012345678"))
        assertTrue(authUrl.contains("scope=identify"))

        val bad = mgr.handleRedirect("jarvisdiscord://oauth/callback?code=abc&state=wrong")
        assertTrue(bad.isFailure)
        assertFalse(mgr.hasToken())
    }

    private class FakeDiscordBackend(
        private val personalProfile: DiscordUserProfile? = null,
        private val personalConnected: Boolean = false,
        private val botConfigured: Boolean = false,
        private val botConnected: Boolean = false
    ) : PluginRouterBackend {
        val sentMessages = mutableListOf<String>()
        var triggerCount: Int = 0

        override fun getEntry(pluginId: String): com.jarvis.assistant.plugin.model.PluginEntry? {
            if (pluginId != "discord") return null
            val def = PluginCatalog.findById("discord") ?: return null
            val state = com.jarvis.assistant.plugin.model.PluginState(
                pluginId = "discord",
                installState = com.jarvis.assistant.plugin.model.PluginInstallState.INSTALLED,
                enableState = com.jarvis.assistant.plugin.model.PluginEnableState.ENABLED,
                connectionState = if (botConnected || personalConnected) PluginConnectionState.CONNECTED else PluginConnectionState.DISCONNECTED
            )
            return com.jarvis.assistant.plugin.model.PluginEntry(def, state)
        }
        override fun getEntries() = listOfNotNull(getEntry("discord"))
        override fun githubProfile(): Result<com.jarvis.assistant.plugin.github.GitHubUser> = Result.failure(UnsupportedOperationException("unused"))
        override fun githubRepos(): Result<List<com.jarvis.assistant.plugin.github.GitHubRepo>> = Result.failure(UnsupportedOperationException("unused"))
        override fun githubCommits(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubCommit>> = Result.failure(UnsupportedOperationException("unused"))
        override fun githubBranches(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubBranch>> = Result.failure(UnsupportedOperationException("unused"))
        override fun githubIssues(owner: String, repo: String): Result<List<com.jarvis.assistant.plugin.github.GitHubIssue>> = Result.failure(UnsupportedOperationException("unused"))
        override fun gmailProfile() = Result.failure<com.jarvis.assistant.plugin.gmail.GoogleUserInfo>(UnsupportedOperationException("unused"))
        override fun gmailInbox() = Result.failure<List<com.jarvis.assistant.plugin.gmail.GmailMessageSummary>>(UnsupportedOperationException("unused"))
        override fun gmailSearch(query: String) = Result.failure<List<com.jarvis.assistant.plugin.gmail.GmailMessageSummary>>(UnsupportedOperationException("unused"))
        override fun gmailThreads(query: String?) = Result.failure<List<com.jarvis.assistant.plugin.gmail.GmailThreadSummary>>(UnsupportedOperationException("unused"))
        override fun gmailRead(messageId: String) = Result.failure<com.jarvis.assistant.plugin.gmail.GmailMessageDetail>(UnsupportedOperationException("unused"))
        override fun gmailCreateDraft(to: String, subject: String, body: String, threadId: String?) = Result.failure<com.jarvis.assistant.plugin.gmail.GmailDraft>(UnsupportedOperationException("unused"))
        override fun gmailUpdateDraft(draftId: String, to: String, subject: String, body: String, threadId: String?) = Result.failure<com.jarvis.assistant.plugin.gmail.GmailDraft>(UnsupportedOperationException("unused"))
        override fun gmailSendDraft(draftId: String) = Result.failure<com.jarvis.assistant.plugin.gmail.GmailMessageDetail>(UnsupportedOperationException("unused"))
        override fun gmailSendEmail(to: String, subject: String, body: String, threadId: String?) = Result.failure<com.jarvis.assistant.plugin.gmail.GmailMessageDetail>(UnsupportedOperationException("unused"))
        override fun discordPersonalProfile(): Result<DiscordUserProfile> = personalProfile?.let { Result.success(it) } ?: Result.failure(IllegalStateException("not connected"))
        override fun discordPersonalStatus(): Map<String, Any?> = mapOf("connected" to personalConnected, "username" to personalProfile?.username)
        override fun discordBotStatus(): Map<String, Any?> = mapOf("configured" to botConfigured, "connected" to botConnected, "last_status" to if (botConnected) "Connected" else "Not configured")
        override fun discordBotTriggerEvent(message: String?): Result<DiscordWebhookResult> { triggerCount++; return Result.success(DiscordWebhookResult(true, 200, "triggered")) }
        override fun discordBotSendMessage(message: String): Result<DiscordWebhookResult> { sentMessages += message; return Result.success(DiscordWebhookResult(true, 200, "sent")) }
    }
}
