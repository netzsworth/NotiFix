package com.netz.notifix

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.core.content.edit

class SettingsMonitorBootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent?) {
        if (intent?.action != Intent.ACTION_BOOT_COMPLETED) return

        val preferences = context.getSharedPreferences(
            SettingProtection.PREFERENCES,
            Context.MODE_PRIVATE,
        )
        if (
            !preferences.getBoolean(SettingProtection.MONITORING_ENABLED, false) ||
            !preferences.getBoolean(SettingProtection.HAS_PROTECTED_VALUE, false)
        ) {
            return
        }

        val error = when {
            !SettingProtection.canWriteSystemSettings(context) &&
                !ShizukuOptimizer.hasPermission() ->
                "System settings access is required to resume protection after restart."
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) &&
                (context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
                    PackageManager.PERMISSION_GRANTED) ->
                "Allow notifications to resume visible protection after restart."
            else -> null
        }
        if (error != null) {
            preferences.edit {
                putBoolean(SettingProtection.MONITORING_ENABLED, false)
                putString(SettingProtection.ERROR_MESSAGE, error)
            }
            return
        }

        val serviceIntent = Intent(context, SettingsMonitorService::class.java)
            .setAction(SettingsMonitorService.ACTION_RESTORE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            context.startForegroundService(serviceIntent)
        } else {
            context.startService(serviceIntent)
        }
    }
}
