package com.cleanapk.patcher

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Inventory2
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
import com.cleanapk.patcher.ui.theme.CleanApkTheme
import com.cleanapk.patcher.vpn.AdBlockVpnService

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT)
        )
        setContent {
            CleanApkTheme {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background
                ) {
                    CleanApkApp()
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CleanApkApp(viewModel: CleanApkViewModel = viewModel()) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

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

    val isRootView = state.activeTab == MainTab.PatchedBuilds ||
        state.activeTab == MainTab.NetworkShield ||
        state.currentScreen == CleanApkScreen.AppPicker

    val title = when {
        state.activeTab == MainTab.PatchedBuilds -> "CleanApk • Patched Builds"
        state.activeTab == MainTab.NetworkShield -> "CleanApk • Network Shield"
        state.currentScreen == CleanApkScreen.AppPicker -> "CleanApk • Select App"
        state.currentScreen == CleanApkScreen.PatchRules -> "CleanApk • Patch Rules"
        else -> "CleanApk • Console"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (!isRootView && !state.isPatching) {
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
        },
        bottomBar = {
            if (isRootView) {
                NavigationBar {
                    NavigationBarItem(
                        selected = state.activeTab == MainTab.PatchApps,
                        onClick = { viewModel.selectTab(MainTab.PatchApps) },
                        icon = { Icon(Icons.Default.Build, contentDescription = "Patch Apps") },
                        label = { Text("Patch Apps") }
                    )
                    NavigationBarItem(
                        selected = state.activeTab == MainTab.PatchedBuilds,
                        onClick = { viewModel.selectTab(MainTab.PatchedBuilds) },
                        icon = { Icon(Icons.Default.Inventory2, contentDescription = "Patched Builds") },
                        label = { Text("Patched Builds") }
                    )
                    NavigationBarItem(
                        selected = state.activeTab == MainTab.NetworkShield,
                        onClick = { viewModel.selectTab(MainTab.NetworkShield) },
                        icon = { Icon(Icons.Default.Shield, contentDescription = "Network Shield") },
                        label = { Text("Network Shield") }
                    )
                }
            }
        }
    ) { innerPadding ->
        if (state.activeTab == MainTab.NetworkShield) {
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
                },
                modifier = Modifier.padding(innerPadding)
            )
        } else if (state.activeTab == MainTab.PatchedBuilds) {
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
                onDeleteBuild = viewModel::deleteBuild,
                modifier = Modifier.padding(innerPadding)
            )
        } else {
            when (state.currentScreen) {
                CleanApkScreen.AppPicker -> {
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
                        },
                        modifier = Modifier.padding(innerPadding)
                    )
                }

                CleanApkScreen.PatchRules -> {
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
                        onStartPatching = viewModel::startPatching,
                        modifier = Modifier.padding(innerPadding)
                    )
                }

                CleanApkScreen.PatchingConsole -> {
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
                        onUninstallOriginalClick = viewModel::uninstallTargetPackage,
                        modifier = Modifier.padding(innerPadding)
                    )
                }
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
