package com.netz.notifix

import android.content.ComponentName
import android.content.Context
import android.content.ServiceConnection
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.util.Log
import androidx.annotation.Keep
import rikka.shizuku.Shizuku
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledFuture
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.system.exitProcess

@Keep
class ShizukuShellService() : IShizukuShellService.Stub() {
    private val watchdogExecutor = Executors.newSingleThreadScheduledExecutor { runnable ->
        Thread(runnable, "GmsNoRestrictWatchdog").apply { isDaemon = true }
    }
    private val watchdogLock = Any()
    private val settingLock = Any()
    @Volatile
    private var watchdogTask: ScheduledFuture<*>? = null

    @Keep
    constructor(context: Context) : this()

    override fun destroy() {
        watchdogTask?.cancel(true)
        watchdogExecutor.shutdownNow()
        exitProcess(0)
    }

    override fun runCommands(commands: Array<out String>?): String {
        val commandList = commands?.toList().orEmpty()
        var succeeded = 0
        val failures = mutableListOf<String>()

        for (command in commandList) {
            val args = command.trim().split(WHITESPACE_REGEX)
            if (args.isEmpty() || args[0].isEmpty()) continue
            try {
                val process = ProcessBuilder(args)
                    .redirectErrorStream(true)
                    .start()
                val output = process.inputStream.bufferedReader().use { it.readText().trim() }
                val exitCode = process.waitFor()
                if (exitCode == 0) {
                    succeeded++
                } else {
                    val detail = if (output.isNotEmpty()) " ($output)" else ""
                    failures += "$command -> exit $exitCode$detail"
                }
            } catch (e: Exception) {
                failures += "$command -> ${e.message ?: e::class.java.simpleName}"
            }
        }

        return buildString {
            append(succeeded).append('/').append(commandList.size)
            if (failures.isNotEmpty()) {
                append('\n')
                append(failures.joinToString("\n"))
            }
        }
    }

    override fun putSystemSetting(key: String?, value: String?): String =
        synchronized(settingLock) {
            if (key != SettingProtection.SETTING_KEY) {
                throw IllegalArgumentException("Unsupported system setting: $key")
            }
            val expectedPackages = SettingProtection.parsePackageList(value)
            val command = if (value == null || expectedPackages.isEmpty()) {
                listOf("settings", "--user", "0", "delete", "system", key)
            } else {
                val normalizedValue = expectedPackages.joinToString(",")
                listOf("settings", "--user", "0", "put", "system", key, normalizedValue)
            }
            val writeResult = runCommand(command)
            check(writeResult.exitCode == 0) {
                "settings command failed (${writeResult.exitCode}): ${writeResult.output}"
            }

            val actualPackages = SettingProtection.parsePackageList(readSystemSetting(key))
            check(actualPackages.toSet() == expectedPackages.toSet()) {
                "System setting verification failed: expected ${expectedPackages.joinToString()}, " +
                    "found ${actualPackages.joinToString()}"
            }
            "Updated and verified ${SettingProtection.SETTING_KEY}."
        }

    override fun ensureGmsNoRestrict(): String = synchronized(settingLock) {
        val currentValue = readSystemSetting(SettingProtection.SETTING_KEY)
        val currentPackages = SettingProtection.parsePackageList(currentValue)
        if (SettingProtection.GOOGLE_PLAY_SERVICES_PACKAGE in currentPackages) {
            "Google Play services is already unrestricted."
        } else {
            putSystemSetting(
                SettingProtection.SETTING_KEY,
                ShizukuOptimizer.withGmsNoRestrict(currentValue),
            )
        }
    }

    override fun startGmsWatchdog(intervalMillis: Long): String {
        val interval = intervalMillis.coerceIn(
            ShizukuOptimizer.MIN_GMS_WATCHDOG_INTERVAL_MS,
            ShizukuOptimizer.MAX_GMS_WATCHDOG_INTERVAL_MS,
        )
        synchronized(watchdogLock) {
            if (watchdogTask?.isDone != false) {
                watchdogTask = watchdogExecutor.scheduleWithFixedDelay(
                    {
                        try {
                            val result = ensureGmsNoRestrict()
                            if (result.startsWith("Updated")) {
                                Log.i(TAG, result)
                            }
                        } catch (e: Exception) {
                            Log.e(TAG, "GMS No restrictions watchdog check failed", e)
                        }
                    },
                    interval,
                    interval,
                    TimeUnit.MILLISECONDS,
                )
            }
        }
        val status = ensureGmsNoRestrict()
        return "$status GMS watchdog is active with interval of $interval ms."
    }

    override fun stopGmsWatchdog(): String {
        synchronized(watchdogLock) {
            watchdogTask?.cancel(false)
            watchdogTask = null
        }
        return "GMS No restrictions watchdog stopped."
    }

    /**
     * Idempotent diff-apply executed entirely within the privileged shell process:
     *
     * - **[toAdd]**: for each package, reads the current appops state and deviceidle whitelist
     *   before issuing any command.  A `WAKE_LOCK` / `RUN_ANY_IN_BACKGROUND` op command is only
     *   emitted when the current mode is not already `allow`.  A deviceidle whitelist command is
     *   only emitted when the package is not already listed.
     *
     * - **[toRemove]**: for each package, reverts `WAKE_LOCK` and `RUN_ANY_IN_BACKGROUND` back to
     *   `default` (only if currently `allow`) and removes the package from the deviceidle
     *   whitelist (only if currently listed).
     *
     * Returns the same `"succeeded/total\nfailures…"` string format as [runCommands].
     */
    override fun applyOptimizations(toAdd: Array<out String>?, toRemove: Array<out String>?): String {
        val commands = linkedSetOf<String>()

        // ── Read current state ────────────────────────────────────────────────
        val packagesToInspect = (toAdd.orEmpty().asList() + toRemove.orEmpty().asList())
            .map(String::trim)
            .filter(String::isNotEmpty)
            .distinct()
        val appopsState = readAppopsState(packagesToInspect)
        val whitelistedPackages = readDeviceidleWhitelist()

        // ── Packages to add / ensure-optimized ───────────────────────────────
        (toAdd?.toList().orEmpty())
            .map(String::trim)
            .filter { it.isNotEmpty() }
            .forEach { pkg ->
                for (op in ShizukuOptimizer.MANAGED_OPS) {
                    if (appopsState[pkg]?.get(op) != "allow") {
                        commands += "cmd appops set $pkg $op allow"
                    }
                }
                if (pkg !in whitelistedPackages) {
                    commands += "dumpsys deviceidle whitelist +$pkg"
                }
            }

        // ── Packages to remove / revert ───────────────────────────────────────
        (toRemove?.toList().orEmpty())
            .map(String::trim)
            .filter { it.isNotEmpty() }
            // Never revert GMS core packages — they are managed separately
            .filterNot { it in ShizukuOptimizer.GMS_CORE_PACKAGES }
            .forEach { pkg ->
                for (op in ShizukuOptimizer.MANAGED_OPS) {
                    if (appopsState[pkg]?.get(op) == "allow") {
                        commands += "cmd appops set $pkg $op default"
                    }
                }
                if (pkg in whitelistedPackages) {
                    commands += "dumpsys deviceidle whitelist -$pkg"
                }
            }

        return if (commands.isEmpty()) {
            "0/0" // nothing to do — all already in desired state
        } else {
            runCommands(commands.toTypedArray())
        }
    }

    // ── State readers ─────────────────────────────────────────────────────────

    /**
     * Returns a map of `packageName -> (opName -> mode)` for the ops we manage.
     * Queries each affected package because `cmd appops get` requires a package name.
     */
    private fun readAppopsState(packages: Collection<String>): Map<String, Map<String, String>> {
        val state = mutableMapOf<String, Map<String, String>>()
        for (pkg in packages) {
            val result = runCommand(listOf("cmd", "appops", "get", pkg))
            if (result.exitCode == 0) {
                state[pkg] = ShizukuOptimizer.parseManagedAppOpsOutput(result.output)
            }
        }
        return state
    }

    /**
     * Returns package names from the system and user rows in the deviceidle whitelist output.
     */
    private fun readDeviceidleWhitelist(): Set<String> {
        val result = runCommand(listOf("dumpsys", "deviceidle", "whitelist"))
        if (result.exitCode != 0) return emptySet()
        return ShizukuOptimizer.parseDeviceidleWhitelist(result.output)
    }

    private fun readSystemSetting(key: String): String? {
        val result = runCommand(listOf("settings", "--user", "0", "get", "system", key))
        check(result.exitCode == 0) {
            "Could not read $key (${result.exitCode}): ${result.output}"
        }
        return result.output.takeUnless { it.isBlank() || it.equals("null", ignoreCase = true) }
    }

    private fun runCommand(arguments: List<String>): CommandResult {
        val process = ProcessBuilder(arguments)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText().trim() }
        return CommandResult(process.waitFor(), output)
    }

    private data class CommandResult(val exitCode: Int, val output: String)

    private companion object {
        const val TAG = "ShizukuShellService"
        val WHITESPACE_REGEX = Regex("\\s+")

    }
}

object ShizukuOptimizer {
    const val PERMISSION_REQUEST_CODE = 2001
    private const val SERVICE_TIMEOUT_MS = 10_000L
    internal const val MIN_GMS_WATCHDOG_INTERVAL_MS = 1_000L
    internal const val MAX_GMS_WATCHDOG_INTERVAL_MS = 30_000L
    const val GMS_WATCHDOG_INTERVAL_MS = 3_000L
    private const val SERVICE_VERSION = 7 // restart the daemon with the corrected GMS package handling

    private val validPackageRegex = Regex("^[a-zA-Z0-9._-]+$")
    private val restorablePackageRegex = Regex("^[A-Za-z0-9_][A-Za-z0-9._-]*$")
    private const val LEGACY_GMS_PERSISTENT_PROCESS = "com.google.android.gms.persistent"
    private val MANAGED_OP_LINE_RE = Regex("""^\s*([A-Z_]+):\s+(\w+)""")
    private val WHITELIST_LINE_RE = Regex("""^\s*[^,\s]+,([a-zA-Z0-9._-]+),\d+\s*$""")
    private val executor by lazy { Executors.newSingleThreadExecutor() }
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    /** App-ops that we manage for each protected package. */
    internal val MANAGED_OPS = listOf("WAKE_LOCK", "RUN_ANY_IN_BACKGROUND")

    /**
     * Packages that receive GMS-level tweaks unconditionally and must never be
     * reverted via the user-facing protected-apps list.
     */
    internal val GMS_CORE_PACKAGES = setOf(
        "com.google.android.gms",
        "com.google.android.gsf",
    )

    data class ApplyResult(
        val succeededCount: Int,
        val totalCount: Int,
        val failureDetails: String?,
    ) {
        val isFullSuccess: Boolean get() = (failureDetails == null) && (succeededCount == totalCount)
    }

    /**
     * Builds the unconditional command list for GMS core packages plus [allowlistedPackages].
     *
     * This is a **pure** function (no I/O) used for display / testing.  For the actual
     * apply-with-idempotency-check use [apply] or [applyDiff].
     */
    fun buildCommands(allowlistedPackages: Collection<String>): List<String> {
        val commands = linkedSetOf(
            "cmd appops set com.google.android.gms WAKE_LOCK allow",
            "cmd appops set com.google.android.gms RUN_ANY_IN_BACKGROUND allow",
            "cmd appops set com.google.android.gsf RUN_ANY_IN_BACKGROUND allow",
            "dumpsys deviceidle whitelist +com.google.android.gms",
            "dumpsys deviceidle whitelist +com.google.android.gsf",
        )
        allowlistedPackages
            .asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && validPackageRegex.matches(it) }
            .forEach { pkg ->
                commands += "cmd appops set $pkg WAKE_LOCK allow"
                commands += "cmd appops set $pkg RUN_ANY_IN_BACKGROUND allow"
                commands += "dumpsys deviceidle whitelist +$pkg"
            }
        return commands.toList()
    }

    /**
     * Builds the revert command list for packages that have been removed from the
     * protected-apps list.  GMS core packages are excluded — they are never reverted.
     *
     * This is a **pure** function (no I/O). The actual idempotent revert (which checks
     * current appops state before emitting commands) happens inside [applyDiff].
     */
    fun revertCommands(packagesToRemove: Collection<String>): List<String> {
        return packagesToRemove
            .asSequence()
            .map(String::trim)
            .filter { it.isNotEmpty() && validPackageRegex.matches(it) }
            .filterNot { it in GMS_CORE_PACKAGES }
            .flatMap { pkg ->
                MANAGED_OPS.map { op -> "cmd appops set $pkg $op default" } +
                    "dumpsys deviceidle whitelist -$pkg"
            }
            .toList()
    }

    internal fun withGmsNoRestrict(value: String?): String {
        val packages = SettingProtection.parsePackageList(value)
        return if (SettingProtection.GOOGLE_PLAY_SERVICES_PACKAGE in packages) {
            packages.joinToString(", ")
        } else {
            (packages + SettingProtection.GOOGLE_PLAY_SERVICES_PACKAGE).joinToString(", ")
        }
    }

    internal fun parseManagedAppOpsOutput(output: String): Map<String, String> =
        output.lineSequence()
            .mapNotNull { line ->
                MANAGED_OP_LINE_RE.find(line)?.let { match ->
                    match.groupValues[1] to match.groupValues[2]
                }
            }
            .filter { (op, _) -> op in MANAGED_OPS }
            .toMap()

    internal fun parseDeviceidleWhitelist(output: String): Set<String> =
        output.lineSequence()
            .mapNotNull { line -> WHITELIST_LINE_RE.find(line)?.groupValues?.get(1) }
            .toSet()

    fun isRunning(): Boolean = Shizuku.pingBinder()

    fun isSupportedVersion(): Boolean = Shizuku.pingBinder() && !Shizuku.isPreV11()

    fun hasPermission(): Boolean =
        isSupportedVersion() && (Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED)

    internal fun buildRestoreCommand(packageName: String, isInstalled: Boolean): String? {
        if (!restorablePackageRegex.matches(packageName)) return null
        val action = if (isInstalled) "enable" else "install-existing"
        return "cmd package $action --user 0 $packageName"
    }

    fun restorePackageWithShizuku(
        context: Context,
        packageName: String,
        isInstalled: Boolean,
        onComplete: (Result<ApplyResult>) -> Unit,
    ) {
        val command = buildRestoreCommand(packageName, isInstalled)
        if (command == null) {
            onComplete(Result.failure(IllegalArgumentException("Invalid package name.")))
            return
        }
        bindAndExecute(context, onComplete) { service ->
            val result = parseShellOutput(service.runCommands(arrayOf(command)), 1)
            check(result.isFullSuccess) {
                result.failureDetails ?: "Package restore command failed."
            }
            result
        }
    }

    /**
     * Applies Shizuku tweaks **without** checking prior state (all commands run unconditionally).
     * Prefer [applyDiff] when you know which packages were added/removed.
     */
    fun apply(
        context: Context,
        allowlistedPackages: Collection<String>,
        onComplete: (Result<ApplyResult>) -> Unit,
    ) {
        val commands = buildCommands(allowlistedPackages).toTypedArray()
        bindAndExecute(context, onComplete) { service ->
            val rawOutput = service.runCommands(commands)
            parseShellOutput(rawOutput, commands.size)
        }
    }

    /**
     * Idempotent diff-apply:
     *
     * - Packages in [newPackages] get `WAKE_LOCK`/`RUN_ANY_IN_BACKGROUND` set to `allow` and are
     *   added to the deviceidle whitelist — **only if not already in that state**.
     * - Packages that are in [previousPackages] but not in [newPackages] have their ops reverted
     *   to `default` and are removed from the deviceidle whitelist — **only if currently set**.
     * - GMS core packages ([GMS_CORE_PACKAGES]) are always included in the "add" pass and are
     *   never placed in the "remove" pass.
     * - A stale deviceidle entry for the old GMS persistent process name is removed.
     *
     * All state-checking happens inside the privileged shell process (zero extra binder calls).
     */
    fun applyDiff(
        context: Context,
        newPackages: Collection<String>,
        previousPackages: Collection<String>,
        onComplete: (Result<ApplyResult>) -> Unit,
    ) {
        val newSet = newPackages
            .map(String::trim)
            .filter { it.isNotEmpty() && validPackageRegex.matches(it) }
            .toHashSet()

        val prevSet = previousPackages
            .map(String::trim)
            .filter { it.isNotEmpty() && validPackageRegex.matches(it) }
            .toHashSet()

        // GMS core packages are always "add" candidates, never "remove"
        val toAdd = (newSet + GMS_CORE_PACKAGES).toTypedArray()
        val toRemove = (
            prevSet - newSet - GMS_CORE_PACKAGES + LEGACY_GMS_PERSISTENT_PROCESS
        ).toTypedArray()

        bindAndExecute(context, onComplete) { service ->
            val rawOutput = service.applyOptimizations(toAdd, toRemove)
            parseShellOutput(rawOutput, toAdd.size * MANAGED_OPS.size + toAdd.size +
                toRemove.size * MANAGED_OPS.size + toRemove.size)
        }
    }

    fun putSystemSetting(
        context: Context,
        key: String,
        value: String?,
        onComplete: (Result<String>) -> Unit,
    ) {
        bindAndExecute(context, onComplete) { service ->
            service.putSystemSetting(key, value)
        }
    }

    fun startGmsWatchdog(context: Context, onComplete: (Result<String>) -> Unit) {
        bindAndExecute(context, onComplete) { service ->
            service.startGmsWatchdog(GMS_WATCHDOG_INTERVAL_MS)
        }
    }

    fun stopGmsWatchdog(context: Context, onComplete: (Result<String>) -> Unit) {
        bindAndExecute(context, onComplete) { service ->
            service.stopGmsWatchdog()
        }
    }

    private fun <T> bindAndExecute(
        context: Context,
        onComplete: (Result<T>) -> Unit,
        block: (IShizukuShellService) -> T,
    ) {
        if (!isRunning()) {
            onComplete(Result.failure(IllegalStateException("Shizuku is not running.")))
            return
        }
        if (Shizuku.isPreV11()) {
            onComplete(Result.failure(IllegalStateException("Shizuku v11 or newer is required.")))
            return
        }
        if (!hasPermission()) {
            onComplete(Result.failure(SecurityException("Shizuku permission is not granted.")))
            return
        }

        val appContext = context.applicationContext
        val args = Shizuku.UserServiceArgs(
            ComponentName(appContext.packageName, ShizukuShellService::class.java.name),
        )
            .daemon(true)
            .processNameSuffix("shizuku_shell")
            .debuggable((appContext.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0)
            .version(SERVICE_VERSION)

        val finished = AtomicBoolean(false)
        lateinit var connection: ServiceConnection

        val timeoutRunnable = Runnable {
            if (finished.compareAndSet(false, true)) {
                safeUnbind(args, connection)
                onComplete(Result.failure(IllegalStateException("Timed out waiting for Shizuku service.")))
            }
        }

        connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
                if (!finished.compareAndSet(false, true)) {
                    safeUnbind(args, this)
                    return
                }
                mainHandler.removeCallbacks(timeoutRunnable)
                if (binder == null) {
                    safeUnbind(args, this)
                    mainHandler.post {
                        onComplete(Result.failure(IllegalStateException("Shizuku returned an empty binder.")))
                    }
                    return
                }

                val service = IShizukuShellService.Stub.asInterface(binder)
                executor.execute {
                    val result = runCatching { block(service) }
                    safeUnbind(args, connection)
                    mainHandler.post { onComplete(result) }
                }
            }

            override fun onServiceDisconnected(name: ComponentName?) {
                failIfPending("Shizuku service disconnected.")
            }

            override fun onBindingDied(name: ComponentName?) {
                failIfPending("Shizuku service binding died.")
            }

            override fun onNullBinding(name: ComponentName?) {
                failIfPending("Shizuku service returned a null binding.")
            }

            private fun failIfPending(message: String) {
                if (finished.compareAndSet(false, true)) {
                    mainHandler.removeCallbacks(timeoutRunnable)
                    safeUnbind(args, this)
                    mainHandler.post {
                        onComplete(Result.failure(IllegalStateException(message)))
                    }
                }
            }
        }

        mainHandler.postDelayed(timeoutRunnable, SERVICE_TIMEOUT_MS)
        try {
            Shizuku.bindUserService(args, connection)
        } catch (e: Throwable) {
            if (finished.compareAndSet(false, true)) {
                mainHandler.removeCallbacks(timeoutRunnable)
                onComplete(Result.failure(e))
            }
        }
    }

    internal fun parseShellOutput(rawOutput: String, fallbackTotal: Int): ApplyResult {
        val lines = rawOutput.lines()
        val counts = lines.firstOrNull().orEmpty().split('/')
        val succeeded = counts.getOrNull(0)?.toIntOrNull() ?: 0
        val total = counts.getOrNull(1)?.toIntOrNull() ?: fallbackTotal
        val failures = lines.asSequence().drop(1).filter(String::isNotBlank).joinToString("\n").ifEmpty { null }
        return ApplyResult(
            succeededCount = succeeded,
            totalCount = total,
            failureDetails = failures,
        )
    }

    private fun safeUnbind(args: Shizuku.UserServiceArgs, connection: ServiceConnection) {
        mainHandler.post {
            try {
                Shizuku.unbindUserService(args, connection, false)
            } catch (_: Throwable) {
            }
        }
    }
}
