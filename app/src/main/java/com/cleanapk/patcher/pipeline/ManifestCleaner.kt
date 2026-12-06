package com.cleanapk.patcher.pipeline

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Lightweight in-place Android Binary XML (AXML) cleaner for `AndroidManifest.xml`.
 *
 * Scans `RES_XML_START_ELEMENT_TYPE` (`0x0102`) for `<activity>`, `<service>`, `<receiver>`,
 * and `<provider>` tags whose `android:name` matches known ad/analytics SDK components,
 * and neutralizes them in-place in `RES_STRING_POOL_TYPE` (`0x0001`) by replacing `"com."`
 * with `"off."` — preserving exact UTF-8/UTF-16 byte lengths and all string pool offsets.
 */
object ManifestCleaner {

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102
    private const val UTF8_FLAG = 0x0100

    private val COMPONENT_TAGS = setOf("activity", "service", "receiver", "provider")

    private val TARGET_PREFIXES = listOf(
        "com.google.android.gms.ads.",
        "com.google.firebase.provider.FirebaseInitProvider",
        "com.google.firebase.analytics.",
        "com.google.firebase.crashlytics.",
        "com.applovin.",
        "com.ironsource.",
        "com.bytedance.sdk.openadsdk.",
        "com.vungle.",
        "com.mbridge.",
        "com.unity3d.ads.",
        "com.facebook.ads.",
        "com.appsflyer.",
        "com.mixpanel.",
        "com.adjust.sdk."
    )

    data class ManifestCleanResult(
        val strippedComponents: List<String>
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

        // Locate RES_STRING_POOL_TYPE
        var offset = fileHeaderSize
        var poolOffset = -1
        while (offset + 8 <= fileSize) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize < 8 || offset + chunkSize > fileSize) break
            if (chunkType == RES_STRING_POOL_TYPE) {
                poolOffset = offset
                break
            }
            offset += chunkSize
        }
        if (poolOffset < 0) return ManifestCleanResult(emptyList())

        val stringCount = buf.getInt(poolOffset + 8)
        val flags = buf.getInt(poolOffset + 16)
        val stringsStart = buf.getInt(poolOffset + 20)
        val isUtf8 = (flags and UTF8_FLAG) != 0
        val poolDataBase = poolOffset + stringsStart
        val offsetsTableBase = poolOffset + 28

        if (stringCount <= 0 || offsetsTableBase + stringCount * 4 > fileSize) {
            return ManifestCleanResult(emptyList())
        }

        fun readPoolString(idx: Int): String? {
            if (idx < 0 || idx >= stringCount) return null
            val relOff = buf.getInt(offsetsTableBase + idx * 4)
            var p = poolDataBase + relOff
            if (p < 0 || p >= fileSize) return null
            return if (isUtf8) {
                // Skip UTF-16 length
                if ((axml[p].toInt() and 0x80) != 0) p += 2 else p += 1
                if (p >= fileSize) return null
                // Read UTF-8 byte length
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

        fun neutralizeComPrefixInPool(idx: Int): Boolean {
            if (idx < 0 || idx >= stringCount) return false
            val relOff = buf.getInt(offsetsTableBase + idx * 4)
            var p = poolDataBase + relOff
            if (isUtf8) {
                p += if ((axml[p].toInt() and 0x80) != 0) 2 else 1
                p += if ((axml[p].toInt() and 0x80) != 0) 2 else 1
                if (p + 4 > fileSize) return false
                // Replace "com." with "off."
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

        // Collect string indices used as android:name on <activity>, <service>, <receiver>, <provider>
        val candidateStringIndices = linkedSetOf<Int>()
        var scanOff = fileHeaderSize
        while (scanOff + 8 <= fileSize) {
            val chunkType = buf.getShort(scanOff).toInt() and 0xFFFF
            val chunkSize = buf.getInt(scanOff + 4)
            if (chunkSize < 8 || scanOff + chunkSize > fileSize) break

            if (chunkType == RES_XML_START_ELEMENT_TYPE && scanOff + 36 <= fileSize) {
                val nameIdx = buf.getInt(scanOff + 20)
                val tagName = readPoolString(nameIdx)
                if (tagName in COMPONENT_TAGS) {
                    val attrStart = buf.getShort(scanOff + 24).toInt() and 0xFFFF
                    val attrSize = buf.getShort(scanOff + 26).toInt() and 0xFFFF
                    val attrCount = buf.getShort(scanOff + 28).toInt() and 0xFFFF
                    val attrsBase = scanOff + 16 + attrStart
                    for (a in 0 until attrCount) {
                        val attrOff = attrsBase + a * attrSize
                        if (attrOff + 20 > scanOff + chunkSize) break
                        val attrNameIdx = buf.getInt(attrOff + 4)
                        if (readPoolString(attrNameIdx) == "name") {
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
            val value = readPoolString(strIdx) ?: continue
            if (TARGET_PREFIXES.any { value.startsWith(it) }) {
                if (neutralizeComPrefixInPool(strIdx)) {
                    stripped.add(value)
                }
            }
        }
        return ManifestCleanResult(stripped)
    }
}
