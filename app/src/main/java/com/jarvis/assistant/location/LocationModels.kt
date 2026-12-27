package com.jarvis.assistant.location

data class GeoPoint(
    val latitude: Double,
    val longitude: Double
)

data class PlaceResolution(
    val label: String,
    val point: GeoPoint
)

data class DistanceResult(
    val fromLabel: String,
    val toLabel: String,
    val straightLineKm: Double,
    val roadDistanceKm: Double? = null,
    val travelTimeMinutes: Int? = null,
    val provider: String = "local",
    val warning: String? = null
) {
    fun formatSummary(): String {
        val parts = mutableListOf<String>()
        parts.add("Straight-line: %.1f km".format(straightLineKm))
        if (roadDistanceKm != null) {
            val mins = travelTimeMinutes
            parts.add(
                if (mins != null) "Road: %.1f km (~%d min)".format(roadDistanceKm, mins)
                else "Road: %.1f km".format(roadDistanceKm)
            )
        }
        warning?.takeIf { it.isNotBlank() }?.let { parts.add(it) }
        return parts.joinToString(" | ")
    }
}

data class LocationTask(
    val id: String,
    val type: String, // PLACE_REMINDER / DISTANCE_WATCH / GEOFENCE
    val label: String,
    val destinationLabel: String? = null,
    val destinationLat: Double? = null,
    val destinationLon: Double? = null,
    val radiusMeters: Int? = null,
    val enabled: Boolean = true,
    val createdAtMs: Long = System.currentTimeMillis(),
    val lastStatus: String = "Pending",
    val lastNotifiedAtMs: Long = 0L
)

data class LocationStatusSnapshot(
    val smartEnabled: Boolean,
    val backgroundTasksEnabled: Boolean,
    val batteryFriendly: Boolean,
    val permissionState: String,
    val lastCheckAtMs: Long,
    val lastCheckStatus: String,
    val activeTasks: List<LocationTask>
)
