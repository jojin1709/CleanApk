package com.cleanapk.patcher.ui

import android.app.Application
import android.graphics.drawable.Drawable
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.pipeline.ApkExtractor
import com.cleanapk.patcher.pipeline.ApkSignerManager
import com.cleanapk.patcher.pipeline.InstallStatus
import com.cleanapk.patcher.pipeline.InstalledAppInfo
import com.cleanapk.patcher.pipeline.PatchedBuildItem
import com.cleanapk.patcher.pipeline.PatchedBuildsManager
import com.cleanapk.patcher.pipeline.SessionInstaller
import com.cleanapk.patcher.pipeline.TargetInstallState
import com.cleanapk.patcher.pipeline.ZipAlignRepackager
import com.cleanapk.patcher.ui.screens.checkCleanApkPermissions
import android.content.Intent
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class MainTab {
    PatchApps,
    PatchedBuilds
}

enum class CleanApkScreen {
    AppPicker,
    PatchRules,
    PatchingConsole
}

data class CleanApkUiState(
    val permissionGatePassed: Boolean = false,
    val activeTab: MainTab = MainTab.PatchApps,
    val currentScreen: CleanApkScreen = CleanApkScreen.AppPicker,
    val showSystemApps: Boolean = false,
    val isLoadingApps: Boolean = true,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val searchQuery: String = "",
    val selectedApp: InstalledAppInfo? = null,
    val externalApkUri: Uri? = null,
    val externalApkLabel: String? = null,
    val targetAppName: String = "",
    val targetPackageName: String? = null,
    val targetVersionName: String? = null,
    val targetTotalSizeBytes: Long = 0L,
    val targetSplitCount: Int = 0,
    val targetIcon: Drawable? = null,
    val patchRules: PatchRules = PatchRules(),
    val consoleLogs: List<String> = emptyList(),
    val patchedMethods: List<String> = emptyList(),
    val isPatching: Boolean = false,
    val patchCompleted: Boolean = false,
    val latestBuild: PatchedBuildItem? = null,
    val signedApks: List<File> = emptyList(),
    val isWaitingForUninstall: Boolean = false,
    val pendingInstallApks: List<File> = emptyList(),
    val pendingInstallPackage: String? = null,
    val isInstalling: Boolean = false,
    val installSuccess: Boolean = false,
    val signatureConflictPackage: String? = null,
    val installError: String? = null,
    val exportMessage: String? = null,
    val savedBuilds: List<PatchedBuildItem> = emptyList()
)

class CleanApkViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CleanApkUiState())
    val uiState: StateFlow<CleanApkUiState> = _uiState.asStateFlow()

    init {
        val perms = checkCleanApkPermissions(application)
        _uiState.update { it.copy(permissionGatePassed = perms.allCriticalGranted) }
        refreshInstalledApps(includeSystem = false)
        refreshPatchedBuilds()
    }

    fun dismissPermissionGate() {
        _uiState.update { it.copy(permissionGatePassed = true) }
    }

    fun selectTab(tab: MainTab) {
        _uiState.update { it.copy(activeTab = tab, exportMessage = null) }
        if (tab == MainTab.PatchedBuilds) {
            refreshPatchedBuilds()
        }
    }

    fun toggleShowSystemApps(showSystem: Boolean) {
        if (_uiState.value.showSystemApps == showSystem) return
        _uiState.update { it.copy(showSystemApps = showSystem) }
        refreshInstalledApps(includeSystem = showSystem)
    }

    fun refreshInstalledApps(includeSystem: Boolean = _uiState.value.showSystemApps) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoadingApps = true) }
            val apps = ApkExtractor.listInstalledApps(getApplication(), includeSystemApps = includeSystem)
            _uiState.update { it.copy(installedApps = apps, isLoadingApps = false) }
        }
    }

    fun refreshPatchedBuilds() {
        viewModelScope.launch(Dispatchers.IO) {
            val builds = PatchedBuildsManager.listPatchedBuilds(getApplication())
            _uiState.update { it.copy(savedBuilds = builds) }
        }
    }

    fun onSearchQueryChange(query: String) {
        _uiState.update { it.copy(searchQuery = query) }
    }

    fun selectInstalledApp(app: InstalledAppInfo) {
        _uiState.update {
            it.copy(
                selectedApp = app,
                externalApkUri = null,
                externalApkLabel = null,
                targetAppName = app.appName,
                targetPackageName = app.packageName,
                targetVersionName = app.versionName,
                targetTotalSizeBytes = app.totalSizeBytes,
                targetSplitCount = app.splitCount,
                targetIcon = app.icon,
                currentScreen = CleanApkScreen.PatchRules
            )
        }
    }

    fun selectExternalApk(uri: Uri, displayName: String) {
        _uiState.update {
            it.copy(
                selectedApp = null,
                externalApkUri = uri,
                externalApkLabel = displayName,
                targetAppName = displayName,
                targetPackageName = null,
                targetVersionName = null,
                targetTotalSizeBytes = 0L,
                targetSplitCount = 0,
                targetIcon = null,
                currentScreen = CleanApkScreen.PatchRules
            )
        }
    }

    fun navigateTo(screen: CleanApkScreen) {
        _uiState.update { it.copy(currentScreen = screen) }
    }

    fun updateRules(transform: (PatchRules) -> PatchRules) {
        _uiState.update { it.copy(patchRules = transform(it.patchRules)) }
    }

    private fun appendLog(line: String) {
        _uiState.update { state ->
            state.copy(consoleLogs = state.consoleLogs + line)
        }
    }

    fun startPatching() {
        val state = _uiState.value
        val app = state.selectedApp
        val extUri = state.externalApkUri
        if (app == null && extUri == null) return

        _uiState.update {
            it.copy(
                currentScreen = CleanApkScreen.PatchingConsole,
                consoleLogs = listOf("[INIT] Preparing CleanApk workspace..."),
                patchedMethods = emptyList(),
                isPatching = true,
                patchCompleted = false,
                latestBuild = null,
                signedApks = emptyList(),
                isInstalling = false,
                installSuccess = false,
                signatureConflictPackage = null,
                installError = null,
                exportMessage = null
            )
        }

        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val workDir = File(context.cacheDir, "cleanapk_work")
            workDir.deleteRecursively()
            workDir.mkdirs()

            try {
                // 1. Extract base.apk + splits
                val extracted = if (app != null) {
                    appendLog("[EXTRACT] Target: ${app.appName} (${app.packageName})")
                    ApkExtractor.copyInstalledApkSet(app, workDir) { appendLog(it) }
                } else {
                    appendLog("[EXTRACT] Target: ${state.externalApkLabel ?: "external.apk"}")
                    ApkExtractor.copyExternalApk(context, extUri!!, workDir) { appendLog(it) }
                }

                _uiState.update {
                    it.copy(
                        targetAppName = extracted.appNameHint ?: it.targetAppName,
                        targetPackageName = extracted.packageNameHint ?: it.targetPackageName,
                        targetVersionName = extracted.versionNameHint ?: it.targetVersionName,
                        targetTotalSizeBytes = extracted.totalSizeBytes,
                        targetSplitCount = extracted.splitApks.size,
                        targetIcon = extracted.iconHint ?: it.targetIcon
                    )
                }

                // 2. Patch all classes*.dex (natural numeric order) and zipalign repackage base.apk
                appendLog("[PATCH] Scanning DEX bytecode with Rust engine...")
                val alignedBaseApk = File(workDir, "base_aligned.apk")
                val stats = ZipAlignRepackager.patchAndRepackageBaseApk(
                    inputBaseApk = extracted.baseApk,
                    outputBaseApk = alignedBaseApk,
                    rules = state.patchRules,
                    onLog = { appendLog(it) }
                )
                appendLog(
                    "[PATCH] Summary: ${stats.dexFilesProcessed} DEX files, " +
                        "${stats.totalClassesScanned} classes, " +
                        "${stats.totalMethodsPatched} patched, " +
                        "${stats.totalMethodsSkipped} skipped."
                )

                // 3. Sign base.apk and every split APK permanently into getExternalFilesDir("patched")
                val pkgName = extracted.packageNameHint ?: "external.apk"
                val permanentDir = PatchedBuildsManager.createBuildDirectory(context, pkgName)
                val signedList = mutableListOf<File>()

                val signedBase = File(permanentDir, "base.apk")
                appendLog("[SIGN] Signing base.apk (v1/v2/v3)...")
                ApkSignerManager.signApk(context, alignedBaseApk, signedBase)
                signedList.add(signedBase)

                extracted.splitApks.forEach { splitFile ->
                    val signedSplit = File(permanentDir, splitFile.name)
                    appendLog("[SIGN] Signing ${splitFile.name}...")
                    ApkSignerManager.signApk(context, splitFile, signedSplit)
                    signedList.add(signedSplit)
                }

                val savedBuild = PatchedBuildsManager.saveMetadata(
                    buildDir = permanentDir,
                    appName = extracted.appNameHint ?: state.targetAppName,
                    packageName = pkgName,
                    versionName = extracted.versionNameHint ?: "1.0",
                    apkFiles = signedList
                )

                // Clean up temporary cache copy
                workDir.deleteRecursively()

                appendLog("[DONE] Saved ${signedList.size} signed APK(s) to ${permanentDir.name}.")
                if (extracted.packageNameHint != null) {
                    appendLog(
                        "[NOTE] If ${extracted.packageNameHint} is already installed with its original " +
                            "signature, uninstall it first to avoid INSTALL_FAILED_UPDATE_INCOMPATIBLE."
                    )
                }

                _uiState.update {
                    it.copy(
                        isPatching = false,
                        patchCompleted = true,
                        patchedMethods = stats.patchedMethods,
                        latestBuild = savedBuild,
                        signedApks = signedList
                    )
                }
                refreshPatchedBuilds()
            } catch (t: Throwable) {
                appendLog("[ERROR] ${t.message ?: t.javaClass.simpleName}")
                _uiState.update {
                    it.copy(
                        isPatching = false,
                        patchCompleted = false,
                        installError = t.message ?: "Patching failed"
                    )
                }
            }
        }
    }

    fun handleSmartInstall(
        apks: List<File> = _uiState.value.signedApks,
        packageName: String? = _uiState.value.targetPackageName,
        launchUninstallIntent: (Intent) -> Unit
    ) {
        if (apks.isEmpty() || _uiState.value.isInstalling || _uiState.value.isWaitingForUninstall) return

        val context = getApplication<Application>()
        viewModelScope.launch(Dispatchers.IO) {
            val installState = SessionInstaller.checkInstallState(context, packageName)
            when (installState) {
                TargetInstallState.NotInstalled -> {
                    installPatchedApks(apks, packageName)
                }
                TargetInstallState.InstalledSameSignature -> {
                    appendLog("[INSTALL] Same CleanApk signature detected; updating in-place (app data preserved)...")
                    installPatchedApks(apks, packageName)
                }
                TargetInstallState.InstalledDifferentSignature -> {
                    val pkg = packageName!!
                    appendLog("[UNINSTALL] Different signature detected for $pkg. Launching uninstall...")
                    _uiState.update {
                        it.copy(
                            isWaitingForUninstall = true,
                            pendingInstallApks = apks,
                            pendingInstallPackage = pkg,
                            installError = null,
                            signatureConflictPackage = null
                        )
                    }
                    launchUninstallIntent(SessionInstaller.createUninstallIntent(pkg))
                }
            }
        }
    }

    fun onUninstallActivityReturned() {
        val state = _uiState.value
        val pkg = state.pendingInstallPackage
        val apks = state.pendingInstallApks
        if (!state.isWaitingForUninstall || pkg == null || apks.isEmpty()) return

        viewModelScope.launch(Dispatchers.IO) {
            // Brief wait for PackageManager to flush removal
            var stillInstalled = SessionInstaller.checkInstallState(getApplication(), pkg) != TargetInstallState.NotInstalled
            if (stillInstalled) {
                delay(350)
                stillInstalled = SessionInstaller.checkInstallState(getApplication(), pkg) != TargetInstallState.NotInstalled
            }

            if (!stillInstalled) {
                appendLog("[UNINSTALL] Original app removed. Auto-launching PackageInstaller...")
                _uiState.update {
                    it.copy(
                        isWaitingForUninstall = false,
                        pendingInstallApks = emptyList(),
                        pendingInstallPackage = null
                    )
                }
                installPatchedApks(apks, pkg)
            } else {
                appendLog("[WARN] Uninstall was canceled or incomplete; original app is still installed.")
                _uiState.update {
                    it.copy(
                        isWaitingForUninstall = false,
                        pendingInstallApks = emptyList(),
                        pendingInstallPackage = null,
                        installError = "Original app must be uninstalled before installing the patched APK."
                    )
                }
            }
        }
    }

    fun installPatchedApks(
        apks: List<File> = _uiState.value.signedApks,
        packageName: String? = _uiState.value.targetPackageName
    ) {
        if (apks.isEmpty() || _uiState.value.isInstalling) return

        _uiState.update {
            it.copy(
                isInstalling = true,
                installSuccess = false,
                signatureConflictPackage = null,
                installError = null
            )
        }
        appendLog("[INSTALL] Starting PackageInstaller session for ${apks.size} APK(s)...")

        SessionInstaller.installApkSet(
            context = getApplication(),
            apks = apks,
            targetPackageName = packageName
        ) { status ->
            when (status) {
                is InstallStatus.Success -> {
                    appendLog("[DONE] Installation succeeded!")
                    _uiState.update {
                        it.copy(isInstalling = false, installSuccess = true)
                    }
                }
                is InstallStatus.SignatureConflict -> {
                    appendLog("[CONFLICT] ${status.message}")
                    _uiState.update {
                        it.copy(
                            isInstalling = false,
                            signatureConflictPackage = status.packageName,
                            installError = status.message
                        )
                    }
                }
                is InstallStatus.Failure -> {
                    appendLog("[ERROR] Install failed (code=${status.statusCode}): ${status.message}")
                    _uiState.update {
                        it.copy(isInstalling = false, installError = status.message)
                    }
                }
            }
        }
    }

    fun exportBuildToDownloads(build: PatchedBuildItem) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                PatchedBuildsManager.exportToDownloads(getApplication(), build)
            }.onSuccess { savedPath ->
                appendLog("[DONE] Exported to $savedPath")
                _uiState.update { it.copy(exportMessage = "Saved to $savedPath") }
            }.onFailure { err ->
                appendLog("[ERROR] Export failed: ${err.message}")
                _uiState.update { it.copy(exportMessage = "Export failed: ${err.message}") }
            }
        }
    }

    fun deleteBuild(build: PatchedBuildItem) {
        viewModelScope.launch(Dispatchers.IO) {
            PatchedBuildsManager.deletePatchedBuild(build)
            refreshPatchedBuilds()
        }
    }

    fun uninstallTargetPackage(packageName: String) {
        appendLog("[UNINSTALL] Requesting uninstall of $packageName...")
        SessionInstaller.launchUninstall(getApplication(), packageName)
    }
}
