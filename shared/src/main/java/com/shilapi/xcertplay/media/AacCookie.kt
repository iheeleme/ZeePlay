package com.shilapi.xcertplay.media

/**
 * An MPEG-4 ES descriptor ('esds' body, ISO/IEC 14496-1) as the iPhone sends it in APAP field 18 for an AAC track
 * (19.12: a 39-byte `03 80 80 80 22 …` after a track change on the same buffered stream), and the
 * AudioSpecificConfig inside it, which MediaCodec takes as csd-0.
 */
class AacCookie(val audioSpecificConfig: ByteArray, val objectType: Int, val sampleRate: Int, val channels: Int) {
    companion object {
        private const val ES = 0x03
        private const val DECODER_CONFIG = 0x04
        private const val DECODER_SPECIFIC = 0x05
        private val RATES = intArrayOf(96000, 88200, 64000, 48000, 44100, 32000, 24000, 22050, 16000, 12000, 11025, 8000, 7350)

        fun isEsDescriptor(value: ByteArray) = value.isNotEmpty() && value[0].toInt() == ES

        fun parse(value: ByteArray): AacCookie? {
            val asc = findSpecific(value, 0, value.size) ?: return null
            if (asc.size < 2) return null
            val bits = Bits(asc)
            var objectType = bits.read(5)
            if (objectType == 31) objectType = 32 + bits.read(6)
            val index = bits.read(4)
            val rate = if (index == 15) bits.read(24) else RATES.getOrNull(index) ?: return null
            val config = bits.read(4)
            val channels = when (config) { in 1..6 -> config; 7 -> 8; else -> return null }
            return AacCookie(asc, objectType, rate, channels)
        }

        /** Walks descriptors in [start, end) and returns the first DecoderSpecificInfo's contents. */
        private fun findSpecific(b: ByteArray, start: Int, end: Int): ByteArray? {
            var p = start
            while (p < end) {
                val tag = b[p++].toInt() and 0xff
                var length = 0
                for (i in 0 until 4) {
                    if (p >= end) return null
                    val c = b[p++].toInt() and 0xff
                    length = (length shl 7) or (c and 0x7f)
                    if (c and 0x80 == 0) break
                }
                val bodyEnd = p + length
                if (bodyEnd > end) return null
                when (tag) {
                    DECODER_SPECIFIC -> return b.copyOfRange(p, bodyEnd)
                    ES -> {
                        if (p + 3 > bodyEnd) return null
                        val flags = b[p + 2].toInt() and 0xff
                        var q = p + 3
                        if (flags and 0x80 != 0) q += 2
                        if (flags and 0x40 != 0) { if (q >= bodyEnd) return null; q += 1 + (b[q].toInt() and 0xff) }
                        if (flags and 0x20 != 0) q += 2
                        findSpecific(b, q, bodyEnd)?.let { return it }
                    }
                    DECODER_CONFIG -> findSpecific(b, p + 13, bodyEnd)?.let { return it }
                }
                p = bodyEnd
            }
            return null
        }
    }

    private class Bits(private val b: ByteArray) {
        private var bit = 0
        fun read(n: Int): Int {
            var v = 0
            repeat(n) {
                val byte = if (bit / 8 < b.size) b[bit / 8].toInt() else 0
                v = (v shl 1) or ((byte shr (7 - bit % 8)) and 1)
                bit++
            }
            return v
        }
    }
}
