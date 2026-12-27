package com.jarvis.assistant.location

object SmartLocationEvaluator {
    data class Evaluation(
        val task: LocationTask,
        val shouldNotify: Boolean,
        val distanceMeters: Double?
    )

    fun evaluate(task: LocationTask, current: GeoPoint, nowMs: Long, cooldownMs: Long = 6L * 60L * 60L * 1000L): Evaluation {
        if (!task.enabled || task.type != "PLACE_REMINDER") return Evaluation(task, false, null)
        val lat = task.destinationLat ?: return Evaluation(task, false, null)
        val lon = task.destinationLon ?: return Evaluation(task, false, null)
        val radius = (task.radiusMeters ?: 200).coerceIn(50, 5000)
        val distanceMeters = SmartLocationManager.haversineKm(current, GeoPoint(lat, lon)) * 1000.0
        val recentlyNotified = task.lastNotifiedAtMs > 0L && (nowMs - task.lastNotifiedAtMs) < cooldownMs
        val inside = distanceMeters <= radius
        val shouldNotify = inside && !recentlyNotified
        val updated = when {
            shouldNotify -> task.copy(lastStatus = "Triggered near destination", lastNotifiedAtMs = nowMs)
            inside -> task.copy(lastStatus = "Near destination (already notified)")
            else -> task.copy(lastStatus = "Checked (${distanceMeters.toInt()} m away)")
        }
        return Evaluation(updated, shouldNotify, distanceMeters)
    }
}
