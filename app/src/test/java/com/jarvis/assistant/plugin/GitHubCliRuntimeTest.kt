package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.BundledGitHubCliRuntime
import com.jarvis.assistant.plugin.github.GitHubCliBinaryVerifier
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class GitHubCliRuntimeTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun validHeader(): ByteArray = ByteArray(20).apply {
        this[0] = 0x7F
        this[1] = 'E'.code.toByte()
        this[2] = 'L'.code.toByte()
        this[3] = 'F'.code.toByte()
        this[4] = 2 // ELFCLASS64
        this[5] = 1 // little endian
        this[16] = 3 // ET_DYN (PIE)
        this[17] = 0
        this[18] = 0xB7.toByte() // EM_AARCH64
        this[19] = 0
    }

    @Test
    fun elfHeaderValidationAcceptsAndroidArm64AndRejectsOtherTargets() {
        val header = validHeader()
        assertTrue(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header))

        val execHeader = validHeader().also { it[16] = 2 }
        assertTrue(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(execHeader))

        assertFalse(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header.copyOf(10)))
        assertFalse(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header.copyOf().also { it[0] = 0 }))
        assertFalse(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header.copyOf().also { it[4] = 1 })) // 32-bit
        assertFalse(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header.copyOf().also { it[5] = 2 })) // big endian
        assertFalse(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header.copyOf().also { it[16] = 1 })) // ET_REL
        assertFalse(GitHubCliBinaryVerifier.isAndroidArm64ElfHeader(header.copyOf().also { it[18] = 0x3E })) // x86_64
    }

    @Test
    fun bundledBinaryMatchesPinnedAndroidArm64Release() {
        val binary = findBundledBinary()
        assertNotNull("Bundled libgh_cli.so was not found", binary)
        assertTrue("Bundled GitHub CLI failed verification", GitHubCliBinaryVerifier.verify(binary!!))
        assertTrue(GitHubCliBinaryVerifier.hasAndroidArm64ElfHeader(binary))
    }

    @Test
    fun verifierRejectsRandomAndTruncatedFiles() {
        val fake = tempFolder.newFile("fake-gh.so")
        fake.writeBytes(ByteArray(1_100_000) { 0x41 })
        assertFalse(GitHubCliBinaryVerifier.verify(fake))

        val headerOnly = tempFolder.newFile("header-only.so")
        headerOnly.writeBytes(validHeader())
        assertFalse(GitHubCliBinaryVerifier.verify(headerOnly))
    }

    private fun findBundledBinary(): File? {
        var dir: File? = File(System.getProperty("user.dir") ?: ".").absoluteFile
        repeat(5) {
            val current = dir ?: return null
            val candidates = listOf(
                File(current, "app/src/main/jniLibs/arm64-v8a/${BundledGitHubCliRuntime.BINARY_NAME}"),
                File(current, "src/main/jniLibs/arm64-v8a/${BundledGitHubCliRuntime.BINARY_NAME}")
            )
            candidates.firstOrNull { it.isFile }?.let { return it }
            dir = current.parentFile
        }
        return null
    }
}
