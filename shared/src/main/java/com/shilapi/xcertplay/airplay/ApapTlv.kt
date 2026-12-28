package com.shilapi.xcertplay.airplay

/**
 * Experimental (APAC probe), a hypothesis checked against the stream: a decrypted APAP payload starts with a list
 * of ULEB128 (id, length, value) fields ended by id 0, and the codec access unit follows. Field 18 is expected to
 * carry the stream's magic cookie.
 */
internal class ApapTlv private constructor(val fields: List<Pair<Int, ByteArray>>, val accessUnit: ByteArray) {
    fun value(id: Int): ByteArray? = fields.firstOrNull { it.first == id }?.second

    /**
     * "id:length" of every field, for the session log, with the value of the small integer fields the notes name
     * (2 format index, 8 samples per frame, 17 cookie id, 20 source format index) as "=value".
     */
    fun summary(): String = fields.joinToString(" ") { (id, value) ->
        "$id:${value.size}" + if (id in INTEGER_FIELDS && value.size <= 8) "=${bigEndian(value)}" else ""
    } + " au=${accessUnit.size}"

    companion object {
        const val COOKIE = 18
        private val INTEGER_FIELDS = setOf(2, 8, 10, 17, 20)

        private fun bigEndian(value: ByteArray): Long = value.fold(0L) { acc, b -> (acc shl 8) or (b.toLong() and 0xff) }

        /** The fields and the access unit, or null when [payload] does not read as such a list. */
        fun parse(payload: ByteArray): ApapTlv? {
            var at = 0
            val fields = ArrayList<Pair<Int, ByteArray>>()
            fun uleb(): Long? {
                var value = 0L
                var shift = 0
                while (at < payload.size && shift < 35) {
                    val b = payload[at++].toInt() and 0xff
                    value = value or ((b and 0x7f).toLong() shl shift)
                    if (b and 0x80 == 0) return value
                    shift += 7
                }
                return null
            }
            while (fields.size < 64) {
                val id = uleb() ?: return null
                if (id == 0L) return ApapTlv(fields, payload.copyOfRange(at, payload.size))
                val length = uleb() ?: return null
                if (length > payload.size - at) return null
                fields.add(id.toInt() to payload.copyOfRange(at, at + length.toInt()))
                at += length.toInt()
            }
            return null
        }

        /**
         * The cookie as mapac may take it: the value itself, then around every 'dapa' inside it (also nested in an
         * 'frma' box): from its size field, from the tag, and after the tag.
         */
        fun cookieCandidates(value: ByteArray): List<ByteArray> {
            val list = mutableListOf(value)
            var at = 0
            while (true) {
                val tag = indexOf(value, DAPA, at)
                if (tag < 0) break
                if (tag >= 4) list.add(value.copyOfRange(tag - 4, value.size))
                list.add(value.copyOfRange(tag, value.size))
                if (tag + 4 < value.size) list.add(value.copyOfRange(tag + 4, value.size))
                at = tag + 1
            }
            return list.distinctBy { it.contentHashCode() }
        }

        private val DAPA = "dapa".toByteArray(Charsets.US_ASCII)

        private fun indexOf(data: ByteArray, pattern: ByteArray, from: Int): Int {
            outer@ for (i in from..data.size - pattern.size) {
                for (j in pattern.indices) if (data[i + j] != pattern[j]) continue@outer
                return i
            }
            return -1
        }
    }
}
