package com.jarvis.assistant.plugin.mcp

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.browser.customtabs.CustomTabsIntent

/**
 * Launches the OAuth authorization page in an Android Custom Tab (Phase 9).
 *
 * Targets a browser that advertises the Custom Tabs service; when none is available it
 * falls back to any external browser — the authorization always happens in an external
 * user agent (RFC 8252), never in an in-app webview. Returns false when nothing can
 * open the URL so the caller can report a clean failure.
 */
object McpOAuthBrowser {

    private const val CUSTOM_TABS_SERVICE = "android.support.customtabs.action.CustomTabsService"

    fun launch(context: Context, uri: Uri): Boolean {
        val customTabs = CustomTabsIntent.Builder().build()
        resolveCustomTabsPackage(context)?.let { pkg -> customTabs.intent.setPackage(pkg) }
        return try {
            customTabs.launchUrl(context, uri)
            true
        } catch (_: ActivityNotFoundException) {
            // Fallback: any external browser still satisfies "external user agent".
            try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                true
            } catch (_: Exception) {
                false
            }
        } catch (_: Exception) {
            false
        }
    }

    /** First installed browser that advertises Custom Tabs support. */
    fun resolveCustomTabsPackage(context: Context): String? = try {
        val query = Intent(CUSTOM_TABS_SERVICE)
        context.packageManager
            .queryIntentServices(query, 0)
            .asSequence()
            .mapNotNull { it.serviceInfo?.packageName }
            .firstOrNull()
    } catch (_: Exception) {
        null
    }
}
