package com.cleanapk.patcher

import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.compose.viewModel
import com.cleanapk.patcher.ui.CleanApkScreen
import com.cleanapk.patcher.ui.CleanApkViewModel
import com.cleanapk.patcher.ui.screens.AppPickerScreen
import com.cleanapk.patcher.ui.screens.PatchRulesScreen
import com.cleanapk.patcher.ui.screens.PatchingConsoleScreen

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            CleanApkTheme {
                CleanApkApp()
            }
        }
    }
}

@Composable
private fun CleanApkTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val colorScheme = when {
        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> darkColorScheme()
        else -> lightColorScheme()
    }
    MaterialTheme(colorScheme = colorScheme, content = content)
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

    val title = when (state.currentScreen) {
        CleanApkScreen.AppPicker -> "CleanApk • Select App"
        CleanApkScreen.PatchRules -> "CleanApk • Patch Rules"
        CleanApkScreen.PatchingConsole -> "CleanApk • Console"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(title) },
                navigationIcon = {
                    if (state.currentScreen != CleanApkScreen.AppPicker && !state.isPatching) {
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
    ) { innerPadding ->
        when (state.currentScreen) {
            CleanApkScreen.AppPicker -> {
                AppPickerScreen(
                    apps = state.installedApps,
                    searchQuery = state.searchQuery,
                    isLoading = state.isLoadingApps,
                    onSearchQueryChange = viewModel::onSearchQueryChange,
                    onSelectApp = viewModel::selectInstalledApp,
                    onPickExternalApk = {
                        apkPickerLauncher.launch(arrayOf("application/vnd.android.package-archive", "*/*"))
                    },
                    modifier = Modifier.padding(innerPadding)
                )
            }

            CleanApkScreen.PatchRules -> {
                PatchRulesScreen(
                    selectedApp = state.selectedApp,
                    externalApkLabel = state.externalApkLabel,
                    rules = state.patchRules,
                    onRulesChange = viewModel::updateRules,
                    onStartPatching = viewModel::startPatching,
                    modifier = Modifier.padding(innerPadding)
                )
            }

            CleanApkScreen.PatchingConsole -> {
                PatchingConsoleScreen(
                    logs = state.consoleLogs,
                    isPatching = state.isPatching,
                    patchCompleted = state.patchCompleted,
                    isInstalling = state.isInstalling,
                    installSuccess = state.installSuccess,
                    targetPackageName = state.targetPackageName,
                    signatureConflictPackage = state.signatureConflictPackage,
                    installError = state.installError,
                    onInstallClick = viewModel::installPatchedApks,
                    onUninstallOriginalClick = viewModel::uninstallTargetPackage,
                    modifier = Modifier.padding(innerPadding)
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
