package com.jarvis.assistant.plugin

import com.jarvis.assistant.plugin.gmail.GoogleGmailApiClient
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class GmailApiClientExtraTest {

    private val captured = mutableListOf<Request>()

    private fun client(handler: (Request) -> Pair<Int, String>): GoogleGmailApiClient {
        val http = OkHttpClient.Builder()
            .addInterceptor(Interceptor { chain ->
                val req = chain.request()
                captured.add(req)
                val (code, body) = handler(req)
                Response.Builder()
                    .request(req)
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message("OK")
                    .body(body.toResponseBody("application/json".toMediaType()))
                    .build()
            })
            .build()
        return GoogleGmailApiClient(http = http)
    }

    private fun lastBody(): String {
        val req = captured.last()
        val body = req.body ?: return ""
        val buf = okio.Buffer()
        body.writeTo(buf)
        return buf.readUtf8()
    }

    @Test
    fun setReadSendsLabelUpdate() {
        val api = client { _ -> 200 to """{"id":"m1"}""" }
        api.setRead("tok", "m1", read = true)
        val req = captured.last()
        assertTrue(req.url.toString().contains("/messages/m1"))
        val body = lastBody()
        assertTrue(body.contains("addLabelIds"))
        assertTrue(body.contains("READ"))
        assertTrue(body.contains("removeLabelIds"))
        assertTrue(body.contains("UNREAD"))
    }

    @Test
    fun archiveSendsRemoveInboxLabel() {
        val api = client { _ -> 200 to """{"id":"m1"}""" }
        api.archive("tok", "m1")
        val body = lastBody()
        assertTrue(body.contains("INBOX"))
        assertTrue(body.contains("removeLabelIds"))
    }

    @Test
    fun moveToInboxSendsAddInboxLabel() {
        val api = client { _ -> 200 to """{"id":"m1"}""" }
        api.moveToInbox("tok", "m1")
        val body = lastBody()
        assertTrue(body.contains("INBOX"))
        assertTrue(body.contains("addLabelIds"))
    }

    @Test
    fun listMessagesMarksUnreadFromLabelIds() {
        val api = client { req ->
            val url = req.url.toString()
            if (url.contains("/messages?maxResults=")) {
                200 to """{"messages":[{"id":"m1","threadId":"t1"}]}"""
            } else {
                200 to """{"id":"m1","threadId":"t1","labelIds":["INBOX","UNREAD"],"payload":{"headers":[{"name":"From","value":"a@x"},{"name":"Subject","value":"Hi"},{"name":"Date","value":"d"}]}}"""
            }
        }
        val msgs = api.listMessages("tok")
        assertEquals(1, msgs.size)
        assertEquals(false, msgs[0].isRead)
    }

    @Test
    fun listMessagesMarksReadWhenNoUnreadLabel() {
        val api = client { req ->
            val url = req.url.toString()
            if (url.contains("/messages?maxResults=")) {
                200 to """{"messages":[{"id":"m1","threadId":"t1"}]}"""
            } else {
                200 to """{"id":"m1","threadId":"t1","labelIds":["INBOX","READ"],"payload":{"headers":[{"name":"From","value":"a@x"},{"name":"Subject","value":"Hi"},{"name":"Date","value":"d"}]}}"""
            }
        }
        val msgs = api.listMessages("tok")
        assertEquals(true, msgs[0].isRead)
    }

    @Test
    fun revokeAccessTokenSendsTokenAndClientId() {
        val api = client { _ -> 200 to """{}""" }
        api.revokeAccessToken("client-id", "refresh-token")
        val req = captured.last()
        assertTrue(req.url.toString().contains("/revoke"))
        val body = lastBody()
        assertTrue(body.contains("token=refresh-token"))
        assertTrue(body.contains("client_id=client-id"))
    }

    @Test
    fun createDraftPostsRawMime() {
        val api = client { _ -> 200 to """{"id":"d1","message":{"id":"m1","threadId":"t1"}}""" }
        api.createDraft("tok", "a@b.com", "Hi", "Body")
        val req = captured.last()
        assertTrue(req.url.toString().contains("/drafts"))
        val body = lastBody()
        assertTrue(body.contains("\"raw\""))
        // Decode the base64url raw MIME and check headers.
        val rawStart = body.indexOf("\"raw\":\"") + "\"raw\":\"".length
        val rawEnd = body.indexOf("\"", rawStart)
        val rawB64 = body.substring(rawStart, rawEnd)
        val mime = String(Base64.getUrlDecoder().decode(rawB64), Charsets.UTF_8)
        assertTrue(mime.contains("To: a@b.com"))
        assertTrue(mime.contains("Subject: Hi"))
        assertTrue(mime.contains("Body"))
    }
}
