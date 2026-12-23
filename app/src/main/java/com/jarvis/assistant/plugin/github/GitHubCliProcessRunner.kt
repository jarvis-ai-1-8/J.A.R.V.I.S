package com.jarvis.assistant.plugin.github

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.TimeUnit

interface GitHubCliProcessRunner {
    suspend fun run(
        binaryPath: String,
        args: List<String>,
        environment: Map<String, String>,
        workingDirectory: String?,
        stdin: ByteArray?,
        timeoutMs: Long
    ): GitHubCliProcessResult
}

/**
 * Runs the bundled GitHub CLI as a direct child process with a fixed argv list,
 * a cleared environment, captured streams, a hard timeout, and cancellation that
 * terminates the child process.
 */
class RealGitHubCliProcessRunner : GitHubCliProcessRunner {

    override suspend fun run(
        binaryPath: String,
        args: List<String>,
        environment: Map<String, String>,
        workingDirectory: String?,
        stdin: ByteArray?,
        timeoutMs: Long
    ): GitHubCliProcessResult = withContext(Dispatchers.IO) {
        val process = try {
            ProcessBuilder(listOf(binaryPath) + args)
                .apply {
                    if (!workingDirectory.isNullOrBlank()) {
                        directory(File(workingDirectory))
                    }
                    environment().apply {
                        clear()
                        putAll(environment)
                    }
                }
                .start()
        } catch (_: Exception) {
            throw GitHubCliException("GitHub CLI runtime could not be started.")
        }

        try {
            coroutineScope {
                val outDeferred = async { readBounded(process.inputStream, MAX_OUTPUT_BYTES) }
                val errDeferred = async { readBounded(process.errorStream, MAX_OUTPUT_BYTES) }
                val stdinDeferred = if (stdin == null) {
                    try {
                        process.outputStream.close()
                    } catch (_: IOException) {
                        // The child may exit before consuming stdin.
                    }
                    null
                } else {
                    async {
                        try {
                            process.outputStream.use { stream ->
                                stream.write(stdin)
                                stream.flush()
                            }
                        } catch (_: IOException) {
                            // The child may exit or be killed before consuming stdin.
                        }
                    }
                }

                try {
                    val effectiveTimeout = timeoutMs.coerceAtLeast(100L)
                    val deadlineNs = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(effectiveTimeout)
                    var timedOut = false
                    while (true) {
                        currentCoroutineContext().ensureActive()
                        val exited = try {
                            process.waitFor(POLL_INTERVAL_MS, TimeUnit.MILLISECONDS)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw CancellationException("GitHub CLI command cancelled.")
                        }
                        if (exited) break
                        if (System.nanoTime() >= deadlineNs) {
                            timedOut = true
                            break
                        }
                    }

                    if (timedOut) {
                        throw GitHubCliTimeoutException(effectiveTimeout)
                    }

                    stdinDeferred?.await()
                    val (stdout, outTruncated) = outDeferred.await()
                    val (stderr, errTruncated) = errDeferred.await()
                    val exitCode = try {
                        process.exitValue()
                    } catch (_: IllegalThreadStateException) {
                        -1
                    }
                    GitHubCliProcessResult(
                        exitCode = exitCode,
                        stdout = stdout,
                        stderr = stderr,
                        truncated = outTruncated || errTruncated
                    )
                } catch (e: Throwable) {
                    destroyProcess(process)
                    throw e
                }
            }
        } finally {
            destroyProcess(process)
        }
    }

    private fun destroyProcess(process: Process) {
        try {
            if (process.isAlive) {
                process.destroy()
                try {
                    if (!process.waitFor(200, TimeUnit.MILLISECONDS)) {
                        process.destroyForcibly()
                    }
                } catch (_: Exception) {
                    process.destroyForcibly()
                }
            }
        } catch (_: Exception) {
            try {
                process.destroyForcibly()
            } catch (_: Exception) {
                // Process already exited or was reaped.
            }
        }
    }

    private fun readBounded(input: InputStream, maxBytes: Int): Pair<String, Boolean> {
        val buffer = ByteArrayOutputStream()
        val chunk = ByteArray(8192)
        var truncated = false
        try {
            input.use { stream ->
                while (true) {
                    val n = stream.read(chunk)
                    if (n < 0) break
                    if (n == 0) continue
                    val remaining = maxBytes - buffer.size()
                    if (remaining > 0) {
                        val keep = minOf(n, remaining)
                        buffer.write(chunk, 0, keep)
                        if (keep < n) truncated = true
                    } else {
                        truncated = true
                    }
                }
            }
        } catch (_: IOException) {
            // Pipe closed because the process exited or was cancelled.
        }
        return buffer.toByteArray().toString(Charsets.UTF_8) to truncated
    }

    companion object {
        private const val POLL_INTERVAL_MS = 50L
        private const val MAX_OUTPUT_BYTES = 64 * 1024
    }
}
