package com.cleanapk.patcher.pipeline

import android.content.Context
import org.json.JSONObject
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL

data class AppReleaseInfo(
    val tagName: String,
    val versionName: String,
    val releaseNotes: String,
    val apkDownloadUrl: String,
    val apkFileName: String,
    val isNewer: Boolean
)

/**
 * Checks `https://api.github.com/repos/jojin1709/CleanApk/releases/latest` for newer APK releases
 * and downloads the `.apk` asset with live progress callbacks.
 */
object AppUpdater {

    private const val LATEST_RELEASE_API =
        "https://api.github.com/repos/jojin1709/CleanApk/releases/latest"

    fun getCurrentVersionName(context: Context): String {
        return runCatching {
            val pInfo = context.packageManager.getPackageInfo(context.packageName, 0)
            pInfo.versionName ?: "1.0.0"
        }.getOrDefault("1.0.0")
    }

    fun checkForUpdate(context: Context): AppReleaseInfo {
        val currentVersion = getCurrentVersionName(context)
        val conn = (URL(LATEST_RELEASE_API).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "CleanApk/$currentVersion")
        }
        val body = try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("GitHub API returned HTTP $code")
            }
            conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }

        val json = JSONObject(body)
        val tagName = json.optString("tag_name")
        val remoteVersion = tagName.removePrefix("v").trim()
        val notes = json.optString("body", "")
        val assets = json.optJSONArray("assets")

        var apkUrl = ""
        var apkName = "CleanApk-$tagName.apk"
        if (assets != null) {
            for (i in 0 until assets.length()) {
                val asset = assets.optJSONObject(i) ?: continue
                val name = asset.optString("name")
                if (name.endsWith(".apk", ignoreCase = true)) {
                    apkName = name
                    apkUrl = asset.optString("browser_download_url")
                    break
                }
            }
        }
        if (apkUrl.isBlank()) {
            throw IllegalStateException("No .apk asset found in release $tagName")
        }

        return AppReleaseInfo(
            tagName = tagName,
            versionName = remoteVersion,
            releaseNotes = notes,
            apkDownloadUrl = apkUrl,
            apkFileName = apkName,
            isNewer = isVersionNewer(remoteVersion, currentVersion)
        )
    }

    fun downloadApk(
        context: Context,
        release: AppReleaseInfo,
        onProgress: (Float) -> Unit
    ): File {
        val dest = File(context.cacheDir, release.apkFileName)
        val conn = (URL(release.apkDownloadUrl).openConnection() as HttpURLConnection).apply {
            connectTimeout = 12000
            readTimeout = 15000
            instanceFollowRedirects = true
            setRequestProperty("User-Agent", "CleanApk")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("Download failed with HTTP $code")
            }
            val totalBytes = conn.contentLengthLong.coerceAtLeast(1L)
            var downloaded = 0L
            val buffer = ByteArray(16 * 1024)
            conn.inputStream.use { input ->
                FileOutputStream(dest).use { output ->
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        downloaded += read
                        onProgress((downloaded.toFloat() / totalBytes).coerceIn(0f, 1f))
                    }
                }
            }
            return dest
        } finally {
            conn.disconnect()
        }
    }

    private fun isVersionNewer(remote: String, current: String): Boolean {
        val rParts = remote.split(".").map { it.toIntOrNull() ?: 0 }
        val cParts = current.split(".").map { it.toIntOrNull() ?: 0 }
        val maxLen = maxOf(rParts.size, cParts.size)
        for (i in 0 until maxLen) {
            val r = rParts.getOrElse(i) { 0 }
            val c = cParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }
}
