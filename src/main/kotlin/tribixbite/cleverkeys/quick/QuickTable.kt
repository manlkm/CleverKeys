package tribixbite.cleverkeys.quick

import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * Zero-materialization reader for the `CKQK` v1 binary Quick 3 (速成三代) table.
 *
 * Holds the raw ~298 KB byte array directly in memory and answers code lookups and
 * single-character association lookups via binary search without allocating per-entry
 * objects at load time.
 *
 * Pure JVM (no Android dependencies).
 */
class QuickTable private constructor(
    private val data: ByteArray,
    private val codeCount: Int,
    private val assocCount: Int,
    private val codeIndexOffset: Int,
    private val assocIndexOffset: Int,
    private val poolOffset: Int,
) {
    /** Exact candidate lookup for a 1- or 2-letter lowercase ASCII Quick code (e.g. `"a"`, `"ab"`). */
    fun lookupCode(code: String): List<String> {
        if (code.isEmpty() || code.length > 2) return emptyList()
        val targetKey = packCodeKey(code)
        var lo = 0
        var hi = codeCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val entryOff = codeIndexOffset + mid * CODE_ENTRY_BYTES
            val midKey = readCodeKey(entryOff)
            when {
                midKey < targetKey -> lo = mid + 1
                midKey > targetKey -> hi = mid - 1
                else -> {
                    val dataOff = readIntLE(entryOff + 4)
                    val dataLen = readIntLE(entryOff + 8)
                    return decodeBlob(dataOff, dataLen)
                }
            }
        }
        return emptyList()
    }

    /**
     * Wildcard lookup for `<firstCode>*`: returns exact 1-char matches first, followed by
     * top candidates across all 2-char codes starting with [firstCode].
     */
    fun lookupWildcard(firstCode: Char, limit: Int = 80): List<String> {
        if (firstCode !in 'a'..'z' || limit <= 0) return emptyList()
        val out = ArrayList<String>(minOf(limit, 64))
        val seen = HashSet<String>(minOf(limit * 2, 128))

        fun addFrom(list: List<String>, maxTake: Int) {
            var taken = 0
            for (c in list) {
                if (out.size >= limit || taken >= maxTake) break
                if (seen.add(c)) {
                    out.add(c)
                    taken++
                }
            }
        }

        // Exact 1-char code candidates first (e.g. "a" -> 日, 曰)
        addFrom(lookupCode(firstCode.toString()), limit)
        // Then first few high-frequency candidates from each 2-char bucket starting with firstCode
        val prefixByte = firstCode.code
        for (i in 0 until codeCount) {
            if (out.size >= limit) break
            val entryOff = codeIndexOffset + i * CODE_ENTRY_BYTES
            val len = data[entryOff].toInt() and 0xFF
            val c0 = data[entryOff + 1].toInt() and 0xFF
            if (c0 < prefixByte) continue
            if (c0 > prefixByte) break
            if (len == 2) {
                val dataOff = readIntLE(entryOff + 4)
                val dataLen = readIntLE(entryOff + 8)
                addFrom(decodeBlob(dataOff, dataLen), 3)
            }
        }
        return out
    }

    /** Associated next characters/phrases following [precedingText] (keyed by its last codepoint). */
    fun lookupAssociations(precedingText: String): List<String> {
        if (precedingText.isEmpty() || assocCount == 0) return emptyList()
        val cp = precedingText.codePointBefore(precedingText.length)
        var lo = 0
        var hi = assocCount - 1
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val entryOff = assocIndexOffset + mid * ASSOC_ENTRY_BYTES
            val midCp = readIntLE(entryOff)
            when {
                midCp < cp -> lo = mid + 1
                midCp > cp -> hi = mid - 1
                else -> {
                    val dataOff = readIntLE(entryOff + 4)
                    val dataLen = readIntLE(entryOff + 8)
                    return decodeBlob(dataOff, dataLen)
                }
            }
        }
        return emptyList()
    }

    fun codeEntryCount(): Int = codeCount
    fun assocEntryCount(): Int = assocCount

    private fun readCodeKey(entryOff: Int): Int {
        val c0 = data[entryOff + 1].toInt() and 0xFF
        val c1 = data[entryOff + 2].toInt() and 0xFF
        return (c0 shl 8) or c1
    }

    private fun readIntLE(offset: Int): Int {
        return (data[offset].toInt() and 0xFF) or
            ((data[offset + 1].toInt() and 0xFF) shl 8) or
            ((data[offset + 2].toInt() and 0xFF) shl 16) or
            ((data[offset + 3].toInt() and 0xFF) shl 24)
    }

    private fun decodeBlob(relOffset: Int, byteLen: Int): List<String> {
        if (byteLen <= 0) return emptyList()
        val start = poolOffset + relOffset
        val end = start + byteLen
        val out = ArrayList<String>(16)
        var segStart = start
        var i = start
        while (i < end) {
            if (data[i].toInt() == 0) {
                if (i > segStart) {
                    out.add(String(data, segStart, i - segStart, StandardCharsets.UTF_8))
                }
                segStart = i + 1
            }
            i++
        }
        if (end > segStart) {
            out.add(String(data, segStart, end - segStart, StandardCharsets.UTF_8))
        }
        return out
    }

    companion object {
        private const val HEADER_BYTES = 16
        private const val CODE_ENTRY_BYTES = 12
        private const val ASSOC_ENTRY_BYTES = 12
        private const val MAGIC = 0x4B514B43 // "CKQK" little-endian
        private const val VERSION = 1
        private const val MAX_TABLE_BYTES = 8 * 1024 * 1024

        private fun packCodeKey(code: String): Int {
            val c0 = code[0].code and 0xFF
            val c1 = if (code.length > 1) code[1].code and 0xFF else 0
            return (c0 shl 8) or c1
        }

        fun fromStream(stream: InputStream): QuickTable {
            val bytes = stream.readBytes()
            return fromBytes(bytes)
        }

        fun fromBytes(bytes: ByteArray): QuickTable {
            require(bytes.size >= HEADER_BYTES) { "Quick table too short: ${bytes.size}" }
            require(bytes.size <= MAX_TABLE_BYTES) { "Quick table too large: ${bytes.size}" }

            val bb = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            val magic = bb.int
            require(magic == MAGIC) { "Invalid Quick table magic: 0x${magic.toString(16)}" }
            val version = bb.short.toInt() and 0xFFFF
            require(version == VERSION) { "Unsupported Quick table version: $version" }
            bb.short // flags
            val codeCount = bb.int
            val assocCount = bb.int
            require(codeCount in 0..10_000) { "Invalid code count: $codeCount" }
            require(assocCount in 0..200_000) { "Invalid assoc count: $assocCount" }

            val codeIndexOffset = HEADER_BYTES
            val assocIndexOffset = codeIndexOffset + codeCount * CODE_ENTRY_BYTES
            val poolOffset = assocIndexOffset + assocCount * ASSOC_ENTRY_BYTES
            require(poolOffset <= bytes.size) { "Quick table index exceeds file length" }
            val poolSize = bytes.size - poolOffset

            // Validate code index bounds and strictly ascending key order
            var prevCodeKey = -1
            for (i in 0 until codeCount) {
                val off = codeIndexOffset + i * CODE_ENTRY_BYTES
                val len = bytes[off].toInt() and 0xFF
                require(len in 1..2) { "Invalid code length $len at index $i" }
                val c0 = bytes[off + 1].toInt() and 0xFF
                val c1 = bytes[off + 2].toInt() and 0xFF
                val key = (c0 shl 8) or c1
                require(key > prevCodeKey) { "Code index not strictly sorted at $i" }
                prevCodeKey = key
                val dataOff = bb.getInt(off + 4)
                val dataLen = bb.getInt(off + 8)
                require(dataOff >= 0 && dataLen >= 0 && dataOff + dataLen <= poolSize) {
                    "Code blob out of bounds at $i"
                }
            }

            // Validate association index bounds and strictly ascending codepoint order
            var prevCp = -1
            for (i in 0 until assocCount) {
                val off = assocIndexOffset + i * ASSOC_ENTRY_BYTES
                val cp = bb.getInt(off)
                require(cp > prevCp) { "Assoc index not strictly sorted at $i" }
                prevCp = cp
                val dataOff = bb.getInt(off + 4)
                val dataLen = bb.getInt(off + 8)
                require(dataOff >= 0 && dataLen >= 0 && dataOff + dataLen <= poolSize) {
                    "Assoc blob out of bounds at $i"
                }
            }

            return QuickTable(
                data = bytes,
                codeCount = codeCount,
                assocCount = assocCount,
                codeIndexOffset = codeIndexOffset,
                assocIndexOffset = assocIndexOffset,
                poolOffset = poolOffset,
            )
        }
    }
}
