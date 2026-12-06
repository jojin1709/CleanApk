package com.cleanapk.patcher.ui

import android.app.Application
import android.content.Intent
import android.content.pm.PackageInfo
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cleanapk.patcher.DetectedPackage
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.pipeline.ApkExtractor
import com.cleanapk.patcher.pipeline.ApkSignerManager
import com.cleanapk.patcher.pipeline.AppReleaseInfo
import com.cleanapk.patcher.pipeline.AppUpdater
import com.cleanapk.patcher.pipeline.InstallStatus
import com.cleanapk.patcher.pipeline.InstalledAppInfo
import com.cleanapk.patcher.pipeline.PatchSourceConfig
import com.cleanapk.patcher.pipeline.PatchSourcesManager
import com.cleanapk.patcher.pipeline.PatchedBuildItem
import com.cleanapk.patcher.pipeline.PatchedBuildsManager
import com.cleanapk.patcher.pipeline.SessionInstaller
import com.cleanapk.patcher.pipeline.TargetInstallState
import com.cleanapk.patcher.pipeline.ZipAlignRepackager
import com.cleanapk.patcher.ui.screens.checkCleanApkPermissions
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class MainTab {
    Sources,
    PatchApps,
    PatchedBuilds,
    NetworkShield,
    Settings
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
    val targetPackageInfo: PackageInfo? = null,
    val isScanningPackages: Boolean = false,
    val detectedPackages: List<DetectedPackage> = emptyList(),
    val patchSources: List<PatchSourceConfig> = emptyList(),
    val isSyncingSource: Boolean = false,
    val sourceSyncError: String? = null,
    val pendingDeepLinkUrl: String? = null,
    val installedGmsCorePackage: String? = null,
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
    val savedBuilds: List<PatchedBuildItem> = emptyList(),
    val excludedVpnPackages: Set<String> = emptySet(),
    val currentAppVersion: String = "1.0.0",
    val isCheckingUpdate: Boolean = false,
    val latestRelease: AppReleaseInfo? = null,
    val updateDownloadProgress: Float? = null,
    val updateMessage: String? = null,
    val keystoreSha256Hex: String = "",
    val autoExportToDownloads: Boolean = false
)

class CleanApkViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CleanApkUiState())
    val uiState: StateFlow<CleanApkUiState> = _uiState.asStateFlow()

    init {
        val perms = checkCleanApkPermissions(application)
        val excluded = com.cleanapk.patcher.vpn.AdBlockVpnService.getExcludedPackages(application)
        val sources = PatchSourcesManager.loadSources(application)
        val gmsCorePkg = detectInstalledGmsCore(application)
        val prefs = application.getSharedPreferences("cleanapk_settings", android.content.Context.MODE_PRIVATE)
        val autoExport = prefs.getBoolean("auto_export", false)
        val showSystemDefault = prefs.getBoolean("show_system_default", false)
        val ver = AppUpdater.getCurrentVersionName(application)

        _uiState.update {
            it.copy(
                permissionGatePassed = perms.allCriticalGranted,
                excludedVpnPackages = excluded,
                patchSources = sources,
                installedGmsCorePackage = gmsCorePkg,
                currentAppVersion = ver,
                autoExportToDownloads = autoExport,
                showSystemApps = showSystemDefault,
                patchRules = it.patchRules.copy(
                    gmscorePackage = gmsCorePkg ?: "app.revanced.android.gms"
                )
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val sha = runCatching {
                ApkSignerManager.getCleanApkCertSha256(application)
                    .joinToString(":") { b -> "%02X".format(b) }
            }.getOrDefault("Unavailable")
            _uiState.update { it.copy(keystoreSha256Hex = sha) }
        }
        refreshInstalledApps(includeSystem = showSystemDefault)
        refreshPatchedBuilds()
    }

    fun reopenPermissionGate() {
        _uiState.update { it.copy(permissionGatePassed = false) }
    }

    fun toggleAutoExport(enabled: Boolean) {
        getApplication<Application>()
            .getSharedPreferences("cleanapk_settings", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("auto_export", enabled).apply()
        _uiState.update { it.copy(autoExportToDownloads = enabled) }
    }

    fun toggleShowSystemByDefault(enabled: Boolean) {
        getApplication<Application>()
            .getSharedPreferences("cleanapk_settings", android.content.Context.MODE_PRIVATE)
            .edit().putBoolean("show_system_default", enabled).apply()
        toggleShowSystemApps(enabled)
    }

    fun clearTempCache() {
        viewModelScope.launch(Dispatchers.IO) {
            getApplication<Application>().cacheDir.listFiles()?.forEach { it.deleteRecursively() }
            _uiState.update { it.copy(updateMessage = "Temporary cache cleared.") }
        }
    }

    fun checkForAppUpdate() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isCheckingUpdate = true, updateMessage = null) }
            runCatching {
                AppUpdater.checkForUpdate(getApplication())
            }.onSuccess { info ->
                val msg = if (info.isNewer) {
                    "New version ${info.tagName} is available!"
                } else {
                    "You are on the latest version (v${_uiState.value.currentAppVersion})."
                }
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        latestRelease = info,
                        updateMessage = msg
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isCheckingUpdate = false,
                        updateMessage = "Update check failed: ${err.message}"
                    )
                }
            }
        }
    }

    fun downloadAndInstallAppUpdate(release: AppReleaseInfo) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(updateDownloadProgress = 0f, updateMessage = "Downloading ${release.tagName}...") }
            runCatching {
                val apkFile = AppUpdater.downloadApk(getApplication(), release) { progress ->
                    _uiState.update { it.copy(updateDownloadProgress = progress) }
                }
                _uiState.update {
                    it.copy(
                        updateDownloadProgress = null,
                        updateMessage = "Launching installer for ${release.tagName}..."
                    )
                }
                SessionInstaller.installApkSet(
                    context = getApplication(),
                    apks = listOf(apkFile),
                    targetPackageName = getApplication<Application>().packageName
                ) { status ->
                    when (status) {
                        is InstallStatus.Success -> _uiState.update {
                            it.copy(updateMessage = "Updated to ${release.tagName}!")
                        }
                        is InstallStatus.Failure -> _uiState.update {
                            it.copy(updateMessage = "Update install failed: ${status.message}")
                        }
                        is InstallStatus.SignatureConflict -> _uiState.update {
                            it.copy(updateMessage = status.message)
                        }
                    }
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        updateDownloadProgress = null,
                        updateMessage = "Download failed: ${err.message}"
                    )
                }
            }
        }
    }

    private fun detectInstalledGmsCore(context: android.content.Context): String? {
        val candidates = listOf("app.revanced.android.gms", "com.mgoogle.android.gms")
        for (pkg in candidates) {
            val found = runCatching { context.packageManager.getPackageInfo(pkg, 0) }.isSuccess
            if (found) return pkg
        }
        return null
    }

    fun addPatchSource(url: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isSyncingSource = true, sourceSyncError = null) }
            runCatching {
                PatchSourcesManager.fetchAndParseSource(url)
            }.onSuccess { newSrc ->
                val updated = _uiState.value.patchSources.filterNot { it.url == newSrc.url } + newSrc
                PatchSourcesManager.saveSources(getApplication(), updated)
                _uiState.update { it.copy(patchSources = updated, isSyncingSource = false) }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isSyncingSource = false,
                        sourceSyncError = err.message ?: "Failed to fetch source"
                    )
                }
            }
        }
    }

    fun togglePatchSource(id: String) {
        val updated = _uiState.value.patchSources.map {
            if (it.id == id) it.copy(enabled = !it.enabled) else it
        }
        PatchSourcesManager.saveSources(getApplication(), updated)
        _uiState.update { it.copy(patchSources = updated) }
    }

    fun handleDeepLinkSource(url: String) {
        _uiState.update {
            it.copy(
                activeTab = MainTab.Sources,
                pendingDeepLinkUrl = url
            )
        }
    }

    fun dismissDeepLinkSource() {
        _uiState.update { it.copy(pendingDeepLinkUrl = null) }
    }

    fun deletePatchSource(id: String) {
        val updated = _uiState.value.patchSources.filterNot { it.id == id }
        PatchSourcesManager.saveSources(getApplication(), updated)
        _uiState.update { it.copy(patchSources = updated) }
    }

    fun toggleExcludedVpnPackage(packageName: String) {
        _uiState.update { state ->
            val updated = state.excludedVpnPackages.toMutableSet()
            if (!updated.add(packageName)) {
                updated.remove(packageName)
            }
            com.cleanapk.patcher.vpn.AdBlockVpnService.setExcludedPackages(getApplication(), updated)
            state.copy(excludedVpnPackages = updated)
        }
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
                targetPackageInfo = app.packageInfo,
                detectedPackages = emptyList(),
                isScanningPackages = true,
                currentScreen = CleanApkScreen.PatchRules
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val apkFiles = listOf(File(app.sourceDir)) + app.splitSourceDirs.map { File(it) }
            val pkgs = ZipAlignRepackager.scanPackagesAcrossApks(apkFiles)
            _uiState.update { it.copy(detectedPackages = pkgs, isScanningPackages = false) }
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
                targetPackageInfo = null,
                detectedPackages = emptyList(),
                isScanningPackages = true,
                currentScreen = CleanApkScreen.PatchRules
            )
        }
        viewModelScope.launch(Dispatchers.IO) {
            val context = getApplication<Application>()
            val scanTemp = File(context.cacheDir, "cleanapk_scan.apk")
            val pkgs = runCatching {
                context.contentResolver.openInputStream(uri)?.use { input ->
                    scanTemp.outputStream().use { output -> input.copyTo(output) }
                }
                ZipAlignRepackager.scanPackagesAcrossApks(listOf(scanTemp))
            }.getOrDefault(emptyList())
            scanTemp.delete()
            _uiState.update { it.copy(detectedPackages = pkgs, isScanningPackages = false) }
        }
    }

    fun appendCustomPackagePrefix(packagePrefix: String) {
        val normalized = if (packagePrefix.endsWith(".")) packagePrefix else "$packagePrefix."
        _uiState.update { state ->
            val existing = state.patchRules.customPrefixesCsv
                .split(',', ';', '\n')
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            if (existing.any { it.equals(normalized, ignoreCase = true) }) {
                return@update state
            }
            val updatedCsv = (existing + normalized).joinToString(", ")
            state.copy(patchRules = state.patchRules.copy(customPrefixesCsv = updatedCsv))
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
                        targetPackageInfo = extracted.packageInfoHint ?: it.targetPackageInfo
                    )
                }

                // Merge enabled third-party patch sources into effective PatchRules
                val externalPackages = state.patchSources
                    .filter { it.enabled }
                    .flatMap { it.packages }
                val userPrefixes = state.patchRules.customPrefixesCsv
                    .split(',', ';', '\n')
                    .map { it.trim() }
                    .filter { it.isNotEmpty() }
                val mergedPrefixes = (userPrefixes + externalPackages).distinct().joinToString(",")
                val effectiveRules = state.patchRules.copy(customPrefixesCsv = mergedPrefixes)
                if (externalPackages.isNotEmpty()) {
                    appendLog("[PATCH] Loaded ${externalPackages.size} rule(s) from enabled third-party sources.")
                }

                // 2. Patch all classes*.dex (natural numeric order) in base.apk + feature splits
                appendLog("[PATCH] Scanning DEX bytecode with Rust engine...")
                val alignedBaseApk = File(workDir, "base_aligned.apk")
                val baseStats = ZipAlignRepackager.patchAndRepackageBaseApk(
                    inputBaseApk = extracted.baseApk,
                    outputBaseApk = alignedBaseApk,
                    rules = effectiveRules,
                    stripManifest = true,
                    onLog = { appendLog(it) }
                )

                var totalDex = baseStats.dexFilesProcessed
                var totalClasses = baseStats.totalClassesScanned
                var totalPatched = baseStats.totalMethodsPatched
                var totalSkipped = baseStats.totalMethodsSkipped
                val allPatchedMethods = baseStats.patchedMethods.toMutableList()

                // 3. Sign base.apk and patch/sign every split APK permanently into getExternalFilesDir("patched")
                val pkgName = baseStats.renamedPackageName ?: extracted.packageNameHint ?: "external.apk"
                val permanentDir = PatchedBuildsManager.createBuildDirectory(context, pkgName)
                val signedList = mutableListOf<File>()

                val signedBase = File(permanentDir, "base.apk")
                appendLog("[SIGN] Signing base.apk (v1/v2/v3)...")
                ApkSignerManager.signApk(context, alignedBaseApk, signedBase)
                signedList.add(signedBase)

                extracted.splitApks.forEach { splitFile ->
                    val needsRepackage = ZipAlignRepackager.containsDexFiles(splitFile) ||
                        (effectiveRules.enableMicrog && effectiveRules.renamePackageForMicrog)
                    val inputForSigning = if (needsRepackage) {
                        appendLog("[PATCH] Repackaging split ${splitFile.name}...")
                        val alignedSplit = File(workDir, "aligned_${splitFile.name}")
                        val splitStats = ZipAlignRepackager.patchAndRepackageBaseApk(
                            inputBaseApk = splitFile,
                            outputBaseApk = alignedSplit,
                            rules = effectiveRules,
                            stripManifest = false,
                            onLog = { appendLog(it) }
                        )
                        totalDex += splitStats.dexFilesProcessed
                        totalClasses += splitStats.totalClassesScanned
                        totalPatched += splitStats.totalMethodsPatched
                        totalSkipped += splitStats.totalMethodsSkipped
                        allPatchedMethods.addAll(splitStats.patchedMethods)
                        alignedSplit
                    } else {
                        splitFile
                    }
                    val signedSplit = File(permanentDir, splitFile.name)
                    appendLog("[SIGN] Signing ${splitFile.name}...")
                    ApkSignerManager.signApk(context, inputForSigning, signedSplit)
                    signedList.add(signedSplit)
                }

                appendLog(
                    "[PATCH] Total: $totalDex DEX files, " +
                        "$totalClasses classes, " +
                        "$totalPatched patched, " +
                        "$totalSkipped skipped."
                )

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
                        targetPackageName = baseStats.renamedPackageName ?: it.targetPackageName,
                        patchedMethods = allPatchedMethods,
                        latestBuild = savedBuild,
                        signedApks = signedList
                    )
                }
                if (_uiState.value.autoExportToDownloads) {
                    runCatching {
                        val exportedPath = PatchedBuildsManager.exportToDownloads(context, savedBuild)
                        appendLog("[DONE] Auto-exported to $exportedPath")
                    }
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
