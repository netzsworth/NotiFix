package com.netz.notifix

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.BroadcastReceiver
import android.content.Context
import android.content.SharedPreferences
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.pm.ResolveInfo
import android.database.ContentObserver
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.format.DateUtils
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Cancel
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FilterList
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Restore
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.graphics.drawable.toBitmap
import com.netz.notifix.ui.theme.NotiFixTheme
import android.content.pm.IPackageDeleteObserver
import android.content.pm.IPackageManager
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.io.IOException
import java.util.Locale
import org.json.JSONException

private val SHIZUKU_TWEAK_WARNINGS = listOf(
    "Applying Shizuku tweaks include putting your apps out of Doze and allow your applications to run in the background without restrictions.",
    "This may not solve your notification problem, and can introduce more battery drain.",
    "You should try enabling Autostart and set your app to No restrictions first.",
)
// TODO: make an option that only apply to GMS
private const val ACTION_FIREBASE_MESSAGING_EVENT = "com.google.firebase.MESSAGING_EVENT"
private const val ACTION_GCM_RECEIVE = "com.google.android.c2dm.intent.RECEIVE"
private const val PACKAGE_DELETE_SUCCEEDED = 1
private const val DELETE_SYSTEM_APP = 0x4

private data class InstalledApp(
    val label: String,
    val packageName: String,
    val icon: ImageBitmap,
    val pushProtocol: String?,
)

private data class DebloatApp(
    val entry: DebloatEntry,
    val isInstalled: Boolean,
    val isSystemApp: Boolean,
    val isDisabled: Boolean,
    val isRestorable: Boolean,
    val label: String,
    val icon: ImageBitmap?,
)

/** Human-readable summary of the active debloater filters. */
private fun debloatFilterLabel(filters: Set<String>): String {
    if (filters.isEmpty()) return "All apps"
    return filters.sorted().joinToString(" · ") { filter ->
        val separator = filter.indexOf(':')
        if (separator < 0) {
            filter
        } else {
            val kind = filter.substring(0, separator)
            val value = filter.substring(separator + 1)
            when (kind) {
                "list" -> "List · $value"
                "removal" -> "Removal · $value"
                "label" -> "Tag · $value"
                else -> when (filter) {
                    "status:installed" -> "Status · Installed"
                    "status:disabled" -> "Status · Disabled"
                    "status:uninstalled" -> "Status · Uninstalled for user"
                    else -> "Status · $value"
                }
            }
        }
    }
}

class MainActivity : ComponentActivity() {
    private val preferences by lazy {
        getSharedPreferences(SettingProtection.PREFERENCES, MODE_PRIVATE)
    }

    private var canWriteSettings by mutableStateOf(false)
    private var isMonitoring by mutableStateOf(false)
    private var overwriteCount by mutableLongStateOf(0L)
    private var lastOverwriteAt by mutableLongStateOf(0L)
    private var currentValue by mutableStateOf<String?>(null)
    private var settingAvailable by mutableStateOf(false)
    private var monitoringError by mutableStateOf<String?>(null)
    private var installedApps by mutableStateOf(emptyList<InstalledApp>())
    private var appsLoading by mutableStateOf(false)
    private var initialSelectedPackages by mutableStateOf(emptySet<String>())
    private var selectedPackages by mutableStateOf(emptySet<String>())
    private var appSearch by mutableStateOf("")
    private var pickerError by mutableStateOf<String?>(null)
    private var savingPickerApps by mutableStateOf(false)
    private var appLoadJob: Job? = null
    /**
     * The package list most recently committed to Shizuku. Used as the "previous" baseline
     * for [applyShizukuTweaks] so removed packages can be automatically reverted.
     */
    private var previouslyOptimizedPackages: List<String> = emptyList()
    private var startingProtection by mutableStateOf(false)
    private var shizukuRunning by mutableStateOf(false)
    private var shizukuSupported by mutableStateOf(false)
    private var shizukuPermissionGranted by mutableStateOf(false)
    private var shizukuBusy by mutableStateOf(false)
    private var shizukuStatus by mutableStateOf<String?>(null)
    private var shizukuIsError by mutableStateOf(false)
    private var gmsWatchdogStatus by mutableStateOf<String?>(null)
    private var gmsWatchdogFailed by mutableStateOf(false)
    private var gmsWatchdogRequested = false
    private var awaitingWriteSettingsReturn = false

    // Debloater state
    private var debloatApps by mutableStateOf(emptyList<DebloatApp>())
    private var debloatLoading by mutableStateOf(false)
    private var debloatSearch by mutableStateOf("")
    private var debloatShowSystemApps by mutableStateOf(true)
    private var debloatCategoryFilters by mutableStateOf(setOf("removal:Recommended"))
    private var debloatError by mutableStateOf<String?>(null)
    private var debloatUninstalling by mutableStateOf(emptySet<String>())
    private var debloatRestoring by mutableStateOf(emptySet<String>())
    private var debloatSelectedPackages by mutableStateOf(emptySet<String>())
    private var debloatEntriesCache: List<DebloatEntry>? = null
    private var debloatListJson: String? = null
    private var showDebloater by mutableStateOf(false)

    // Pending bulk debloat operation, awaiting user confirmation
    private data class DebloatBulkAction(val isUninstall: Boolean, val apps: List<DebloatApp>)
    private var pendingBulkAction by mutableStateOf<DebloatBulkAction?>(null)

    // Pending Shizuku tweak request, awaiting user confirmation
    private data class ShizukuTweaksConfirmation(
        val packages: List<String>,
        val previousPackages: List<String>,
        val gmsOnly: Boolean = false,
    )
    private var tweaksConfirmation by mutableStateOf<ShizukuTweaksConfirmation?>(null)

    // Bottom nav state: 0 = Home, 1 = Protected Apps, 2 = Tools
    private var selectedTab by mutableIntStateOf(0)

    /** Invalidates the app list cache whenever a package is installed/removed/updated. */
    private val packageChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            // Don't reload if the user is mid-edit to avoid resetting their selection
            if (!savingPickerApps) {
                loadAppsAsync(resetSelection = false)
            }
            if (showDebloater && debloatApps.isNotEmpty()) {
                // Local package change — just rebuild from the cached list, no network needed.
                loadDebloatList(fromNetwork = false)
            }
        }
    }

    private val shizukuBinderReceivedListener = Shizuku.OnBinderReceivedListener {
        refreshShizukuState()
    }

    private val shizukuBinderDeadListener = Shizuku.OnBinderDeadListener {
        refreshShizukuState()
    }

    private val shizukuPermissionResultListener =
        Shizuku.OnRequestPermissionResultListener { requestCode, grantResult ->
            if (requestCode == ShizukuOptimizer.PERMISSION_REQUEST_CODE) {
                refreshShizukuState()
                if (grantResult == PackageManager.PERMISSION_GRANTED) {
                    confirmShizukuTweaks()
                } else {
                    shizukuIsError = true
                    shizukuStatus = "Shizuku permission denied."
                }
            }
        }

    private val notificationPermissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            if (granted) {
                startProtection()
            } else {
                monitoringError = "Allow notifications before starting visible protection."
            }
        }

    private val settingObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) {
            refreshCurrentValue()
        }
    }
    private val protectionStatsListener =
        SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (
                key == SettingProtection.OVERWRITE_COUNT ||
                key == SettingProtection.LAST_OVERWRITE_AT
            ) {
                refreshOverwriteStats()
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        Shizuku.addBinderReceivedListenerSticky(shizukuBinderReceivedListener)
        Shizuku.addBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.addRequestPermissionResultListener(shizukuPermissionResultListener)
        refreshState()
        // Pre-load app list in background so the Protected Apps tab is instant
        loadAppsAsync(resetSelection = true)
        setContent {
            NotiFixTheme {
                NotiFixApp()
            }
        }
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(shizukuBinderReceivedListener)
        Shizuku.removeBinderDeadListener(shizukuBinderDeadListener)
        Shizuku.removeRequestPermissionResultListener(shizukuPermissionResultListener)
        super.onDestroy()
    }

    override fun onStart() {
        super.onStart()
        preferences.registerOnSharedPreferenceChangeListener(protectionStatsListener)
        contentResolver.registerContentObserver(
            Settings.System.getUriFor(SettingProtection.SETTING_KEY),
            false,
            settingObserver,
        )
        // Listen for package installs / removals / updates to keep the cache fresh
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            registerReceiver(packageChangeReceiver, filter, RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(packageChangeReceiver, filter)
        }
        refreshState()
    }

    override fun onStop() {
        preferences.unregisterOnSharedPreferenceChangeListener(protectionStatsListener)
        contentResolver.unregisterContentObserver(settingObserver)
        unregisterReceiver(packageChangeReceiver)
        super.onStop()
    }

    override fun onResume() {
        super.onResume()
        try {
            refreshState()
        } catch (error: RuntimeException) {
            Log.e("MainActivity", "Could not refresh state after returning to the app", error)
            monitoringError = "Could not refresh permission status: " +
                (error.message ?: "Android rejected the request.")
        }
        if (awaitingWriteSettingsReturn) {
            awaitingWriteSettingsReturn = false
            if (canWriteSettings) {
                window.decorView.post {
                    if (isFinishing || isDestroyed) return@post
                    try {
                        continuePermissionSetup()
                    } catch (error: RuntimeException) {
                        Log.e("MainActivity", "Could not continue after system settings permission", error)
                        monitoringError = "Could not continue permission setup: " +
                            (error.message ?: "Android rejected the request.")
                    }
                }
            } else {
                monitoringError = "Modify system settings access is required to enable protection."
            }
        }
    }

    // ── Root composable with bottom navigation ──────────────────────────────

    @Composable
    private fun NotiFixApp() {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            bottomBar = {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    shape = RoundedCornerShape(28.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shadowElevation = 3.dp,
                ) {
                    NavigationBar(
                        containerColor = Color.Transparent,
                        windowInsets = WindowInsets(0.dp),
                    ) {
                        NavigationBarItem(
                            selected = selectedTab == 0,
                            onClick = {
                                selectedTab = 0
                                showDebloater = false
                            },
                            icon = { Icon(Icons.Default.Home, contentDescription = null) },
                            label = { Text("Home") },
                        )
                        NavigationBarItem(
                            selected = selectedTab == 1,
                            onClick = {
                                selectedTab = 1
                                showDebloater = false
                            },
                            icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                            label = { Text("Protected Apps") },
                        )
                        NavigationBarItem(
                            selected = selectedTab == 2,
                            onClick = {
                                selectedTab = 2
                                showDebloater = false
                            },
                            icon = { Icon(Icons.Default.Build, contentDescription = null) },
                            label = { Text("Tools") },
                        )
                    }
                }
            },
        ) { innerPadding ->
            when (selectedTab) {
                0 -> HomeScreen(modifier = Modifier.padding(innerPadding))
                1 -> ProtectedAppsScreen(modifier = Modifier.padding(innerPadding))
                2 -> if (showDebloater) {
                    DebloaterScreen(modifier = Modifier.padding(innerPadding))
                } else {
                    ToolsScreen(modifier = Modifier.padding(innerPadding))
                }
            }
        }

        tweaksConfirmation?.let { confirmation ->
            AlertDialog(
                onDismissRequest = { tweaksConfirmation = null },
                title = { Text("Apply Shizuku tweaks?") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            if (confirmation.gmsOnly) {
                                "This applies app-ops and Doze whitelist tweaks only to Google Play services " +
                                    "and Google Services Framework. Protected apps won't be changed."
                            } else {
                                "This applies app-ops and Doze whitelist tweaks via Shizuku for " +
                                    "${confirmation.packages.size} protected apps."
                            },
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Checkbox(
                                checked = confirmation.gmsOnly,
                                onCheckedChange = { checked ->
                                    tweaksConfirmation = confirmation.copy(gmsOnly = checked)
                                },
                            )
                            Text("Apply to GMS only")
                        }
                        Text(
                            "Please review the following before continuing:",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState()),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            SHIZUKU_TWEAK_WARNINGS.forEach { warning ->
                                Text(
                                    "• $warning",
                                    style = MaterialTheme.typography.bodySmall,
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        tweaksConfirmation = null
                        applyShizukuTweaks(
                            packages = if (confirmation.gmsOnly) emptyList() else confirmation.packages,
                            previousPackages = confirmation.previousPackages,
                        )
                    }) { Text("Apply") }
                },
                dismissButton = {
                    TextButton(onClick = { tweaksConfirmation = null }) { Text("Cancel") }
                },
            )
        }
    }

    // ── Home screen ─────────────────────────────────────────────────────────

    @Composable
    private fun HomeScreen(modifier: Modifier = Modifier) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("NotiFix", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "Keep Xiaomi's unrestricted-app list reliable for your notification apps.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                ProtectionCard()
                ShizukuCard()

                monitoringError?.let { error ->
                    ErrorBanner(error = error)
                }

                if (settingAvailable) {
                    if (isMonitoring) {
                        OutlinedButton(
                            onClick = ::stopProtection,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Stop protection")
                        }
                    } else {
                        Button(
                            onClick = ::requestRequiredPermissionsAndStart,
                            enabled = !startingProtection,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (startingProtection) "Starting protection..." else "Start Protection")
                        }
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    TextButton(
                        onClick = ::openAppInfoSettings,
                        modifier = Modifier.align(Alignment.CenterHorizontally),
                    ) {
                        Text("Open App info for restricted settings")
                    }
                }
            }
        }
    }

    // ── Tools screen ───────────────────────────────────────────────────────

    @Composable
    private fun ToolsScreen(modifier: Modifier = Modifier) {
        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Tools", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "Extra utilities for diagnosing and fixing notification delivery.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable {
                            selectedTab = 2
                            showDebloater = true
                        },
                ) {
                    Row(
                        modifier = Modifier.padding(20.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            Icons.Default.FilterList,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text("Debloater", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Review installed packages against the Universal Debloater Alliance list.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        }
    }

    // ── Debloater screen ────────────────────────────────────────────────────

    @Composable
    private fun DebloaterScreen(modifier: Modifier = Modifier) {
        val filterDialogExpanded = remember { mutableStateOf(false) }
        var selectedDebloatDetails by remember { mutableStateOf<DebloatApp?>(null) }
        val screenMenuExpanded = remember { mutableStateOf(false) }
        val listFilterOptions = remember(debloatEntriesCache) {
            debloatEntriesCache.orEmpty().mapTo(mutableSetOf()) { it.list }
                .apply { add("Unlisted") }
                .sorted()
        }
        val removalFilterOptions = remember(debloatEntriesCache) {
            debloatEntriesCache.orEmpty().mapTo(mutableSetOf()) { it.removal }
                .apply { add("Unlisted") }
                .filterTo(mutableSetOf(), String::isNotBlank)
                .sorted()
        }
        val selectedFilterLabel = debloatFilterLabel(debloatCategoryFilters)
        val selectedLists = debloatCategoryFilters.filter { it.startsWith("list:") }
        val selectedRemovals = debloatCategoryFilters.filter { it.startsWith("removal:") }
        val selectedStatuses = debloatCategoryFilters.filter { it.startsWith("status:") }
        val selectedLabels = debloatCategoryFilters.filter { it.startsWith("label:") }
        val filteredApps = debloatApps.filter { app ->
            if (!app.isInstalled && !app.isRestorable) return@filter false
            val matchesSearch = app.entry.id.contains(debloatSearch, ignoreCase = true) ||
                app.label.contains(debloatSearch, ignoreCase = true)
            val matchesSystem = debloatShowSystemApps || !app.isSystemApp
            val matchesList = selectedLists.isEmpty() || selectedLists.any {
                app.entry.list == it.removePrefix("list:")
            }
            val matchesRemoval = selectedRemovals.isEmpty() || selectedRemovals.any {
                app.entry.removal == it.removePrefix("removal:")
            }
            val matchesStatus = selectedStatuses.isEmpty() || selectedStatuses.any { status ->
                when (status) {
                    "status:installed" -> app.isInstalled && !app.isDisabled
                    "status:disabled" -> app.isInstalled && app.isDisabled
                    "status:uninstalled" -> app.isRestorable
                    else -> false
                }
            }
            val matchesLabels = selectedLabels.isEmpty() || selectedLabels.any {
                it.removePrefix("label:") in app.entry.labels
            }
            matchesSearch && matchesSystem && matchesList && matchesRemoval && matchesStatus && matchesLabels
        }
        val selectedApps = debloatApps.filter { it.entry.id in debloatSelectedPackages }
        val canUninstall = selectedApps.any { it.isInstalled && !it.isDisabled } && shizukuPermissionGranted
        val canRestore = selectedApps.any { it.isDisabled || it.isRestorable } && shizukuPermissionGranted
        val operationsInProgress = debloatUninstalling.isNotEmpty() || debloatRestoring.isNotEmpty()

        LaunchedEffect(showDebloater) {
            // Renders from cache immediately; refreshes the UDA list in the background
            // only when the cached copy is stale (or absent).
            if (!debloatLoading) loadDebloatList()
        }

        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(onClick = { showDebloater = false }) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                    Text(
                        "Debloater",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleLarge,
                    )
                    Box {
                        IconButton(onClick = { screenMenuExpanded.value = true }) {
                            Icon(Icons.Default.Menu, contentDescription = "Debloater menu")
                        }
                        DropdownMenu(
                            expanded = screenMenuExpanded.value,
                            onDismissRequest = { screenMenuExpanded.value = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(if (debloatLoading) "Refreshing UDA list…" else "Refresh UDA list") },
                                enabled = !debloatLoading,
                                onClick = {
                                    screenMenuExpanded.value = false
                                    loadDebloatList(forceNetwork = true)
                                },
                            )
                        }
                    }
                }

                if (!shizukuRunning || !shizukuPermissionGranted) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                if (!shizukuRunning) "Start Shizuku to manage packages."
                                else "Grant Shizuku permission to manage packages.",
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                            if (shizukuRunning && !shizukuPermissionGranted) {
                                Button(onClick = ::requestShizukuPermission) {
                                    Text("Grant Shizuku permission")
                                }
                            }
                        }
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    OutlinedTextField(
                        value = debloatSearch,
                        onValueChange = { debloatSearch = it },
                        modifier = Modifier.weight(1f),
                        placeholder = { Text("Search apps") },
                        singleLine = true,
                        leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                    )
                    Box {
                        IconButton(onClick = { filterDialogExpanded.value = true }) {
                            Icon(Icons.Default.FilterList, contentDescription = "Filter apps")
                        }
                    }

                    DebloatFilterDialog(
                        expanded = filterDialogExpanded.value,
                        onDismiss = { filterDialogExpanded.value = false },
                        listOptions = listFilterOptions,
                        removalOptions = removalFilterOptions,
                        selectedFilters = debloatCategoryFilters,
                        showSystemApps = debloatShowSystemApps,
                        onShowSystemAppsChange = { debloatShowSystemApps = it },
                        onFilterToggled = { filter ->
                            debloatCategoryFilters = if (filter in debloatCategoryFilters) {
                                debloatCategoryFilters - filter
                            } else {
                                debloatCategoryFilters + filter
                            }
                        },
                        onClearFilters = {
                            debloatCategoryFilters = emptySet()
                            debloatShowSystemApps = true
                        },
                    )
                }

                debloatError?.let { error ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            error,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(12.dp),
                        )
                    }
                }

                Text(
                    "${filteredApps.size} ${if (filteredApps.size == 1) "app" else "apps"} · $selectedFilterLabel",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                LazyColumn(
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    if (debloatLoading && debloatApps.isEmpty()) {
                        item { Text("Loading UDA package list…", modifier = Modifier.padding(vertical = 8.dp)) }
                    } else if (filteredApps.isEmpty()) {
                        item {
                            Text(
                                if (debloatError == null) "No matching apps found." else "The package list is unavailable.",
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    } else {
                        items(filteredApps, key = { it.entry.id }) { app ->
                            DebloatAppRow(
                                app = app,
                                selected = app.entry.id in debloatSelectedPackages,
                                busy = app.entry.id in debloatUninstalling || app.entry.id in debloatRestoring,
                                onClick = { selectedDebloatDetails = app },
                                onToggle = {
                                    debloatSelectedPackages = if (app.entry.id in debloatSelectedPackages) {
                                        debloatSelectedPackages - app.entry.id
                                    } else {
                                        debloatSelectedPackages + app.entry.id
                                    }
                                },
                            )
                        }
                    }
                }

                if (debloatSelectedPackages.isNotEmpty()) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text("${debloatSelectedPackages.size} selected", style = MaterialTheme.typography.bodySmall)
                        TextButton(
                            onClick = { debloatSelectedPackages = emptySet() },
                            enabled = !operationsInProgress,
                        ) { Text("Clear selection") }
                    }
                }
                if (operationsInProgress) {
                    Text(
                        "Uninstalling ${debloatUninstalling.size} · restoring ${debloatRestoring.size}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Button(
                        onClick = {
                            val uninstallableApps = debloatApps.filter { app ->
                                app.entry.id in debloatSelectedPackages && app.isInstalled && !app.isDisabled
                            }
                            if (uninstallableApps.isNotEmpty()) {
                                pendingBulkAction = DebloatBulkAction(isUninstall = true, apps = uninstallableApps)
                            }
                        },
                        enabled = canUninstall && !operationsInProgress,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                        ),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Uninstall")
                    }
                    Button(
                        onClick = {
                            val restorableApps = debloatApps.filter { app ->
                                app.entry.id in debloatSelectedPackages && (app.isDisabled || app.isRestorable)
                            }
                            if (restorableApps.isNotEmpty()) {
                                pendingBulkAction = DebloatBulkAction(isUninstall = false, apps = restorableApps)
                            }
                        },
                        enabled = canRestore && !operationsInProgress,
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                            contentColor = MaterialTheme.colorScheme.tertiary,
                        ),
                    ) {
                        Icon(Icons.Default.Restore, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                        Text("Restore")
                    }
                }

                pendingBulkAction?.let { action ->
                    val actionVerb = if (action.isUninstall) "Uninstall" else "Restore"
                    val appNames = action.apps.mapTo(mutableListOf()) { it.label }
                    val namePreview = appNames.take(5).joinToString(", ") +
                        if (appNames.size > 5) " and ${appNames.size - 5} more" else ""
                    AlertDialog(
                        onDismissRequest = { pendingBulkAction = null },
                        title = {
                            Text("$actionVerb ${action.apps.size} ${if (action.apps.size == 1) "app" else "apps"}?")
                        },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text(
                                    namePreview,
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                                Text(
                                    if (action.isUninstall) {
                                        "These apps will be removed from the device."
                                    } else {
                                        "These apps will be re-enabled for this user."
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = {
                                pendingBulkAction = null
                                debloatSelectedPackages = emptySet()
                                if (action.isUninstall) {
                                    action.apps.forEach { app -> uninstallPackage(app.entry.id) }
                                } else {
                                    action.apps.forEach { app -> restorePackage(app.entry.id) }
                                }
                            }) {
                                Text(if (action.apps.size == 1) actionVerb else "$actionVerb all")
                            }
                        },
                        dismissButton = {
                            TextButton(onClick = { pendingBulkAction = null }) { Text("Cancel") }
                        },
                    )
                }
            }
            selectedDebloatDetails?.let { app ->
                DebloatDetailsDialog(
                    app = app,
                    onDismiss = { selectedDebloatDetails = null },
                )
            }
        }
    }

    // ── Protected Apps screen ───────────────────────────────────────────────

    @Composable
    private fun ProtectedAppsScreen(modifier: Modifier = Modifier) {
        val filteredApps = installedApps.filter { app ->
            app.label.contains(appSearch, ignoreCase = true) ||
                app.packageName.contains(appSearch, ignoreCase = true)
        }

        Box(
            modifier = modifier.fillMaxSize(),
            contentAlignment = Alignment.TopCenter,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 640.dp)
                    .padding(horizontal = 20.dp, vertical = 24.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Protected Apps", style = MaterialTheme.typography.headlineLarge)
                    Text(
                        "Select apps to protect.",
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                if (!settingAvailable) {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Text(
                            "This device doesn't expose the required settings key. NotiFix is only designed for CN Xiaomi devices.",
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.padding(16.dp),
                        )
                    }
                }

                OutlinedTextField(
                    value = appSearch,
                    onValueChange = { appSearch = it },
                    modifier = Modifier.fillMaxWidth(),
                    label = { Text("Search apps") },
                    singleLine = true,
                )

                pickerError?.let { error ->
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.errorContainer,
                        ),
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(error, color = MaterialTheme.colorScheme.onErrorContainer)
                            TextButton(onClick = ::openWriteSettingsAccess) {
                                Text("Open system settings access")
                            }
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                TextButton(onClick = ::openAppInfoSettings) {
                                    Text("Open app info for sideload restrictions")
                                }
                            }
                        }
                    }
                }

                Button(
                    onClick = ::saveSelectedApps,
                    enabled = !savingPickerApps && (selectedPackages != initialSelectedPackages),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(if (savingPickerApps) "Saving..." else "Save (${selectedPackages.size})")
                }

                LazyColumn(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    if (appsLoading && installedApps.isEmpty()) {
                        item {
                            Text(
                                "Loading apps…",
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    } else if (!settingAvailable) {
                        item {
                            Text(
                                "Not available on this device.",
                                modifier = Modifier.padding(vertical = 8.dp),
                            )
                        }
                    } else if (filteredApps.isEmpty()) {
                        item { Text("No matching apps found.", modifier = Modifier.padding(vertical = 8.dp)) }
                    } else {
                        items(filteredApps, key = { it.packageName }) { app ->
                            val isSelected = app.packageName in selectedPackages
                            InstalledAppRow(
                                app = app,
                                selected = isSelected,
                            ) {
                                selectedPackages = if (isSelected) {
                                    selectedPackages - app.packageName
                                } else {
                                    selectedPackages + app.packageName
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // ── Cards / banners ─────────────────────────────────────────────────────

    @Composable
    private fun ProtectionCard() {
        val protectedPackages = SettingProtection.parsePackageList(currentValue)
        val packageCount = protectedPackages.size
        val protectionTitle = when {
            !isMonitoring -> "Protection inactive"
            shizukuPermissionGranted -> "Protection active (with Shizuku)"
            else -> "Protection active"
        }
        val lastOverwriteLabel = if (lastOverwriteAt == 0L) {
            "Never"
        } else {
            DateUtils.getRelativeTimeSpanString(
                lastOverwriteAt,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
        }

        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
            ),
        ) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = if (isMonitoring) {
                            Icons.Default.CheckCircle
                        } else {
                            Icons.Default.Cancel
                        },
                        contentDescription = null,
                        modifier = Modifier.size(36.dp),
                        tint = if (isMonitoring) {
                            MaterialTheme.colorScheme.tertiary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(
                            protectionTitle,
                            style = MaterialTheme.typography.titleMedium,
                        )
                        if (settingAvailable) {
                            Text(
                                "$packageCount ${if (packageCount == 1) "app" else "apps"} in the protection list",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
                if (!settingAvailable) {
                    Text(
                        "This device doesn't expose the required settings key. NotiFix is only designed for CN Xiaomi devices.",
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "Overwrites",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                "$overwriteCount ${if (overwriteCount == 1L) "time" else "times"}",
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                    Surface(
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(28.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                "Last overwrite",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                lastOverwriteLabel,
                                style = MaterialTheme.typography.titleLarge,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ShizukuCard() {
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Shizuku", style = MaterialTheme.typography.titleMedium)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Shizuku service", style = MaterialTheme.typography.bodyMedium)
                    Text(
                        if (shizukuRunning) "Running" else "Not running",
                        style = MaterialTheme.typography.labelMedium,
                        color = if (shizukuRunning) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                    )
                }
                PermissionStatusRow(
                    label = "Shizuku permission",
                    granted = shizukuPermissionGranted,
                    notRequired = !shizukuRunning,
                )
                Text(
                    "Keeps Google Play services in Xiaomi's No restrictions list and repairs " +
                        "policy overwrites while protection is on. Also applies app-ops and Doze " +
                        "whitelist tweaks for Google Play services, GSF, and protected apps.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                shizukuStatus?.let { status ->
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (shizukuIsError) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
                gmsWatchdogStatus?.let { status ->
                    Text(
                        status,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (gmsWatchdogFailed) {
                            MaterialTheme.colorScheme.error
                        } else {
                            MaterialTheme.colorScheme.primary
                        },
                    )
                }
                when {
                    !shizukuRunning -> {
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Start Shizuku service first")
                        }
                    }
                    !shizukuSupported -> {
                        OutlinedButton(
                            onClick = {},
                            enabled = false,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Shizuku v11 or newer required")
                        }
                    }
                    !shizukuPermissionGranted -> {
                        Button(
                            onClick = ::requestShizukuPermission,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Grant Shizuku permission")
                        }
                    }
                    else -> {
                        Button(
                            onClick = { confirmShizukuTweaks() },
                            enabled = !shizukuBusy,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (shizukuBusy) "Applying Shizuku tweaks..." else "Apply Shizuku tweaks")
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun ErrorBanner(error: String) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            colors = CardDefaults.cardColors(
                containerColor = MaterialTheme.colorScheme.errorContainer,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(error, color = MaterialTheme.colorScheme.onErrorContainer)
                TextButton(onClick = ::openWriteSettingsAccess) {
                    Text("Review system settings access")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    TextButton(onClick = ::openAppInfoSettings) {
                        Text("Open App info for restricted settings")
                    }
                }
            }
        }
    }

    // ── Business logic ───────────────────────────────────────────────────────

    private fun refreshState() {
        canWriteSettings = SettingProtection.canWriteSystemSettings(this)
        isMonitoring = preferences.getBoolean(SettingProtection.MONITORING_ENABLED, false)
        monitoringError = preferences.getString(SettingProtection.ERROR_MESSAGE, null)
        refreshOverwriteStats()
        refreshCurrentValue()
        refreshShizukuState()
    }

    private fun refreshShizukuState() {
        shizukuRunning = ShizukuOptimizer.isRunning()
        shizukuSupported = ShizukuOptimizer.isSupportedVersion()
        shizukuPermissionGranted = ShizukuOptimizer.hasPermission()
        if (shizukuPermissionGranted) {
            startGmsWatchdogIfNeeded()
        } else {
            gmsWatchdogRequested = false
            gmsWatchdogStatus = null
            gmsWatchdogFailed = false
        }
    }

    private fun startGmsWatchdogIfNeeded() {
        if (!isMonitoring || !shizukuPermissionGranted || gmsWatchdogRequested) return
        gmsWatchdogRequested = true
        gmsWatchdogFailed = false
        gmsWatchdogStatus = "Starting GMS No restrictions watchdog..."
        ShizukuOptimizer.startGmsWatchdog(this) { result ->
            result.onSuccess { status ->
                gmsWatchdogStatus = status
            }.onFailure { error ->
                gmsWatchdogFailed = true
                gmsWatchdogStatus = "GMS No restrictions watchdog failed: " +
                    (error.message ?: "unknown error")
            }
        }
    }

    private fun refreshOverwriteStats() {
        overwriteCount = preferences.getLong(SettingProtection.OVERWRITE_COUNT, 0L)
        lastOverwriteAt = preferences.getLong(SettingProtection.LAST_OVERWRITE_AT, 0L)
    }

    private fun refreshCurrentValue() {
        currentValue = Settings.System.getString(contentResolver, SettingProtection.SETTING_KEY)
        settingAvailable = currentValue != null
    }

    private fun findPushAppProtocols(): Map<String, String> {
        val protocolsByPackage = linkedMapOf<String, MutableSet<String>>()
        queryIntentServices(ACTION_FIREBASE_MESSAGING_EVENT)
            .mapNotNull { it.serviceInfo?.packageName }
            .forEach { protocolsByPackage.getOrPut(it) { mutableSetOf() }.add("FCM") }
        queryIntentServices(ACTION_GCM_RECEIVE)
            .mapNotNull { it.serviceInfo?.packageName }
            .forEach { protocolsByPackage.getOrPut(it) { mutableSetOf() }.add("GCM") }
        queryGcmBroadcastReceivers()
            .mapNotNull { it.activityInfo?.packageName }
            .forEach { protocolsByPackage.getOrPut(it) { mutableSetOf() }.add("GCM") }

        return protocolsByPackage.mapValues { (_, protocols) ->
            protocols.sorted().joinToString(" / ")
        }
    }

    @Suppress("DEPRECATION")
    private fun queryIntentServices(action: String): List<ResolveInfo> {
        val intent = Intent(action)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryIntentServices(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            packageManager.queryIntentServices(intent, 0)
        }
    }

    @Suppress("DEPRECATION")
    private fun queryGcmBroadcastReceivers(): List<ResolveInfo> {
        val intent = Intent(ACTION_GCM_RECEIVE)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.queryBroadcastReceivers(intent, PackageManager.ResolveInfoFlags.of(0))
        } else {
            packageManager.queryBroadcastReceivers(intent, 0)
        }
    }

    /**
     * Loads installed apps on [Dispatchers.IO], then publishes the result on the main thread.
     * Cancels any in-progress load before starting a new one.
     *
     * @param resetSelection If true the user's current checkbox selection is replaced with
     *   whatever is currently stored in the system setting (used on first load / package removal).
     *   If false the existing [selectedPackages] is preserved (used on package-added updates so
     *   the user doesn't lose unsaved changes).
     */
    private fun loadAppsAsync(resetSelection: Boolean) {
        if (!settingAvailable) return
        appLoadJob?.cancel()
        appLoadJob = lifecycleScope.launch {
            appsLoading = true
            val (apps, existing) = withContext(Dispatchers.IO) {
                val messagingProtocols = findPushAppProtocols()
                val apps = packageManager.getInstalledApplications(0)
                    .asSequence()
                    .filterNot { it.packageName == packageName }
                    .filter { info ->
                        val isSystem = info.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM != 0
                        !isSystem || packageManager.getLaunchIntentForPackage(info.packageName) != null
                    }
                    .map { info ->
                        InstalledApp(
                            label = packageManager.getApplicationLabel(info).toString(),
                            packageName = info.packageName,
                            icon = info.loadIcon(packageManager)
                                .toBitmap(width = 96, height = 96)
                                .asImageBitmap(),
                            pushProtocol = messagingProtocols[info.packageName],
                        )
                    }
                    .sortedBy { it.label.lowercase(Locale.getDefault()) }
                    .toList()
                val visiblePackages = apps.mapTo(hashSetOf()) { it.packageName }
                val existing = SettingProtection.parsePackageList(
                    Settings.System.getString(contentResolver, SettingProtection.SETTING_KEY),
                ).filterTo(hashSetOf()) { it in visiblePackages }
                Pair(apps, existing)
            }
            // Back on Main — update Compose state atomically
            installedApps = apps
            if (resetSelection) {
                initialSelectedPackages = existing
                selectedPackages = existing
                appSearch = ""
                pickerError = null
            } else {
                // Keep user's current selection; just refresh initialSelectedPackages
                // so the Save button still reflects the latest system-setting baseline
                initialSelectedPackages = existing
                // Drop any selected packages that were uninstalled
                selectedPackages = selectedPackages.filterTo(hashSetOf()) { pkg ->
                    apps.any { it.packageName == pkg }
                }
            }
            appsLoading = false
        }
    }

    private fun saveSelectedApps() {
        if (savingPickerApps) return
        if (!settingAvailable) {
            pickerError = "This device does not expose the required setting key."
            return
        }
        if (!canWriteSettings && !shizukuPermissionGranted) {
            pickerError = "Grant Modify system settings access or Shizuku permission before updating apps."
            return
        }

        val existingPackages = SettingProtection.parsePackageList(
            Settings.System.getString(contentResolver, SettingProtection.SETTING_KEY),
        )
        val visiblePackages = installedApps.mapTo(hashSetOf()) { it.packageName }
        val keptPackages = existingPackages.filter { it !in visiblePackages || it in selectedPackages }
        val addedPackages = selectedPackages.filterNot(existingPackages::contains)
        val updatedPackages = (keptPackages + addedPackages + SettingProtection.GOOGLE_PLAY_SERVICES_PACKAGE)
            .distinct()
        if (updatedPackages == existingPackages) {
            return
        }
        val updatedValue = updatedPackages.joinToString(", ")

        val wasMonitoring = preferences.getBoolean(SettingProtection.MONITORING_ENABLED, false)
        val hadProtectedValue = preferences.getBoolean(SettingProtection.HAS_PROTECTED_VALUE, false)
        val previousProtectedValue = preferences.getString(SettingProtection.PROTECTED_VALUE, null)
        if (wasMonitoring) {
            val saved = preferences.edit()
                .putBoolean(SettingProtection.HAS_PROTECTED_VALUE, true)
                .putString(SettingProtection.PROTECTED_VALUE, updatedValue)
                .commit()
            if (!saved) {
                pickerError = "Could not save the protected list. Try again."
                return
            }
        }

        savingPickerApps = true
        pickerError = null
        updateProtectedSystemSetting(
            updatedValue = updatedValue,
            onSuccess = {
                savingPickerApps = false
                // Refresh initial so the Save button disables again
                initialSelectedPackages = selectedPackages
                if (ShizukuOptimizer.hasPermission()) {
                    confirmShizukuTweaks(
                        packages = updatedPackages,
                        previousPackages = existingPackages,
                    )
                }
            },
            onFailure = { errorMessage ->
                if (wasMonitoring) {
                    preferences.edit(commit = true) {
                        putBoolean(SettingProtection.HAS_PROTECTED_VALUE, hadProtectedValue)
                        putString(SettingProtection.PROTECTED_VALUE, previousProtectedValue)
                    }
                }
                savingPickerApps = false
                pickerError = errorMessage
            },
        )
    }

    private fun openWriteSettingsAccess() {
        val intent = Intent(
            Settings.ACTION_MANAGE_WRITE_SETTINGS,
            Uri.fromParts("package", packageName, null),
        )
        try {
            startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            openAppInfoSettings()
        }
    }

    private fun openAppInfoSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null),
            ),
        )
    }

    private fun requestRequiredPermissionsAndStart() {
        monitoringError = null
        continuePermissionSetup()
    }

    private fun continuePermissionSetup() {
        if (!canWriteSettings && !shizukuPermissionGranted) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                awaitingWriteSettingsReturn = true
                openWriteSettingsAccess()
            } else {
                monitoringError = "NotiFix does not have the write to settings permission."
            }
            return
        }
        if (
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionRequest.launch(Manifest.permission.POST_NOTIFICATIONS)
            return
        }
        startProtection()
    }

    private fun startProtection() {
        if (startingProtection) return
        if (!settingAvailable) {
            monitoringError = "This device does not expose the required setting key."
            return
        }
        if (!canWriteSettings && !shizukuPermissionGranted) {
            monitoringError = "Grant Modify system settings access or Shizuku permission before enabling protection."
            return
        }

        val currentPackages = SettingProtection.parsePackageList(
            Settings.System.getString(contentResolver, SettingProtection.SETTING_KEY),
        )
        if (SettingProtection.GOOGLE_PLAY_SERVICES_PACKAGE in currentPackages) {
            launchMonitorService()
            return
        }

        val updatedValue = (currentPackages + SettingProtection.GOOGLE_PLAY_SERVICES_PACKAGE)
            .joinToString(", ")
        startingProtection = true
        monitoringError = null
        updateProtectedSystemSetting(
            updatedValue = updatedValue,
            onSuccess = {
                startingProtection = false
                launchMonitorService()
            },
            onFailure = { errorMessage ->
                startingProtection = false
                monitoringError = errorMessage
            },
        )
    }

    private fun launchMonitorService() {
        val intent = Intent(this, SettingsMonitorService::class.java)
            .setAction(SettingsMonitorService.ACTION_START)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        monitoringError = null
        isMonitoring = true
        startGmsWatchdogIfNeeded()
    }

    private fun updateProtectedSystemSetting(
        updatedValue: String,
        onSuccess: () -> Unit,
        onFailure: (String) -> Unit,
    ) {
        when (
            val directResult = SettingProtection.tryPutSystemSettingDirect(
                this,
                SettingProtection.SETTING_KEY,
                updatedValue,
            )
        ) {
            SettingProtection.DirectWriteResult.Success -> {
                currentValue = updatedValue
                onSuccess()
            }
            is SettingProtection.DirectWriteResult.Failed -> {
                if (ShizukuOptimizer.hasPermission()) {
                    ShizukuOptimizer.putSystemSetting(
                        context = this,
                        key = SettingProtection.SETTING_KEY,
                        value = updatedValue,
                    ) { result ->
                        result.onSuccess {
                            currentValue = updatedValue
                            onSuccess()
                        }.onFailure { error ->
                            onFailure(
                                "Direct and Shizuku writes to MILLET_NO_RESTRICT_APP failed: " +
                                    (error.message ?: "unknown error"),
                            )
                        }
                    }
                } else {
                    val message = when {
                        directResult.blockedBySystemRestriction ->
                            "Android rejected direct updates to MILLET_NO_RESTRICT_APP: " +
                                (directResult.reason ?: "the setting is protected by the system.")
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.VANILLA_ICE_CREAM ->
                            "Android could not update the Xiaomi setting. Review system settings " +
                                "access and confirm any Android 15+ system prompts."
                        else ->
                            "Android could not update the Xiaomi setting. Check system settings access."
                    }
                    onFailure(message)
                }
            }
        }
    }

    private fun requestShizukuPermission() {
        refreshShizukuState()
        if (!shizukuRunning) {
            shizukuIsError = true
            shizukuStatus = "Start Shizuku before requesting permission."
            return
        }
        if (!shizukuSupported) {
            shizukuIsError = true
            shizukuStatus = "Shizuku v11 or newer is required."
            return
        }
        if (shizukuPermissionGranted) {
            confirmShizukuTweaks()
            return
        }
        Shizuku.requestPermission(ShizukuOptimizer.PERMISSION_REQUEST_CODE)
    }

    /**
     * Shows the warning confirmation dialog before applying Shizuku tweaks.
     * [packages] / [previousPackages] are the arguments that will be handed to
     * [applyShizukuTweaks] once the user confirms.
     */
    private fun confirmShizukuTweaks(
        packages: List<String> = SettingProtection.parsePackageList(currentValue),
        previousPackages: List<String> = previouslyOptimizedPackages,
    ) {
        if (shizukuBusy) return
        tweaksConfirmation = ShizukuTweaksConfirmation(packages, previousPackages)
    }

    private fun applyShizukuTweaks(
        packages: List<String> = SettingProtection.parsePackageList(currentValue),
        previousPackages: List<String> = previouslyOptimizedPackages,
    ) {
        startGmsWatchdogIfNeeded()
        if (shizukuBusy) return
        shizukuBusy = true
        shizukuIsError = false
        shizukuStatus = "Applying Shizuku tweaks..."

        ShizukuOptimizer.applyDiff(this, packages, previousPackages) { result ->
            shizukuBusy = false
            result.onSuccess { summary ->
                // Record the new optimized set so the next call knows what to diff against
                previouslyOptimizedPackages = packages
                if (summary.isFullSuccess) {
                    shizukuIsError = false
                    shizukuStatus = "Applied ${summary.succeededCount} Shizuku commands."
                } else {
                    shizukuIsError = true
                    shizukuStatus = buildString {
                        append("${summary.succeededCount}/${summary.totalCount} commands succeeded.")
                        summary.failureDetails?.let {
                            append('\n')
                            append(it)
                        }
                    }
                }
            }.onFailure { error ->
                shizukuIsError = true
                shizukuStatus = error.message ?: "Failed to run Shizuku commands."
            }
        }
    }

    private fun stopProtection() {
        startService(
            Intent(this, SettingsMonitorService::class.java)
                .setAction(SettingsMonitorService.ACTION_STOP),
        )
        if (shizukuPermissionGranted) {
            ShizukuOptimizer.stopGmsWatchdog(this) { result ->
                result.onFailure { error ->
                    gmsWatchdogFailed = true
                    gmsWatchdogStatus = "Could not stop GMS watchdog: " +
                        (error.message ?: "unknown error")
                }
            }
        }
        gmsWatchdogRequested = false
        gmsWatchdogStatus = null
        isMonitoring = false
        monitoringError = null
    }

    // ── Debloater business logic ───────────────────────────────────────────────

    /**
     * Builds the debloat list. Renders from the local cache first so the list is available
     * immediately, then (optionally) updates the UDA list in the background. The on-screen
     * list is only replaced when the downloaded content actually changed.
     *
     * @param fromNetwork whether to attempt updating the UDA list from the network.
     *   Skipped automatically while the cache is still fresh (see [DebloatListRepository.isStale]).
     * @param forceNetwork bypasses the freshness check and always hits the network
     *   (used by the manual "Refresh UDA list" action).
     */
    private fun loadDebloatList(fromNetwork: Boolean = true, forceNetwork: Boolean = false) {
        if (debloatLoading) return
        debloatLoading = true
        debloatError = null
        lifecycleScope.launch {
            try {
                // Step 1: render from cache so the list is available immediately.
                if (debloatEntriesCache == null) {
                    withContext(Dispatchers.IO) {
                        DebloatListRepository.loadCached(this@MainActivity)?.let { cached ->
                            debloatListJson = cached.first
                            debloatEntriesCache = cached.second
                        }
                    }
                }
                val entries = debloatEntriesCache
                if (entries != null) {
                    debloatApps = withContext(Dispatchers.IO) { buildDebloatApps(entries) }
                }

                // Step 2: refresh in the background, replacing the list only when it changed.
                val shouldFetch = fromNetwork &&
                    (forceNetwork ||
                        debloatListJson == null ||
                        DebloatListRepository.isStale(this@MainActivity))
                if (shouldFetch) {
                    val json = withContext(Dispatchers.IO) { DebloatListRepository.fetchRaw() }
                    if (json != debloatListJson) {
                        val freshEntries = withContext(Dispatchers.IO) { DebloatListRepository.parse(json) }
                        withContext(Dispatchers.IO) { DebloatListRepository.saveCached(this@MainActivity, json) }
                        debloatListJson = json
                        debloatEntriesCache = freshEntries
                        debloatApps = withContext(Dispatchers.IO) { buildDebloatApps(freshEntries) }
                    }
                }
            } catch (error: IOException) {
                if (forceNetwork || debloatApps.isEmpty()) {
                    debloatError = "Could not download the UDA list: ${error.message ?: "network error"}"
                }
            } catch (error: JSONException) {
                if (forceNetwork || debloatApps.isEmpty()) {
                    debloatError = "The UDA list could not be parsed: ${error.message ?: "invalid JSON"}"
                }
            } catch (error: IllegalArgumentException) {
                if (forceNetwork || debloatApps.isEmpty()) {
                    debloatError = "The UDA list contains invalid data: ${error.message ?: "invalid entry"}"
                }
            } catch (error: IllegalStateException) {
                if (forceNetwork || debloatApps.isEmpty()) {
                    debloatError = error.message ?: "Could not load the UDA list."
                }
            } catch (error: SecurityException) {
                debloatError = "Android denied access to the installed package list: ${error.message ?: "permission denied"}"
            } finally {
                debloatLoading = false
            }
        }
    }

    /**
     * Resolves the UDA [entries] against the packages installed on this device.
     * Must be called from a background thread (it queries the package manager and loads icons).
     */
    private fun buildDebloatApps(entries: List<DebloatEntry>): List<DebloatApp> {
        val installedApps = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            packageManager.getInstalledApplications(
                PackageManager.ApplicationInfoFlags.of(PackageManager.MATCH_UNINSTALLED_PACKAGES.toLong()),
            )
        } else {
            @Suppress("DEPRECATION")
            packageManager.getInstalledApplications(PackageManager.MATCH_UNINSTALLED_PACKAGES)
        }
        val applicationsByPackage = installedApps.associateBy(ApplicationInfo::packageName)
        fun toDebloatApp(entry: DebloatEntry, appInfo: ApplicationInfo): DebloatApp {
            val isInstalled = appInfo.flags and ApplicationInfo.FLAG_INSTALLED != 0
            val isSystemApp = appInfo.flags and
                (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            val icon = try {
                appInfo.loadIcon(packageManager).toBitmap(width = 96, height = 96).asImageBitmap()
            } catch (error: RuntimeException) {
                Log.w("MainActivity", "Could not load icon for ${entry.id}", error)
                null
            }
            return DebloatApp(
                entry = entry,
                isInstalled = isInstalled,
                isSystemApp = isSystemApp,
                isDisabled = !appInfo.enabled,
                isRestorable = isSystemApp && !isInstalled,
                label = packageManager.getApplicationLabel(appInfo).toString(),
                icon = icon,
            )
        }
        val listedPackageNames = entries.mapTo(hashSetOf()) { it.id }
        val listedApps = entries.mapNotNull { entry ->
            val appInfo = applicationsByPackage[entry.id] ?: return@mapNotNull null
            toDebloatApp(entry, appInfo).takeIf { it.isInstalled || it.isRestorable }
        }
        val unlistedApps = installedApps.asSequence()
            .filter { appInfo ->
                appInfo.flags and ApplicationInfo.FLAG_INSTALLED != 0 &&
                    appInfo.packageName !in listedPackageNames
            }
            .map { appInfo ->
                toDebloatApp(
                    DebloatEntry(
                        id = appInfo.packageName,
                        list = "Unlisted",
                        description = "",
                        removal = "Unlisted",
                        labels = emptyList(),
                    ),
                    appInfo,
                )
            }
            .toList()
        return (listedApps + unlistedApps).sortedWith(
            compareByDescending<DebloatApp> { it.isInstalled }
                .thenBy { it.label.lowercase(Locale.getDefault()) },
        )
    }

    private fun uninstallPackage(packageName: String) {
        if (!ShizukuOptimizer.hasPermission()) {
            refreshShizukuState()
            debloatError = "Grant Shizuku permission before uninstalling packages."
            return
        }

        debloatUninstalling += packageName
        debloatError = null
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val binder = ShizukuBinderWrapper(SystemServiceHelper.getSystemService("package"))
                val pm = IPackageManager.Stub.asInterface(binder)
                val observer = object : IPackageDeleteObserver.Stub() {
                    override fun packageDeleted(deletedPackageName: String, returnCode: Int) {
                        lifecycleScope.launch(Dispatchers.Main) {
                            debloatUninstalling -= packageName
                            if (returnCode == PACKAGE_DELETE_SUCCEEDED) {
                                debloatError = null
                                // Fast in-cache refresh so the just-uninstalled app disappears.
                                loadDebloatList(fromNetwork = false)
                            } else {
                                debloatError = "Could not uninstall $deletedPackageName: package manager returned status $returnCode."
                            }
                        }
                    }
                }
                pm.deletePackageAsUser(
                    packageName,
                    PackageManager.VERSION_CODE_HIGHEST,
                    observer,
                    0,
                    DELETE_SYSTEM_APP,
                )
            } catch (error: Exception) {
                withContext(Dispatchers.Main) {
                    debloatUninstalling -= packageName
                    debloatError = "Could not uninstall $packageName: ${error.message ?: error.javaClass.simpleName}"
                }
            }
        }
    }

    private fun restorePackage(packageName: String) {
        if (!ShizukuOptimizer.hasPermission()) {
            refreshShizukuState()
            debloatError = "Grant Shizuku permission before restoring packages."
            return
        }
        val app = debloatApps.firstOrNull { it.entry.id == packageName }
        if (app == null) {
            debloatError = "Package $packageName is no longer in the UDA list. Refresh and try again."
            return
        }
        debloatRestoring += packageName
        debloatError = null
        ShizukuOptimizer.restorePackageWithShizuku(
            context = this,
            packageName = packageName,
            isInstalled = app.isInstalled,
        ) { result ->
            debloatRestoring -= packageName
            result.onSuccess {
                debloatError = null
                loadDebloatList(fromNetwork = false)
            }.onFailure { error ->
                debloatError = "Could not restore $packageName: ${error.message ?: "unknown error"}"
            }
        }
    }

    /** Popup filter dialog with independent List, Removal, and Status selections. */
    @Composable
    private fun DebloatFilterDialog(
        expanded: Boolean,
        onDismiss: () -> Unit,
        listOptions: List<String>,
        removalOptions: List<String>,
        selectedFilters: Set<String>,
        showSystemApps: Boolean,
        onShowSystemAppsChange: (Boolean) -> Unit,
        onFilterToggled: (String) -> Unit,
        onClearFilters: () -> Unit,
    ) {
        if (!expanded) return
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text("Filter apps", style = MaterialTheme.typography.titleMedium) },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(0.dp),
                ) {
                    FilterSectionHeader(title = "List")
                    listOptions.forEach { option ->
                        FilterOptionRow(
                            filterValue = "list:$option",
                            label = option,
                            selectedFilters = selectedFilters,
                            onFilterToggled = onFilterToggled,
                        )
                    }
                    FilterSectionHeader(title = "Removal")
                    removalOptions.forEach { option ->
                        FilterOptionRow(
                            filterValue = "removal:$option",
                            label = option,
                            selectedFilters = selectedFilters,
                            onFilterToggled = onFilterToggled,
                        )
                    }
                    FilterSectionHeader(title = "Status")
                    FilterOptionRow(
                        filterValue = "status:installed",
                        label = "Installed",
                        selectedFilters = selectedFilters,
                        onFilterToggled = onFilterToggled,
                    )
                    FilterOptionRow(
                        filterValue = "status:disabled",
                        label = "Disabled",
                        selectedFilters = selectedFilters,
                        onFilterToggled = onFilterToggled,
                    )
                    FilterOptionRow(
                        filterValue = "status:uninstalled",
                        label = "Uninstalled for user",
                        selectedFilters = selectedFilters,
                        onFilterToggled = onFilterToggled,
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { onShowSystemAppsChange(!showSystemApps) }
                            .padding(horizontal = 8.dp, vertical = 0.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Checkbox(checked = showSystemApps, onCheckedChange = onShowSystemAppsChange)
                        Text("Show system apps", style = MaterialTheme.typography.bodySmall)
                    }
                }
            },
            confirmButton = {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(onClick = onClearFilters) { Text("Clear") }
                    TextButton(onClick = onDismiss) { Text("Done") }
                }
            },
        )
    }

    @Composable
    private fun FilterSectionHeader(title: String) {
        Text(
            title,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }

    @Composable
    private fun FilterOptionRow(
        filterValue: String,
        label: String,
        selectedFilters: Set<String>,
        onFilterToggled: (String) -> Unit,
    ) {
        val selected = filterValue in selectedFilters
        val onToggle = { onFilterToggled(filterValue) }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(horizontal = 8.dp, vertical = 0.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Checkbox(checked = selected, onCheckedChange = { onToggle() })
            Text(label, style = MaterialTheme.typography.bodySmall)
        }
    }

    @Composable
    private fun DebloatAppRow(
        app: DebloatApp,
        selected: Boolean,
        busy: Boolean,
        onClick: () -> Unit,
        onToggle: () -> Unit,
    ) {
        val statusText = when {
            app.isRestorable -> "Uninstalled for user"
            app.isDisabled -> "Disabled"
            app.isInstalled && app.isSystemApp -> "System app"
            app.isInstalled -> "User app"
            else -> "Not installed on device"
        }
        val statusColor = when {
            app.isRestorable -> MaterialTheme.colorScheme.onSurfaceVariant
            app.isDisabled -> MaterialTheme.colorScheme.tertiary
            app.isInstalled && app.isSystemApp -> MaterialTheme.colorScheme.error
            app.isInstalled -> MaterialTheme.colorScheme.primary
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
        val packageDetails = if (app.entry.list == "Unlisted") {
            "Unlisted"
        } else {
            "${app.entry.list} · ${app.entry.removal}"
        }
        val removalColor = when (app.entry.removal) {
            "Recommended" -> MaterialTheme.colorScheme.tertiary
            "Advanced" -> MaterialTheme.colorScheme.secondary
            else -> MaterialTheme.colorScheme.error
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(enabled = !busy, onClick = onClick)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            app.icon?.let { icon ->
                Image(bitmap = icon, contentDescription = null, modifier = Modifier.size(40.dp))
            } ?: Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(Icons.Default.Build, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.width(8.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(app.label, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(app.entry.id, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "$statusText · $packageDetails",
                    style = MaterialTheme.typography.labelSmall,
                    color = statusColor,
                )
                if (app.entry.labels.isNotEmpty()) {
                    Text(
                        app.entry.labels.joinToString(" · "),
                        style = MaterialTheme.typography.labelSmall,
                        color = removalColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (app.entry.description.isNotBlank()) {
                    Text(
                        app.entry.description,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (busy) {
                    Text("Working…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                }
            }
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
                enabled = !busy,
            )
        }
    }

    @Composable
    private fun DebloatDetailsDialog(
        app: DebloatApp,
        onDismiss: () -> Unit,
    ) {
        val status = when {
            app.isRestorable -> "Uninstalled for user"
            app.isDisabled -> "Disabled"
            app.isInstalled && app.isSystemApp -> "System app"
            app.isInstalled -> "User app"
            else -> "Not installed on device"
        }
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(app.label, maxLines = 2, overflow = TextOverflow.Ellipsis) },
            text = {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        app.entry.id,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    DebloatDetail("Device status", status)
                    DebloatDetail("UDA list", app.entry.list)
                    app.entry.removal.takeIf(String::isNotBlank)?.let {
                        DebloatDetail("Removal recommendation", it)
                    }
                    app.entry.description.takeIf(String::isNotBlank)?.let {
                        DebloatDetail("Description", it)
                    }
                    app.entry.labels.takeIf(List<String>::isNotEmpty)?.let {
                        DebloatDetail("Labels", it.joinToString(", "))
                    }
                    app.entry.dependencies.takeIf(List<String>::isNotEmpty)?.let {
                        DebloatDetail("Dependencies", it.joinToString(", "))
                    }
                    app.entry.neededBy.takeIf(List<String>::isNotEmpty)?.let {
                        DebloatDetail("Needed by", it.joinToString(", "))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = onDismiss) { Text("Close") }
            },
        )
    }

    @Composable
    private fun DebloatDetail(label: String, value: String) {
        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(value, style = MaterialTheme.typography.bodyMedium)
        }
    }

    @Composable
    private fun PermissionStatusRow(
        label: String,
        granted: Boolean,
        notRequired: Boolean = false,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(label, style = MaterialTheme.typography.bodyMedium)
            Text(
                when {
                    notRequired -> "Not required"
                    granted -> "Granted"
                    else -> "Needed"
                },
                style = MaterialTheme.typography.labelMedium,
                color = if (granted || notRequired) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.error
                },
            )
        }
    }

    @Composable
    private fun InstalledAppRow(
        app: InstalledApp,
        selected: Boolean,
        onToggle: () -> Unit,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Image(
                bitmap = app.icon,
                contentDescription = null,
                modifier = Modifier.size(48.dp),
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(app.label)
                Text(app.packageName, style = MaterialTheme.typography.bodySmall)
                app.pushProtocol?.let { protocol ->
                    Text(
                        protocol,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }
            }
            Checkbox(
                checked = selected,
                onCheckedChange = { onToggle() },
            )
        }
    }
}
