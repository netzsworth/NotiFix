package com.netz.notifix

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShizukuOptimizerTest {
    @Test
    fun buildRestoreCommand_usesInstallExistingForUninstalledAndEnableForDisabled() {
        assertEquals(
            "cmd package install-existing --user 0 com.example.system",
            ShizukuOptimizer.buildRestoreCommand("com.example.system", isInstalled = false),
        )
        assertEquals(
            "cmd package enable --user 0 com.example.disabled",
            ShizukuOptimizer.buildRestoreCommand("com.example.disabled", isInstalled = true),
        )
        assertNull(ShizukuOptimizer.buildRestoreCommand("com.example;id", isInstalled = false))
    }

    @Test
    fun buildCommands_includesRequiredGmsGsfAndAllowlistCommandsWithoutDuplicates() {
        val commands = ShizukuOptimizer.buildCommands(
            listOf("com.google.android.gms", "com.example.chat", "com.example.mail"),
        )

        assertEquals(
            listOf(
                "cmd appops set com.google.android.gms WAKE_LOCK allow",
                "cmd appops set com.google.android.gms RUN_ANY_IN_BACKGROUND allow",
                "cmd appops set com.google.android.gsf RUN_ANY_IN_BACKGROUND allow",
                "dumpsys deviceidle whitelist +com.google.android.gms",
                "dumpsys deviceidle whitelist +com.google.android.gsf",
                "cmd appops set com.example.chat WAKE_LOCK allow",
                "cmd appops set com.example.chat RUN_ANY_IN_BACKGROUND allow",
                "dumpsys deviceidle whitelist +com.example.chat",
                "cmd appops set com.example.mail WAKE_LOCK allow",
                "cmd appops set com.example.mail RUN_ANY_IN_BACKGROUND allow",
                "dumpsys deviceidle whitelist +com.example.mail",
            ),
            commands,
        )
    }

    @Test
    fun buildCommands_withNoAppPackagesOnlyTweaksGmsCorePackages() {
        assertEquals(
            listOf(
                "cmd appops set com.google.android.gms WAKE_LOCK allow",
                "cmd appops set com.google.android.gms RUN_ANY_IN_BACKGROUND allow",
                "cmd appops set com.google.android.gsf RUN_ANY_IN_BACKGROUND allow",
                "dumpsys deviceidle whitelist +com.google.android.gms",
                "dumpsys deviceidle whitelist +com.google.android.gsf",
            ),
            ShizukuOptimizer.buildCommands(emptyList()),
        )
    }

    @Test
    fun gmsCorePackages_excludesPersistentProcessNameThatIsNotAnInstalledPackage() {
        assertFalse("com.google.android.gms.persistent" in ShizukuOptimizer.GMS_CORE_PACKAGES)
    }

    @Test
    fun withGmsNoRestrict_preservesExistingPackagesAndAddsGmsOnlyOnce() {
        assertEquals(
            "com.android.vending, com.example.chat, com.google.android.gms",
            ShizukuOptimizer.withGmsNoRestrict("com.android.vending, com.example.chat"),
        )
        assertEquals(
            "com.google.android.gms, com.example.chat",
            ShizukuOptimizer.withGmsNoRestrict(
                "com.google.android.gms, com.example.chat, com.google.android.gms",
            ),
        )
        assertEquals(
            "com.google.android.gms",
            ShizukuOptimizer.withGmsNoRestrict(null),
        )
    }

    @Test
    fun parseManagedAppOpsOutput_readsManagedModesFromPackageOutput() {
        val modes = ShizukuOptimizer.parseManagedAppOpsOutput(
            """
                WAKE_LOCK: allow; time=+1m
                RUN_ANY_IN_BACKGROUND: ignore
                CAMERA: allow
            """.trimIndent(),
        )

        assertEquals(
            mapOf("WAKE_LOCK" to "allow", "RUN_ANY_IN_BACKGROUND" to "ignore"),
            modes,
        )
    }

    @Test
    fun parseDeviceidleWhitelist_acceptsSystemAndUserRows() {
        val packages = ShizukuOptimizer.parseDeviceidleWhitelist(
            """
                Whitelist user apps:
                system,com.example.system,1000
                user,com.example.user,10123
                user-excidle,com.example.excidle,10124
            """.trimIndent(),
        )

        assertEquals(
            setOf("com.example.system", "com.example.user", "com.example.excidle"),
            packages,
        )
    }

    @Test
    fun parseShellOutput_parsesSuccessAndFailures() {
        val ok = ShizukuOptimizer.parseShellOutput("6/6", 6)
        assertEquals(6, ok.succeededCount)
        assertEquals(6, ok.totalCount)
        assertNull(ok.failureDetails)
        assertTrue(ok.isFullSuccess)

        val partial = ShizukuOptimizer.parseShellOutput("5/6\ndumpsys deviceidle whitelist +x -> exit 1", 6)
        assertEquals(5, partial.succeededCount)
        assertEquals(6, partial.totalCount)
        assertEquals("dumpsys deviceidle whitelist +x -> exit 1", partial.failureDetails)
    }

}
