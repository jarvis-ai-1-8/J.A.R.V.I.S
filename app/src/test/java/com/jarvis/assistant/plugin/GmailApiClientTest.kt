package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.gmail.GmailApiException
import com.jarvis.assistant.plugin.gmail.GoogleGmailApiClient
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

class GmailApiClientTest {

    private fun client(handler: (okhttp3.Request) -> Pair<Int, String>): GoogleGmailApiClient {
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
        return GoogleGmailApiClient(http = http)
    }

    @Test
    fun requestDeviceCodeParsesResponse() {
        val api = client { req ->
            assertTrue(req.url.toString().contains("/device/code"))
            200 to """{"device_code":"dc1","user_code":"CODE-123","verification_url":"https://www.google.com/device","expires_in":1800,"interval":5}"""
        }
        val code = api.requestDeviceCode("client-id", "openid email")
        assertEquals("dc1", code.deviceCode)
        assertEquals("CODE-123", code.userCode)
        assertEquals("https://www.google.com/device", code.verificationUrl)
    }

    @Test
    fun pollDeviceTokenReturnsNullWhenPending() {
        val api = client { _ -> 428 to """{"error":"authorization_pending"}""" }
        val token = api.pollDeviceToken("client-id", "dc1")
        assertNull(token)
    }

    @Test
    fun pollDeviceTokenReturnsTokenOnSuccess() {
        val api = client { _ -> 200 to """{"access_token":"ya29.a","refresh_token":"rt1","token_type":"Bearer","scope":"openid email","expires_in":3600}""" }
        val token = api.pollDeviceToken("client-id", "dc1")
        assertEquals("ya29.a", token?.accessToken)
        assertEquals("rt1", token?.refreshToken)
        assertEquals(3600L, token?.expiresInSeconds)
    }

    @Test
    fun pollDeviceTokenThrowsOnDenied() {
        val api = client { _ -> 400 to """{"error":"access_denied"}""" }
        try {
            api.pollDeviceToken("client-id", "dc1")
            throw AssertionError("Expected exception")
        } catch (e: GmailApiException) {
            assertTrue(e.message!!.contains("denied", ignoreCase = true))
        }
    }

    @Test
    fun refreshAccessTokenUsesRefreshToken() {
        val api = client { req ->
            assertTrue(req.url.toString().contains("/token"))
            200 to """{"access_token":"ya29.new","token_type":"Bearer","expires_in":3600,"scope":"openid"}"""
        }
        val token = api.refreshAccessToken("client-id", "rt1")
        assertEquals("ya29.new", token.accessToken)
        assertEquals("rt1", token.refreshToken) // preserved when absent
    }

    @Test
    fun getUserInfoParsesProfile() {
        val api = client { req ->
            assertTrue(req.header("Authorization")!!.startsWith("Bearer "))
            200 to """{"email":"boss@example.com","name":"Boss","picture":"https://img"}"""
        }
        val user = api.getUserInfo("tok")
        assertEquals("boss@example.com", user.email)
        assertEquals("Boss", user.name)
    }

    @Test
    fun apiErrorMaps401() {
        val api = client { _ -> 401 to """{"error":{"message":"Invalid Credentials"}}""" }
        try {
            api.getUserInfo("bad")
            throw AssertionError("Expected exception")
        } catch (e: GmailApiException) {
            assertEquals(401, e.code)
            assertTrue(e.message!!.contains("authentication", ignoreCase = true))
        }
    }

    @Test
    fun listMessagesParsesAndFetchesMetadata() {
        val api = client { req ->
            val url = req.url.toString()
            when {
                url.contains("/messages?") -> 200 to """{"messages":[{"id":"m1","threadId":"t1"}]}"""
                url.contains("/messages/m1") -> 200 to """{"id":"m1","threadId":"t1","snippet":"hi","payload":{"headers":[{"name":"From","value":"a@example.com"},{"name":"Subject","value":"Hello"},{"name":"Date","value":"today"}]}}"""
                else -> 404 to """{"error":{"message":"not found"}}"""
            }
        }
        val msgs = api.listMessages("tok")
        assertEquals(1, msgs.size)
        assertEquals("m1", msgs[0].id)
        assertEquals("Hello", msgs[0].subject)
        assertEquals("a@example.com", msgs[0].from)
    }
}
