package com.cleanapk.patcher.pipeline

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Build
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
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
    val totalSizeBytes: Long,
    val isSystemApp: Boolean
) {
    val splitCount: Int get() = splitSourceDirs.size
}

/**
 * Result of copying an app's base + split APKs into the temporary patching workspace.
 */
data class ExtractedApkSet(
    val packageNameHint: String?,
    val appNameHint: String?,
    val versionNameHint: String?,
    val iconHint: Drawable?,
    val baseApk: File,
    val splitApks: List<File>,
    val totalSizeBytes: Long
)

object ApkExtractor {

    /**
     * Lists installed applications. When [includeSystemApps] is false (default),
     * packages with [ApplicationInfo.FLAG_SYSTEM] (like Android System WebView or Main components)
     * are excluded.
     */
    fun listInstalledApps(
        context: Context,
        includeSystemApps: Boolean = false
    ): List<InstalledAppInfo> {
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
            if (!includeSystemApps && isSystem) return@mapNotNull null

            val sourceDir = appInfo.sourceDir ?: return@mapNotNull null
            val splits = appInfo.splitSourceDirs?.toList().orEmpty()
            val totalSize = File(sourceDir).length() + splits.sumOf { File(it).length() }
            val label = pm.getApplicationLabel(appInfo).toString()

            InstalledAppInfo(
                packageName = pkgInfo.packageName,
                appName = label,
                versionName = pkgInfo.versionName ?: "1.0",
                sourceDir = sourceDir,
                splitSourceDirs = splits,
                totalSizeBytes = totalSize,
                isSystemApp = isSystem
            )
        }.sortedBy { it.appName.lowercase() }
    }

    /**
     * Loads and downscales an installed app's launcher icon to [sizePx]x[sizePx] on a background thread.
     */
    fun loadAppIconBitmap(context: Context, packageName: String, sizePx: Int = 96): ImageBitmap? {
        return runCatching {
            val drawable = context.packageManager.getApplicationIcon(packageName)
            drawableToScaledImageBitmap(drawable, sizePx)
        }.getOrNull()
    }

    fun drawableToScaledImageBitmap(drawable: Drawable, sizePx: Int = 96): ImageBitmap {
        if (drawable is BitmapDrawable && drawable.bitmap != null) {
            val src = drawable.bitmap
            if (src.width == sizePx && src.height == sizePx) {
                return src.asImageBitmap()
            }
            return Bitmap.createScaledBitmap(src, sizePx, sizePx, true).asImageBitmap()
        }
        val bmp = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        drawable.setBounds(0, 0, canvas.width, canvas.height)
        drawable.draw(canvas)
        return bmp.asImageBitmap()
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
        onLog("[EXTRACT] Copied base.apk (${baseDest.length() / 1024} KB)")

        val splitFiles = app.splitSourceDirs.mapIndexed { index, splitPath ->
            val src = File(splitPath)
            val destName = src.name.ifBlank { "split_$index.apk" }
            val dest = File(workspaceDir, destName)
            src.inputStream().use { input ->
                FileOutputStream(dest).use { output -> input.copyTo(output) }
            }
            onLog("[EXTRACT] Copied split: $destName (${dest.length() / 1024} KB)")
            dest
        }

        val totalBytes = baseDest.length() + splitFiles.sumOf { it.length() }
        return ExtractedApkSet(
            packageNameHint = app.packageName,
            appNameHint = app.appName,
            versionNameHint = app.versionName,
            iconHint = null,
            baseApk = baseDest,
            splitApks = splitFiles,
            totalSizeBytes = totalBytes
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
        onLog("[EXTRACT] Imported external APK (${baseDest.length() / 1024} KB)")

        val pm = context.packageManager
        val pkgInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            pm.getPackageArchiveInfo(
                baseDest.absolutePath,
                PackageManager.PackageInfoFlags.of(0)
            )
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageArchiveInfo(baseDest.absolutePath, 0)
        }

        val appInfo = pkgInfo?.applicationInfo?.apply {
            sourceDir = baseDest.absolutePath
            publicSourceDir = baseDest.absolutePath
        }
        val appName = appInfo?.let { runCatching { pm.getApplicationLabel(it).toString() }.getOrNull() }
        val icon = appInfo?.let { runCatching { pm.getApplicationIcon(it) }.getOrNull() }

        return ExtractedApkSet(
            packageNameHint = pkgInfo?.packageName,
            appNameHint = appName,
            versionNameHint = pkgInfo?.versionName,
            iconHint = icon,
            baseApk = baseDest,
            splitApks = emptyList(),
            totalSizeBytes = baseDest.length()
        )
    }
}
