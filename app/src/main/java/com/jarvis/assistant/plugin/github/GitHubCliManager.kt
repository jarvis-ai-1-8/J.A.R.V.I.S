package com.jarvis.assistant.plugin.github

import android.content.Context
import android.util.Log
import com.jarvis.assistant.plugin.runtime.PluginManager
import kotlinx.coroutines.CancellationException
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.UUID

/**
 * Managed GitHub CLI integration.
 *
 * Security model:
 * - Authentication is owned by [GitHubAuthManager] (verified OAuth device flow).
 * - The same encrypted token is passed to gh only through the child process
 *   environment as GH_TOKEN. It never appears in argv, config files, logs, or
 *   returned stdout/stderr.
 * - gh receives a cleared environment and an ephemeral app-private
 *   GH_CONFIG_DIR that is deleted after every command, so gh cannot create a
 *   plaintext hosts.yml or keep an authentication state separate from the API.
 * - Only validated [GitHubCliCommand] objects are executed; destructive/mutating
 *   commands also require explicit confirmation at the manager and router layers.
 */
class GitHubCliManager internal constructor(
    private val authManager: GitHubAuthManager,
    private val runtime: GitHubCliRuntime,
    private val runner: GitHubCliProcessRunner,
    private val configBaseDirProvider: () -> File,
    private val timeoutMs: Long = DEFAULT_TIMEOUT_MS,
    private val logger: (String) -> Unit = {}
) {
    constructor(
        context: Context,
        pluginManager: PluginManager,
        authManager: GitHubAuthManager = GitHubAuthManager(context, pluginManager)
    ) : this(
        authManager = authManager,
        runtime = BundledGitHubCliRuntime(context.applicationContext),
        runner = RealGitHubCliProcessRunner(),
        configBaseDirProvider = { File(context.applicationContext.cacheDir, CONFIG_BASE_NAME) },
        timeoutMs = DEFAULT_TIMEOUT_MS,
        logger = { message -> Log.w(TAG, message) }
    )

    fun runtimeInfo(): GitHubCliRuntimeInfo = runtime.resolve()

    /**
     * Browser-based device login through the native OAuth manager. This is how
     * `gh auth login` is supported without letting the CLI write plaintext
     * credential files. The caller displays the one-time code and polls.
     */
    suspend fun authLogin(onDeviceCode: suspend (GitHubDeviceCode) -> Unit): Result<GitHubUser> {
        val started = authManager.startDeviceAuth()
        val code = started.getOrElse { error ->
            return Result.failure(error)
        }
        try {
            onDeviceCode(code)
        } catch (e: CancellationException) {
            authManager.cancelAuthorization()
            throw e
        } catch (e: Exception) {
            authManager.cancelAuthorization()
            return Result.failure(GitHubCliException("GitHub sign-in could not continue."))
        }
        return authManager.pollForAuthorization(code)
    }

    suspend fun authStatus(): Result<GitHubCliAuthStatus> {
        val info = runtime.resolve()
        if (!info.available) {
            return Result.failure(GitHubCliRuntimeUnavailableException(info.error ?: RUNTIME_UNAVAILABLE))
        }
        val binary = info.binaryPath
            ?: return Result.failure(GitHubCliRuntimeUnavailableException(RUNTIME_UNAVAILABLE))
        val token = authManager.getAccessTokenOrNull()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(GitHubCliNotConnectedException())

        val command = GitHubCliCommand(group = GitHubCliGroup.AUTH, operation = "status")
        return try {
            val result = runCommand(command, binary, token)
            if (result.exitCode != 0) {
                val output = result.stderr.ifBlank { result.stdout }
                if (looksLikeUnauthorized(output)) {
                    authManager.clearAuthenticationAfterUnauthorized()
                    return Result.failure(GitHubCliUnauthorizedException())
                }
                return Result.failure(GitHubCliException("GitHub CLI auth status failed."))
            }
            parseAuthStatus(result.stdout)
        } catch (e: CancellationException) {
            throw e
        } catch (e: GitHubCliException) {
            Result.failure(e)
        } catch (e: Exception) {
            logger("GitHub CLI auth status failed: ${e.javaClass.simpleName}")
            Result.failure(GitHubCliException("GitHub CLI auth status failed."))
        }
    }

    suspend fun execute(command: GitHubCliCommand, confirmed: Boolean): Result<GitHubCliExecution> {
        if (command.group == GitHubCliGroup.AUTH && command.operation == "login") {
            return Result.failure(
                GitHubCliException("GitHub sign-in uses the in-app browser device flow, not a CLI credential file.")
            )
        }
        if (command.requiresConfirmation && !confirmed) {
            return Result.failure(GitHubCliConfirmationRequiredException(command))
        }

        val info = runtime.resolve()
        if (!info.available) {
            return Result.failure(GitHubCliRuntimeUnavailableException(info.error ?: RUNTIME_UNAVAILABLE))
        }
        val binary = info.binaryPath
            ?: return Result.failure(GitHubCliRuntimeUnavailableException(RUNTIME_UNAVAILABLE))
        val token = authManager.getAccessTokenOrNull()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(GitHubCliNotConnectedException())

        return try {
            val result = runCommand(command, binary, token)
            if (result.exitCode != 0) {
                val output = result.stderr.ifBlank { result.stdout }
                if (looksLikeUnauthorized(output)) {
                    authManager.clearAuthenticationAfterUnauthorized()
                    return Result.failure(GitHubCliUnauthorizedException())
                }
            }
            Result.success(
                GitHubCliExecution(
                    command = command,
                    exitCode = result.exitCode,
                    stdout = result.stdout,
                    stderr = result.stderr,
                    truncated = result.truncated
                )
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: GitHubCliException) {
            Result.failure(e)
        } catch (e: Exception) {
            logger("GitHub CLI command failed: ${e.javaClass.simpleName}")
            Result.failure(GitHubCliException("GitHub CLI command failed."))
        }
    }

    suspend fun execute(args: Map<String, String>, confirmed: Boolean): Result<GitHubCliExecution> {
        val command = GitHubCliCommandParser.parse(args).getOrElse { error ->
            return Result.failure(error)
        }
        return execute(command, confirmed)
    }

    private suspend fun runCommand(
        command: GitHubCliCommand,
        binaryPath: String,
        token: String
    ): GitHubCliProcessResult {
        val args = GitHubCliCommandBuilder.build(command)
        val stdinText = GitHubCliCommandBuilder.stdin(command)
        val stdinBytes = stdinText?.toByteArray(Charsets.UTF_8)
        if (args.any { it.contains(token) } || stdinText?.contains(token) == true) {
            throw GitHubCliException("GitHub CLI command rejected for safety.")
        }

        val baseDir = configBaseDirProvider()
        val runDir = File(baseDir, "run-${UUID.randomUUID()}")
        try {
            if (!baseDir.exists() && !baseDir.mkdirs()) {
                throw GitHubCliException("Could not prepare GitHub CLI runtime storage.")
            }
            if (!runDir.mkdirs()) {
                throw GitHubCliException("Could not prepare GitHub CLI runtime storage.")
            }
            val home = File(runDir, "home").apply { mkdirs() }
            val ghConfig = File(runDir, "gh-config").apply { mkdirs() }
            val xdgConfig = File(runDir, "xdg-config").apply { mkdirs() }

            val environment = mapOf(
                "PATH" to "/system/bin:/system/xbin:/vendor/bin",
                "HOME" to home.absolutePath,
                "GH_CONFIG_DIR" to ghConfig.absolutePath,
                "XDG_CONFIG_HOME" to xdgConfig.absolutePath,
                "GH_TOKEN" to token,
                "GH_HOST" to "github.com",
                "GH_PROMPT_DISABLED" to "1",
                "GH_NO_UPDATE_NOTIFIER" to "1",
                "NO_COLOR" to "1",
                "CLICOLOR" to "0",
                "PAGER" to "cat",
                "GH_PAGER" to "cat",
                "GIT_PAGER" to "cat",
                "TERM" to "dumb",
                "GIT_TERMINAL_PROMPT" to "0",
                "LC_ALL" to "C.UTF-8"
            )

            val raw = runner.run(
                binaryPath = binaryPath,
                args = args,
                environment = environment,
                workingDirectory = home.absolutePath,
                stdin = stdinBytes,
                timeoutMs = timeoutMs
            )
            return GitHubCliProcessResult(
                exitCode = raw.exitCode,
                stdout = redactCliSecrets(raw.stdout, token),
                stderr = redactCliSecrets(raw.stderr, token),
                truncated = raw.truncated
            )
        } finally {
            deleteRunDirectory(runDir)
        }
    }

    private fun parseAuthStatus(stdout: String): Result<GitHubCliAuthStatus> {
        return try {
            val root = JSONObject(stdout)
            val hosts = root.optJSONObject("hosts")
            val githubEntries = hosts?.optJSONArray("github.com")
            val entry = if (githubEntries != null && githubEntries.length() > 0) {
                githubEntries.optJSONObject(0)
            } else {
                null
            }
            if (entry == null) {
                return Result.failure(GitHubCliException("GitHub CLI authentication status was unavailable."))
            }
            val state = entry.optString("state").trim()
            val login = entry.optString("login").trim()
            if (state == "success" && login.isNotEmpty()) {
                val storedLogin = authManager.getStoredUserLogin()?.trim().orEmpty()
                if (storedLogin.isNotEmpty() && storedLogin != login) {
                    // Read-only validation must report a mismatch without disconnecting,
                    // clearing tokens, or resetting the connected account.
                    return Result.failure(
                        GitHubCliException(
                            "GitHub CLI account @$login does not match the connected GitHub plugin account @$storedLogin. Account left connected; verify or reconnect manually."
                        )
                    )
                }
                return Result.success(GitHubCliAuthStatus(host = "github.com", login = login, authenticated = true))
            }
            val errorText = entry.optString("error")
            if (looksLikeUnauthorized(errorText)) {
                authManager.clearAuthenticationAfterUnauthorized()
                return Result.failure(GitHubCliUnauthorizedException())
            }
            Result.failure(GitHubCliException("GitHub CLI authentication is not active. Please reconnect."))
        } catch (_: Exception) {
            Result.failure(GitHubCliException("GitHub CLI returned an invalid authentication status."))
        }
    }

    private fun looksLikeUnauthorized(text: String): Boolean =
        UNAUTHORIZED_REGEX.containsMatchIn(text)

    private fun deleteRunDirectory(dir: File) {
        val root = try {
            dir.canonicalFile
        } catch (_: Exception) {
            dir.absoluteFile
        }
        fun deleteRecursively(file: File) {
            val isSymlink = try {
                java.nio.file.Files.isSymbolicLink(file.toPath())
            } catch (_: Exception) {
                false
            }
            if (isSymlink) {
                // Delete the link itself, never follow it outside the run directory.
                try {
                    file.delete()
                } catch (_: Exception) {
                    // Best-effort cleanup.
                }
                return
            }
            val canonical = try {
                file.canonicalFile
            } catch (_: Exception) {
                return
            }
            if (canonical != root && !canonical.path.startsWith(root.path + File.separator)) return
            if (canonical.isDirectory) {
                canonical.listFiles()?.forEach { child -> deleteRecursively(child) }
            }
            try {
                canonical.delete()
            } catch (_: Exception) {
                // Best-effort cleanup of ephemeral, non-secret config files.
            }
        }
        try {
            deleteRecursively(root)
        } catch (_: Exception) {
            // Best-effort cleanup.
        }
    }

    companion object {
        private const val TAG = "GitHubCli"
        private const val CONFIG_BASE_NAME = "jarvis-gh-cli"
        private const val DEFAULT_TIMEOUT_MS = 25_000L
        private const val RUNTIME_UNAVAILABLE = "GitHub CLI runtime is unavailable."

        private val UNAUTHORIZED_REGEX = Regex(
            "(?i)(\\b401\\b|bad credentials|requires authentication|not logged in|authentication failed|unauthorized)",
            RegexOption.IGNORE_CASE
        )
        private val GITHUB_TOKEN_REGEX = Regex(
            "(?i)(gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,})"
        )
        private val BEARER_REGEX = Regex(
            "(?i)([\"']?authorization[\"']?\\s*[:=]\\s*[\"']?(?:bearer|token|basic)\\s+)[^\"',}\\s]+"
        )
        private val ACCESS_TOKEN_REGEX = Regex(
            "(?i)([\"']?(?:access_token|refresh_token|id_token|client_secret|password|gh_token|github_token)[\"']?\\s*[:=]\\s*[\"']?)[^&\"'\\s,}]+"
        )
        private const val REDACTED = "[REDACTED]"

        internal fun redactCliSecrets(text: String, accessToken: String?): String {
            var result = text
            if (!accessToken.isNullOrBlank()) {
                result = result.replace(accessToken, REDACTED)
            }
            result = BEARER_REGEX.replace(result) { match ->
                "${match.groupValues[1]}$REDACTED"
            }
            result = ACCESS_TOKEN_REGEX.replace(result) { match ->
                "${match.groupValues[1]}$REDACTED"
            }
            result = GITHUB_TOKEN_REGEX.replace(result, REDACTED)
            return result
        }
    }
}
