package com.jarvis.assistant.plugin.gmail

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class GmailApiException(message: String, val code: Int? = null) : IOException(message)

/**
 * Minimal Google OAuth (device flow) + Gmail API client.
 * No tokens are logged or exposed in exceptions.
 */
class GoogleGmailApiClient(
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .build(),
    private val gson: Gson = Gson(),
    private val googleOAuthBase: String = "https://oauth2.googleapis.com",
    private val gmailBase: String = "https://gmail.googleapis.com/gmail/v1/users/me",
    private val userInfoUrl: String = "https://openidconnect.googleapis.com/v1/userinfo"
) {
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()

    fun requestDeviceCode(clientId: String, scope: String): GoogleDeviceCode {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("scope", scope)
            .build()
        val req = Request.Builder()
            .url("$googleOAuthBase/device/code")
            .post(body)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GmailApiException("Google device code request failed (${resp.code}).")
            val json = gson.fromJson(text, JsonObject::class.java)
            return GoogleDeviceCode(
                deviceCode = json.str("device_code") ?: throw GmailApiException("Missing device_code from Google."),
                userCode = json.str("user_code") ?: throw GmailApiException("Missing user_code from Google."),
                verificationUrl = json.str("verification_url") ?: json.str("verification_uri") ?: "https://www.google.com/device",
                expiresInSeconds = json.int("expires_in") ?: 1800,
                intervalSeconds = json.int("interval") ?: 5
            )
        }
    }

    fun pollDeviceToken(clientId: String, deviceCode: String): GoogleToken? {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("device_code", deviceCode)
            .add("grant_type", "urn:ietf:params:oauth:grant-type:device_code")
            .build()
        val req = Request.Builder()
            .url("$googleOAuthBase/token")
            .post(body)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
            val error = json.str("error")
            if (error != null) {
                return when (error) {
                    "authorization_pending" -> null
                    "slow_down" -> null
                    "expired_token" -> throw GmailApiException("Google authorization expired. Please try again.")
                    "access_denied" -> throw GmailApiException("Google authorization was denied.")
                    else -> throw GmailApiException("Google authorization failed: $error")
                }
            }
            if (!resp.isSuccessful) throw GmailApiException("Google token request failed (${resp.code}).")
            val accessToken = json.str("access_token") ?: return null
            return GoogleToken(
                accessToken = accessToken,
                refreshToken = json.str("refresh_token"),
                tokenType = json.str("token_type") ?: "Bearer",
                scope = json.str("scope").orEmpty(),
                expiresInSeconds = json.long("expires_in") ?: 3600L
            )
        }
    }

    fun refreshAccessToken(clientId: String, refreshToken: String): GoogleToken {
        val body = FormBody.Builder()
            .add("client_id", clientId)
            .add("refresh_token", refreshToken)
            .add("grant_type", "refresh_token")
            .build()
        val req = Request.Builder()
            .url("$googleOAuthBase/token")
            .post(body)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            val json = runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrNull() ?: JsonObject()
            if (!resp.isSuccessful) {
                val err = json.str("error")
                throw GmailApiException("Google token refresh failed${err?.let { ": $it" } ?: " (${resp.code})"}.", resp.code)
            }
            val accessToken = json.str("access_token") ?: throw GmailApiException("Missing access_token from Google refresh.")
            return GoogleToken(
                accessToken = accessToken,
                refreshToken = json.str("refresh_token") ?: refreshToken,
                tokenType = json.str("token_type") ?: "Bearer",
                scope = json.str("scope").orEmpty(),
                expiresInSeconds = json.long("expires_in") ?: 3600L
            )
        }
    }

    fun getUserInfo(accessToken: String): GoogleUserInfo {
        val json = getJson(userInfoUrl, accessToken)
        return GoogleUserInfo(
            email = json.str("email") ?: throw GmailApiException("Missing email from Google profile."),
            name = json.str("name"),
            picture = json.str("picture")
        )
    }

    fun listMessages(accessToken: String, query: String? = null, maxResults: Int = 10): List<GmailMessageSummary> {
        val q = if (query.isNullOrBlank()) "" else "&q=${enc(query)}"
        val url = "$gmailBase/messages?maxResults=${maxResults.coerceIn(1, 50)}$q"
        val json = getJson(url, accessToken)
        val msgs = json.arr("messages") ?: return emptyList()
        return msgs.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            val id = obj.str("id") ?: return@mapNotNull null
            val threadId = obj.str("threadId").orEmpty()
            // Fetch metadata for list view
            val detail = getMessageMetadata(accessToken, id)
            detail ?: GmailMessageSummary(id, threadId, "", "(no subject)", "", "", false)
        }
    }

    fun getMessage(accessToken: String, messageId: String): GmailMessageDetail {
        val url = "$gmailBase/messages/${enc(messageId)}?format=full"
        val json = getJson(url, accessToken)
        val payload = json.obj("payload")
        val headers = payload?.arr("headers")
        return GmailMessageDetail(
            id = json.str("id").orEmpty(),
            threadId = json.str("threadId").orEmpty(),
            from = header(headers, "From"),
            to = header(headers, "To"),
            subject = header(headers, "Subject"),
            snippet = json.str("snippet").orEmpty(),
            bodyText = extractBody(payload),
            date = header(headers, "Date"),
            messageId = header(headers, "Message-ID"),
            references = header(headers, "References")
        )
    }

    fun listThreads(accessToken: String, query: String? = null, maxResults: Int = 10): List<GmailThreadSummary> {
        val q = if (query.isNullOrBlank()) "" else "&q=${enc(query)}"
        val url = "$gmailBase/threads?maxResults=${maxResults.coerceIn(1, 50)}$q"
        val json = getJson(url, accessToken)
        val threads = json.arr("threads") ?: return emptyList()
        return threads.mapNotNull { el ->
            val obj = el.asJsonObject ?: return@mapNotNull null
            GmailThreadSummary(
                id = obj.str("id") ?: return@mapNotNull null,
                snippet = obj.str("snippet").orEmpty(),
                historyId = obj.str("historyId")
            )
        }
    }

    fun createDraft(
        accessToken: String,
        to: String,
        subject: String,
        body: String,
        threadId: String? = null,
        inReplyTo: String? = null,
        references: String? = null
    ): GmailDraft {
        val raw = buildRawMime(to = to, subject = subject, body = body, threadId = threadId, inReplyTo = inReplyTo, references = references)
        val msgObj = JsonObject().apply {
            addProperty("raw", raw)
            if (!threadId.isNullOrBlank()) addProperty("threadId", threadId)
        }
        val payload = JsonObject().apply { add("message", msgObj) }
        val json = postJson("$gmailBase/drafts", accessToken, payload.toString())
        val msg = json.obj("message")
        return GmailDraft(
            id = json.str("id").orEmpty(),
            messageId = msg?.str("id"),
            threadId = msg?.str("threadId"),
            to = to,
            subject = subject
        )
    }

    fun updateDraft(
        accessToken: String,
        draftId: String,
        to: String,
        subject: String,
        body: String,
        threadId: String? = null,
        inReplyTo: String? = null,
        references: String? = null
    ): GmailDraft {
        val raw = buildRawMime(to = to, subject = subject, body = body, threadId = threadId, inReplyTo = inReplyTo, references = references)
        val msgObj = JsonObject().apply {
            addProperty("raw", raw)
            if (!threadId.isNullOrBlank()) addProperty("threadId", threadId)
        }
        val payload = JsonObject().apply { add("message", msgObj) }
        val json = putJson("$gmailBase/drafts/${enc(draftId)}", accessToken, payload.toString())
        val msg = json.obj("message")
        return GmailDraft(
            id = json.str("id") ?: draftId,
            messageId = msg?.str("id"),
            threadId = msg?.str("threadId"),
            to = to,
            subject = subject
        )
    }

    fun sendDraft(accessToken: String, draftId: String): GmailMessageDetail {
        val payload = JsonObject().apply { addProperty("id", draftId) }
        val json = postJson("$gmailBase/drafts/send", accessToken, payload.toString())
        val id = json.str("id").orEmpty()
        return getMessage(accessToken, id)
    }

    fun sendMessage(accessToken: String, to: String, subject: String, body: String, threadId: String? = null, inReplyTo: String? = null, references: String? = null): GmailMessageDetail {
        val raw = buildRawMime(to = to, subject = subject, body = body, threadId = threadId, inReplyTo = inReplyTo, references = references)
        val payload = JsonObject().apply {
            addProperty("raw", raw)
            if (!threadId.isNullOrBlank()) addProperty("threadId", threadId)
        }
        val json = postJson("$gmailBase/messages/send", accessToken, payload.toString())
        val id = json.str("id").orEmpty()
        return getMessage(accessToken, id)
    }

    fun setRead(accessToken: String, messageId: String, read: Boolean) {
        val payload = JsonObject()
        val add = JsonArray()
        val remove = JsonArray()
        if (read) {
            add.add("READ")
            remove.add("UNREAD")
        } else {
            add.add("UNREAD")
            remove.add("READ")
        }
        payload.add("addLabelIds", add)
        payload.add("removeLabelIds", remove)
        putJson("$gmailBase/messages/${enc(messageId)}", accessToken, payload.toString())
    }

    fun archive(accessToken: String, messageId: String) {
        val payload = JsonObject()
        val remove = JsonArray()
        remove.add("INBOX")
        payload.add("removeLabelIds", remove)
        putJson("$gmailBase/messages/${enc(messageId)}", accessToken, payload.toString())
    }

    fun moveToInbox(accessToken: String, messageId: String) {
        val payload = JsonObject()
        val add = JsonArray()
        add.add("INBOX")
        payload.add("addLabelIds", add)
        putJson("$gmailBase/messages/${enc(messageId)}", accessToken, payload.toString())
    }

    fun replyTo(accessToken: String, messageId: String, to: String, subject: String? = null, body: String? = null): GmailMessageDetail {
        val original = getMessage(accessToken, messageId)
        val finalSubject = subject ?: "Re: ${original.subject}".ifBlank { "Re:" }
        val finalBody = body ?: original.bodyText
        return sendMessage(
            accessToken = accessToken,
            to = to,
            subject = finalSubject,
            body = finalBody,
            threadId = original.threadId,
            inReplyTo = original.messageId,
            references = original.references
        )
    }

    fun forward(accessToken: String, messageId: String, to: String, subject: String? = null, body: String? = null): GmailMessageDetail {
        val original = getMessage(accessToken, messageId)
        val finalSubject = subject ?: "Fwd: ${original.subject}".ifBlank { "Fwd:" }
        val finalBody = body ?: original.bodyText
        return sendMessage(accessToken = accessToken, to = to, subject = finalSubject, body = finalBody)
    }

    fun revokeAccessToken(clientId: String?, token: String) {
        val body = FormBody.Builder().add("token", token)
        if (!clientId.isNullOrBlank()) body.add("client_id", clientId)
        val form = body.build()
        val req = Request.Builder()
            .url("$googleOAuthBase/revoke")
            .post(form)
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            // Revocation is best-effort; the response is not used.
            resp.body?.string().orEmpty()
        }
    }

    private fun getMessageMetadata(accessToken: String, messageId: String): GmailMessageSummary? {
        return try {
            val url = "$gmailBase/messages/${enc(messageId)}?format=metadata&metadataHeaders=From&metadataHeaders=Subject&metadataHeaders=Date"
            val json = getJson(url, accessToken)
            val payload = json.obj("payload")
            val headers = payload?.arr("headers")
            val labelIds = json.arr("labelIds")?.mapNotNull { it.asString } ?: emptyList()
            val isRead = labelIds.none { it.equals("UNREAD", ignoreCase = true) }
            GmailMessageSummary(
                id = json.str("id").orEmpty(),
                threadId = json.str("threadId").orEmpty(),
                from = header(headers, "From"),
                subject = header(headers, "Subject").ifBlank { "(no subject)" },
                snippet = json.str("snippet").orEmpty(),
                date = header(headers, "Date"),
                isRead = isRead
            )
        } catch (_: Exception) {
            null
        }
    }

    private fun getJson(url: String, token: String): JsonObject {
        val req = Request.Builder().url(url).get()
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GmailApiException(mapApiError(resp.code, text), resp.code)
            return runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrDefault(JsonObject())
        }
    }

    private fun postJson(url: String, token: String, body: String): JsonObject {
        val req = Request.Builder().url(url).post(body.toRequestBody(jsonMedia))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GmailApiException(mapApiError(resp.code, text), resp.code)
            return runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrDefault(JsonObject())
        }
    }

    private fun putJson(url: String, token: String, body: String): JsonObject {
        val req = Request.Builder().url(url).put(body.toRequestBody(jsonMedia))
            .header("Authorization", "Bearer $token")
            .header("Accept", "application/json")
            .build()
        http.newCall(req).execute().use { resp ->
            val text = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw GmailApiException(mapApiError(resp.code, text), resp.code)
            return runCatching { gson.fromJson(text, JsonObject::class.java) }.getOrDefault(JsonObject())
        }
    }

    private fun mapApiError(code: Int, body: String): String {
        val serverMessage = try { gson.fromJson(body, JsonObject::class.java).str("message") } catch (_: Exception) { null }
        return when (code) {
            401 -> "Gmail authentication failed or token expired. Please reconnect."
            403 -> "Gmail access denied. Check granted permissions."
            404 -> "Gmail resource not found."
            429 -> "Gmail API rate limit reached. Try again later."
            else -> "Gmail API error ($code)${serverMessage?.let { ": $it" } ?: "."}"
        }
    }

    private fun buildRawMime(to: String, subject: String, body: String, threadId: String? = null, inReplyTo: String? = null, references: String? = null): String {
        val sb = StringBuilder()
        sb.append("To: ").append(to).append("\r\n")
        sb.append("Subject: ").append(subject).append("\r\n")
        if (!inReplyTo.isNullOrBlank()) sb.append("In-Reply-To: ").append(inReplyTo).append("\r\n")
        if (!references.isNullOrBlank()) sb.append("References: ").append(references).append("\r\n")
        sb.append("Content-Type: text/plain; charset=\"UTF-8\"\r\n")
        sb.append("\r\n")
        sb.append(body)
        return java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(sb.toString().toByteArray(Charsets.UTF_8))
    }

    private fun header(headers: com.google.gson.JsonArray?, name: String): String {
        if (headers == null) return ""
        for (el in headers) {
            val obj = el.asJsonObject ?: continue
            if (obj.str("name").equals(name, ignoreCase = true)) return obj.str("value").orEmpty()
        }
        return ""
    }

    private fun extractBody(payload: JsonObject?): String {
        if (payload == null) return ""
        val body = payload.obj("body")?.str("data")
        val direct = decodeBodyData(body)
        if (direct.isNotBlank()) return direct
        val parts = payload.arr("parts") ?: return ""
        for (part in parts) {
            val p = part.asJsonObject ?: continue
            val mime = p.str("mimeType").orEmpty()
            if (mime == "text/plain") {
                val text = decodeBodyData(p.obj("body")?.str("data"))
                if (text.isNotBlank()) return text
            }
        }
        for (part in parts) {
            val p = part.asJsonObject ?: continue
            val nested = extractBody(p)
            if (nested.isNotBlank()) return nested
        }
        return ""
    }

    private fun decodeBodyData(data: String?): String {
        if (data.isNullOrBlank()) return ""
        return try {
            val bytes = java.util.Base64.getUrlDecoder().decode(data)
            String(bytes, Charsets.UTF_8)
        } catch (_: Exception) {
            try {
                val bytes = java.util.Base64.getDecoder().decode(data)
                String(bytes, Charsets.UTF_8)
            } catch (_: Exception) {
                ""
            }
        }
    }

    private fun enc(v: String): String = URLEncoder.encode(v, "UTF-8")
    private fun JsonObject.str(name: String): String? = get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asString }.getOrNull() }
    private fun JsonObject.int(name: String): Int? = get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asInt }.getOrNull() }
    private fun JsonObject.long(name: String): Long? = get(name)?.takeIf { !it.isJsonNull }?.let { runCatching { it.asLong }.getOrNull() }
    private fun JsonObject.obj(name: String): JsonObject? = get(name)?.takeIf { it.isJsonObject }?.asJsonObject
    private fun JsonObject.arr(name: String): com.google.gson.JsonArray? = get(name)?.takeIf { it.isJsonArray }?.asJsonArray
}
