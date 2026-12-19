package com.shilapi.xcertplay.airplay

import java.math.BigInteger

/**
 * Experimental (Zeekr): offer spatial audio (APAC) to the iPhone and record what it answers. Nothing is decoded.
 *
 * Only the format indices 65 and 66 have been observed from a real iPhone (a CarPlay receiver's own logs, luka-dev
 * mib2q-carplay-rgi #62: 66 with Atmos, 65 without). How a receiver has to declare formats above bit 63 is not known,
 * so the offer is made in one of two candidate forms, and the iPhone's SETUP answer, the stream keys and the first
 * packets go to the session log. A stream the iPhone opens with such a format is captured, not played.
 */
object ApacProbe {
    const val OFF = 0
    /** One integer wider than 64 bits in audioOutputFormats (bplist 16-byte integer). */
    const val WIDE_MASK = 1
    /** audioOutputFormats unchanged, plus a list of format indices in audioOutputFormatsExtended. */
    const val INDEX_LIST = 2
    /** 67 (7.1, unconfirmed): its layout family is one mapac takes as it is. (5.1, 65, has a family it rejects.) */
    const val INDEX_LIST_71 = 3
    /** 68 (7.1.4, unconfirmed) before 67: the car's own layout, a family mapac takes as it is. */
    const val INDEX_LIST_714 = 4
    const val LAST_MODE = INDEX_LIST_714

    val CANDIDATE_INDICES = listOf(66, 65)
    const val EXTENDED_KEY = "audioOutputFormatsExtended"
    /** Packets of an APAC stream whose first bytes go to the session log. */
    const val LOGGED_PACKETS = 3
    private const val LOGGED_BYTES = 48

    /** [base] with the candidate APAC bits, as one integer. */
    fun wideMask(base: Long): BigInteger =
        CANDIDATE_INDICES.fold(BigInteger.valueOf(base)) { mask, bit -> mask.setBit(bit) }

    /** [base] in the form the offer needs: an Int as before, or the wide mask. */
    fun outputFormats(base: Int, mode: Int): Any = if (mode == WIDE_MASK) wideMask(base.toLong()) else base

    /** The spatial indices a mode offers, preferred first. */
    fun candidates(mode: Int): List<Int> = when (mode) {
        INDEX_LIST_71 -> listOf(67)
        INDEX_LIST_714 -> listOf(68, 67)
        else -> CANDIDATE_INDICES
    }

    fun isIndexList(mode: Int) = mode == INDEX_LIST || mode == INDEX_LIST_71 || mode == INDEX_LIST_714

    /** The index list for an index-list mode: its candidates, then the index of [base]'s lowest format bit. */
    fun indexList(base: Int, mode: Int = INDEX_LIST): List<Int> = candidates(mode) + Integer.numberOfTrailingZeros(base)

    /** The iPhone chose a spatial format for a stream: an audioFormatIndex above 63, a wide format or APAP packets. */
    fun isSpatialChoice(stream: Map<String, Any?>): Boolean =
        ((stream["audioFormatIndex"] as? Number)?.toInt() ?: 0) >= 64 || isWide(stream["audioFormat"]) ||
            stream["packetFormatAPAP"] == true

    /** A format value the iPhone chose that does not fit the 64-bit codecs this receiver knows. */
    fun isWide(value: Any?): Boolean = value is BigInteger && value.bitLength() > 64

    fun hex(value: Any?): String = when (value) {
        is BigInteger -> "0x" + value.toString(16)
        is Number -> "0x" + java.lang.Long.toHexString(value.toLong())
        null -> "none"
        else -> value.toString()
    }

    /** A stream's SETUP keys and values for the log; keys and other byte data show only their size. */
    fun setupLine(type: Int, stream: Map<String, Any?>): String =
        "APAC probe: setup type=$type " + stream.entries.sortedBy { it.key }.joinToString(" ") { (key, value) ->
            "$key=" + when {
                key == "shk" || value is ByteArray -> "<${(value as? ByteArray)?.size ?: 0} bytes>"
                key.startsWith("audioFormat") || key.startsWith("audioOutputFormat") -> hex(value)
                else -> value.toString().take(120)
            }
        }

    fun packetLine(type: Int, index: Int, rtp: ByteArray?): String =
        "APAC probe: packet type=$type #$index bytes=${rtp?.size ?: -1} head=" +
            (rtp?.take(LOGGED_BYTES)?.joinToString("") { "%02x".format(it) } ?: "none")
}
