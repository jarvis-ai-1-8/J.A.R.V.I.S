package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.gmail.GmailApiException
import com.jarvis.assistant.plugin.gmail.GmailAuthManager
import com.jarvis.assistant.plugin.gmail.GoogleGmailApiClient
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GmailPermissionAuditTest {

    private fun client(handler: (okhttp3.Request) -> Pair<Int, String>): GoogleGmailApiClient {
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val (code, body) = handler(chain.request())
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("ERR")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return GoogleGmailApiClient(http = http)
    }

    @Test
    fun hasRequiredScopesRejectsMissingOrOldScopes() {
        assertFalse(GmailAuthManager.hasRequiredScopes(null))
        assertFalse(GmailAuthManager.hasRequiredScopes(""))
        // Old insufficient set (no gmail.modify) must NOT be accepted.
        assertFalse(GmailAuthManager.hasRequiredScopes("openid email profile https://www.googleapis.com/auth/gmail.readonly https://www.googleapis.com/auth/gmail.compose"))
        assertFalse(GmailAuthManager.hasRequiredScopes("https://www.googleapis.com/auth/gmail.readonly"))
        assertFalse(GmailAuthManager.hasRequiredScopes("openid email profile"))
    }

    @Test
    fun hasRequiredScopesAcceptsMinimumSufficientScope() {
        val required = "openid email profile https://www.googleapis.com/auth/gmail.modify"
        assertTrue(GmailAuthManager.hasRequiredScopes(required))
        // Superset is also acceptable.
        assertTrue(GmailAuthManager.hasRequiredScopes("$required https://www.googleapis.com/auth/gmail.readonly"))
    }

    @Test
    fun api403IsSurfacedAsPermissionError() {
        val api = client { _ -> 403 to """{"error":{"code":403,"message":"Request had insufficient authentication scopes.","status":"PERMISSION_DENIED"}}""" }
        try {
            api.listMessages("tok")
            throw AssertionError("Expected GmailApiException")
        } catch (e: GmailApiException) {
            assertEquals(403, e.code)
            val msg = e.message.orEmpty().lowercase()
            assertTrue(msg.contains("denied") || msg.contains("permission"))
        }
    }

    @Test
    fun api401IsSurfacedAsAuthError() {
        val api = client { _ -> 401 to """{"error":{"code":401,"message":"Invalid Credentials","status":"UNAUTHENTICATED"}}""" }
        try {
            api.listMessages("tok")
            throw AssertionError("Expected GmailApiException")
        } catch (e: GmailApiException) {
            assertEquals(401, e.code)
            val msg = e.message.orEmpty().lowercase()
            assertTrue(msg.contains("auth") || msg.contains("token") || msg.contains("reconnect"))
        }
    }
}
