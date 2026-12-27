package com.jarvis.assistant.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Looper
import android.util.Log
import androidx.core.content.ContextCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import androidx.core.location.LocationRequestCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * On-demand, battery-friendly location utilities.
 * - No continuous GPS polling.
 * - No coordinates/addresses logged.
 * - External routing is used only for explicit road-distance requests.
 */
class SmartLocationManager(private val context: Context) {
    private val appContext = context.applicationContext
    private val prefs = LocationPrefs(appContext)
    private val http = OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    fun prefs(): LocationPrefs = prefs

    fun hasForegroundLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasBackgroundLocationPermission(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
        } else {
            hasForegroundLocationPermission()
        }
    }

    fun permissionStatusText(): String {
        val fg = hasForegroundLocationPermission()
        val bg = hasBackgroundLocationPermission()
        return when {
            fg && bg -> "Foreground + background location granted"
            fg -> "Foreground location granted (background not granted)"
            else -> "Location permission not granted"
        }
    }

    @SuppressLint("MissingPermission")
    suspend fun getCurrentLocation(): Result<GeoPoint> = withContext(Dispatchers.IO) {
        if (!prefs.smartLocationEnabled) {
            return@withContext Result.failure(IllegalStateException("Smart Location is off. Enable it in Settings."))
        }
        if (!hasForegroundLocationPermission()) {
            return@withContext Result.failure(SecurityException("Location permission not granted."))
        }
        val lm = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@withContext Result.failure(IllegalStateException("Location service unavailable."))

        val bestLast = bestLastKnown(lm)
        val freshThreshold = System.currentTimeMillis() - 15 * 60 * 1000
        val chosen = if (bestLast != null && bestLast.time >= freshThreshold) {
            bestLast
        } else {
            requestSingleUpdate(lm) ?: bestLast
        }
        if (chosen == null) {
            prefs.lastCheckAtMs = System.currentTimeMillis()
            prefs.lastCheckStatus = "Location unavailable"
            return@withContext Result.failure(IllegalStateException("Current location unavailable. Check GPS/location settings."))
        }
        prefs.lastCheckAtMs = System.currentTimeMillis()
        prefs.lastCheckStatus = "Location fetched successfully"
        prefs.markHistoryPresent()
        Result.success(GeoPoint(chosen.latitude, chosen.longitude))
    }

    suspend fun resolvePlace(query: String): Result<PlaceResolution> = withContext(Dispatchers.IO) {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return@withContext Result.failure(IllegalArgumentException("Place name is empty."))
        try {
            val geocoder = Geocoder(appContext, Locale.getDefault())
            @Suppress("DEPRECATION")
            val results = geocoder.getFromLocationName(trimmed, 1)
            val first = results?.firstOrNull() ?: return@withContext Result.failure(IllegalArgumentException("Could not find that place."))
            val label = listOfNotNull(first.featureName, first.locality, first.adminArea, first.countryName)
                .firstOrNull { !it.isNullOrBlank() }
                ?.take(80)
                ?: trimmed
            Result.success(PlaceResolution(label = label, point = GeoPoint(first.latitude, first.longitude)))
        } catch (e: SecurityException) {
            Result.failure(e)
        } catch (_: Exception) {
            Result.failure(IllegalStateException("Place lookup failed. Check network/location services and try again."))
        }
    }

    suspend fun distanceToPlace(placeQuery: String, includeRoadDistance: Boolean): Result<DistanceResult> {
        val current = getCurrentLocation().getOrElse { return Result.failure(it) }
        val place = resolvePlace(placeQuery).getOrElse { return Result.failure(it) }
        val straight = haversineKm(current, place.point)

        var roadKm: Double? = null
        var minutes: Int? = null
        var warning: String? = null
        val provider = if (includeRoadDistance) "osrm" else "local"
        if (includeRoadDistance) {
            val road = fetchRoadDistance(current, place.point)
            road.onSuccess {
                roadKm = it.first
                minutes = it.second
            }.onFailure {
                warning = "Road distance unavailable (${it.message ?: "routing failed"}). Showing straight-line distance."
            }
        }

        prefs.lastCheckStatus = "Distance calculated"
        prefs.markHistoryPresent()
        return Result.success(
            DistanceResult(
                fromLabel = "Current location",
                toLabel = place.label,
                straightLineKm = straight,
                roadDistanceKm = roadKm,
                travelTimeMinutes = minutes,
                provider = provider,
                warning = warning
            )
        )
    }

    suspend fun reverseGeocodeLabel(point: GeoPoint): String = withContext(Dispatchers.IO) {
        try {
            val geocoder = Geocoder(appContext, Locale.getDefault())
            @Suppress("DEPRECATION")
            val list = geocoder.getFromLocation(point.latitude, point.longitude, 1)
            val addr = list?.firstOrNull()
            listOfNotNull(addr?.locality, addr?.adminArea, addr?.countryName)
                .firstOrNull { !it.isNullOrBlank() } ?: "Current location"
        } catch (_: Exception) {
            "Current location"
        }
    }

    private suspend fun fetchRoadDistance(from: GeoPoint, to: GeoPoint): Result<Pair<Double, Int?>> = withContext(Dispatchers.IO) {
        // External routing provider used only for explicit road-distance request.
        // Coordinates are sent to the routing endpoint; caller must only invoke on user request.
        try {
            val url = "https://router.project-osrm.org/route/v1/driving/" +
                "${from.longitude},${from.latitude};${to.longitude},${to.latitude}?overview=false"
            val req = Request.Builder().url(url).get().header("User-Agent", "JarvisAssistant/1.0").build()
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext Result.failure(IllegalStateException("HTTP ${resp.code}"))
                val body = resp.body?.string().orEmpty()
                val json = JSONObject(body)
                val routes = json.optJSONArray("routes") ?: return@withContext Result.failure(IllegalStateException("No route"))
                val route = routes.optJSONObject(0) ?: return@withContext Result.failure(IllegalStateException("No route"))
                val meters = route.optDouble("distance", Double.NaN)
                val seconds = route.optDouble("duration", Double.NaN)
                if (!meters.isFinite() || meters < 0) return@withContext Result.failure(IllegalStateException("Invalid route distance"))
                val km = meters / 1000.0
                val mins = if (seconds.isFinite() && seconds >= 0) max(1.0, seconds / 60.0).toInt() else null
                Result.success(km to mins)
            }
        } catch (_: Exception) {
            Result.failure(IllegalStateException("routing service unreachable"))
        }
    }

    @SuppressLint("MissingPermission")
    private fun bestLastKnown(lm: LocationManager): Location? {
        val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        var best: Location? = null
        for (provider in providers) {
            val loc = try {
                if (lm.isProviderEnabled(provider)) lm.getLastKnownLocation(provider) else null
            } catch (_: Exception) { null }
            if (loc != null && (best == null || loc.time > best.time)) best = loc
        }
        return best
    }

    @SuppressLint("MissingPermission")
    private suspend fun requestSingleUpdate(lm: LocationManager): Location? {
        return withTimeoutOrNull(6_000L) {
            suspendCancellableCoroutine { cont ->
                val listener = object : LocationListenerCompat {
                    override fun onLocationChanged(location: Location) {
                        try { LocationManagerCompat.removeUpdates(lm, this) } catch (_: Exception) {}
                        if (cont.isActive) cont.resume(location)
                    }
                    override fun onProviderDisabled(provider: String) {}
                }
                cont.invokeOnCancellation {
                    try { LocationManagerCompat.removeUpdates(lm, listener) } catch (_: Exception) {}
                }
                try {
                    val provider = when {
                        lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                        lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                        lm.isProviderEnabled(LocationManager.PASSIVE_PROVIDER) -> LocationManager.PASSIVE_PROVIDER
                        else -> null
                    }
                    if (provider == null) {
                        if (cont.isActive) cont.resume(null)
                        return@suspendCancellableCoroutine
                    }
                    val req = LocationRequestCompat.Builder(1000L)
                        .setQuality(LocationRequestCompat.QUALITY_BALANCED_POWER_ACCURACY)
                        .setMaxUpdates(1)
                        .build()
                    LocationManagerCompat.requestLocationUpdates(lm, provider, req, listener, Looper.getMainLooper())
                } catch (_: Exception) {
                    if (cont.isActive) cont.resume(null)
                }
            }
        }
    }

    companion object {
        fun haversineKm(a: GeoPoint, b: GeoPoint): Double {
            val r = 6371.0088 // km
            val dLat = Math.toRadians(b.latitude - a.latitude)
            val dLon = Math.toRadians(b.longitude - a.longitude)
            val lat1 = Math.toRadians(a.latitude)
            val lat2 = Math.toRadians(b.latitude)
            val h = sin(dLat / 2) * sin(dLat / 2) + cos(lat1) * cos(lat2) * sin(dLon / 2) * sin(dLon / 2)
            val c = 2 * atan2(sqrt(h), sqrt(max(0.0, 1 - h)))
            return r * c
        }
    }
}
