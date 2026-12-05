package com.cleanapk.patcher.pipeline

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import java.io.File
import java.io.FileOutputStream

/**
 * Metadata for an installed application shown in the App Picker screen.
 */
data class InstalledAppInfo(
    val packageName: String,
    val appName: String,
    val versionName: String,
    val sourceDir: String,
    val splitSourceDirs: List<String>,
    val icon: Drawable?
) {
    val splitCount: Int get() = splitSourceDirs.size
}

/**
 * Result of copying an app's base + split APKs into the temporary patching workspace.
 */
data class ExtractedApkSet(
    val packageNameHint: String?,
    val baseApk: File,
    val splitApks: List<File>
)

object ApkExtractor {

    /**
     * Lists installed non-system user applications (including updated system apps).
     */
    fun listInstalledUserApps(context: Context): List<InstalledAppInfo> {
        val pm = context.packageManager
        val packages = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getInstalledPackages(PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            pm.getInstalledPackages(0)
        }

        return packages.mapNotNull { pkgInfo ->
            val appInfo = pkgInfo.applicationInfo ?: return@mapNotNull null
            if (pkgInfo.packageName == context.packageName) return@mapNotNull null

            val isSystem = (appInfo.flags and ApplicationInfo.FLAG_SYSTEM) != 0
            val isUpdatedSystem = (appInfo.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0
            if (isSystem && !isUpdatedSystem) return@mapNotNull null

            val sourceDir = appInfo.sourceDir ?: return@mapNotNull null
            val splits = appInfo.splitSourceDirs?.toList().orEmpty()
            val label = pm.getApplicationLabel(appInfo).toString()
            val icon = runCatching { pm.getApplicationIcon(appInfo) }.getOrNull()

            InstalledAppInfo(
                packageName = pkgInfo.packageName,
                appName = label,
                versionName = pkgInfo.versionName ?: "1.0",
                sourceDir = sourceDir,
                splitSourceDirs = splits,
                icon = icon
            )
        }.sortedBy { it.appName.lowercase() }
    }

    /**
     * Copies `base.apk` and all `split_config.*.apk` files of an installed app into [workspaceDir].
     */
    fun copyInstalledApkSet(
        app: InstalledAppInfo,
        workspaceDir: File,
        onLog: (String) -> Unit
    ): ExtractedApkSet {
        workspaceDir.mkdirs()

        val baseDest = File(workspaceDir, "base.apk")
        File(app.sourceDir).inputStream().use { input ->
            FileOutputStream(baseDest).use { output -> input.copyTo(output) }
        }
        onLog("Copied base.apk (${baseDest.length() / 1024} KB)")

        val splitFiles = app.splitSourceDirs.mapIndexed { index, splitPath ->
            val src = File(splitPath)
            val destName = src.name.ifBlank { "split_$index.apk" }
            val dest = File(workspaceDir, destName)
            src.inputStream().use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            onLog("Copied split: $destName (${dest.length() / 1024} KB)")
            dest
        }

        return ExtractedApkSet(
            packageNameHint = app.packageName,
            baseApk = baseDest,
            splitApks = splitFiles
        )
    }

    /**
     * Copies an external `.apk` selected via Storage Access Framework into [workspaceDir].
     */
    fun copyExternalApk(
        context: Context,
        uri: Uri,
        workspaceDir: File,
        onLog: (String) -> Unit
    ): ExtractedApkSet {
        workspaceDir.mkdirs()
        val baseDest = File(workspaceDir, "base.apk")
        val inputStream = context.contentResolver.openInputStream(uri)
            ?: throw IllegalStateException("Unable to open selected APK URI: $uri")

        inputStream.use { input ->
            FileOutputStream(baseDest).use { output -> input.copyTo(output) }
        }
        onLog("Imported external APK (${baseDest.length() / 1024} KB)")

        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.packageManager.getPackageArchiveInfo(
                baseDest.absolutePath,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageArchiveInfo(baseDest.absolutePath, 0)
        }

        return ExtractedApkSet(
            packageNameHint = pkgInfo?.packageName,
            baseApk = baseDest,
            splitApks = emptyList()
        )
    }
}
