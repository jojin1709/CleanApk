package com.cleanapk.patcher

import org.json.JSONObject

/**
 * Result returned by the native Rust DEX patcher for a single `classes*.dex` buffer.
 */
data class DexPatchResult(
    val classesScanned: Int,
    val methodsPatched: Int,
    val methodsSkipped: Int,
    val patchedMethods: List<String> = emptyList(),
    val error: String? = null
)

/**
 * Package prefix summary returned by the Rust DEX package scanner.
 */
data class DetectedPackage(
    val packageName: String,
    val classCount: Int,
    val suspectedAd: Boolean
)

/**
 * Patch configuration flags passed from Kotlin UI/Pipeline to the Rust JNI engine & Manifest cleaner.
 */
data class PatchRules(
    val blockAdmob: Boolean = true,
    val blockUnityMeta: Boolean = true,
    val blockOtherAds: Boolean = true,
    val blockAttribution: Boolean = true,
    val disableFirebase: Boolean = true,
    val bypassFlagSecure: Boolean = false,
    val stripManifestServices: Boolean = false,
    val blockObfuscatedStrings: Boolean = false,
    val enableMicrog: Boolean = false,
    val renamePackageForMicrog: Boolean = true,
    val gmscorePackage: String = "app.revanced.android.gms",
    val customPrefixesCsv: String = ""
)

/**
 * JNI bridge to `libcleanapk_core.so`.
 */
object CleanApkBridge {
    init {
        System.loadLibrary("cleanapk_core")
    }

    /**
     * Native entrypoint implemented in `cleanapk_core/src/lib.rs`.
     * Mutates [dexBytes] in-place and returns a JSON summary string.
     */
    external fun patchDexBuffer(
        dexBytes: ByteArray,
        blockAdmob: Boolean,
        blockUnityMeta: Boolean,
        blockOtherAds: Boolean,
        blockAttribution: Boolean,
        disableFirebase: Boolean,
        bypassFlagSecure: Boolean,
        blockObfuscatedStrings: Boolean,
        enableMicrog: Boolean,
        customPrefixesCsv: String
    ): String

    /**
     * Native entrypoint returning top non-framework packages in a `.dex` buffer.
     */
    external fun scanDexPackages(dexBytes: ByteArray): String

    fun patchDex(dexBytes: ByteArray, rules: PatchRules): DexPatchResult {
        val rawJson = patchDexBuffer(
            dexBytes = dexBytes,
            blockAdmob = rules.blockAdmob,
            blockUnityMeta = rules.blockUnityMeta,
            blockOtherAds = rules.blockOtherAds,
            blockAttribution = rules.blockAttribution,
            disableFirebase = rules.disableFirebase,
            bypassFlagSecure = rules.bypassFlagSecure,
            blockObfuscatedStrings = rules.blockObfuscatedStrings,
            enableMicrog = rules.enableMicrog,
            customPrefixesCsv = rules.customPrefixesCsv
        )
        val json = JSONObject(rawJson)
        val error = if (json.isNull("error")) null else json.optString("error")
        val methodsArray = json.optJSONArray("patched_methods")
        val methodsList = buildList {
            if (methodsArray != null) {
                for (i in 0 until methodsArray.length()) {
                    add(methodsArray.optString(i))
                }
            }
        }
        return DexPatchResult(
            classesScanned = json.optInt("classes_scanned", 0),
            methodsPatched = json.optInt("methods_patched", 0),
            methodsSkipped = json.optInt("methods_skipped", 0),
            patchedMethods = methodsList,
            error = error
        )
    }

    fun scanPackages(dexBytes: ByteArray): List<DetectedPackage> {
        val rawJson = scanDexPackages(dexBytes)
        val json = JSONObject(rawJson)
        val arr = json.optJSONArray("packages") ?: return emptyList()
        return buildList {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                add(
                    DetectedPackage(
                        packageName = obj.optString("package"),
                        classCount = obj.optInt("count", 0),
                        suspectedAd = obj.optBoolean("suspected_ad", false)
                    )
                )
            }
        }
    }
}
