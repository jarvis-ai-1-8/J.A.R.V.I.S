package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubApiClient
import com.jarvis.assistant.plugin.github.GitHubApiException
import com.jarvis.assistant.plugin.github.GitHubAuthManager
import com.jarvis.assistant.plugin.github.GitHubLocalStore
import com.jarvis.assistant.plugin.github.InMemoryGitHubLocalStore
import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import com.jarvis.assistant.plugin.github.TokenStore
import com.jarvis.assistant.plugin.model.PluginConnectionState
import com.jarvis.assistant.plugin.model.PluginEnableState
import com.jarvis.assistant.plugin.model.PluginInstallState
import com.jarvis.assistant.plugin.runtime.InMemoryPluginStateStore
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAuthManagerTest {

    private fun apiClient(handler: (Request) -> Pair<Int, String>): GitHubApiClient {
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val (code, body) = handler(chain.request())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return GitHubApiClient(http = http)
    }

    private fun pluginManager(): PluginManager {
        val manager = PluginManager(InMemoryPluginStateStore())
        manager.install("github")
        manager.enable("github")
        return manager
    }

    private fun manager(
        api: GitHubApiClient,
        plugins: PluginManager = pluginManager(),
        tokenStore: TokenStore = InMemoryTokenStore(),
        localStore: GitHubLocalStore = InMemoryGitHubLocalStore(),
        configuredClientId: String = "appClient123",
        now: () -> Long = { 0L },
        delayFn: suspend (Long) -> Unit = {},
        logger: (String) -> Unit = {}
    ): GitHubAuthManager = GitHubAuthManager(
        pluginManager = plugins,
        tokenStore = tokenStore,
        api = api,
        localStore = localStore,
        configuredClientId = configuredClientId,
        now = now,
        delayFn = delayFn,
        logger = logger
    )

    private val deviceCodeJson =
        """{"device_code":"dc123","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""

    @Test
    fun deviceFlowSuccessConnectsOnlyAfterTokenAndProfileVerification() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to """{"access_token":"tok-success","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 200 to """{"login":"octocat","name":"The Octocat","avatar_url":"https://a.example/a.png","html_url":"https://github.com/octocat"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens, localStore = local)

        val code = auth.startDeviceAuth().getOrThrow()
        assertEquals("ABCD-1234", code.userCode)
        assertTrue(auth.hasPendingAuthorization())
        assertNull(tokens.getString("github_access_token"))
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)

        val user = auth.pollForAuthorization(code).getOrThrow()
        assertEquals("octocat", user.login)
        assertEquals("The Octocat", user.name)
        assertEquals("tok-success", tokens.getString("github_access_token"))
        assertEquals("octocat", auth.getStoredUserLogin())
        assertEquals(PluginConnectionState.CONNECTED, plugins.getState("github").connectionState)
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("pending_device_code"))
        assertEquals(0L, local.getLong("pending_device_expires_at"))
        assertEquals(0, local.getInt("pending_interval"))
    }

    @Test
    fun pendingAuthorizationNeverConnectsOrStoresToken() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        var fakeNow = 0L
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to
                    """{"device_code":"dc-pending","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":1,"interval":5}"""
                "/login/oauth/access_token" -> 200 to """{"error":"authorization_pending"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(
            api = api,
            plugins = plugins,
            tokenStore = tokens,
            localStore = local,
            now = { fakeNow },
            delayFn = { ms -> fakeNow += ms }
        )
        val code = auth.startDeviceAuth().getOrThrow()
        var pendingCallbacks = 0
        val result = auth.pollForAuthorization(code) {
            pendingCallbacks += 1
            assertNull(tokens.getString("github_access_token"))
            assertFalse(auth.hasToken())
            assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
        }
        assertTrue(result.isFailure)
        assertTrue(pendingCallbacks >= 1)
        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasToken())
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("pending_device_code"))
        assertEquals(0L, local.getLong("pending_device_expires_at"))
        assertEquals(0, local.getInt("pending_interval"))
    }

    @Test
    fun deviceFlowSuccessInstallsEnablesAndConnectsFreshPlugin() = runBlocking {
        val plugins = PluginManager(InMemoryPluginStateStore())
        val tokens = InMemoryTokenStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to
                    """{"access_token":"tok-fresh-connect","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 200 to """{"login":"octocat","name":"The Octocat"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens)
        val code = auth.startDeviceAuth().getOrThrow()
        val user = auth.pollForAuthorization(code).getOrThrow()

        assertEquals("octocat", user.login)
        val state = plugins.getState("github")
        assertEquals(PluginInstallState.INSTALLED, state.installState)
        assertEquals(PluginEnableState.ENABLED, state.enableState)
        assertEquals(PluginConnectionState.CONNECTED, state.connectionState)
    }

    @Test
    fun deviceFlowDeniedDoesNotConnectOrStoreToken() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to """{"error":"access_denied"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens, localStore = local)
        val code = auth.startDeviceAuth().getOrThrow()

        val result = auth.pollForAuthorization(code)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("denied", ignoreCase = true))
        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasPendingAuthorization())
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
    }

    @Test
    fun deviceFlowExpiredClearsPendingAndDoesNotConnect() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to """{"error":"expired_token"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens, localStore = local)
        val code = auth.startDeviceAuth().getOrThrow()

        val result = auth.pollForAuthorization(code)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("expired", ignoreCase = true))
        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("pending_device_code"))
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
    }

    @Test
    fun deviceFlowTimeoutClearsPendingAndNeverConnects() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        var fakeNow = 0L
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to
                    """{"device_code":"dc-timeout","user_code":"WXYZ-1234","verification_uri":"https://github.com/login/device","expires_in":1,"interval":5}"""
                "/login/oauth/access_token" -> 200 to """{"error":"authorization_pending"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(
            api = api,
            plugins = plugins,
            tokenStore = tokens,
            localStore = local,
            now = { fakeNow },
            delayFn = { ms -> fakeNow += ms }
        )
        val code = auth.startDeviceAuth().getOrThrow()
        val result = auth.pollForAuthorization(code)

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("timed out", ignoreCase = true))
        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasPendingAuthorization())
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
    }

    @Test
    fun cancellationClearsPendingAuthorization() = runBlocking {
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                else -> 404 to """{}"""
            }
        }
        val auth = manager(
            api = api,
            localStore = local,
            delayFn = { throw CancellationException("cancelled") }
        )
        val code = auth.startDeviceAuth().getOrThrow()
        assertTrue(auth.hasPendingAuthorization())

        try {
            auth.pollForAuthorization(code)
            throw AssertionError("Expected cancellation")
        } catch (_: CancellationException) {
            // expected
        }
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("pending_device_code"))
        assertEquals(0L, local.getLong("pending_device_expires_at"))
        assertEquals(0, local.getInt("pending_interval"))

        // Explicit cancel button path also clears pending state.
        auth.startDeviceAuth().getOrThrow()
        assertTrue(auth.hasPendingAuthorization())
        auth.cancelAuthorization()
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("pending_device_code"))
        assertEquals(0L, local.getLong("pending_device_expires_at"))
        assertEquals(0, local.getInt("pending_interval"))
    }

    @Test
    fun clientIdValidationAndConfiguredFallback() {
        val api = apiClient { throw AssertionError("API must not be called without a valid client ID") }
        val local = InMemoryGitHubLocalStore()
        val auth = manager(api = api, localStore = local, configuredClientId = "appClient-1")

        assertTrue(auth.hasConfiguredClientId())
        assertEquals("appClient-1", auth.getClientId())
        assertEquals("", auth.getManualClientId())

        assertFalse(auth.saveClientId("bad client id"))
        assertFalse(auth.saveClientId(""))
        assertFalse(auth.saveClientId("a".repeat(129)))

        // A manual ID is stored only as a fallback; the app-configured ID stays active.
        assertTrue(auth.saveClientId("  manual.Client-2  "))
        assertEquals("manual.Client-2", auth.getManualClientId())
        assertEquals("appClient-1", auth.getClientId())

        auth.clearManualClientId()
        assertEquals("", auth.getManualClientId())
        assertEquals("appClient-1", auth.getClientId())

        val noConfigAuth = manager(api = api, configuredClientId = "")
        assertFalse(noConfigAuth.hasConfiguredClientId())
        assertTrue(noConfigAuth.saveClientId("manual.Client-3"))
        assertEquals("manual.Client-3", noConfigAuth.getClientId())
        noConfigAuth.clearManualClientId()
        assertEquals("", noConfigAuth.getClientId())
        val result = noConfigAuth.startDeviceAuth()
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull()!!.message!!.contains("client ID", ignoreCase = true))
        assertFalse(noConfigAuth.hasPendingAuthorization())
    }

    @Test
    fun unauthorizedApiOperationClearsTokenAndDisconnectsPlugin() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to """{"access_token":"tok-401-case","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 200 to """{"login":"octocat","name":"The Octocat"}"""
                "/user/repos" -> 401 to """{"message":"Bad credentials tok-401-case"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens)
        val code = auth.startDeviceAuth().getOrThrow()
        auth.pollForAuthorization(code).getOrThrow()
        assertEquals(PluginConnectionState.CONNECTED, plugins.getState("github").connectionState)

        val repos = auth.listRepos()
        assertTrue(repos.isFailure)
        assertEquals(401, (repos.exceptionOrNull() as com.jarvis.assistant.plugin.github.GitHubApiException).code)
        assertNull(tokens.getString("github_access_token"))
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
        assertFalse(repos.exceptionOrNull()!!.message!!.contains("tok-401-case"))
    }

    @Test
    fun unauthorizedResponseHandledConsistentlyAcrossAllGitHubOperations() = runBlocking {
        val secretToken = "tok-401-every-operation"
        val operations: List<Pair<String, (GitHubAuthManager) -> Result<*>>> = listOf(
            "repos" to { auth -> auth.listRepos() },
            "branches" to { auth -> auth.listBranches("owner", "repo") },
            "commits" to { auth -> auth.listCommits("owner", "repo") },
            "issues" to { auth -> auth.listIssues("owner", "repo") },
            "profile" to { auth -> auth.fetchProfile() }
        )

        for ((name, operation) in operations) {
            val plugins = pluginManager()
            val tokens = InMemoryTokenStore()
            val local = InMemoryGitHubLocalStore()
            var profileCalls = 0
            val api = apiClient { req ->
                val path = req.url.encodedPath
                when {
                    path == "/login/device/code" -> 200 to deviceCodeJson
                    path == "/login/oauth/access_token" -> 200 to
                        """{"access_token":"$secretToken","token_type":"bearer","scope":"read:user public_repo"}"""
                    path == "/user" && profileCalls++ == 0 -> 200 to """{"login":"octocat","name":"The Octocat"}"""
                    path == "/user" || path == "/user/repos" ||
                        path.startsWith("/repos/owner/repo/") ->
                        401 to """{"message":"Bad credentials $secretToken"}"""
                    else -> 404 to """{}"""
                }
            }
            val auth = manager(api = api, plugins = plugins, tokenStore = tokens, localStore = local)
            val code = auth.startDeviceAuth().getOrThrow()
            auth.pollForAuthorization(code).getOrThrow()
            assertEquals(name, PluginConnectionState.CONNECTED, plugins.getState("github").connectionState)

            val result = operation(auth)
            assertTrue("$name should fail with 401", result.isFailure)
            val error = result.exceptionOrNull()
            assertTrue("$name should surface GitHubApiException", error is GitHubApiException)
            assertEquals(name, 401, (error as GitHubApiException).code)
            assertFalse(name, error.message.orEmpty().contains(secretToken))
            assertNull(name, tokens.getString("github_access_token"))
            assertFalse(name, auth.hasToken())
            assertNull(name, auth.getStoredUserLogin())
            assertNull(name, auth.getStoredUserName())
            assertEquals(name, PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
        }
    }

    @Test
    fun disconnectClearsTokenProfilePendingStateAndPluginConnection() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to
                    """{"access_token":"tok-disconnect-secret","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 200 to """{"login":"octocat","name":"The Octocat"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens, localStore = local)
        val code = auth.startDeviceAuth().getOrThrow()
        auth.pollForAuthorization(code).getOrThrow()
        assertEquals(PluginConnectionState.CONNECTED, plugins.getState("github").connectionState)
        auth.startDeviceAuth().getOrThrow()
        assertTrue(auth.hasPendingAuthorization())

        auth.disconnect()

        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasToken())
        assertNull(auth.getAccessTokenOrNull())
        assertNull(auth.getStoredUserLogin())
        assertNull(auth.getStoredUserName())
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("pending_device_code"))
        assertNull(local.getString("github_user_login"))
        assertNull(local.getString("github_user_name"))
        assertNull(local.getString("github_access_token"))
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
        assertTrue(auth.requireAccessTokenSafely().isFailure)
    }

    @Test
    fun cancelAuthorizationDiscardsTokenCommittedInRaceWithCancel() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to
                    """{"access_token":"tok-race-cancel","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 200 to """{"login":"octocat","name":"The Octocat"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(api = api, plugins = plugins, tokenStore = tokens, localStore = local)
        val code = auth.startDeviceAuth().getOrThrow()
        auth.pollForAuthorization(code).getOrThrow()
        assertEquals(PluginConnectionState.CONNECTED, plugins.getState("github").connectionState)
        assertTrue(auth.hasToken())

        // Simulates the user's cancel arriving just after the token commit won the lock.
        auth.cancelAuthorization()

        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasToken())
        assertNull(auth.getStoredUserLogin())
        assertFalse(auth.hasPendingAuthorization())
        assertNull(local.getString("github_user_login"))
        assertNull(local.getString("github_user_name"))
        assertNull(local.getString("github_access_token"))
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
    }

    private fun GitHubAuthManager.requireAccessTokenSafely(): Result<String> = try {
        Result.success(requireAccessToken())
    } catch (e: Exception) {
        Result.failure(e)
    }

    @Test
    fun verificationFailureDoesNotStoreTokenConnectOrLeakToken() = runBlocking {
        val plugins = pluginManager()
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val logs = mutableListOf<String>()
        val secretToken = "tok-should-never-leak-123"
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to deviceCodeJson
                "/login/oauth/access_token" -> 200 to """{"access_token":"$secretToken","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 500 to """{"message":"echoed $secretToken"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = manager(
            api = api,
            plugins = plugins,
            tokenStore = tokens,
            localStore = local,
            logger = { logs += it }
        )
        val code = auth.startDeviceAuth().getOrThrow()
        val result = auth.pollForAuthorization(code)

        assertTrue(result.isFailure)
        val message = result.exceptionOrNull()!!.message.orEmpty()
        assertFalse(message.contains(secretToken))
        assertTrue(logs.none { it.contains(secretToken) })
        assertNull(tokens.getString("github_access_token"))
        assertFalse(auth.hasPendingAuthorization())
        assertFalse(auth.hasToken())
        assertEquals(PluginConnectionState.DISCONNECTED, plugins.getState("github").connectionState)
        assertNotNull(local) // pending key checks are asserted via hasPendingAuthorization
    }
}
