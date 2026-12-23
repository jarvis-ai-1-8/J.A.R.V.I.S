package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.github.GitHubApiClient
import com.jarvis.assistant.plugin.github.GitHubApiException
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GitHubApiClientTest {

    private fun client(handler: (okhttp3.Request) -> Pair<Int, String>): GitHubApiClient {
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

    @Test
    fun requestDeviceCodeParsesResponse() {
        val api = client { req ->
            assertTrue(req.url.toString().contains("/login/device/code"))
            200 to """{"device_code":"dc123","user_code":"ABCD-1234","verification_uri":"https://github.com/login/device","expires_in":900,"interval":5}"""
        }
        val code = api.requestDeviceCode("client123", "read:user public_repo")
        assertEquals("dc123", code.deviceCode)
        assertEquals("ABCD-1234", code.userCode)
        assertEquals("https://github.com/login/device", code.verificationUri)
    }

    @Test
    fun pollDeviceTokenReturnsNullWhenPending() {
        val api = client { _ -> 200 to """{"error":"authorization_pending"}""" }
        val token = api.pollDeviceToken("client123", "dc123")
        assertNull(token)
    }

    @Test
    fun pollDeviceTokenReturnsNullWhenSlowDown() {
        val api = client { _ -> 200 to """{"error":"slow_down","interval":10}""" }
        val token = api.pollDeviceToken("client123", "dc123")
        assertNull(token)
    }

    @Test
    fun pollDeviceTokenMalformedJsonDoesNotLeakResponseOrToken() {
        val secret = "tok-malformed-echo-123"
        val api = client { _ -> 200 to """{"access_token":"$secret", broken""" }
        try {
            api.pollDeviceToken("client123", "dc123")
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertTrue(e.message!!.contains("invalid", ignoreCase = true))
            assertTrue(!e.message!!.contains(secret))
        }
    }

    @Test
    fun pollDeviceTokenRejectsMissingAccessTokenInsteadOfPendingForever() {
        val api = client { _ -> 200 to """{"token_type":"bearer"}""" }
        try {
            api.pollDeviceToken("client123", "dc123")
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertTrue(e.message!!.contains("invalid token", ignoreCase = true))
        }
    }

    @Test
    fun pollDeviceTokenThrowsOnExpiredToken() {
        val api = client { _ -> 200 to """{"error":"expired_token"}""" }
        try {
            api.pollDeviceToken("client123", "dc123")
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertTrue(e.message!!.contains("expired", ignoreCase = true))
        }
    }

    @Test
    fun pollDeviceTokenUsesGenericMessageForUnknownError() {
        val api = client { _ -> 200 to """{"error":"unexpected secret-value"}""" }
        try {
            api.pollDeviceToken("client123", "dc123")
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertTrue(e.message!!.contains("failed", ignoreCase = true))
            assertTrue(!e.message!!.contains("secret-value"))
        }
    }

    @Test
    fun pollDeviceTokenReturnsTokenOnSuccess() {
        val api = client { _ -> 200 to """{"access_token":"tok_abc","token_type":"bearer","scope":"read:user"}""" }
        val token = api.pollDeviceToken("client123", "dc123")
        assertEquals("tok_abc", token?.accessToken)
        assertEquals("bearer", token?.tokenType)
    }

    @Test
    fun pollDeviceTokenThrowsOnDenied() {
        val api = client { _ -> 200 to """{"error":"access_denied"}""" }
        try {
            api.pollDeviceToken("client123", "dc123")
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertTrue(e.message!!.contains("denied", ignoreCase = true))
        }
    }

    @Test
    fun getAuthenticatedUserParsesProfile() {
        val api = client { req ->
            assertTrue(req.header("Authorization")!!.startsWith("Bearer "))
            200 to """{"login":"octocat","name":"The Octocat","avatar_url":"https://a.example/a.png","html_url":"https://github.com/octocat"}"""
        }
        val user = api.getAuthenticatedUser("tok")
        assertEquals("octocat", user.login)
        assertEquals("The Octocat", user.name)
    }

    @Test
    fun apiErrorMaps401() {
        val api = client { _ -> 401 to """{"message":"Bad credentials"}""" }
        try {
            api.getAuthenticatedUser("bad")
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertEquals(401, e.code)
            assertTrue(e.message!!.contains("authentication", ignoreCase = true))
        }
    }

    @Test
    fun apiErrorDoesNotExposeTokenOrServerBody() {
        val secret = "tok-must-not-leak"
        val api = client { _ -> 500 to """{"message":"server said $secret"}""" }
        try {
            api.listRepositories(secret)
            throw AssertionError("Expected exception")
        } catch (e: GitHubApiException) {
            assertEquals(500, e.code)
            assertTrue(!e.message!!.contains(secret))
            assertTrue(!e.message!!.contains("server said"))
        }
    }

    @Test
    fun listRepositoriesParsesResponse() {
        val api = client { req ->
            assertTrue(req.url.toString().contains("/user/repos"))
            200 to """[{"id":1,"name":"repo1","full_name":"octocat/repo1","private":false,"html_url":"https://github.com/octocat/repo1","description":"d","default_branch":"main"}]"""
        }
        val repos = api.listRepositories("tok")
        assertEquals(1, repos.size)
        assertEquals("octocat/repo1", repos[0].fullName)
        assertEquals(false, repos[0].privateRepo)
    }

    @Test
    fun listIssuesFiltersPullRequests() {
        val api = client { _ ->
            200 to """[
              {"number":1,"title":"Bug","state":"open","html_url":"u","user":{"login":"octocat"}},
              {"number":2,"title":"PR","state":"open","html_url":"u2","user":{"login":"octocat"},"pull_request":{}}
            ]"""
        }
        val issues = api.listIssues("tok", "octocat", "repo1")
        assertEquals(1, issues.size)
        assertEquals(1, issues[0].number)
    }
}
