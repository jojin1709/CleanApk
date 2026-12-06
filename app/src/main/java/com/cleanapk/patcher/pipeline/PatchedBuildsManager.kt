package com.cleanapk.patcher.pipeline

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

data class PatchedBuildItem(
    val buildDir: File,
    val appName: String,
    val packageName: String,
    val versionName: String,
    val timestampMillis: Long,
    val totalSizeBytes: Long,
    val apkFiles: List<File>
)

object PatchedBuildsManager {

    private const val PATCHED_DIR_NAME = "patched"
    private const val METADATA_FILE = "metadata.json"

    fun createBuildDirectory(context: Context, packageName: String?): File {
        val root = context.getExternalFilesDir(PATCHED_DIR_NAME)
            ?: File(context.filesDir, PATCHED_DIR_NAME)
        root.mkdirs()
        val safePkg = (packageName ?: "external_apk").replace(Regex("[^a-zA-Z0-9._-]"), "_")
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        return File(root, "${safePkg}_$stamp").apply { mkdirs() }
    }

    fun saveMetadata(
        buildDir: File,
        appName: String,
        packageName: String,
        versionName: String,
        apkFiles: List<File>
    ): PatchedBuildItem {
        val now = System.currentTimeMillis()
        val totalSize = apkFiles.sumOf { it.length() }
        val json = JSONObject().apply {
            put("appName", appName)
            put("packageName", packageName)
            put("versionName", versionName)
            put("timestampMillis", now)
            put("totalSizeBytes", totalSize)
            put("apkNames", JSONArray(apkFiles.map { it.name }))
        }
        File(buildDir, METADATA_FILE).writeText(json.toString(2))
        return PatchedBuildItem(
            buildDir = buildDir,
            appName = appName,
            packageName = packageName,
            versionName = versionName,
            timestampMillis = now,
            totalSizeBytes = totalSize,
            apkFiles = apkFiles
        )
    }

    fun listPatchedBuilds(context: Context): List<PatchedBuildItem> {
        val root = context.getExternalFilesDir(PATCHED_DIR_NAME)
            ?: File(context.filesDir, PATCHED_DIR_NAME)
        if (!root.exists()) return emptyList()

        return root.listFiles()
            ?.filter { it.isDirectory }
            ?.mapNotNull { dir ->
                val metaFile = File(dir, METADATA_FILE)
                if (!metaFile.exists()) return@mapNotNull null
                runCatching {
                    val json = JSONObject(metaFile.readText())
                    val namesArr = json.optJSONArray("apkNames")
                    val apks = buildList {
                        if (namesArr != null) {
                            for (i in 0 until namesArr.length()) {
                                val f = File(dir, namesArr.getString(i))
                                if (f.exists()) add(f)
                            }
                        }
                    }
                    if (apks.isEmpty()) return@mapNotNull null
                    PatchedBuildItem(
                        buildDir = dir,
                        appName = json.optString("appName", dir.name),
                        packageName = json.optString("packageName", ""),
                        versionName = json.optString("versionName", "1.0"),
                        timestampMillis = json.optLong("timestampMillis", dir.lastModified()),
                        totalSizeBytes = apks.sumOf { it.length() },
                        apkFiles = apks
                    )
                }.getOrNull()
            }
            ?.sortedByDescending { it.timestampMillis }
            ?: emptyList()
    }

    fun deletePatchedBuild(build: PatchedBuildItem): Boolean {
        return build.buildDir.deleteRecursively()
    }

    /**
     * Exports a single `.apk` (or a `.zip` bundle for split APKs) into `Downloads/CleanApk/`.
     * Returns the display path saved.
     */
    fun exportToDownloads(context: Context, build: PatchedBuildItem): String {
        val safeName = build.appName.replace(Regex("[^a-zA-Z0-9._-]"), "_").ifBlank { "CleanApk" }
        val isSingle = build.apkFiles.size == 1
        val fileName = if (isSingle) {
            "${safeName}_patched.apk"
        } else {
            "${safeName}_patched_splits.zip"
        }
        val mimeType = if (isSingle) {
            "application/vnd.android.package-archive"
        } else {
            "application/zip"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, fileName)
                put(MediaStore.Downloads.MIME_TYPE, mimeType)
                put(
                    MediaStore.Downloads.RELATIVE_PATH,
                    "${Environment.DIRECTORY_DOWNLOADS}/CleanApk"
                )
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val resolver = context.contentResolver
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Failed to create MediaStore entry in Downloads/CleanApk")

            try {
                resolver.openOutputStream(uri)?.use { out ->
                    if (isSingle) {
                        FileInputStream(build.apkFiles.first()).use { it.copyTo(out) }
                    } else {
                        ZipOutputStream(BufferedOutputStream(out)).use { zos ->
                            for (apk in build.apkFiles) {
                                zos.putNextEntry(ZipEntry(apk.name))
                                FileInputStream(apk).use { it.copyTo(zos) }
                                zos.closeEntry()
                            }
                        }
                    }
                } ?: throw IllegalStateException("Unable to open output stream for $uri")

                values.clear()
                values.put(MediaStore.Downloads.IS_PENDING, 0)
                resolver.update(uri, values, null, null)
            } catch (t: Throwable) {
                resolver.delete(uri, null, null)
                throw t
            }
            return "Downloads/CleanApk/$fileName"
        } else {
            @Suppress("DEPRECATION")
            val downloadsDir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "CleanApk"
            ).apply { mkdirs() }
            val destFile = File(downloadsDir, fileName)
            FileOutputStream(destFile).use { out ->
                if (isSingle) {
                    FileInputStream(build.apkFiles.first()).use { it.copyTo(out) }
                } else {
                    ZipOutputStream(BufferedOutputStream(out)).use { zos ->
                        for (apk in build.apkFiles) {
                            zos.putNextEntry(ZipEntry(apk.name))
                            FileInputStream(apk).use { it.copyTo(zos) }
                            zos.closeEntry()
                        }
                    }
                }
            }
            return destFile.absolutePath
        }
    }
}
