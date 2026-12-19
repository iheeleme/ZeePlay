package com.shilapi.xcertplay.airplay

/**
 * Experimental (APAC probe), a hypothesis checked against the stream: a decrypted APAP payload starts with a list
 * of ULEB128 (id, length, value) fields ended by id 0, and the codec access unit follows. Field 18 is expected to
 * carry the stream's magic cookie.
 */
internal class ApapTlv private constructor(val fields: List<Pair<Int, ByteArray>>, val accessUnit: ByteArray) {
    fun value(id: Int): ByteArray? = fields.firstOrNull { it.first == id }?.second

    /** "id:length" of every field, for the session log. */
    fun summary(): String = fields.joinToString(" ") { "${it.first}:${it.second.size}" } + " au=${accessUnit.size}"

    companion object {
        const val COOKIE = 18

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

        /** The cookie as mapac takes it: the value, or without its 8-byte box header when it is a 'dapa' box. */
        fun cookieCandidates(value: ByteArray): List<ByteArray> {
            val list = mutableListOf(value)
            if (value.size > 8 && String(value, 4, 4, Charsets.US_ASCII) == "dapa") list.add(value.copyOfRange(8, value.size))
            return list
        }
    }
}
