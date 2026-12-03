package com.netz.notifix

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.util.Log
import androidx.core.content.edit

object SettingProtection {
    const val SETTING_KEY = "MILLET_NO_RESTRICT_APP"
    const val GOOGLE_PLAY_SERVICES_PACKAGE = "com.google.android.gms"
    const val PREFERENCES = "setting_protection"
    const val MONITORING_ENABLED = "monitoring_enabled"
    const val HAS_PROTECTED_VALUE = "has_protected_value"
    const val PROTECTED_VALUE = "protected_value"
    const val ERROR_MESSAGE = "error_message"
    const val OVERWRITE_COUNT = "overwrite_count"
    const val LAST_OVERWRITE_AT = "last_overwrite_at"

    sealed interface DirectWriteResult {
        data object Success : DirectWriteResult
        data class Failed(
            val reason: String?,
            val blockedBySystemRestriction: Boolean,
        ) : DirectWriteResult
    }

    fun canWriteSystemSettings(context: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            Settings.System.canWrite(context)
        } else {
            context.checkCallingOrSelfPermission(Manifest.permission.WRITE_SETTINGS) ==
                PackageManager.PERMISSION_GRANTED
        }

    fun tryPutSystemSettingDirect(
        context: Context,
        key: String,
        value: String?,
    ): DirectWriteResult {
        if (!canWriteSystemSettings(context)) {
            return DirectWriteResult.Failed(
                reason = "Modify system settings access is not granted.",
                blockedBySystemRestriction = false,
            )
        }
        return try {
            if (Settings.System.putString(context.contentResolver, key, value)) {
                DirectWriteResult.Success
            } else {
                DirectWriteResult.Failed(
                    reason = "Android returned false while updating $key.",
                    blockedBySystemRestriction = false,
                )
            }
        } catch (e: IllegalArgumentException) {
            DirectWriteResult.Failed(
                reason = e.message,
                blockedBySystemRestriction = true,
            )
        } catch (e: SecurityException) {
            DirectWriteResult.Failed(
                reason = e.message,
                blockedBySystemRestriction = true,
            )
        } catch (e: RuntimeException) {
            DirectWriteResult.Failed(
                reason = e.message,
                blockedBySystemRestriction = false,
            )
        }
    }

    fun parsePackageList(value: String?): List<String> =
        value.orEmpty()
            .split(',')
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()

    internal data class ReconcileResult(
        val uninstalledPackages: List<String>,
        val updatedProtectedValue: String?,
        val needsSystemRestore: Boolean,
    )

    internal fun reconcileProtectedValue(
        protectedValue: String?,
        currentSystemValue: String?,
        isInstalled: (String) -> Boolean,
    ): ReconcileResult {
        val protectedPackages = parsePackageList(protectedValue)
        val currentPackages = parsePackageList(currentSystemValue)

        val installedProtected = mutableListOf<String>()
        val uninstalled = linkedSetOf<String>()

        for (pkg in protectedPackages) {
            if (isInstalled(pkg)) {
                installedProtected += pkg
            } else {
                uninstalled += pkg
            }
        }
        for (pkg in currentPackages) {
            if (!isInstalled(pkg)) {
                uninstalled += pkg
            }
        }

        val cleanedProtectedValue = if (protectedValue == null) {
            null
        } else {
            installedProtected.joinToString(", ")
        }

        val currentInstalledPackages = currentPackages.filter(isInstalled)
        val systemMatchesCleaned =
            (currentPackages.size == currentInstalledPackages.size) &&
                (currentInstalledPackages.toSet() == installedProtected.toSet())

        val updatedProtectedValue = if (systemMatchesCleaned) {
            currentSystemValue
        } else {
            cleanedProtectedValue
        }

        return ReconcileResult(
            uninstalledPackages = uninstalled.toList(),
            updatedProtectedValue = updatedProtectedValue,
            needsSystemRestore = !systemMatchesCleaned,
        )
    }
}

class SettingsMonitorService : Service() {
    private val preferences by lazy {
        getSharedPreferences(SettingProtection.PREFERENCES, MODE_PRIVATE)
    }
    private var observerRegistered = false
    private var restoreInFlight = false
    private var destroyed = false

    private val settingObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            restoreIfChanged()
        }
    }
    private val settingWatchdogHandler = Handler(Looper.getMainLooper())
    private val settingWatchdog = object : Runnable {
        override fun run() {
            if (destroyed || !preferences.getBoolean(SettingProtection.MONITORING_ENABLED, false)) {
                return
            }
            restoreIfChanged()
            settingWatchdogHandler.postDelayed(this, SETTING_WATCHDOG_INTERVAL_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        createNotificationChannels()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            preferences.edit { putBoolean(SettingProtection.MONITORING_ENABLED, false) }
            stopGmsWatchdogIfAvailable()
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        startForeground(NOTIFICATION_ID, buildNotification("Restoring changes automatically, tap to disable this persistent notification."))

        if (intent?.action == ACTION_START) {
            if (
                !SettingProtection.canWriteSystemSettings(this) &&
                !ShizukuOptimizer.hasPermission()
            ) {
                stopWithFailure("System settings access or Shizuku permission is no longer available")
                return START_NOT_STICKY
            }
            val currentValue = Settings.System.getString(
                contentResolver,
                SettingProtection.SETTING_KEY,
            )
            preferences.edit {
                putBoolean(SettingProtection.HAS_PROTECTED_VALUE, true)
                putString(SettingProtection.PROTECTED_VALUE, currentValue)
                putBoolean(SettingProtection.MONITORING_ENABLED, true)
                remove(SettingProtection.ERROR_MESSAGE)
            }
        } else if (
            !preferences.getBoolean(SettingProtection.MONITORING_ENABLED, false) ||
            !preferences.getBoolean(SettingProtection.HAS_PROTECTED_VALUE, false)
        ) {
            preferences.edit { putBoolean(SettingProtection.MONITORING_ENABLED, false) }
            stopGmsWatchdogIfAvailable()
            stopForegroundCompat()
            stopSelf(startId)
            return START_NOT_STICKY
        }

        if (!observerRegistered) {
            contentResolver.registerContentObserver(
                Settings.System.getUriFor(SettingProtection.SETTING_KEY),
                false,
                settingObserver,
            )
            observerRegistered = true
        }
        val protectedValue = preferences.getString(SettingProtection.PROTECTED_VALUE, null)
        val protectedWithGms = ShizukuOptimizer.withGmsNoRestrict(protectedValue)
        if (protectedValue != protectedWithGms) {
            preferences.edit {
                putString(SettingProtection.PROTECTED_VALUE, protectedWithGms)
            }
        }
        if (ShizukuOptimizer.hasPermission()) {
            ShizukuOptimizer.startGmsWatchdog(this) { result ->
                result.onFailure { error ->
                    Log.e(TAG, "Could not start GMS No restrictions watchdog", error)
                }
            }
        }
        restoreIfChanged()
        settingWatchdogHandler.removeCallbacks(settingWatchdog)
        settingWatchdogHandler.postDelayed(settingWatchdog, SETTING_WATCHDOG_INTERVAL_MS)
        return START_STICKY
    }

    private fun restoreIfChanged() {
        if (destroyed || restoreInFlight) return
        if (!preferences.getBoolean(SettingProtection.HAS_PROTECTED_VALUE, false)) return

        val protectedValue = preferences.getString(SettingProtection.PROTECTED_VALUE, null)
        val currentSystemValue = Settings.System.getString(
            contentResolver,
            SettingProtection.SETTING_KEY,
        )
        if (currentSystemValue == protectedValue) {
            return
        }

        val reconcile = SettingProtection.reconcileProtectedValue(
            protectedValue = protectedValue,
            currentSystemValue = currentSystemValue,
            isInstalled = ::isPackageInstalled,
        )
        for (uninstalledPackage in reconcile.uninstalledPackages) {
            Log.i(
                TAG,
                "Uninstalled app in ${SettingProtection.SETTING_KEY}, removing: $uninstalledPackage",
            )
        }
        if (reconcile.updatedProtectedValue != protectedValue) {
            preferences.edit {
                putString(SettingProtection.PROTECTED_VALUE, reconcile.updatedProtectedValue)
            }
        }
        if (!reconcile.needsSystemRestore) {
            return
        }
        recordOverwrite()

        when (
            val directResult = SettingProtection.tryPutSystemSettingDirect(
                this,
                SettingProtection.SETTING_KEY,
                reconcile.updatedProtectedValue,
            )
        ) {
            SettingProtection.DirectWriteResult.Success -> notifyRestored()
            is SettingProtection.DirectWriteResult.Failed -> {
                if (ShizukuOptimizer.hasPermission()) {
                    restoreViaShizuku(reconcile.updatedProtectedValue)
                } else {
                    val message = if (directResult.blockedBySystemRestriction) {
                        "Android rejected direct writes to MILLET_NO_RESTRICT_APP: " +
                            (directResult.reason ?: "the setting is protected by the system.")
                    } else {
                        "Android blocked restoring MILLET_NO_RESTRICT_APP. Review NotiFix's " +
                            "system settings access, confirm any system prompts, then restart protection."
                    }
                    stopWithFailure(message)
                }
            }
        }
    }

    private fun recordOverwrite() {
        val overwriteCount = preferences.getLong(SettingProtection.OVERWRITE_COUNT, 0L)
        preferences.edit {
            putLong(SettingProtection.OVERWRITE_COUNT, overwriteCount + 1)
            putLong(SettingProtection.LAST_OVERWRITE_AT, System.currentTimeMillis())
        }
    }

    private fun restoreViaShizuku(valueToRestore: String?) {
        restoreInFlight = true
        ShizukuOptimizer.putSystemSetting(
            context = this,
            key = SettingProtection.SETTING_KEY,
            value = valueToRestore,
        ) { result ->
            restoreInFlight = false
            if (destroyed || !preferences.getBoolean(SettingProtection.MONITORING_ENABLED, false)) {
                return@putSystemSetting
            }
            result.onSuccess {
                notifyRestored()
            }.onFailure { error ->
                stopWithFailure(
                    "Direct and Shizuku restores of MILLET_NO_RESTRICT_APP failed: " +
                        (error.message ?: "unknown error"),
                )
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun notifyRestored() {
        notificationManager().notify(
            CHANGE_NOTIFICATION_ID,
            buildNotification(
                message = "A change was detected and the protected value was restored.",
                ongoing = false,
                title = "Protection restored",
                channelId = CHANGE_CHANNEL_ID,
                category = Notification.CATEGORY_STATUS,
                priority = Notification.PRIORITY_DEFAULT,
            ),
        )
    }

    @Suppress("DEPRECATION")
    private fun isPackageInstalled(packageName: String): Boolean = try {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            packageManager.getPackageInfo(packageName, 0)
        }
        true
    } catch (_: PackageManager.NameNotFoundException) {
        false
    }

    private fun stopWithFailure(message: String) {
        preferences.edit {
            putBoolean(SettingProtection.MONITORING_ENABLED, false)
            putString(SettingProtection.ERROR_MESSAGE, message)
        }
        stopGmsWatchdogIfAvailable()
        stopForegroundCompat()
        notificationManager().notify(NOTIFICATION_ID, buildNotification(message, ongoing = false))
        stopSelf()
    }

    @Suppress("DEPRECATION")
    private fun buildNotification(
        message: String,
        ongoing: Boolean = true,
        title: String = "NotiFix",
        channelId: String = CHANNEL_ID,
        category: String = Notification.CATEGORY_SERVICE,
        priority: Int = Notification.PRIORITY_LOW,
    ): Notification {
        val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Notification.Builder(this, channelId)
        } else {
            Notification.Builder(this)
        }
        val contentIntent = PendingIntent.getActivity(
            this,
            if (ongoing) 1 else 0,
            if (ongoing) notificationSettingsIntent(channelId) else Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                    PendingIntent.FLAG_IMMUTABLE
                } else {
                    0
                },
        )
        return builder
            .setSmallIcon(android.R.drawable.ic_lock_lock)
            .setContentTitle(title)
            .setContentText(message)
            .setContentIntent(contentIntent)
            .setCategory(category)
            .setPriority(priority)
            .setOngoing(ongoing)
            .setOnlyAlertOnce(ongoing)
            .setAutoCancel(!ongoing)
            .build()
    }

    private fun notificationSettingsIntent(channelId: String): Intent =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                .putExtra(Settings.EXTRA_CHANNEL_ID, channelId)
        } else {
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS)
                .setData(Uri.fromParts("package", packageName, null))
        }

    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val protectionChannel = NotificationChannel(
                CHANNEL_ID,
                "Setting protection",
                NotificationManager.IMPORTANCE_LOW,
            )
            val changesChannel = NotificationChannel(
                CHANGE_CHANNEL_ID,
                "Setting changes",
                NotificationManager.IMPORTANCE_DEFAULT,
            ).apply {
                description = "Alerts when HyperOS overwrites the protection."
            }
            notificationManager().createNotificationChannels(listOf(protectionChannel, changesChannel))
        }
    }

    private fun notificationManager(): NotificationManager =
        getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun stopGmsWatchdogIfAvailable() {
        if (!ShizukuOptimizer.hasPermission()) return
        ShizukuOptimizer.stopGmsWatchdog(this) { result ->
            result.onFailure { error ->
                Log.e(TAG, "Could not stop GMS No restrictions watchdog", error)
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            stopForeground(true)
        }
    }

    override fun onDestroy() {
        destroyed = true
        settingWatchdogHandler.removeCallbacks(settingWatchdog)
        if (observerRegistered) {
            contentResolver.unregisterContentObserver(settingObserver)
            observerRegistered = false
        }
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val ACTION_START = "com.netz.notifix.action.START_MONITORING"
        const val ACTION_RESTORE = "com.netz.notifix.action.RESTORE_MONITORING"
        const val ACTION_STOP = "com.netz.notifix.action.STOP_MONITORING"

        private const val TAG = "SettingsMonitorService"
        private const val CHANNEL_ID = "setting_protection"
        private const val CHANGE_CHANNEL_ID = "setting_changes"
        private const val NOTIFICATION_ID = 1001
        private const val CHANGE_NOTIFICATION_ID = 1002
        private const val SETTING_WATCHDOG_INTERVAL_MS = 5_000L
    }
}
