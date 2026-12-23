package com.jarvis.assistant.util

import android.Manifest
import android.os.Build
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PermissionHelperTest {

    @Test
    fun olderAndroidUsesInstallTimeBluetoothPermissions() {
        assertEquals(emptyList<String>(), PermissionHelper.requiredBluetoothRuntimePermissions(Build.VERSION_CODES.R))
        assertEquals(emptyList<String>(), PermissionHelper.requiredBluetoothRuntimePermissions(Build.VERSION_CODES.Q))
    }

    @Test
    fun androidTwelveAndNewerRequestsConnectAndScan() {
        val permissions = PermissionHelper.requiredBluetoothRuntimePermissions(Build.VERSION_CODES.S)
        assertEquals(2, permissions.size)
        assertTrue(permissions.contains(Manifest.permission.BLUETOOTH_CONNECT))
        assertTrue(permissions.contains(Manifest.permission.BLUETOOTH_SCAN))

        val latest = PermissionHelper.requiredBluetoothRuntimePermissions(35)
        assertEquals(permissions, latest)
    }
}
