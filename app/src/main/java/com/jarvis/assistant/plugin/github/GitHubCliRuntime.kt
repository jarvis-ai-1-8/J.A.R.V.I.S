package com.jarvis.assistant.plugin.github

import android.content.Context
import android.os.Build
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * Verifies the bundled ARM64 ELF executable without starting it. The expected
 * SHA-256 pins the exact GitHub CLI release shipped for Android Bionic.
 */
object GitHubCliBinaryVerifier {
    const val EXPECTED_SHA256 = "dd16f93828ec7883d85bc031759ed1c0e8aef2686628f0fca69971fa7f5ed6d1"
    private const val MIN_BINARY_SIZE = 1_000_000L
    private const val MAX_HEADER_BYTES = 20

    fun verify(file: File): Boolean {
        return try {
            file.isFile &&
                file.length() >= MIN_BINARY_SIZE &&
                hasAndroidArm64ElfHeader(file) &&
                sha256(file) == EXPECTED_SHA256
        } catch (_: Exception) {
            false
        }
    }

    fun hasAndroidArm64ElfHeader(file: File): Boolean {
        return try {
            FileInputStream(file).use { input ->
                val header = ByteArray(MAX_HEADER_BYTES)
                var read = 0
                while (read < header.size) {
                    val n = input.read(header, read, header.size - read)
                    if (n < 0) return false
                    read += n
                }
                isAndroidArm64ElfHeader(header)
            }
        } catch (_: Exception) {
            false
        }
    }

    internal fun isAndroidArm64ElfHeader(header: ByteArray): Boolean {
        if (header.size < MAX_HEADER_BYTES) return false
        val magicOk = header[0] == 0x7F.toByte() &&
            header[1] == 'E'.code.toByte() &&
            header[2] == 'L'.code.toByte() &&
            header[3] == 'F'.code.toByte()
        val classOk = header[4].toInt() and 0xFF == 2 // ELFCLASS64
        val endianOk = header[5].toInt() and 0xFF == 1 // little-endian
        val type = u16le(header, 16)
        val typeOk = type == 3 || type == 2 // ET_DYN (PIE) or ET_EXEC
        val machineOk = u16le(header, 18) == 0xB7 // EM_AARCH64
        return magicOk && classOk && endianOk && typeOk && machineOk
    }

    private fun sha256(file: File): String? {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                if (n > 0) digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { byte -> "%02x".format(byte) }
    }

    private fun u16le(bytes: ByteArray, offset: Int): Int {
        val lo = bytes[offset].toInt() and 0xFF
        val hi = bytes[offset + 1].toInt() and 0xFF
        return lo or (hi shl 8)
    }
}

/**
 * Resolves the GitHub CLI executable bundled for Android ARM64 (Bionic).
 *
 * The binary is shipped as an APK native library so Android extracts it into the
 * read-only nativeLibraryDir. It is never downloaded, written to app data, or
 * replaced from user input. Availability is recomputed on every resolve so app
 * updates and ABI mismatches are detected rather than cached stale.
 */
interface GitHubCliRuntime {
    fun resolve(): GitHubCliRuntimeInfo
}

class BundledGitHubCliRuntime(private val context: Context) : GitHubCliRuntime {

    override fun resolve(): GitHubCliRuntimeInfo {
        return try {
            val abis = Build.SUPPORTED_ABIS?.toList().orEmpty()
            val arch = System.getProperty("os.arch").orEmpty().lowercase(Locale.ROOT)
            val arm64Device = abis.contains(ARM64_ABI)
            val arm64Process = arch.isEmpty() || arch == "aarch64" || arch == "arm64"
            if (!arm64Device || !arm64Process) {
                return unavailable(
                    abi = abis.firstOrNull().orEmpty().ifBlank { arch.ifBlank { "unknown" } },
                    message = "GitHub CLI runtime requires an Android ARM64 device."
                )
            }

            val nativeDir = context.applicationInfo?.nativeLibraryDir.orEmpty()
            if (nativeDir.isBlank()) {
                return unavailable(ARM64_ABI, "GitHub CLI runtime directory is unavailable.")
            }
            val binary = File(nativeDir, BINARY_NAME)
            if (!binary.isFile) {
                return unavailable(ARM64_ABI, "GitHub CLI runtime is missing from this app package.")
            }
            if (!binary.canExecute()) {
                return unavailable(ARM64_ABI, "GitHub CLI runtime is not executable on this device.")
            }
            val cacheKey = "${binary.absolutePath}|${binary.length()}|${binary.lastModified()}"
            val verified = verifiedBinaries[cacheKey] ?: GitHubCliBinaryVerifier.verify(binary).also { ok ->
                if (ok) verifiedBinaries[cacheKey] = true
            }
            if (!verified) {
                return unavailable(
                    ARM64_ABI,
                    "GitHub CLI runtime failed the Android ARM64 binary integrity check."
                )
            }
            GitHubCliRuntimeInfo(
                available = true,
                binaryPath = binary.absolutePath,
                version = BUNDLED_VERSION,
                abi = ARM64_ABI,
                error = null
            )
        } catch (_: Exception) {
            unavailable(ARM64_ABI, "GitHub CLI runtime could not be verified on this device.")
        }
    }

    private fun unavailable(abi: String, message: String): GitHubCliRuntimeInfo =
        GitHubCliRuntimeInfo(
            available = false,
            binaryPath = null,
            version = null,
            abi = abi,
            error = message
        )

    companion object {
        const val ARM64_ABI = "arm64-v8a"
        const val BINARY_NAME = "libgh_cli.so"
        const val BUNDLED_VERSION = "2.105.0"
        private val verifiedBinaries = ConcurrentHashMap<String, Boolean>()
    }
}
