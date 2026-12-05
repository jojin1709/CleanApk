package com.cleanapk.patcher.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cleanapk.patcher.PatchRules
import com.cleanapk.patcher.pipeline.ApkExtractor
import com.cleanapk.patcher.pipeline.ApkSignerManager
import com.cleanapk.patcher.pipeline.InstallStatus
import com.cleanapk.patcher.pipeline.InstalledAppInfo
import com.cleanapk.patcher.pipeline.SessionInstaller
import com.cleanapk.patcher.pipeline.ZipAlignRepackager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.io.File

enum class CleanApkScreen {
    AppPicker,
    PatchRules,
    PatchingConsole
}

data class CleanApkUiState(
    val currentScreen: CleanApkScreen = CleanApkScreen.AppPicker,
    val isLoadingApps: Boolean = true,
    val installedApps: List<InstalledAppInfo> = emptyList(),
    val searchQuery: String = "",
    val selectedApp: InstalledAppInfo? = null,
    val externalApkUri: Uri? = null,
    val externalApkLabel: String? = null,
    val patchRules: PatchRules = PatchRules(),
    val consoleLogs: List<String> = emptyList(),
    val isPatching: Boolean = false,
    val patchCompleted: Boolean = false,
    val signedApks: List<File> = emptyList(),
    val targetPackageName: String? = null,
    val isInstalling: Boolean = false,
    val installSuccess: Boolean = false,
    val signatureConflictPackage: String? = null,
    val installError: String? = null
)

class CleanApkViewModel(application: Application) : AndroidViewModel(application) {

    private val _uiState = MutableStateFlow(CleanApkUiState())
    val uiState: StateFlow<CleanApkUiState> = _uiState.asStateFlow()

    init {
        refreshInstalledApps()
    }

    fun refreshInstalledApps() {
        viewModelScope.launch(Dispatchers.IO) {
            _uiState.update { it.copy(isLoadingApps = true) }
            val apps = ApkExtractor.listInstalledUserApps(getApplication())
            _uiState.update { it.copy(installedApps = apps, isLoadingApps = false) }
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
                isPatching = true,
                patchCompleted = false,
                signedApks = emptyList(),
                targetPackageName = app?.packageName,
                isInstalling = false,
                installSuccess = false,
                signatureConflictPackage = null,
                installError = null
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
                    ApkExtractor.copyInstalledApkSet(app, workDir) { appendLog("[EXTRACT] $it") }
                } else {
                    appendLog("[EXTRACT] Target: ${state.externalApkLabel ?: "external.apk"}")
                    ApkExtractor.copyExternalApk(context, extUri!!, workDir) { appendLog("[EXTRACT] $it") }
                }

                // 2. Patch all classes*.dex and zipalign repackage base.apk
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

                // 3. Sign base.apk and every split APK with persistent PKCS12 keystore
                val signedDir = File(workDir, "signed").apply { mkdirs() }
                val signedList = mutableListOf<File>()

                val signedBase = File(signedDir, "base.apk")
                appendLog("[SIGN] Signing base.apk (v1/v2/v3)...")
                ApkSignerManager.signApk(context, alignedBaseApk, signedBase)
                signedList.add(signedBase)

                extracted.splitApks.forEach { splitFile ->
                    val signedSplit = File(signedDir, splitFile.name)
                    appendLog("[SIGN] Signing ${splitFile.name}...")
                    ApkSignerManager.signApk(context, splitFile, signedSplit)
                    signedList.add(signedSplit)
                }

                appendLog("[DONE] All ${signedList.size} APK(s) aligned and signed.")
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
                        signedApks = signedList,
                        targetPackageName = extracted.packageNameHint
                    )
                }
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

    fun installPatchedApks() {
        val state = _uiState.value
        if (state.signedApks.isEmpty() || state.isInstalling) return

        _uiState.update {
            it.copy(
                isInstalling = true,
                installSuccess = false,
                signatureConflictPackage = null,
                installError = null
            )
        }
        appendLog("[INSTALL] Starting PackageInstaller session for ${state.signedApks.size} APK(s)...")

        SessionInstaller.installApkSet(
            context = getApplication(),
            apks = state.signedApks,
            targetPackageName = state.targetPackageName
        ) { status ->
            when (status) {
                is InstallStatus.Success -> {
                    appendLog("[INSTALL] Installation succeeded!")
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
                    appendLog("[INSTALL ERROR] ${status.message}")
                    _uiState.update {
                        it.copy(isInstalling = false, installError = status.message)
                    }
                }
            }
        }
    }

    fun uninstallTargetPackage(packageName: String) {
        appendLog("[UNINSTALL] Requesting uninstall of $packageName...")
        SessionInstaller.launchUninstall(getApplication(), packageName)
    }
}
