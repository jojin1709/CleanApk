package com.cleanapk.patcher.pipeline

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Lightweight Android Binary XML (AXML) cleaner & MicroG (`GmsCore`) rewriter for `AndroidManifest.xml`.
 */
object ManifestCleaner {

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val UTF8_FLAG = 0x0100

    private val COMPONENT_TAGS = setOf("activity")

    private val TARGET_PREFIXES = listOf(
        "com.google.android.gms.ads.AdActivity",
        "com.applovin.adview.",
        "com.unity3d.services.ads.adunit.AdUnitActivity"
    )

    data class ManifestCleanResult(
        val strippedComponents: List<String>
    )

    data class MicrogManifestResult(
        val updatedXml: ByteArray,
        val rewrittenStringsCount: Int,
        val newPackageName: String?
    )

    fun cleanManifestInPlace(axml: ByteArray): ManifestCleanResult {
        if (axml.size < 36) return ManifestCleanResult(emptyList())
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)

        val fileType = buf.getShort(0).toInt() and 0xFFFF
        val fileHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val fileSize = buf.getInt(4)
        if (fileType != RES_XML_TYPE || fileSize > axml.size) {
            return ManifestCleanResult(emptyList())
        }

        val poolOffset = findStringPoolOffset(buf, fileHeaderSize, fileSize) ?: return ManifestCleanResult(emptyList())
        val stringCount = buf.getInt(poolOffset + 8)
        val flags = buf.getInt(poolOffset + 16)
        val stringsStart = buf.getInt(poolOffset + 20)
        val isUtf8 = (flags and UTF8_FLAG) != 0
        val poolDataBase = poolOffset + stringsStart
        val offsetsTableBase = poolOffset + 28

        if (stringCount <= 0 || offsetsTableBase + stringCount * 4 > fileSize) {
            return ManifestCleanResult(emptyList())
        }

        fun neutralizeComPrefixInPool(idx: Int): Boolean {
            if (idx < 0 || idx >= stringCount) return false
            val relOff = buf.getInt(offsetsTableBase + idx * 4)
            var p = poolDataBase + relOff
            if (isUtf8) {
                p += if ((axml[p].toInt() and 0x80) != 0) 2 else 1
                p += if ((axml[p].toInt() and 0x80) != 0) 2 else 1
                if (p + 4 > fileSize) return false
                if (axml[p] == 'c'.code.toByte() &&
                    axml[p + 1] == 'o'.code.toByte() &&
                    axml[p + 2] == 'm'.code.toByte() &&
                    axml[p + 3] == '.'.code.toByte()
                ) {
                    axml[p] = 'o'.code.toByte()
                    axml[p + 1] = 'f'.code.toByte()
                    axml[p + 2] = 'f'.code.toByte()
                    return true
                }
            } else {
                val lo = buf.getShort(p).toInt() and 0xFFFF
                p += if ((lo and 0x8000) != 0) 4 else 2
                if (p + 8 > fileSize) return false
                if (axml[p] == 'c'.code.toByte() && axml[p + 1] == 0.toByte() &&
                    axml[p + 2] == 'o'.code.toByte() && axml[p + 3] == 0.toByte() &&
                    axml[p + 4] == 'm'.code.toByte() && axml[p + 5] == 0.toByte() &&
                    axml[p + 6] == '.'.code.toByte() && axml[p + 7] == 0.toByte()
                ) {
                    axml[p] = 'o'.code.toByte()
                    axml[p + 2] = 'f'.code.toByte()
                    axml[p + 4] = 'f'.code.toByte()
                    return true
                }
            }
            return false
        }

        val candidateStringIndices = linkedSetOf<Int>()
        var scanOff = fileHeaderSize
        while (scanOff + 8 <= fileSize) {
            val chunkType = buf.getShort(scanOff).toInt() and 0xFFFF
            val chunkSize = buf.getInt(scanOff + 4)
            if (chunkSize < 8 || scanOff + chunkSize > fileSize) break

            if (chunkType == RES_XML_START_ELEMENT_TYPE && scanOff + 36 <= fileSize) {
                val nameIdx = buf.getInt(scanOff + 20)
                val tagName = readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, nameIdx)
                if (tagName in COMPONENT_TAGS) {
                    val attrStart = buf.getShort(scanOff + 24).toInt() and 0xFFFF
                    val attrSize = buf.getShort(scanOff + 26).toInt() and 0xFFFF
                    val attrCount = buf.getShort(scanOff + 28).toInt() and 0xFFFF
                    val attrsBase = scanOff + 16 + attrStart
                    for (a in 0 until attrCount) {
                        val attrOff = attrsBase + a * attrSize
                        if (attrOff + 20 > scanOff + chunkSize) break
                        val attrNameIdx = buf.getInt(attrOff + 4)
                        val attrName = readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, attrNameIdx)
                        if (attrName == "name") {
                            val rawValIdx = buf.getInt(attrOff + 8)
                            if (rawValIdx >= 0) {
                                candidateStringIndices.add(rawValIdx)
                            }
                        }
                    }
                }
            }
            scanOff += chunkSize
        }

        val stripped = mutableListOf<String>()
        for (strIdx in candidateStringIndices) {
            val value = readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, strIdx) ?: continue
            if (TARGET_PREFIXES.any { value.startsWith(it) }) {
                if (neutralizeComPrefixInPool(strIdx)) {
                    stripped.add(value)
                }
            }
        }
        return ManifestCleanResult(stripped)
    }

    /**
     * Rebuilds `RES_STRING_POOL_TYPE` in `AndroidManifest.xml` to redirect Google Play Services
     * authority/package references (`com.google.android.gms` -> [gmscorePackage]) and optionally
     * rename the app's `package` attribute (appending [renamePackageSuffix], e.g. `.clean`).
     */
    fun rewriteManifestForMicroG(
        axml: ByteArray,
        gmscorePackage: String = "app.revanced.android.gms",
        renamePackageSuffix: String? = ".clean"
    ): MicrogManifestResult {
        if (axml.size < 36) return MicrogManifestResult(axml, 0, null)
        val buf = ByteBuffer.wrap(axml).order(ByteOrder.LITTLE_ENDIAN)

        val fileType = buf.getShort(0).toInt() and 0xFFFF
        val fileHeaderSize = buf.getShort(2).toInt() and 0xFFFF
        val fileSize = buf.getInt(4)
        if (fileType != RES_XML_TYPE || fileSize > axml.size) {
            return MicrogManifestResult(axml, 0, null)
        }

        val poolOffset = findStringPoolOffset(buf, fileHeaderSize, fileSize)
            ?: return MicrogManifestResult(axml, 0, null)
        val poolHeaderSize = buf.getShort(poolOffset + 2).toInt() and 0xFFFF
        val oldPoolChunkSize = buf.getInt(poolOffset + 4)
        val stringCount = buf.getInt(poolOffset + 8)
        val styleCount = buf.getInt(poolOffset + 12)
        val flags = buf.getInt(poolOffset + 16)
        val stringsStart = buf.getInt(poolOffset + 20)
        val stylesStart = buf.getInt(poolOffset + 24)
        val isUtf8 = (flags and UTF8_FLAG) != 0
        val poolDataBase = poolOffset + stringsStart
        val offsetsTableBase = poolOffset + 28

        if (stringCount <= 0 || offsetsTableBase + stringCount * 4 > fileSize) {
            return MicrogManifestResult(axml, 0, null)
        }

        // Find <manifest package="..."> string index
        var manifestPackageStrIdx = -1
        var originalPackage: String? = null
        var scanOff = fileHeaderSize
        while (scanOff + 8 <= fileSize) {
            val chunkType = buf.getShort(scanOff).toInt() and 0xFFFF
            val chunkSize = buf.getInt(scanOff + 4)
            if (chunkSize < 8 || scanOff + chunkSize > fileSize) break
            if (chunkType == RES_XML_START_ELEMENT_TYPE && scanOff + 36 <= fileSize) {
                val nameIdx = buf.getInt(scanOff + 20)
                val tagName = readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, nameIdx)
                if (tagName == "manifest") {
                    val attrStart = buf.getShort(scanOff + 24).toInt() and 0xFFFF
                    val attrSize = buf.getShort(scanOff + 26).toInt() and 0xFFFF
                    val attrCount = buf.getShort(scanOff + 28).toInt() and 0xFFFF
                    val attrsBase = scanOff + 16 + attrStart
                    for (a in 0 until attrCount) {
                        val attrOff = attrsBase + a * attrSize
                        if (attrOff + 20 > scanOff + chunkSize) break
                        val attrNameIdx = buf.getInt(attrOff + 4)
                        val attrName = readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, attrNameIdx)
                        if (attrName == "package") {
                            val rawValIdx = buf.getInt(attrOff + 8)
                            if (rawValIdx >= 0) {
                                manifestPackageStrIdx = rawValIdx
                                originalPackage = readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, rawValIdx)
                            }
                            break
                        }
                    }
                    break
                }
            }
            scanOff += chunkSize
        }

        val newPkgName = if (!renamePackageSuffix.isNullOrBlank() && !originalPackage.isNullOrBlank() && !originalPackage.endsWith(renamePackageSuffix)) {
            originalPackage + renamePackageSuffix
        } else {
            null
        }

        val strings = MutableList(stringCount) { idx ->
            readPoolString(axml, buf, offsetsTableBase, poolDataBase, stringCount, isUtf8, fileSize, idx) ?: ""
        }

        var rewrittenCount = 0
        for (i in strings.indices) {
            val s = strings[i]
            var updated = s
            if (i == manifestPackageStrIdx && newPkgName != null) {
                updated = newPkgName
            } else if (newPkgName != null && originalPackage != null && s.startsWith("$originalPackage.")) {
                // Keep authorities/providers unique if package was renamed
                updated = newPkgName + s.removePrefix(originalPackage)
            }
            if (updated.contains("com.google.android.gms")) {
                updated = updated.replace("com.google.android.gms", gmscorePackage)
            }
            if (updated != s) {
                strings[i] = updated
                rewrittenCount++
            }
        }

        if (rewrittenCount == 0) {
            return MicrogManifestResult(axml, 0, null)
        }

        // Re-encode RES_STRING_POOL_TYPE using the original encoding (UTF-8 or UTF-16LE)
        val encodedStrings = ByteArrayOutputStream()
        val newOffsets = IntArray(stringCount)
        for (i in strings.indices) {
            newOffsets[i] = encodedStrings.size()
            val s = strings[i]
            if (isUtf8) {
                val utf8 = s.toByteArray(StandardCharsets.UTF_8)
                writeUtf8Length(encodedStrings, s.length)
                writeUtf8Length(encodedStrings, utf8.size)
                encodedStrings.write(utf8)
                encodedStrings.write(0)
            } else {
                val utf16 = s.toByteArray(StandardCharsets.UTF_16LE)
                writeUtf16Length(encodedStrings, s.length)
                encodedStrings.write(utf16)
                encodedStrings.write(0)
                encodedStrings.write(0)
            }
        }
        while (encodedStrings.size() % 4 != 0) {
            encodedStrings.write(0)
        }

        val newStringsBytes = encodedStrings.toByteArray()
        val stylesBytesLen = if (styleCount > 0 && stylesStart > 0) {
            oldPoolChunkSize - stylesStart
        } else {
            0
        }
        val newStringsStart = poolHeaderSize + stringCount * 4 + styleCount * 4
        val newStylesStart = if (stylesBytesLen > 0) newStringsStart + newStringsBytes.size else 0
        val newPoolChunkSize = newStringsStart + newStringsBytes.size + stylesBytesLen

        val delta = newPoolChunkSize - oldPoolChunkSize
        val newFileSize = fileSize + delta

        val out = ByteArrayOutputStream(newFileSize)
        // 1. Bytes before string pool
        out.write(axml, 0, poolOffset)
        // 2. Rebuilt string pool header
        val poolHdr = ByteBuffer.allocate(poolHeaderSize).order(ByteOrder.LITTLE_ENDIAN)
        poolHdr.putShort(RES_STRING_POOL_TYPE.toShort())
        poolHdr.putShort(poolHeaderSize.toShort())
        poolHdr.putInt(newPoolChunkSize)
        poolHdr.putInt(stringCount)
        poolHdr.putInt(styleCount)
        poolHdr.putInt(flags)
        poolHdr.putInt(newStringsStart)
        poolHdr.putInt(newStylesStart)
        out.write(poolHdr.array())

        // 3. String offsets + existing style offsets (if any)
        val offBuf = ByteBuffer.allocate(stringCount * 4).order(ByteOrder.LITTLE_ENDIAN)
        newOffsets.forEach { offBuf.putInt(it) }
        out.write(offBuf.array())
        if (styleCount > 0) {
            out.write(axml, offsetsTableBase + stringCount * 4, styleCount * 4)
        }

        // 4. New string data + existing style data
        out.write(newStringsBytes)
        if (stylesBytesLen > 0) {
            out.write(axml, poolOffset + stylesStart, stylesBytesLen)
        }

        // 5. All chunks after string pool
        val afterPoolOffset = poolOffset + oldPoolChunkSize
        out.write(axml, afterPoolOffset, fileSize - afterPoolOffset)

        val resultBytes = out.toByteArray()
        // Update AXML fileSize at offset 4
        ByteBuffer.wrap(resultBytes).order(ByteOrder.LITTLE_ENDIAN).putInt(4, resultBytes.size)
        return MicrogManifestResult(resultBytes, rewrittenCount, newPkgName)
    }

    private fun findStringPoolOffset(buf: ByteBuffer, fileHeaderSize: Int, fileSize: Int): Int? {
        var offset = fileHeaderSize
        while (offset + 8 <= fileSize) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize < 8 || offset + chunkSize > fileSize) break
            if (chunkType == RES_STRING_POOL_TYPE) return offset
            offset += chunkSize
        }
        return null
    }

    private fun readPoolString(
        axml: ByteArray,
        buf: ByteBuffer,
        offsetsTableBase: Int,
        poolDataBase: Int,
        stringCount: Int,
        isUtf8: Boolean,
        fileSize: Int,
        idx: Int
    ): String? {
        if (idx < 0 || idx >= stringCount) return null
        val relOff = buf.getInt(offsetsTableBase + idx * 4)
        var p = poolDataBase + relOff
        if (p < 0 || p >= fileSize) return null
        return if (isUtf8) {
            if ((axml[p].toInt() and 0x80) != 0) p += 2 else p += 1
            if (p >= fileSize) return null
            val u8Len = if ((axml[p].toInt() and 0x80) != 0) {
                if (p + 1 >= fileSize) return null
                val hi = axml[p].toInt() and 0x7F
                val lo = axml[p + 1].toInt() and 0xFF
                p += 2
                (hi shl 8) or lo
            } else {
                val v = axml[p].toInt() and 0x7F
                p += 1
                v
            }
            if (p + u8Len > fileSize) return null
            String(axml, p, u8Len, StandardCharsets.UTF_8)
        } else {
            val lo = buf.getShort(p).toInt() and 0xFFFF
            val u16Len = if ((lo and 0x8000) != 0) {
                if (p + 3 >= fileSize) return null
                val hi = buf.getShort(p + 2).toInt() and 0xFFFF
                p += 4
                ((lo and 0x7FFF) shl 16) or hi
            } else {
                p += 2
                lo
            }
            val byteLen = u16Len * 2
            if (p + byteLen > fileSize) return null
            String(axml, p, byteLen, StandardCharsets.UTF_16LE)
        }
    }

    private fun writeUtf8Length(out: ByteArrayOutputStream, len: Int) {
        if (len > 0x7F) {
            out.write(((len ushr 8) and 0x7F) or 0x80)
            out.write(len and 0xFF)
        } else {
            out.write(len and 0x7F)
        }
    }

    private fun writeUtf16Length(out: ByteArrayOutputStream, len: Int) {
        if (len > 0x7FFF) {
            val hi = ((len ushr 16) and 0x7FFF) or 0x8000
            val lo = len and 0xFFFF
            out.write(hi and 0xFF)
            out.write((hi ushr 8) and 0xFF)
            out.write(lo and 0xFF)
            out.write((lo ushr 8) and 0xFF)
        } else {
            out.write(len and 0xFF)
            out.write((len ushr 8) and 0xFF)
        }
    }
}
