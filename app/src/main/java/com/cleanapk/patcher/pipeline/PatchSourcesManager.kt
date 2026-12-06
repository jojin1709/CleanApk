package com.cleanapk.patcher.pipeline

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

data class PatchSourceConfig(
    val id: String,
    val name: String,
    val url: String,
    val enabled: Boolean = true,
    val packages: List<String> = emptyList(),
    val lastSyncedMillis: Long = 0L,
    val lastError: String? = null
)

/**
 * Manages third-party patch rule links (raw JSON URLs or GitHub repository URLs).
 */
object PatchSourcesManager {

    private const val PREFS_NAME = "cleanapk_patch_sources"
    private const val KEY_SOURCES = "sources_json"

    fun loadSources(context: Context): List<PatchSourceConfig> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SOURCES, null) ?: return emptyList()
        return runCatching {
            val arr = JSONArray(raw)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val pkgsArr = obj.optJSONArray("packages")
                    val pkgs = buildList {
                        if (pkgsArr != null) {
                            for (j in 0 until pkgsArr.length()) {
                                val p = pkgsArr.optString(j).trim()
                                if (p.isNotEmpty()) add(p)
                            }
                        }
                    }
                    add(
                        PatchSourceConfig(
                            id = obj.optString("id"),
                            name = obj.optString("name"),
                            url = obj.optString("url"),
                            enabled = obj.optBoolean("enabled", true),
                            packages = pkgs,
                            lastSyncedMillis = obj.optLong("lastSyncedMillis", 0L),
                            lastError = if (obj.isNull("lastError")) null else obj.optString("lastError")
                        )
                    )
                }
            }
        }.getOrDefault(emptyList())
    }

    fun saveSources(context: Context, sources: List<PatchSourceConfig>) {
        val arr = JSONArray()
        for (src in sources) {
            arr.put(
                JSONObject().apply {
                    put("id", src.id)
                    put("name", src.name)
                    put("url", src.url)
                    put("enabled", src.enabled)
                    put("packages", JSONArray(src.packages))
                    put("lastSyncedMillis", src.lastSyncedMillis)
                    put("lastError", src.lastError)
                }
            )
        }
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SOURCES, arr.toString())
            .apply()
    }

    /**
     * Resolves a user-entered URL (direct JSON URL or GitHub repo link) and fetches its rule bundle.
     * Expected JSON schema: `{ "name": "...", "packages": ["com.example.ads.", ...] }`
     * (also supports plain JSON array `["com.example.ads.", ...]`).
     */
    fun fetchAndParseSource(rawUrl: String): PatchSourceConfig {
        val trimmed = normalizeInputUrl(rawUrl.trim())
        require(trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            "URL must start with http:// or https://"
        }

        val candidateUrls = resolveCandidateUrls(trimmed)
        var lastException: Throwable? = null

        for (candidate in candidateUrls) {
            val result = runCatching {
                val body = httpGet(candidate)
                parseRuleBody(trimmed, body)
            }
            if (result.isSuccess) {
                return result.getOrThrow()
            }
            lastException = result.exceptionOrNull()
        }

        // Fallback: if it's a GitHub repo or Morphe bundle URL without cleanapk-rules.json,
        // inspect GitHub latest release metadata so it still adds cleanly.
        val ghMatch = Regex("""^https?://github\.com/([^/]+)/([^/#?]+)(?:/.*)?$""").matchEntire(trimmed)
        if (ghMatch != null) {
            val owner = ghMatch.groupValues[1]
            val repo = ghMatch.groupValues[2].removeSuffix(".git")
            val releaseName = runCatching {
                val relJson = JSONObject(httpGet("https://api.github.com/repos/$owner/$repo/releases/latest"))
                relJson.optString("tag_name").ifBlank { repo }
            }.getOrDefault(repo)
            return PatchSourceConfig(
                id = UUID.randomUUID().toString(),
                name = "$repo ($releaseName)",
                url = trimmed,
                enabled = true,
                packages = emptyList(),
                lastSyncedMillis = System.currentTimeMillis()
            )
        }

        throw (lastException ?: IllegalStateException("Unable to fetch patch source from $trimmed"))
    }

    private fun normalizeInputUrl(input: String): String {
        if (input.startsWith("morphe://") || input.startsWith("cleanapk://")) {
            val uri = android.net.Uri.parse(input)
            return uri.getQueryParameter("url")
                ?: uri.getQueryParameter("source")
                ?: uri.getQueryParameter("bundle")
                ?: input
        }
        return input
    }

    private fun resolveCandidateUrls(url: String): List<String> {
        val ghMatch = Regex("""^https?://github\.com/([^/]+)/([^/#?]+)(?:/.*)?$""").matchEntire(url)
        return if (ghMatch != null) {
            val owner = ghMatch.groupValues[1]
            val repo = ghMatch.groupValues[2].removeSuffix(".git")
            listOf(
                "https://raw.githubusercontent.com/$owner/$repo/main/cleanapk-rules.json",
                "https://raw.githubusercontent.com/$owner/$repo/master/cleanapk-rules.json",
                "https://github.com/$owner/$repo/releases/latest/download/cleanapk-rules.json"
            )
        } else {
            listOf(url)
        }
    }

    private fun httpGet(urlStr: String): String {
        val conn = (URL(urlStr).openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 8000
            requestMethod = "GET"
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", "CleanApk/1.0")
        }
        try {
            val code = conn.responseCode
            if (code !in 200..299) {
                throw IllegalStateException("HTTP $code from $urlStr")
            }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }

    private fun parseRuleBody(originalUrl: String, body: String): PatchSourceConfig {
        val trimmedBody = body.trim()
        val now = System.currentTimeMillis()
        if (trimmedBody.startsWith("[")) {
            val arr = JSONArray(trimmedBody)
            val pkgs = (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
            return PatchSourceConfig(
                id = UUID.randomUUID().toString(),
                name = URL(originalUrl).host,
                url = originalUrl,
                enabled = true,
                packages = pkgs,
                lastSyncedMillis = now
            )
        }

        val json = JSONObject(trimmedBody)
        val name = json.optString("name").ifBlank { URL(originalUrl).host }
        val arr = json.optJSONArray("packages") ?: json.optJSONArray("rules") ?: JSONArray()
        val pkgs = (0 until arr.length()).mapNotNull { arr.optString(it).trim().takeIf(String::isNotEmpty) }
        return PatchSourceConfig(
            id = UUID.randomUUID().toString(),
            name = name,
            url = originalUrl,
            enabled = true,
            packages = pkgs,
            lastSyncedMillis = now
        )
    }
}
