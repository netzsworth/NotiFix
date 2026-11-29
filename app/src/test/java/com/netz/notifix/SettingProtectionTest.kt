package com.netz.notifix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingProtectionTest {
    @Test
    fun reconcile_removesUninstalledAppWithoutRestoringWhenSystemAlreadyRefreshed() {
        val installed = setOf("com.google.android.gms", "com.example.keep")

        val result = SettingProtection.reconcileProtectedValue(
            protectedValue = "com.google.android.gms, com.example.removed, com.example.keep",
            currentSystemValue = "com.google.android.gms, com.example.keep",
            isInstalled = { it in installed },
        )

        assertEquals(listOf("com.example.removed"), result.uninstalledPackages)
        assertEquals("com.google.android.gms, com.example.keep", result.updatedProtectedValue)
        assertFalse(result.needsSystemRestore)
    }

    @Test
    fun reconcile_removesUninstalledAppAndRestoresRemainingInstalledApps() {
        val installed = setOf("com.google.android.gms", "com.example.keep")

        val result = SettingProtection.reconcileProtectedValue(
            protectedValue = "com.google.android.gms, com.example.removed, com.example.keep",
            currentSystemValue = "com.google.android.gms",
            isInstalled = { it in installed },
        )

        assertEquals(listOf("com.example.removed"), result.uninstalledPackages)
        assertEquals("com.google.android.gms, com.example.keep", result.updatedProtectedValue)
        assertTrue(result.needsSystemRestore)
    }

    @Test
    fun reconcile_logsAndRemovesUninstalledAppStillPresentInSystemValue() {
        val installed = setOf("com.google.android.gms", "com.example.keep")

        val result = SettingProtection.reconcileProtectedValue(
            protectedValue = "com.google.android.gms, com.example.keep",
            currentSystemValue = "com.google.android.gms, com.example.keep, com.example.ghost",
            isInstalled = { it in installed },
        )

        assertEquals(listOf("com.example.ghost"), result.uninstalledPackages)
        assertEquals("com.google.android.gms, com.example.keep", result.updatedProtectedValue)
        assertTrue(result.needsSystemRestore)
    }
}
