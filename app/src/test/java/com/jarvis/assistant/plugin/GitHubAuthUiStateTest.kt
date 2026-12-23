package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubAuthPhase
import com.jarvis.assistant.plugin.github.GitHubAuthUiStateFactory
import com.jarvis.assistant.plugin.github.GitHubClientIdValidator
import com.jarvis.assistant.plugin.github.GitHubDeviceCode
import com.jarvis.assistant.plugin.github.GitHubVerificationUrlValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubAuthUiStateTest {

    private val pending = GitHubDeviceCode(
        deviceCode = "secret-device-code",
        userCode = "ABCD-1234",
        verificationUri = "https://github.com/login/device",
        expiresInSeconds = 900,
        intervalSeconds = 5
    )

    @Test
    fun awaitingStateShowsCodeAndEnablesCopyAndOpen() {
        val state = GitHubAuthUiStateFactory.create(
            connected = false,
            pendingCode = pending,
            storedLogin = null,
            storedName = null
        )
        assertEquals(GitHubAuthPhase.AWAITING_AUTHORIZATION, state.phase)
        assertEquals("Waiting for authorization", state.statusLabel)
        assertTrue(state.showAwaiting)
        assertFalse(state.showContinue)
        assertFalse(state.showConnected)
        assertEquals("ABCD-1234", state.userCode)
        assertEquals("https://github.com/login/device", state.verificationUri)
        assertTrue(state.copyCodeEnabled)
        assertTrue(state.openBrowserEnabled)
        assertFalse(state.statusMessage.contains("secret-device-code"))
    }

    @Test
    fun disconnectedStateHidesCopyAndOpen() {
        val state = GitHubAuthUiStateFactory.create(
            connected = false,
            pendingCode = null,
            storedLogin = "octocat",
            storedName = "The Octocat"
        )
        assertEquals(GitHubAuthPhase.DISCONNECTED, state.phase)
        assertTrue(state.showContinue)
        assertFalse(state.showAwaiting)
        assertFalse(state.copyCodeEnabled)
        assertFalse(state.openBrowserEnabled)
        assertNull(state.userCode)
        assertNull(state.accountLogin)
    }

    @Test
    fun connectedStateShowsUsernameAndAccountDetails() {
        val state = GitHubAuthUiStateFactory.create(
            connected = true,
            pendingCode = null,
            storedLogin = "octocat",
            storedName = "The Octocat",
            statusMessage = "Connected to GitHub as @octocat."
        )
        assertEquals(GitHubAuthPhase.CONNECTED, state.phase)
        assertTrue(state.showConnected)
        assertFalse(state.showContinue)
        assertFalse(state.showAwaiting)
        assertEquals("octocat", state.accountLogin)
        assertEquals("The Octocat", state.accountName)
        assertEquals("Connected as @octocat", state.accountTitle)
        assertTrue(state.accountDetails!!.contains("@octocat"))
        assertTrue(state.accountDetails!!.contains("The Octocat"))
        assertEquals("Connected to GitHub as @octocat.", state.statusMessage)
        assertFalse(state.copyCodeEnabled)
    }

    @Test
    fun expiredAndDeniedOutcomesStayDisconnectedAndShowClearMessage() {
        val expired = GitHubAuthUiStateFactory.create(
            connected = false,
            pendingCode = null,
            storedLogin = null,
            storedName = null,
            statusMessage = "GitHub connection not completed: GitHub authorization expired. Please try again."
        )
        assertEquals(GitHubAuthPhase.DISCONNECTED, expired.phase)
        assertTrue(expired.showContinue)
        assertFalse(expired.showConnected)
        assertFalse(expired.showAwaiting)
        assertFalse(expired.copyCodeEnabled)
        assertTrue(expired.statusMessage.contains("expired", ignoreCase = true))

        val denied = GitHubAuthUiStateFactory.create(
            connected = false,
            pendingCode = null,
            storedLogin = null,
            storedName = null,
            statusMessage = "GitHub connection not completed: GitHub authorization was denied."
        )
        assertEquals(GitHubAuthPhase.DISCONNECTED, denied.phase)
        assertTrue(denied.showContinue)
        assertFalse(denied.showConnected)
        assertTrue(denied.statusMessage.contains("denied", ignoreCase = true))
        assertNull(denied.accountLogin)
    }

    @Test
    fun cancelledAuthorizationReturnsToContinueState() {
        val state = GitHubAuthUiStateFactory.create(
            connected = false,
            pendingCode = null,
            storedLogin = null,
            storedName = null,
            statusMessage = "GitHub authorization cancelled. No account was connected."
        )
        assertEquals(GitHubAuthPhase.DISCONNECTED, state.phase)
        assertTrue(state.showContinue)
        assertFalse(state.showAwaiting)
        assertFalse(state.showConnected)
        assertFalse(state.openBrowserEnabled)
        assertTrue(state.statusMessage.contains("cancelled", ignoreCase = true))
    }

    @Test
    fun malformedVerificationUriFallsBackToGitHubDevicePage() {
        val hostile = pending.copy(verificationUri = "https://evil.example/login/device")
        val state = GitHubAuthUiStateFactory.create(false, hostile, null, null)
        assertEquals("https://github.com/login/device", state.verificationUri)

        assertEquals("https://github.com/login/device", GitHubVerificationUrlValidator.sanitize("javascript:alert(1)"))
        assertEquals("https://github.com/login/device", GitHubVerificationUrlValidator.sanitize("http://github.com/login/device"))
        assertEquals("https://github.com/login/device", GitHubVerificationUrlValidator.sanitize("https://github.com.evil.example/login/device"))
        assertEquals("https://github.com/login/device", GitHubVerificationUrlValidator.sanitize("https://github.com/other/path"))
        assertEquals(
            "https://github.com/login/device?user_code=ABCD-1234",
            GitHubVerificationUrlValidator.sanitize("https://github.com/login/device?user_code=ABCD-1234")
        )
    }

    @Test
    fun clientIdValidationAllowsPublicIdentifiersAndRejectsInvalidValues() {
        assertTrue(GitHubClientIdValidator.isValid("Iv1.abc123"))
        assertTrue(GitHubClientIdValidator.isValid("Ov23liExample_01"))
        assertTrue(GitHubClientIdValidator.isValid("  client-123  "))

        assertFalse(GitHubClientIdValidator.isValid(""))
        assertFalse(GitHubClientIdValidator.isValid("   "))
        assertFalse(GitHubClientIdValidator.isValid("client with spaces"))
        assertFalse(GitHubClientIdValidator.isValid("client\nsecret"))
        assertFalse(GitHubClientIdValidator.isValid("-leading-dash"))
        assertFalse(GitHubClientIdValidator.isValid("a".repeat(129)))
        assertTrue(GitHubClientIdValidator.validationError("").orEmpty().contains("client ID", ignoreCase = true))
    }
}
