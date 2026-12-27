package com.jarvis.assistant.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartLocationMathTest {

    @Test
    fun haversineZeroDistance() {
        val a = GeoPoint(28.6139, 77.2090)
        assertEquals(0.0, SmartLocationManager.haversineKm(a, a), 0.0001)
    }

    @Test
    fun haversineDelhiToMumbaiIsReasonable() {
        val delhi = GeoPoint(28.6139, 77.2090)
        val mumbai = GeoPoint(19.0760, 72.8777)
        val km = SmartLocationManager.haversineKm(delhi, mumbai)
        // Straight-line distance is roughly ~1150 km.
        assertTrue("expected ~1150km but was $km", km in 1100.0..1200.0)
    }

    @Test
    fun distanceResultFormatsRoadAndStraightLine() {
        val r = DistanceResult(
            fromLabel = "Current location",
            toLabel = "Mumbai",
            straightLineKm = 1150.2,
            roadDistanceKm = 1400.5,
            travelTimeMinutes = 1320,
            provider = "osrm"
        )
        val text = r.formatSummary()
        assertTrue(text.contains("Straight-line: 1150.2 km"))
        assertTrue(text.contains("Road: 1400.5 km"))
        assertTrue(text.contains("1320 min"))
    }
}
