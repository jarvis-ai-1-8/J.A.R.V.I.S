package com.jarvis.assistant.location

import android.content.Context
import android.util.Log
import com.jarvis.assistant.util.PermissionHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit

object SmartLocationCommandHandler {
    private const val TAG = "SmartLocCmd"
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build()

    fun isLocationCommand(text: String): Boolean {
        val l = text.lowercase(Locale.ROOT)
        val mentionsLocation = listOf("location", "distance", "entha dooram", "dooram", "ekkada", "daggar", "near me", "nearby", "petrol", "hospital", "pharmacy", "restaurant", "remind cheyyi", "remind when", "current location", "naa location", "my location", "road distance", "straight line")
            .any { l.contains(it) }
        val mentionsAction = listOf("where", "how far", "distance", "cheppu", "tell", "find", "search", "remind", "ekkada", "entha", "daggariki", "navigate", "route")
            .any { l.contains(it) }
        // Avoid hijacking generic "remind me" without location context.
        val hasLocationContext = l.contains("location") || l.contains("distance") || l.contains("dooram") || l.contains("near") || l.contains("daggar") || l.contains("ekkada") || l.contains("petrol") || l.contains("hospital") || l.contains("pharmacy") || l.contains("restaurant") || l.contains("station") || l.contains("bunk")
        return mentionsLocation && (mentionsAction || hasLocationContext)
    }

    suspend fun handle(context: Context, rawText: String): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val prefs = LocationPrefs(app)
        val manager = SmartLocationManager(app)
        val text = rawText.trim()
        val lower = text.lowercase(Locale.ROOT)

        if (!prefs.smartLocationEnabled) {
            return@withContext "Smart Location is off. Open Settings > Smart Location and enable it for on-demand location queries."
        }
        if (!PermissionHelper.hasLocationPermission(app)) {
            return@withContext "Location permission is not granted. I can fetch location only after you grant foreground location permission. Open Settings > Smart Location."
        }

        try {
            when {
                isNearbyQuery(lower) -> handleNearby(manager, app, lower)
                isReminderQuery(lower) -> handleReminder(manager, prefs, app, text, lower)
                isCurrentLocationQuery(lower) -> handleCurrentLocation(manager)
                isDistanceQuery(lower) -> handleDistance(manager, text, lower)
                else -> "I can help with current location, distance to a place, nearby places, or location reminders. Please be specific."
            }
        } catch (_: SecurityException) {
            "Location permission was denied or revoked. I can't access location right now."
        } catch (_: Exception) {
            "I couldn't complete that location request. Please try again."
        }
    }

    private suspend fun handleCurrentLocation(manager: SmartLocationManager): String {
        val loc = manager.getCurrentLocation().getOrElse { return friendlyError(it) }
        val label = manager.reverseGeocodeLabel(loc)
        return "Your current location is around $label. (Exact coordinates are kept local on your device and were not sent to AI.)"
    }

    private suspend fun handleDistance(manager: SmartLocationManager, raw: String, lower: String): String {
        val destination = extractDestination(raw) ?: return "Which destination do you want the distance to?"
        val wantsRoad = lower.contains("road") || lower.contains("drive") || lower.contains("travel time") || lower.contains("eta") || lower.contains("by road")
        val wantsStraight = lower.contains("straight") || lower.contains("straight-line") || lower.contains("as the crow")
        val includeRoad = wantsRoad || !wantsStraight
        val result = manager.distanceToPlace(destination, includeRoadDistance = includeRoad).getOrElse { return friendlyError(it) }
        val sb = StringBuilder()
        sb.append("Distance from current location to ${result.toLabel}: ")
        sb.append("straight-line %.1f km".format(result.straightLineKm))
        if (result.roadDistanceKm != null) {
            sb.append("; road distance %.1f km".format(result.roadDistanceKm))
            if (result.travelTimeMinutes != null) sb.append(" (~${result.travelTimeMinutes} min)")
            sb.append(".")
        } else if (includeRoad) {
            sb.append(". Road distance unavailable right now; showing straight-line distance.")
            if (!result.warning.isNullOrBlank()) sb.append(" ${result.warning}")
        } else {
            sb.append(".")
        }
        if (includeRoad && result.roadDistanceKm != null) {
            sb.append(" Road estimate used an external routing service for this request.")
        }
        return sb.toString()
    }

    private suspend fun handleNearby(manager: SmartLocationManager, context: Context, lower: String): String {
        val loc = manager.getCurrentLocation().getOrElse { return friendlyError(it) }
        val category = detectNearbyCategory(lower)
        val query = when (category) {
            "fuel" -> "petrol bunk"
            "hospital" -> "hospital"
            "pharmacy" -> "pharmacy"
            "restaurant" -> "restaurant"
            "atm" -> "ATM"
            "railway" -> "railway station"
            else -> "place"
        }
        val places = searchNearbyOverpass(loc, category).getOrElse {
            return "I couldn't fetch nearby ${query}s right now (${it.message ?: "service unavailable"}). Please try again."
        }
        if (places.isEmpty()) return "No nearby ${query}s were found right now. Try again or search a different area."
        val lines = places.take(5).mapIndexed { idx, p ->
            val dist = "%.1f km".format(SmartLocationManager.haversineKm(loc, GeoPoint(p.lat, p.lon)))
            val addr = p.address?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
            "${idx + 1}. ${p.name} ($dist)$addr"
        }
        return "Nearby ${query}s (search used OpenStreetMap data for this request):\n" + lines.joinToString("\n")
    }

    private suspend fun handleReminder(manager: SmartLocationManager, prefs: LocationPrefs, context: Context, raw: String, lower: String): String {
        if (!prefs.backgroundTasksEnabled || !PermissionHelper.hasBackgroundLocationPermission(context)) {
            return "Background location reminders need Smart Location background tasks enabled and background location permission granted. Open Smart Location settings to enable it explicitly."
        }
        val destination = extractReminderDestination(raw) ?: return "Which place should I remind you about? Example: remind me when I am near Hyderabad railway station."
        val resolved = manager.resolvePlace(destination).getOrElse { return "I couldn't find that place for the reminder. Please be more specific." }
        val radius = 300
        val task = LocationTask(
            id = "reminder_" + System.currentTimeMillis(),
            type = "PLACE_REMINDER",
            label = "Near ${resolved.label}",
            destinationLabel = resolved.label,
            destinationLat = resolved.point.latitude,
            destinationLon = resolved.point.longitude,
            radiusMeters = radius,
            enabled = true,
            createdAtMs = System.currentTimeMillis(),
            lastStatus = "Scheduled (Android controls timing)"
        )
        prefs.addTask(task)
        prefs.markHistoryPresent()
        SmartLocationScheduler.scheduleIfNeeded(context)
        return "Reminder saved: I'll notify you when you're near ${resolved.label} (about ${radius}m). Background checks are battery-friendly and not exact; Android controls timing."
    }

    private fun isCurrentLocationQuery(lower: String): Boolean {
        return (lower.contains("current location") || lower.contains("my location") || lower.contains("naa location") || lower.contains("where am i")) &&
            !lower.contains("distance") && !lower.contains("dooram") && !lower.contains("remind")
    }

    private fun isDistanceQuery(lower: String): Boolean {
        return lower.contains("distance") || lower.contains("dooram") || lower.contains("how far") || lower.contains("entha dooram")
    }

    private fun isNearbyQuery(lower: String): Boolean {
        return lower.contains("nearest") || lower.contains("nearby") || lower.contains("near me") || lower.contains("daggar") || lower.contains("ekkada") ||
            (lower.contains("petrol") || lower.contains("hospital") || lower.contains("pharmacy") || lower.contains("restaurant") || lower.contains("atm") || lower.contains("railway station"))
    }

    private fun isReminderQuery(lower: String): Boolean {
        return (lower.contains("remind") || lower.contains("reminder")) && (lower.contains("near") || lower.contains("daggar") || lower.contains("vachinappudu") || lower.contains("reach") || lower.contains("when i"))
    }

    private fun detectNearbyCategory(lower: String): String {
        return when {
            lower.contains("petrol") || lower.contains("fuel") || lower.contains("bunk") -> "fuel"
            lower.contains("hospital") -> "hospital"
            lower.contains("pharmacy") || lower.contains("medical") || lower.contains("chemist") -> "pharmacy"
            lower.contains("restaurant") || lower.contains("food") || lower.contains("hotel") -> "restaurant"
            lower.contains("atm") -> "atm"
            lower.contains("railway") || lower.contains("train station") -> "railway"
            else -> "fuel"
        }
    }

    private fun extractDestination(raw: String): String? {
        val cleaned = raw
            .replace(Regex("(?i)^(jarvis[,\\s]+)"), "")
            .replace(Regex("(?i)\\b(what'?s|what is|tell me|cheppu|please|can you|could you)\\b"), " ")
            .replace(Regex("(?i)\\b(road distance|straight line distance|straight-line distance|distance|how far|entha dooram|dooram|from my location|from current location|naa location nunchi|my location to|to|ki|varaku|nunchi)\\b"), " ")
            .replace(Regex("(?i)\\b(in km|km|minutes?|mins?)\\b"), " ")
            .replace(Regex("[?!.]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        if (cleaned.isBlank()) return null
        // If the remainder is too generic, avoid guessing.
        if (cleaned.equals("me", true) || cleaned.equals("my location", true)) return null
        return cleaned.take(80)
    }

    private fun extractReminderDestination(raw: String): String? {
        val cleaned = raw
            .replace(Regex("(?i)^(jarvis[,\\s]+)"), "")
            .replace(Regex("(?i)\\b(remind me|remind cheyyi|reminder|when i am near|when i'm near|near|daggariki|vachinappudu|reach|at)\\b"), " ")
            .replace(Regex("[?!.]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
        return cleaned.takeIf { it.isNotBlank() }?.take(80)
    }

    suspend fun searchNearbyPublic(context: Context, rawQuery: String): String = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val prefs = LocationPrefs(app)
        val manager = SmartLocationManager(app)
        if (!prefs.smartLocationEnabled) return@withContext "Smart Location is off."
        if (!PermissionHelper.hasLocationPermission(app)) return@withContext "Location permission not granted."
        val loc = manager.getCurrentLocation().getOrElse { return@withContext friendlyError(it) }
        val lower = rawQuery.lowercase(Locale.ROOT)
        val category = detectNearbyCategory(lower)
        val query = when (category) {
            "fuel" -> "petrol bunk"
            "hospital" -> "hospital"
            "pharmacy" -> "pharmacy"
            "restaurant" -> "restaurant"
            "atm" -> "ATM"
            "railway" -> "railway station"
            else -> "place"
        }
        val places = searchNearbyOverpass(loc, category).getOrElse {
            return@withContext "I couldn't fetch nearby ${query}s right now (${it.message ?: "service unavailable"})."
        }
        if (places.isEmpty()) return@withContext "No nearby ${query}s found."
        val lines = places.take(8).mapIndexed { idx, p ->
            val dist = "%.1f km".format(SmartLocationManager.haversineKm(loc, GeoPoint(p.lat, p.lon)))
            val addr = p.address?.takeIf { it.isNotBlank() }?.let { " — $it" } ?: ""
            "${idx + 1}. ${p.name} ($dist)$addr"
        }
        "Nearby ${query}s (OpenStreetMap data used for this request; coordinates sent to search service):\n" + lines.joinToString("\n")
    }

    private fun friendlyError(e: Throwable): String {
        val msg = e.message ?: "unknown error"
        return when {
            msg.contains("permission", true) -> "Location permission is required. Please grant it in Smart Location settings."
            msg.contains("off", true) -> "Smart Location is off. Enable it in Smart Location settings."
            else -> "I couldn't get location right now ($msg)."
        }
    }

    private data class NearbyPlace(val name: String, val lat: Double, val lon: Double, val address: String?)

    private fun searchNearbyOverpass(current: GeoPoint, category: String): Result<List<NearbyPlace>> {
        // External service used only for explicit nearby-search request. Coordinates are sent in query.
        val (key, value) = when (category) {
            "fuel" -> "amenity" to "fuel"
            "hospital" -> "amenity" to "hospital"
            "pharmacy" -> "amenity" to "pharmacy"
            "restaurant" -> "amenity" to "restaurant"
            "atm" -> "amenity" to "atm"
            "railway" -> "railway" to "station"
            else -> "amenity" to "fuel"
        }
        val radius = 5000
        val query = """
            [out:json][timeout:10];
            (
              node["$key"="$value"](around:$radius,${current.latitude},${current.longitude});
              way["$key"="$value"](around:$radius,${current.latitude},${current.longitude});
              relation["$key"="$value"](around:$radius,${current.latitude},${current.longitude});
            );
            out center 10;
        """.trimIndent()
        return try {
            val url = "https://overpass-api.de/api/interpreter?data=" + URLEncoder.encode(query, "UTF-8")
            val req = Request.Builder().url(url).get().header("User-Agent", "JarvisAssistant/1.0").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return Result.failure(IllegalStateException("HTTP ${resp.code}"))
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val elements = json.optJSONArray("elements") ?: return Result.success(emptyList())
                val out = mutableListOf<NearbyPlace>()
                for (i in 0 until elements.length()) {
                    val el = elements.optJSONObject(i) ?: continue
                    val tags = el.optJSONObject("tags")
                    val name = tags?.optString("name")?.takeIf { it.isNotBlank() } ?: continue
                    val lat = when {
                        el.has("lat") -> el.optDouble("lat")
                        el.optJSONObject("center") != null -> el.optJSONObject("center")!!.optDouble("lat")
                        else -> Double.NaN
                    }
                    val lon = when {
                        el.has("lon") -> el.optDouble("lon")
                        el.optJSONObject("center") != null -> el.optJSONObject("center")!!.optDouble("lon")
                        else -> Double.NaN
                    }
                    if (!lat.isFinite() || !lon.isFinite()) continue
                    val address = listOfNotNull(
                        tags?.optString("addr:street")?.takeIf { it.isNotBlank() },
                        tags?.optString("addr:city")?.takeIf { it.isNotBlank() }
                    ).joinToString(", ").ifBlank { null }
                    out.add(NearbyPlace(name = name, lat = lat, lon = lon, address = address))
                }
                // sort by distance
                val sorted = out.sortedBy { SmartLocationManager.haversineKm(current, GeoPoint(it.lat, it.lon)) }
                Result.success(sorted)
            }
        } catch (_: Exception) {
            Result.failure(IllegalStateException("nearby search unavailable"))
        }
    }
}
