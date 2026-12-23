package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubCliProcessRunner
import com.jarvis.assistant.plugin.github.GitHubCliTimeoutException
import com.jarvis.assistant.plugin.github.RealGitHubCliProcessRunner
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File

class GitHubCliProcessRunnerTest {

    private val runner: GitHubCliProcessRunner = RealGitHubCliProcessRunner()

    @Test
    fun collectsStdoutStderrAndStdinAndPropagatesExitCode() = runBlocking {
        assumeTrue(File("/bin/sh").exists())
        val ok = runner.run(
            binaryPath = "/bin/sh",
            args = listOf("-c", "/bin/cat; printf 'proxy err' >&2"),
            environment = mapOf("PATH" to "/usr/bin:/bin"),
            workingDirectory = null,
            stdin = "hello stdin".toByteArray(Charsets.UTF_8),
            timeoutMs = 5_000
        )
        assertEquals(0, ok.exitCode)
        assertEquals("hello stdin", ok.stdout)
        assertEquals("proxy err", ok.stderr)
        assertFalse(ok.truncated)

        val failed = runner.run(
            binaryPath = "/bin/sh",
            args = listOf("-c", "printf out; printf err >&2; exit 7"),
            environment = mapOf("PATH" to "/usr/bin:/bin"),
            workingDirectory = null,
            stdin = null,
            timeoutMs = 5_000
        )
        assertEquals(7, failed.exitCode)
        assertEquals("out", failed.stdout)
        assertEquals("err", failed.stderr)
    }

    @Test
    fun truncatesOversizedOutput() = runBlocking {
        assumeTrue(File("/bin/sh").exists())
        val result = runner.run(
            binaryPath = "/bin/sh",
            args = listOf(
                "-c",
                "printf '%s' '${"A".repeat(70_000)}'"
            ),
            environment = mapOf("PATH" to "/usr/bin:/bin"),
            workingDirectory = null,
            stdin = null,
            timeoutMs = 5_000
        )
        assertEquals(0, result.exitCode)
        assertTrue(result.truncated)
        assertTrue(result.stdout.toByteArray(Charsets.UTF_8).size <= 64 * 1024)
    }

    @Test
    fun timeoutTerminatesChildProcess() = runBlocking {
        assumeTrue(File("/bin/sleep").exists())
        val started = System.nanoTime()
        try {
            runner.run(
                binaryPath = "/bin/sleep",
                args = listOf("5"),
                environment = emptyMap(),
                workingDirectory = null,
                stdin = null,
                timeoutMs = 150
            )
            org.junit.Assert.fail("Expected timeout")
        } catch (e: GitHubCliTimeoutException) {
            assertEquals(150L, e.timeoutMs)
        }
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue("Timed out command took too long to terminate: $elapsedMs ms", elapsedMs < 3_000)
    }

    @Test
    fun cancellationTerminatesChildProcess() = runBlocking {
        assumeTrue(File("/bin/sleep").exists())
        val started = System.nanoTime()
        val job = launch {
            try {
                runner.run(
                    binaryPath = "/bin/sleep",
                    args = listOf("5"),
                    environment = emptyMap(),
                    workingDirectory = null,
                    stdin = null,
                    timeoutMs = 10_000
                )
                org.junit.Assert.fail("Expected cancellation")
            } catch (_: kotlinx.coroutines.CancellationException) {
                // Expected: coroutine cancellation closes and destroys the child.
            }
        }
        delay(150)
        job.cancel()
        job.join()
        val elapsedMs = (System.nanoTime() - started) / 1_000_000
        assertTrue(job.isCancelled)
        assertTrue("Cancelled command took too long to terminate: $elapsedMs ms", elapsedMs < 3_000)
    }
}
