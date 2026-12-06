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
 * Patch configuration flags passed from Kotlin UI/Pipeline to the Rust JNI engine & Manifest cleaner.
 */
data class PatchRules(
    val blockAdmob: Boolean = true,
    val blockUnityMeta: Boolean = true,
    val blockOtherAds: Boolean = true,
    val blockAttribution: Boolean = true,
    val disableFirebase: Boolean = true,
    val bypassFlagSecure: Boolean = false,
    val stripManifestServices: Boolean = true,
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
        customPrefixesCsv: String
    ): String

    /**
     * Convenience wrapper that parses the JSON summary into [DexPatchResult].
     */
    fun patchDex(dexBytes: ByteArray, rules: PatchRules): DexPatchResult {
        val rawJson = patchDexBuffer(
            dexBytes = dexBytes,
            blockAdmob = rules.blockAdmob,
            blockUnityMeta = rules.blockUnityMeta,
            blockOtherAds = rules.blockOtherAds,
            blockAttribution = rules.blockAttribution,
            disableFirebase = rules.disableFirebase,
            bypassFlagSecure = rules.bypassFlagSecure,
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
}
