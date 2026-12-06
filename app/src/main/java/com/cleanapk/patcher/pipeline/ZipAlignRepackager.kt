package com.cleanapk.patcher.pipeline

import com.cleanapk.patcher.CleanApkBridge
import com.cleanapk.patcher.PatchRules
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.OutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Aggregate statistics across all `classes*.dex` files in `base.apk`.
 */
data class ApkPatchStats(
    val dexFilesProcessed: Int,
    val totalClassesScanned: Int,
    val totalMethodsPatched: Int,
    val totalMethodsSkipped: Int,
    val patchedMethods: List<String>,
    val renamedPackageName: String? = null
)

/**
 * OutputStream wrapper that tracks exact byte offsets written so far for 4-byte / 4096-byte zipalign.
 */
private class CountingOutputStream(out: OutputStream) : FilterOutputStream(out) {
    var bytesWritten: Long = 0L
        private set

    override fun write(b: Int) {
        out.write(b)
        bytesWritten++
    }

    override fun write(b: ByteArray, off: Int, len: Int) {
        out.write(b, off, len)
        bytesWritten += len
    }
}

object ZipAlignRepackager {

    private val DEX_NAME_REGEX = Regex("""^classes(\d*)\.dex$""")
    private val SIGNATURE_ENTRY_REGEX = Regex("""^META-INF/.*\.(SF|RSA|DSA|EC)$|^META-INF/MANIFEST\.MF$""")

    private fun dexSortKey(name: String): Int {
        val match = DEX_NAME_REGEX.matchEntire(name) ?: return Int.MAX_VALUE
        val numStr = match.groupValues[1]
        return if (numStr.isEmpty()) 1 else numStr.toIntOrNull() ?: Int.MAX_VALUE
    }

    /**
     * Returns true if [apkFile] contains one or more `classes*.dex` entries.
     */
    fun containsDexFiles(apkFile: File): Boolean {
        return ZipFile(apkFile).use { zip ->
            zip.entries().asSequence().any { !it.isDirectory && DEX_NAME_REGEX.matches(it.name) }
        }
    }

    /**
     * Scans all `classes*.dex` inside [apkFiles] and aggregates detected package prefixes.
     */
    fun scanPackagesAcrossApks(apkFiles: List<File>): List<com.cleanapk.patcher.DetectedPackage> {
        val counts = mutableMapOf<String, Int>()
        val suspected = mutableSetOf<String>()
        for (apk in apkFiles) {
            if (!apk.exists()) continue
            runCatching {
                ZipFile(apk).use { zip ->
                    val dexEntries = zip.entries().asSequence()
                        .filter { !it.isDirectory && DEX_NAME_REGEX.matches(it.name) }
                        .sortedBy { dexSortKey(it.name) }
                        .toList()
                    for (entry in dexEntries) {
                        val bytes = zip.getInputStream(entry).use { it.readBytes() }
                        for (pkg in CleanApkBridge.scanPackages(bytes)) {
                            counts[pkg.packageName] = (counts[pkg.packageName] ?: 0) + pkg.classCount
                            if (pkg.suspectedAd) suspected.add(pkg.packageName)
                        }
                    }
                }
            }
        }
        return counts.entries
            .map { (name, count) ->
                com.cleanapk.patcher.DetectedPackage(
                    packageName = name,
                    classCount = count,
                    suspectedAd = name in suspected
                )
            }
            .sortedWith(compareByDescending<com.cleanapk.patcher.DetectedPackage> { it.suspectedAd }.thenByDescending { it.classCount })
            .take(30)
    }

    /**
     * Extracts every `classes*.dex` inside [inputBaseApk] in natural numeric order
     * (`classes.dex`, `classes2.dex`, ..., `classes10.dex`), patches each buffer via
     * [CleanApkBridge.patchDex], and rebuilds [outputBaseApk] with:
     * - `resources.arsc` and `.so` libraries stored uncompressed (`ZipEntry.STORED`)
     * - 4-byte `zipalign` padding on uncompressed entries (4096-byte page alignment for `.so`)
     * - Old `META-INF` signatures stripped for clean re-signing.
     */
    fun patchAndRepackageBaseApk(
        inputBaseApk: File,
        outputBaseApk: File,
        rules: PatchRules,
        stripManifest: Boolean = true,
        onLog: (String) -> Unit
    ): ApkPatchStats {
        var dexCount = 0
        var totalClasses = 0
        var totalPatched = 0
        var totalSkipped = 0
        val allPatchedMethods = mutableListOf<String>()
        var renamedPkg: String? = null

        ZipFile(inputBaseApk).use { zipFile ->
            val allEntries = zipFile.entries().asSequence()
                .filter { !it.isDirectory && !SIGNATURE_ENTRY_REGEX.matches(it.name) }
                .toList()

            val dexEntries = allEntries
                .filter { DEX_NAME_REGEX.matches(it.name) }
                .sortedBy { dexSortKey(it.name) }
            val otherEntries = allEntries.filter { !DEX_NAME_REGEX.matches(it.name) }

            val orderedEntries = dexEntries + otherEntries

            val countingOut = CountingOutputStream(BufferedOutputStream(FileOutputStream(outputBaseApk)))
            ZipOutputStream(countingOut).use { zos ->
                for (srcEntry in orderedEntries) {
                    val name = srcEntry.name
                    val rawBytes = zipFile.getInputStream(srcEntry).use { it.readBytes() }

                    val finalBytes = when {
                        DEX_NAME_REGEX.matches(name) -> {
                            dexCount++
                            val result = CleanApkBridge.patchDex(rawBytes, rules)
                            if (result.error != null) {
                                onLog("[WARN] $name error: ${result.error}")
                            } else {
                                onLog(
                                    "[RUST] $name -> scanned ${result.classesScanned} classes, " +
                                        "patched ${result.methodsPatched}, skipped ${result.methodsSkipped}"
                                )
                            }
                            totalClasses += result.classesScanned
                            totalPatched += result.methodsPatched
                            totalSkipped += result.methodsSkipped
                            allPatchedMethods.addAll(result.patchedMethods)
                            rawBytes
                        }

                        name == "AndroidManifest.xml" -> {
                            var manifestBytes = rawBytes
                            if (stripManifest && rules.stripManifestServices) {
                                val cleanResult = ManifestCleaner.cleanManifestInPlace(manifestBytes)
                                if (cleanResult.strippedComponents.isNotEmpty()) {
                                    onLog(
                                        "[MANIFEST] Stripped ${cleanResult.strippedComponents.size} ad/tracker component(s)"
                                    )
                                    cleanResult.strippedComponents.forEach { comp ->
                                        allPatchedMethods.add("Manifest: $comp")
                                    }
                                }
                            }
                            if (rules.enableMicrog && (stripManifest || rules.renamePackageForMicrog)) {
                                val microgResult = ManifestCleaner.rewriteManifestForMicroG(
                                    axml = manifestBytes,
                                    gmscorePackage = rules.gmscorePackage,
                                    renamePackageSuffix = if (rules.renamePackageForMicrog) ".clean" else null
                                )
                                manifestBytes = microgResult.updatedXml
                                if (microgResult.newPackageName != null && stripManifest) {
                                    renamedPkg = microgResult.newPackageName
                                    onLog("[MICROG] Renamed package to ${microgResult.newPackageName}")
                                }
                                if (microgResult.rewrittenStringsCount > 0 && stripManifest) {
                                    onLog("[MICROG] Redirected ${microgResult.rewrittenStringsCount} GMS reference(s) -> ${rules.gmscorePackage}")
                                    allPatchedMethods.add("MicroG: Redirected -> ${rules.gmscorePackage}")
                                }
                            }
                            manifestBytes
                        }

                        else -> rawBytes
                    }

                    val mustStoreUncompressed =
                        name == "resources.arsc" ||
                            name.endsWith(".so") ||
                            srcEntry.method == ZipEntry.STORED

                    writeAlignedZipEntry(
                        zos = zos,
                        countingOut = countingOut,
                        name = name,
                        data = finalBytes,
                        stored = mustStoreUncompressed
                    )
                }
            }
        }

        return ApkPatchStats(
            dexFilesProcessed = dexCount,
            totalClassesScanned = totalClasses,
            totalMethodsPatched = totalPatched,
            totalMethodsSkipped = totalSkipped,
            patchedMethods = allPatchedMethods,
            renamedPackageName = renamedPkg
        )
    }

    private fun writeAlignedZipEntry(
        zos: ZipOutputStream,
        countingOut: CountingOutputStream,
        name: String,
        data: ByteArray,
        stored: Boolean
    ) {
        val outEntry = ZipEntry(name)
        if (stored) {
            outEntry.method = ZipEntry.STORED
            outEntry.size = data.size.toLong()
            outEntry.compressedSize = data.size.toLong()
            val crc = CRC32().apply { update(data) }.value
            outEntry.crc = crc

            val nameLen = name.toByteArray(StandardCharsets.UTF_8).size
            val alignment = if (name.endsWith(".so")) 4096L else 4L
            zos.flush()
            val headerEndWithoutExtra = countingOut.bytesWritten + 30L + nameLen
            val remainder = (headerEndWithoutExtra % alignment).toInt()
            val padding = if (remainder == 0) 0 else (alignment.toInt() - remainder)
            if (padding > 0) {
                outEntry.extra = ByteArray(padding)
            }
        } else {
            outEntry.method = ZipEntry.DEFLATED
        }

        zos.putNextEntry(outEntry)
        zos.write(data)
        zos.closeEntry()
    }
}
