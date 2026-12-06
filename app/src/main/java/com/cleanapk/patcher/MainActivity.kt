package com.cleanapk.patcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Apps
import androidx.compose.material.icons.filled.Extension
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cleanapk.patcher.ui.CleanApkScreen
import com.cleanapk.patcher.ui.CleanApkViewModel
import com.cleanapk.patcher.ui.MainTab
import com.cleanapk.patcher.ui.screens.AppPickerScreen
import com.cleanapk.patcher.ui.screens.NetworkShieldScreen
import com.cleanapk.patcher.ui.screens.PatchRulesScreen
import com.cleanapk.patcher.ui.screens.PatchedBuildsScreen
import com.cleanapk.patcher.ui.screens.PatchingConsoleScreen
import com.cleanapk.patcher.ui.screens.PermissionGateScreen
import com.cleanapk.patcher.ui.screens.SettingsScreen
import com.cleanapk.patcher.ui.screens.SourcesScreen
import com.cleanapk.patcher.ui.theme.CleanApkTheme
import com.cleanapk.patcher.vpn.AdBlockVpnService

class MainActivity : ComponentActivity() {
    private val deepLinkEvents = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        deepLinkEvents.value = extractAddSourceUrl(intent)
        setContent {
            CleanApkTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    val pendingLink by deepLinkEvents.collectAsState()
                    CleanApkApp(
                        initialDeepLinkUrl = pendingLink,
                        onDeepLinkConsumed = { deepLinkEvents.value = null }
                    )
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        extractAddSourceUrl(intent)?.let { url ->
            deepLinkEvents.value = url
        }
    }

    private fun extractAddSourceUrl(intent: Intent?): String? {
        val data = intent?.data ?: return null
        val scheme = data.scheme?.lowercase()
        if (scheme == "cleanapk" || scheme == "morphe" ||
            (scheme == "https" && data.host == "morphe.software")
        ) {
            return data.getQueryParameter("url")
                ?: data.getQueryParameter("source")
                ?: data.getQueryParameter("bundle")
                ?: data.getQueryParameter("repo")
                ?: data.toString()
        }
        return null
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanApkApp(
    initialDeepLinkUrl: String? = null,
    onDeepLinkConsumed: () -> Unit = {},
    viewModel: CleanApkViewModel = viewModel()
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(initialDeepLinkUrl) {
        if (!initialDeepLinkUrl.isNullOrBlank()) {
            viewModel.handleDeepLinkSource(initialDeepLinkUrl)
            onDeepLinkConsumed()
        }
    }

    val apkPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri: Uri? ->
        if (uri != null) {
            val label = queryDisplayName(context, uri) ?: "external.apk"
            viewModel.selectExternalApk(uri, label)
        }
    }

    val uninstallLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.onUninstallActivityReturned()
    }

    val vpnStats by AdBlockVpnService.stats.collectAsState()

    val vpnPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            context.startService(
                Intent(context, AdBlockVpnService::class.java).apply {
                    action = AdBlockVpnService.ACTION_START
                }
            )
        }
    }

    if (!state.permissionGatePassed) {
        PermissionGateScreen(onContinue = viewModel::dismissPermissionGate)
        return
    }

    val isRootView = state.activeTab != MainTab.PatchApps ||
        state.currentScreen == CleanApkScreen.AppPicker

    val showTopBar = !(isRootView && state.activeTab == MainTab.PatchApps)

    val title = when {
        state.activeTab == MainTab.Sources -> "Patch Sources"
        state.activeTab == MainTab.PatchedBuilds -> "Patched Builds"
        state.activeTab == MainTab.NetworkShield -> "Network Shield"
        state.activeTab == MainTab.Settings -> "Settings"
        state.currentScreen == CleanApkScreen.PatchRules -> "Patch Rules"
        else -> "Patching Console"
    }

    Scaffold(
        topBar = {
            if (showTopBar) {
                TopAppBar(
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    ),
                    title = { Text(title) },
                    navigationIcon = {
                        if (state.activeTab == MainTab.PatchedBuilds) {
                            IconButton(onClick = { viewModel.selectTab(MainTab.Settings) }) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        } else if (!isRootView && !state.isPatching) {
                            IconButton(
                                onClick = {
                                    val prev = when (state.currentScreen) {
                                        CleanApkScreen.PatchRules -> CleanApkScreen.AppPicker
                                        CleanApkScreen.PatchingConsole -> CleanApkScreen.PatchRules
                                        CleanApkScreen.AppPicker -> CleanApkScreen.AppPicker
                                    }
                                    viewModel.navigateTo(prev)
                                }
                            ) {
                                Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                            }
                        }
                    }
                )
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when {
                state.activeTab == MainTab.Sources -> {
                    SourcesScreen(
                        patchSources = state.patchSources,
                        isSyncingSource = state.isSyncingSource,
                        sourceSyncError = state.sourceSyncError,
                        pendingDeepLinkUrl = state.pendingDeepLinkUrl,
                        onDismissDeepLink = viewModel::dismissDeepLinkSource,
                        onAddPatchSource = viewModel::addPatchSource,
                        onTogglePatchSource = viewModel::togglePatchSource,
                        onDeletePatchSource = viewModel::deletePatchSource
                    )
                }

                state.activeTab == MainTab.NetworkShield -> {
                    NetworkShieldScreen(
                        stats = vpnStats,
                        installedApps = state.installedApps,
                        excludedPackages = state.excludedVpnPackages,
                        onToggleExcludedPackage = viewModel::toggleExcludedVpnPackage,
                        onToggleShield = {
                            if (vpnStats.isRunning) {
                                context.startService(
                                    Intent(context, AdBlockVpnService::class.java).apply {
                                        action = AdBlockVpnService.ACTION_STOP
                                    }
                                )
                            } else {
                                val prepIntent = VpnService.prepare(context)
                                if (prepIntent != null) {
                                    vpnPermissionLauncher.launch(prepIntent)
                                } else {
                                    context.startService(
                                        Intent(context, AdBlockVpnService::class.java).apply {
                                            action = AdBlockVpnService.ACTION_START
                                        }
                                    )
                                }
                            }
                        }
                    )
                }

                state.activeTab == MainTab.Settings -> {
                    SettingsScreen(
                        currentVersion = state.currentAppVersion,
                        isCheckingUpdate = state.isCheckingUpdate,
                        latestRelease = state.latestRelease,
                        updateDownloadProgress = state.updateDownloadProgress,
                        updateMessage = state.updateMessage,
                        savedBuildsCount = state.savedBuilds.size,
                        installedGmsCorePackage = state.installedGmsCorePackage,
                        keystoreSha256Hex = state.keystoreSha256Hex,
                        autoExportToDownloads = state.autoExportToDownloads,
                        showSystemAppsByDefault = state.showSystemApps,
                        onCheckForUpdate = viewModel::checkForAppUpdate,
                        onDownloadAndInstallUpdate = viewModel::downloadAndInstallAppUpdate,
                        onOpenPatchedBuilds = { viewModel.selectTab(MainTab.PatchedBuilds) },
                        onOpenPermissionsSetup = viewModel::reopenPermissionGate,
                        onClearCache = viewModel::clearTempCache,
                        onToggleAutoExport = viewModel::toggleAutoExport,
                        onToggleShowSystemByDefault = viewModel::toggleShowSystemByDefault
                    )
                }

                state.activeTab == MainTab.PatchedBuilds -> {
                    PatchedBuildsScreen(
                        builds = state.savedBuilds,
                        exportMessage = state.exportMessage,
                        isInstalling = state.isInstalling,
                        onInstallBuild = { build ->
                            viewModel.handleSmartInstall(
                                apks = build.apkFiles,
                                packageName = build.packageName,
                                launchUninstallIntent = { uninstallLauncher.launch(it) }
                            )
                        },
                        onExportBuild = viewModel::exportBuildToDownloads,
                        onDeleteBuild = viewModel::deleteBuild
                    )
                }

                state.currentScreen == CleanApkScreen.AppPicker -> {
                    AppPickerScreen(
                        apps = state.installedApps,
                        searchQuery = state.searchQuery,
                        showSystemApps = state.showSystemApps,
                        isLoading = state.isLoadingApps,
                        onSearchQueryChange = viewModel::onSearchQueryChange,
                        onToggleShowSystemApps = viewModel::toggleShowSystemApps,
                        onSelectApp = viewModel::selectInstalledApp,
                        onPickExternalApk = {
                            apkPickerLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                        }
                    )
                }

                state.currentScreen == CleanApkScreen.PatchRules -> {
                    PatchRulesScreen(
                        appName = state.targetAppName,
                        packageName = state.targetPackageName,
                        versionName = state.targetVersionName,
                        totalSizeBytes = state.targetTotalSizeBytes,
                        splitCount = state.targetSplitCount,
                        packageInfo = state.targetPackageInfo,
                        rules = state.patchRules,
                        detectedPackages = state.detectedPackages,
                        isScanningPackages = state.isScanningPackages,
                        patchSources = state.patchSources,
                        isSyncingSource = state.isSyncingSource,
                        sourceSyncError = state.sourceSyncError,
                        installedGmsCorePackage = state.installedGmsCorePackage,
                        onRulesChange = viewModel::updateRules,
                        onAddCustomPackage = viewModel::appendCustomPackagePrefix,
                        onAddPatchSource = viewModel::addPatchSource,
                        onTogglePatchSource = viewModel::togglePatchSource,
                        onDeletePatchSource = viewModel::deletePatchSource,
                        onStartPatching = viewModel::startPatching
                    )
                }

                else -> {
                    PatchingConsoleScreen(
                        appName = state.targetAppName,
                        packageName = state.targetPackageName,
                        versionName = state.targetVersionName,
                        totalSizeBytes = state.targetTotalSizeBytes,
                        splitCount = state.targetSplitCount,
                        packageInfo = state.targetPackageInfo,
                        logs = state.consoleLogs,
                        patchedMethods = state.patchedMethods,
                        isPatching = state.isPatching,
                        patchCompleted = state.patchCompleted,
                        isWaitingForUninstall = state.isWaitingForUninstall,
                        isInstalling = state.isInstalling,
                        installSuccess = state.installSuccess,
                        signatureConflictPackage = state.signatureConflictPackage,
                        installError = state.installError,
                        exportMessage = state.exportMessage,
                        onInstallClick = {
                            viewModel.handleSmartInstall(
                                launchUninstallIntent = { uninstallLauncher.launch(it) }
                            )
                        },
                        onExportClick = {
                            state.latestBuild?.let { viewModel.exportBuildToDownloads(it) }
                        },
                        onUninstallOriginalClick = viewModel::uninstallTargetPackage
                    )
                }
            }

            // Morphe-style floating pill bottom navigation bar
            if (isRootView) {
                FloatingPillBottomBar(
                    activeTab = state.activeTab,
                    onSelectTab = viewModel::selectTab,
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .navigationBarsPadding()
                        .padding(horizontal = 20.dp, vertical = 12.dp)
                )
            }
        }
    }
}

@Composable
private fun FloatingPillBottomBar(
    activeTab: MainTab,
    onSelectTab: (MainTab) -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        shape = RoundedCornerShape(32.dp),
        color = Color(0xFF1A2028),
        border = BorderStroke(1.dp, Color(0xFF2B3544)),
        shadowElevation = 10.dp,
        modifier = modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically
        ) {
            PillNavItem(
                label = "Sources",
                icon = Icons.Default.Extension,
                selected = activeTab == MainTab.Sources,
                onClick = { onSelectTab(MainTab.Sources) },
                modifier = Modifier.weight(1f)
            )
            PillNavItem(
                label = "Apps",
                icon = Icons.Default.Apps,
                selected = activeTab == MainTab.PatchApps,
                onClick = { onSelectTab(MainTab.PatchApps) },
                modifier = Modifier.weight(1f)
            )
            PillNavItem(
                label = "Shield",
                icon = Icons.Default.Shield,
                selected = activeTab == MainTab.NetworkShield,
                onClick = { onSelectTab(MainTab.NetworkShield) },
                modifier = Modifier.weight(1f)
            )
            PillNavItem(
                label = "Settings",
                icon = Icons.Default.Settings,
                selected = activeTab == MainTab.Settings || activeTab == MainTab.PatchedBuilds,
                onClick = { onSelectTab(MainTab.Settings) },
                modifier = Modifier.weight(1f)
            )
        }
    }
}

@Composable
private fun PillNavItem(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bgColor = if (selected) Color(0xFF0E3E4B) else Color.Transparent
    val contentColor = if (selected) Color(0xFF34D399) else Color(0xFF94A3B8)

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(24.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 6.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Surface(
            shape = RoundedCornerShape(20.dp),
            color = bgColor
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = label,
                    tint = contentColor,
                    modifier = Modifier.size(20.dp)
                )
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    color = contentColor
                )
            }
        }
    }
}

private fun queryDisplayName(context: android.content.Context, uri: Uri): String? {
    context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
        if (cursor.moveToFirst()) {
            val idx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (idx >= 0) return cursor.getString(idx)
        }
    }
    return uri.lastPathSegment
}
