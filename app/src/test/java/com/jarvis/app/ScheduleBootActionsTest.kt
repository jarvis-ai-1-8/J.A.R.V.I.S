package com.jarvis.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleBootActionsTest {

    @Test
    fun postUnlockSystemBroadcastsRescheduleSchedules() {
        assertTrue(ScheduleBootActions.shouldReschedule("android.intent.action.BOOT_COMPLETED"))
        assertTrue(ScheduleBootActions.shouldReschedule("android.intent.action.MY_PACKAGE_REPLACED"))
        assertTrue(ScheduleBootActions.shouldReschedule("android.intent.action.TIME_SET"))
        assertTrue(ScheduleBootActions.shouldReschedule(android.content.Intent.ACTION_TIME_CHANGED))
        assertTrue(ScheduleBootActions.shouldReschedule("android.intent.action.TIMEZONE_CHANGED"))
    }

    @Test
    fun lockedBootAndUnknownActionsAreIgnored() {
        assertFalse(ScheduleBootActions.shouldReschedule("android.intent.action.LOCKED_BOOT_COMPLETED"))
        assertFalse(ScheduleBootActions.shouldReschedule("android.intent.action.ACTION_POWER_CONNECTED"))
        assertFalse(ScheduleBootActions.shouldReschedule(null))
        assertFalse(ScheduleBootActions.shouldReschedule(""))
    }
}
