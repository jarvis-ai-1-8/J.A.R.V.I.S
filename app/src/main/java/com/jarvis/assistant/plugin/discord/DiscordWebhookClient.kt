package com.jarvis.assistant.plugin.discord

import com.google.gson.Gson
import okhttp3.Dns
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.URI
import java.util.Locale
import java.util.concurrent.TimeUnit

class DiscordWebhookSecurityException(message: String) : IOException(message)
class DiscordWebhookException(message: String, val statusCode: Int? = null) : IOException(message)

/**
 * BotGhost webhook client.
 *
 * Security:
 * - HTTPS only to api.botghost.com webhook path.
 * - No redirects.
 * - DNS resolution validated to block private/reserved/loopback/link-local targets.
 * - Authorization key sent only as header; never logged or returned.
 * - Bounded timeout and response size.
 */
open class DiscordWebhookClient(
    private val gson: Gson = Gson(),
    private val addressResolver: (String) -> List<InetAddress> = { InetAddress.getAllByName(it).toList() },
    private val baseClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .writeTimeout(20, TimeUnit.SECONDS)
        .callTimeout(30, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
) : DiscordWebhookApi {
    companion object {
        private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
        private const val MAX_RESPONSE_CHARS = 8_192
        // BotGhost docs show 2 segments (/webhook/{bot_id}/{event_id}); dashboard Secret Address
        // may include a 3rd segment. Accept exactly 2 or 3 safe segments; never log/return the URL.
        private val WEBHOOK_PATH = Regex("^/webhook/([A-Za-z0-9_-]+)/([A-Za-z0-9_-]+)(?:/([A-Za-z0-9_-]+))?$")
        const val DEFAULT_EVENT_NAME = "jarvis_trigger"
    }

    private val client: OkHttpClient by lazy {
        baseClient.newBuilder()
            .dns(object : Dns {
                override fun lookup(hostname: String): List<InetAddress> {
                    val addresses = try {
                        addressResolver(hostname)
                    } catch (e: Exception) {
                        throw IOException("DNS lookup failed.", e)
                    }
                    if (addresses.isEmpty()) throw IOException("DNS lookup returned no addresses.")
                    validateResolvedAddresses(hostname, addresses)
                    return addresses
                }
            })
            .build()
    }

    override fun validateWebhookUrl(url: String): URI {
        val raw = url.trim()
        val uri = try { URI(raw) } catch (_: Exception) {
            throw DiscordWebhookSecurityException("Webhook URL is invalid.")
        }
        val scheme = (uri.scheme ?: "").lowercase(Locale.ROOT)
        if (scheme != "https") throw DiscordWebhookSecurityException("Webhook URL must use https.")
        if (!uri.userInfo.isNullOrBlank()) throw DiscordWebhookSecurityException("Webhook URL must not contain user info.")
        if (!uri.rawFragment.isNullOrEmpty()) throw DiscordWebhookSecurityException("Webhook URL must not contain a fragment.")
        val host = (uri.host ?: "").lowercase(Locale.ROOT)
        if (host != "api.botghost.com") {
            throw DiscordWebhookSecurityException("Webhook URL must use api.botghost.com.")
        }
        val path = uri.path.orEmpty()
        // Reject ambiguous slash forms before regex match.
        if (path.contains("//") || path.endsWith("/")) {
            throw DiscordWebhookSecurityException("Webhook URL must be a valid BotGhost webhook URL (https://api.botghost.com/webhook/...).")
        }
        if (!WEBHOOK_PATH.matches(path)) {
            throw DiscordWebhookSecurityException("Webhook URL must be a valid BotGhost webhook URL (https://api.botghost.com/webhook/...).")
        }
        if (uri.port != -1 && uri.port != 443) {
            throw DiscordWebhookSecurityException("Webhook URL must use the default HTTPS port.")
        }
        // Reject unexpected query parameters; BotGhost webhook format does not use them.
        if (!uri.rawQuery.isNullOrBlank()) {
            throw DiscordWebhookSecurityException("Webhook URL must not contain query parameters.")
        }
        return uri
    }

    override fun triggerEvent(config: DiscordBotGhostConfig, variables: List<DiscordBotGhostVariable>): DiscordWebhookResult {
        val uri = validateWebhookUrl(config.webhookUrl)
        val key = config.apiKey.trim()
        if (key.isBlank()) throw DiscordWebhookSecurityException("BotGhost API key is required.")

        val bodyJson = gson.toJson(mapOf(
            "variables" to variables.map {
                mapOf(
                    "name" to it.name,
                    "variable" to it.variable,
                    "value" to it.value
                )
            }
        ))

        val req = Request.Builder()
            .url(uri.toString())
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .header("Authorization", key)
            .header("Content-Type", "application/json")
            .header("Accept", "application/json")
            .build()

        try {
            client.newCall(req).execute().use { resp ->
                val code = resp.code
                val body = (resp.body?.string() ?: "").take(MAX_RESPONSE_CHARS)
                return when (code) {
                    200 -> DiscordWebhookResult(true, code, "BotGhost webhook accepted the request.")
                    400 -> DiscordWebhookResult(false, code, "BotGhost rejected the request format (400). Check event variables/configuration.")
                    401 -> DiscordWebhookResult(false, code, "BotGhost rejected the API key (401). Check the webhook API key.")
                    404 -> DiscordWebhookResult(false, code, "BotGhost webhook was not found (404). Check bot/event/webhook URL.")
                    405 -> DiscordWebhookResult(false, code, "BotGhost rejected the HTTP method (405).")
                    429 -> DiscordWebhookResult(false, code, "BotGhost rate-limited the request (429). Try again later.")
                    in 500..599 -> DiscordWebhookResult(false, code, "BotGhost server error ($code). Try again later.")
                    else -> DiscordWebhookResult(false, code, "BotGhost returned HTTP $code.")
                }.also {
                    // Never include body or URL in logs/errors; body may contain sensitive info.
                }
            }
        } catch (e: DiscordWebhookSecurityException) {
            throw e
        } catch (e: DiscordWebhookException) {
            throw e
        } catch (e: IOException) {
            throw DiscordWebhookException("Could not reach BotGhost webhook. Check network and configuration.")
        }
    }

    internal fun validateResolvedAddresses(host: String, addresses: List<InetAddress>) {
        val lower = host.lowercase(Locale.ROOT)
        if (lower != "api.botghost.com") {
            throw DiscordWebhookSecurityException("Webhook host is not allowed.")
        }
        for (address in addresses) {
            if (isBlockedAddress(address)) {
                throw DiscordWebhookSecurityException("Webhook host resolved to a blocked address.")
            }
        }
    }

    internal fun isBlockedAddress(address: InetAddress): Boolean {
        if (address.isAnyLocalAddress || address.isLoopbackAddress || address.isLinkLocalAddress ||
            address.isSiteLocalAddress || address.isMulticastAddress) return true
        val bytes = address.address ?: return true
        return when (address) {
            is Inet4Address -> isBlockedIpv4(bytes)
            is Inet6Address -> isBlockedIpv6(bytes)
            else -> true
        }
    }

    private fun isBlockedIpv4(b: ByteArray): Boolean {
        if (b.size != 4) return true
        val v0 = b[0].toInt() and 0xff
        val v1 = b[1].toInt() and 0xff
        return when (v0) {
            0 -> true // 0.0.0.0/8
            10 -> true // RFC1918
            100 -> v1 in 64..127 // CGNAT
            127 -> true // loopback
            169 -> v1 == 254 // link-local
            172 -> v1 in 16..31 // RFC1918
            192 -> v1 == 168 || (v1 == 0 && (b[2].toInt() and 0xff) == 0) // RFC1918 / IETF protocol
            198 -> v1 == 18 || v1 == 19 // benchmark
            in 224..255 -> true // multicast/reserved
            else -> false
        }
    }

    private fun isBlockedIpv6(b: ByteArray): Boolean {
        if (b.size != 16) return true
        val allZero = b.all { it.toInt() == 0 }
        val loopback = b.copyOfRange(0, 15).all { it.toInt() == 0 } && b[15].toInt() == 1
        if (allZero || loopback) return true
        val v0 = b[0].toInt() and 0xff
        val v1 = b[1].toInt() and 0xff
        // fc00::/7 unique local, fe80::/10 link-local, ff00::/8 multicast
        if ((v0 and 0xfe) == 0xfc) return true
        if (v0 == 0xfe && (v1 and 0xc0) == 0x80) return true
        if (v0 == 0xff) return true
        // ::ffff:0:0/96 IPv4-mapped
        val isMapped = b.copyOfRange(0, 10).all { it.toInt() == 0 } && b[10].toInt() == 0xff && b[11].toInt() == 0xff
        if (isMapped) return isBlockedIpv4(b.copyOfRange(12, 16))
        return false
    }
}
