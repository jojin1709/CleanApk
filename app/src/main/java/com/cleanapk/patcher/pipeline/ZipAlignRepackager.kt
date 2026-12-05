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
    val totalMethodsSkipped: Int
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

    private val DEX_NAME_REGEX = Regex("""^classes\d*\.dex$""")
    private val SIGNATURE_ENTRY_REGEX = Regex("""^META-INF/.*\.(SF|RSA|DSA|EC)$|^META-INF/MANIFEST\.MF$""")

    /**
     * Extracts every `classes*.dex` inside [inputBaseApk], patches each buffer via
     * [CleanApkBridge.patchDex], and rebuilds [outputBaseApk] with:
     * - `resources.arsc` and `.so` libraries stored uncompressed (`ZipEntry.STORED`)
     * - 4-byte `zipalign` padding on uncompressed entries (4096-byte page alignment for `.so`)
     * - Old `META-INF` signatures stripped for clean re-signing.
     */
    fun patchAndRepackageBaseApk(
        inputBaseApk: File,
        outputBaseApk: File,
        rules: PatchRules,
        onLog: (String) -> Unit
    ): ApkPatchStats {
        var dexCount = 0
        var totalClasses = 0
        var totalPatched = 0
        var totalSkipped = 0

        ZipFile(inputBaseApk).use { zipFile ->
            val countingOut = CountingOutputStream(BufferedOutputStream(FileOutputStream(outputBaseApk)))
            ZipOutputStream(countingOut).use { zos ->
                val entries = zipFile.entries()
                while (entries.hasMoreElements()) {
                    val srcEntry = entries.nextElement()
                    val name = srcEntry.name

                    // Skip directories and old v1 signature artifacts.
                    if (srcEntry.isDirectory || SIGNATURE_ENTRY_REGEX.matches(name)) {
                        continue
                    }

                    val rawBytes = zipFile.getInputStream(srcEntry).use { it.readBytes() }
                    val finalBytes = if (DEX_NAME_REGEX.matches(name)) {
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
                        rawBytes
                    } else {
                        rawBytes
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
            totalMethodsSkipped = totalSkipped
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

            // Local File Header is 30 bytes + UTF-8 filename length + extra length.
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
