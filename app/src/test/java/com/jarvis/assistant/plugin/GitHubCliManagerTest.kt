package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubApiClient
import com.jarvis.assistant.plugin.github.GitHubAuthManager
import com.jarvis.assistant.plugin.github.GitHubCliCommand
import com.jarvis.assistant.plugin.github.GitHubCliCommandParser
import com.jarvis.assistant.plugin.github.GitHubCliConfirmationRequiredException
import com.jarvis.assistant.plugin.github.GitHubCliManager
import com.jarvis.assistant.plugin.github.GitHubCliNotConnectedException
import com.jarvis.assistant.plugin.github.GitHubCliProcessResult
import com.jarvis.assistant.plugin.github.GitHubCliProcessRunner
import com.jarvis.assistant.plugin.github.GitHubCliRuntime
import com.jarvis.assistant.plugin.github.GitHubCliRuntimeInfo
import com.jarvis.assistant.plugin.github.GitHubCliRuntimeUnavailableException
import com.jarvis.assistant.plugin.github.GitHubCliUnauthorizedException
import com.jarvis.assistant.plugin.github.GitHubCliTimeoutException
import com.jarvis.assistant.plugin.github.InMemoryGitHubLocalStore
import com.jarvis.assistant.plugin.github.InMemoryTokenStore
import com.jarvis.assistant.plugin.model.PluginConnectionState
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
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitHubCliManagerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private val okRuntime = object : GitHubCliRuntime {
        override fun resolve() = GitHubCliRuntimeInfo(
            available = true,
            binaryPath = "/fake/libgh_cli.so",
            version = "2.105.0",
            abi = "arm64-v8a",
            error = null
        )
    }

    private class FakeRunner(
        private val handler: suspend (
            String, List<String>, Map<String, String>, String?, ByteArray?, Long
        ) -> GitHubCliProcessResult
    ) : GitHubCliProcessRunner {
        var calls = 0
        var lastBinary: String? = null
        var lastArgs: List<String>? = null
        var lastEnvironment: Map<String, String>? = null
        var lastWorkingDirectory: String? = null
        var lastStdin: ByteArray? = null
        var lastTimeoutMs: Long? = null

        override suspend fun run(
            binaryPath: String,
            args: List<String>,
            environment: Map<String, String>,
            workingDirectory: String?,
            stdin: ByteArray?,
            timeoutMs: Long
        ): GitHubCliProcessResult {
            calls += 1
            lastBinary = binaryPath
            lastArgs = args
            lastEnvironment = environment
            lastWorkingDirectory = workingDirectory
            lastStdin = stdin
            lastTimeoutMs = timeoutMs
            return handler(binaryPath, args, environment, workingDirectory, stdin, timeoutMs)
        }
    }

    private data class AuthFixture(
        val auth: GitHubAuthManager,
        val tokens: InMemoryTokenStore,
        val local: InMemoryGitHubLocalStore,
        val plugins: PluginManager
    )

    private fun authFixture(token: String? = "tok-cli-secret-abcdef123456"): AuthFixture {
        val plugins = PluginManager(InMemoryPluginStateStore())
        plugins.install("github")
        plugins.enable("github")
        plugins.applyConnectionResult("github", connected = true, accountLabel = "octocat")
        val tokens = InMemoryTokenStore()
        if (token != null) tokens.putString("github_access_token", token)
        val local = InMemoryGitHubLocalStore()
        if (token != null) {
            local.putString("github_user_login", "octocat")
            local.putString("github_user_name", "The Octocat")
        }
        val auth = GitHubAuthManager(
            pluginManager = plugins,
            tokenStore = tokens,
            api = GitHubApiClient(),
            localStore = local,
            configuredClientId = "client123",
            now = { 0L },
            delayFn = {},
            logger = {}
        )
        return AuthFixture(auth, tokens, local, plugins)
    }

    private fun command(vararg pairs: Pair<String, String>): GitHubCliCommand =
        GitHubCliCommandParser.parse(mapOf(*pairs)).getOrThrow()

    @Test
    fun executeUsesIsolatedEnvironmentRedactsOutputAndCleansConfigDirectory() = runBlocking {
        val fixture = authFixture()
        val token = "tok-cli-secret-abcdef123456"
        val baseDir = tempFolder.newFolder("cli-cache")
        var observedRunDir: File? = null
        val runner = FakeRunner { binary, args, environment, workingDirectory, stdin, timeoutMs ->
            assertEquals("/fake/libgh_cli.so", binary)
            assertEquals(
                listOf("issue", "list", "--repo", "octocat/hello", "--limit", "30", "--state", "open"),
                args
            )
            assertEquals(token, environment["GH_TOKEN"])
            assertEquals("github.com", environment["GH_HOST"])
            assertEquals("1", environment["GH_PROMPT_DISABLED"])
            assertFalse(environment.containsKey("LD_PRELOAD"))
            val home = File(environment["HOME"]!!)
            val config = File(environment["GH_CONFIG_DIR"]!!)
            val xdg = File(environment["XDG_CONFIG_HOME"]!!)
            assertTrue(home.isDirectory)
            assertTrue(config.isDirectory)
            assertTrue(xdg.isDirectory)
            assertEquals(home.absolutePath, workingDirectory)
            val runDir = config.parentFile!!
            assertTrue(runDir.absolutePath.startsWith(baseDir.absolutePath))
            observedRunDir = runDir
            assertNull(stdin)
            assertEquals(25_000L, timeoutMs)
            GitHubCliProcessResult(
                exitCode = 0,
                stdout = "token=$token gh=ghp_abcdefghijklmnopqrstuvwsyz Authorization: Bearer bearer-secret",
                stderr = "access_token=stderr-secret",
                truncated = true
            )
        }
        val manager = GitHubCliManager(fixture.auth, okRuntime, runner, { baseDir })

        val result = manager.execute(
            mapOf(
                "group" to "issue", "operation" to "list",
                "owner" to "octocat", "repo" to "hello"
            ),
            confirmed = false
        ).getOrThrow()

        assertEquals(0, result.exitCode)
        assertEquals(1, runner.calls)
        assertTrue(result.truncated)
        assertFalse(result.stdout.contains(token))
        assertFalse(result.stdout.contains("bearer-secret"))
        assertFalse(result.stdout.contains("ghp_abcdefghijklmnopqrstuvwsyz"))
        assertTrue(result.stdout.contains("[REDACTED]"))
        assertFalse(result.stderr.contains("stderr-secret"))
        assertTrue(result.stderr.contains("[REDACTED]"))
        assertNotNull(observedRunDir)
        assertFalse(observedRunDir!!.exists())
        val remainingEntries = baseDir.list()
        assertTrue(remainingEntries == null || remainingEntries.isEmpty())
        assertFalse(runner.lastArgs!!.any { it.contains(token) })
    }

    @Test
    fun destructiveCommandRequiresConfirmationBeforeStartingProcess() = runBlocking {
        val fixture = authFixture()
        val baseDir = tempFolder.newFolder("cli-confirm")
        val runner = FakeRunner { _, args, _, _, stdin, _ ->
            assertEquals(
                listOf("issue", "create", "--repo", "octocat/hello", "--title", "Bug", "--body-file", "-"),
                args
            )
            assertEquals("Body text", String(stdin ?: ByteArray(0), Charsets.UTF_8))
            GitHubCliProcessResult(0, "created", "")
        }
        val manager = GitHubCliManager(fixture.auth, okRuntime, runner, { baseDir })
        val cmd = command(
            "group" to "issue", "operation" to "create",
            "owner" to "octocat", "repo" to "hello",
            "title" to "Bug", "body" to "Body text"
        )

        val denied = manager.execute(cmd, confirmed = false)
        assertTrue(denied.isFailure)
        assertTrue(denied.exceptionOrNull() is GitHubCliConfirmationRequiredException)
        assertEquals(0, runner.calls)

        val allowed = manager.execute(cmd, confirmed = true).getOrThrow()
        assertEquals(0, allowed.exitCode)
        assertEquals(1, runner.calls)
    }

    @Test
    fun authStatusVerifiesAccountAndReportsMismatchWithoutClearingSession() = runBlocking {
        val fixture = authFixture()
        val baseDir = tempFolder.newFolder("cli-status")
        val successJson = """{"hosts":{"github.com":[{"state":"success","login":"octocat"}]}}"""
        val runner = FakeRunner { _, args, _, _, _, _ ->
            assertEquals(
                listOf("auth", "status", "--hostname", "github.com", "--json", "hosts", "--no-refresh"),
                args
            )
            GitHubCliProcessResult(0, successJson, "")
        }
        val manager = GitHubCliManager(fixture.auth, okRuntime, runner, { baseDir })
        val status = manager.authStatus().getOrThrow()
        assertEquals("github.com", status.host)
        assertEquals("octocat", status.login)
        assertTrue(status.authenticated)
        assertNotNull(fixture.auth.getAccessTokenOrNull())

        // Conflicting account identity is reported read-only: no token clearing,
        // no plugin disconnect, and the stored session remains intact.
        fixture.local.putString("github_user_login", "someone-else")
        val mismatch = manager.authStatus()
        assertTrue(mismatch.isFailure)
        val message = mismatch.exceptionOrNull()!!.message!!
        assertTrue(message.contains("does not match"))
        assertTrue(message.contains("@someone-else"))
        assertEquals("tok-cli-secret-abcdef123456", fixture.auth.getAccessTokenOrNull())
        assertEquals("someone-else", fixture.auth.getStoredUserLogin())
        assertEquals(PluginConnectionState.CONNECTED, fixture.plugins.getState("github").connectionState)
    }

    @Test
    fun cliUnauthorizedResponsesClearNativeAuthSession() = runBlocking {
        val fixture = authFixture()
        val baseDir = tempFolder.newFolder("cli-401")
        val runner = FakeRunner { _, _, _, _, _, _ ->
            GitHubCliProcessResult(1, "", "HTTP 401: Bad credentials")
        }
        val manager = GitHubCliManager(fixture.auth, okRuntime, runner, { baseDir })
        val cmd = command(
            "group" to "issue", "operation" to "list",
            "owner" to "octocat", "repo" to "hello"
        )
        val result = manager.execute(cmd, confirmed = false)
        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is GitHubCliUnauthorizedException)
        assertNull(fixture.auth.getAccessTokenOrNull())
        assertNull(fixture.tokens.getString("github_access_token"))
        assertNull(fixture.local.getString("github_user_login"))
        assertEquals(PluginConnectionState.DISCONNECTED, fixture.plugins.getState("github").connectionState)

        val statusFixture = authFixture()
        val statusRunner = FakeRunner { _, _, _, _, _, _ ->
            GitHubCliProcessResult(
                0,
                """{"hosts":{"github.com":[{"state":"error","error":"HTTP 401: Bad credentials"}]}}""",
                ""
            )
        }
        val statusManager = GitHubCliManager(statusFixture.auth, okRuntime, statusRunner, { baseDir })
        val status = statusManager.authStatus()
        assertTrue(status.isFailure)
        assertTrue(status.exceptionOrNull() is GitHubCliUnauthorizedException)
        assertNull(statusFixture.auth.getAccessTokenOrNull())
        assertEquals(PluginConnectionState.DISCONNECTED, statusFixture.plugins.getState("github").connectionState)
    }

    @Test
    fun runtimeUnavailableAndDisconnectedTokenFailClosed() = runBlocking {
        val fixture = authFixture()
        val baseDir = tempFolder.newFolder("cli-unavailable")
        val runner = FakeRunner { _, _, _, _, _, _ ->
            fail("Runner must not start when runtime is unavailable")
            GitHubCliProcessResult(0, "", "")
        }
        val unavailableRuntime = object : GitHubCliRuntime {
            override fun resolve() = GitHubCliRuntimeInfo(
                available = false,
                binaryPath = null,
                version = null,
                abi = "x86_64",
                error = "GitHub CLI runtime requires an Android ARM64 device."
            )
        }
        val unavailableManager = GitHubCliManager(fixture.auth, unavailableRuntime, runner, { baseDir })
        val runtimeFailure = unavailableManager.execute(
            mapOf("group" to "repo", "operation" to "list"),
            confirmed = false
        )
        assertTrue(runtimeFailure.isFailure)
        assertTrue(runtimeFailure.exceptionOrNull() is GitHubCliRuntimeUnavailableException)
        assertEquals(0, runner.calls)

        val disconnected = authFixture(token = null)
        val manager = GitHubCliManager(disconnected.auth, okRuntime, runner, { baseDir })
        val disconnectedResult = manager.execute(
            mapOf("group" to "repo", "operation" to "list"),
            confirmed = false
        )
        assertTrue(disconnectedResult.isFailure)
        assertTrue(disconnectedResult.exceptionOrNull() is GitHubCliNotConnectedException)
        assertEquals(0, runner.calls)
    }

    @Test
    fun cancellationPropagatesAndTimeoutBecomesFailureWithCleanup() = runBlocking {
        val fixture = authFixture()
        val baseDir = tempFolder.newFolder("cli-cancel")
        var cancelledRunDir: File? = null
        val cancellingRunner = FakeRunner { _, _, environment, _, _, _ ->
            cancelledRunDir = File(environment["GH_CONFIG_DIR"]!!).parentFile
            throw CancellationException("cancelled by caller")
        }
        val cancellingManager = GitHubCliManager(fixture.auth, okRuntime, cancellingRunner, { baseDir })
        val cmd = command("group" to "repo", "operation" to "list")
        try {
            cancellingManager.execute(cmd, confirmed = false)
            fail("CancellationException must propagate")
        } catch (e: CancellationException) {
            assertEquals("cancelled by caller", e.message)
        }
        assertNotNull(cancelledRunDir)
        assertFalse(cancelledRunDir!!.exists())

        var timedOutRunDir: File? = null
        val timeoutRunner = FakeRunner { _, _, environment, _, _, _ ->
            timedOutRunDir = File(environment["GH_CONFIG_DIR"]!!).parentFile
            throw GitHubCliTimeoutException(1234L)
        }
        val timeoutManager = GitHubCliManager(fixture.auth, okRuntime, timeoutRunner, { baseDir })
        val timeout = timeoutManager.execute(cmd, confirmed = false)
        assertTrue(timeout.isFailure)
        assertTrue(timeout.exceptionOrNull() is GitHubCliTimeoutException)
        assertFalse(timedOutRunDir!!.exists())
    }

    @Test
    fun redactionRemovesAllCommonCredentialForms() {
        val token = "tok-cli-secret-abcdef123456"
        val raw = "raw=$token ghp_123456789012345678901234 github_pat_12345678901234567890 " +
            "Authorization: Bearer abc.def.ghi access_token=xyz123&foo=bar " +
            """{"access_token":"json-secret-1","refresh_token":"json-secret-2","id_token":"json-secret-3","client_secret":"json-secret-4","password":"json-secret-5","gh_token":"json-secret-6","github_token":"json-secret-7","Authorization":"Bearer json-bearer-secret"}"""
        val redacted = GitHubCliManager.redactCliSecrets(raw, token)
        assertFalse(redacted.contains(token))
        assertFalse(redacted.contains("ghp_123456789012345678901234"))
        assertFalse(redacted.contains("github_pat_12345678901234567890"))
        assertFalse(redacted.contains("abc.def.ghi"))
        assertFalse(redacted.contains("xyz123"))
        assertFalse(redacted.contains("json-secret-1"))
        assertFalse(redacted.contains("json-secret-2"))
        assertFalse(redacted.contains("json-secret-3"))
        assertFalse(redacted.contains("json-secret-4"))
        assertFalse(redacted.contains("json-secret-5"))
        assertFalse(redacted.contains("json-secret-6"))
        assertFalse(redacted.contains("json-secret-7"))
        assertFalse(redacted.contains("json-bearer-secret"))
        assertTrue(redacted.contains("[REDACTED]"))
        assertTrue(redacted.contains("foo=bar"))
        assertTrue(redacted.contains(""""access_token":"[REDACTED]""""))
        assertTrue(redacted.contains(""""Authorization":"Bearer [REDACTED]""""))
    }

    @Test
    fun authLoginUsesNativeDeviceFlowAndCancellationCleansPendingState() = runBlocking {
        val plugins = PluginManager(InMemoryPluginStateStore())
        val tokens = InMemoryTokenStore()
        val local = InMemoryGitHubLocalStore()
        val api = apiClient { req ->
            when (req.url.encodedPath) {
                "/login/device/code" -> 200 to
                    """{"device_code":"dc-cli","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""
                "/login/oauth/access_token" -> 200 to
                    """{"access_token":"tok-login","token_type":"bearer","scope":"read:user public_repo"}"""
                "/user" -> 200 to """{"login":"octocat","name":"The Octocat"}"""
                else -> 404 to """{}"""
            }
        }
        val auth = GitHubAuthManager(
            pluginManager = plugins,
            tokenStore = tokens,
            api = api,
            localStore = local,
            configuredClientId = "client123",
            now = { 0L },
            delayFn = {},
            logger = {}
        )
        val baseDir = tempFolder.newFolder("cli-login")
        val runner = FakeRunner { _, _, _, _, _, _ ->
            fail("Auth login must never start gh auth login")
            GitHubCliProcessResult(0, "", "")
        }
        val manager = GitHubCliManager(auth, okRuntime, runner, { baseDir })
        var seenCode: String? = null
        val user = manager.authLogin { code ->
            seenCode = code.userCode
            assertEquals("https://github.com/login/device", code.verificationUri)
        }.getOrThrow()
        assertEquals("ABCD-1234", seenCode)
        assertEquals("octocat", user.login)
        assertEquals("tok-login", tokens.getString("github_access_token"))
        assertEquals(PluginConnectionState.CONNECTED, plugins.getState("github").connectionState)
        assertEquals(0, runner.calls)

        val cancelledFixture = authFixture(token = null)
        val cancelledApi = apiClient { req ->
            if (req.url.encodedPath == "/login/device/code") {
                200 to
                    """{"device_code":"dc-cancel","user_code":"WXYZ-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""
            } else {
                404 to """{}"""
            }
        }
        val cancelAuth = GitHubAuthManager(
            pluginManager = cancelledFixture.plugins,
            tokenStore = cancelledFixture.tokens,
            api = cancelledApi,
            localStore = cancelledFixture.local,
            configuredClientId = "client123",
            now = { 0L },
            delayFn = {},
            logger = {}
        )
        val cancelManager = GitHubCliManager(cancelAuth, okRuntime, runner, { baseDir })
        try {
            cancelManager.authLogin { throw CancellationException("screen closed") }
            fail("CancellationException must propagate")
        } catch (e: CancellationException) {
            assertEquals("screen closed", e.message)
        }
        assertFalse(cancelAuth.hasPendingAuthorization())
        assertNull(cancelAuth.getAccessTokenOrNull())
    }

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
}
