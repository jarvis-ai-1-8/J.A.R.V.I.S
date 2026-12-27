package com.jarvis.assistant.location

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartLocationEvaluatorTest {

    @Test
    fun triggersWhenInsideRadiusAndNotNotifiedRecently() {
        val task = LocationTask(
            id = "r1",
            type = "PLACE_REMINDER",
            label = "Near station",
            destinationLabel = "Station",
            destinationLat = 28.6139,
            destinationLon = 77.2090,
            radiusMeters = 500,
            enabled = true,
            lastNotifiedAtMs = 0L
        )
        val eval = SmartLocationEvaluator.evaluate(task, GeoPoint(28.6140, 77.2091), nowMs = 1_000_000L)
        assertTrue(eval.shouldNotify)
        assertEquals("Triggered near destination", eval.task.lastStatus)
        assertTrue(eval.task.lastNotifiedAtMs == 1_000_000L)
    }

    @Test
    fun doesNotTriggerWhenOutsideRadius() {
        val task = LocationTask(
            id = "r2",
            type = "PLACE_REMINDER",
            label = "Near station",
            destinationLat = 28.6139,
            destinationLon = 77.2090,
            radiusMeters = 100,
            enabled = true
        )
        val eval = SmartLocationEvaluator.evaluate(task, GeoPoint(28.7000, 77.3000), nowMs = 1_000_000L)
        assertFalse(eval.shouldNotify)
        assertTrue(eval.task.lastStatus.startsWith("Checked ("))
    }

    @Test
    fun doesNotDuplicateNotificationDuringCooldown() {
        val task = LocationTask(
            id = "r3",
            type = "PLACE_REMINDER",
            label = "Near station",
            destinationLat = 28.6139,
            destinationLon = 77.2090,
            radiusMeters = 500,
            enabled = true,
            lastNotifiedAtMs = 1_000_000L
        )
        val eval = SmartLocationEvaluator.evaluate(task, GeoPoint(28.6140, 77.2091), nowMs = 1_000_000L + 60_000L)
        assertFalse(eval.shouldNotify)
        assertEquals("Near destination (already notified)", eval.task.lastStatus)
    }

    @Test
    fun disabledTaskDoesNotTrigger() {
        val task = LocationTask(
            id = "r4",
            type = "PLACE_REMINDER",
            label = "Near station",
            destinationLat = 28.6139,
            destinationLon = 77.2090,
            radiusMeters = 500,
            enabled = false
        )
        val eval = SmartLocationEvaluator.evaluate(task, GeoPoint(28.6140, 77.2091), nowMs = 1_000_000L)
        assertFalse(eval.shouldNotify)
        assertEquals(task, eval.task)
    }
}
