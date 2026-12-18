package com.shilapi.xcertplay.airplay

import java.io.DataInputStream

/**
 * Experimental (APAC probe): framing of a buffered stream in the APAP packet format, which the iPhone uses on stream
 * 103 once the receiver offers spatial audio (17/18.12: "invalid frame length 0" with the AAC framing, whose first
 * two bytes are a length). Not known yet, so [detect] logs the stream's first bytes and picks the first of these
 * that makes the next frame's prefix plausible too: a 2-byte or 4-byte big-endian length, counting itself or not.
 */
internal class ApapFraming private constructor(val prefixBytes: Int, private val countsItself: Boolean) {
    /** The next frame's body, or null when its length is implausible. */
    fun next(input: DataInputStream): ByteArray? {
        val length = readLength(input, prefixBytes)
        val bodySize = if (countsItself) length - prefixBytes else length
        if (bodySize !in 1..MAX_FRAME) return null
        return ByteArray(bodySize.toInt()).also { input.readFully(it) }
    }

    companion object {
        private const val HEAD_BYTES = 256
        private const val MAX_FRAME = 1L shl 20

        fun detect(input: DataInputStream, log: (String) -> Unit): ApapFraming? {
            input.mark(1 shl 21)
            val head = ByteArray(HEAD_BYTES)
            val read = input.read(head, 0, HEAD_BYTES).coerceAtLeast(0)
            log("Buffered audio: APAP head ($read bytes)=" + head.take(read).joinToString("") { "%02x".format(it) })
            input.reset()
            for ((prefix, counts) in listOf(4 to true, 4 to false, 2 to true, 2 to false)) {
                input.mark(1 shl 21)
                // Three frames in a row must have plausible lengths and complete bodies. The stream may end at a
                // frame boundary (a short test stream), never inside a body.
                val fits = runCatching {
                    for (k in 0 until 3) {
                        val length = try { readLength(input, prefix) } catch (_: java.io.EOFException) { return@runCatching k > 0 }
                        val body = if (counts) length - prefix else length
                        if (body !in 1..MAX_FRAME) return@runCatching false
                        input.skipNBytesCompat(body)
                    }
                    true
                }.getOrDefault(false)
                input.reset()
                if (fits) {
                    log("Buffered audio: APAP framing ${prefix}-byte length${if (counts) " counting itself" else ""}")
                    return ApapFraming(prefix, counts)
                }
            }
            log("Buffered audio: APAP framing not recognised")
            return null
        }

        private fun readLength(input: DataInputStream, bytes: Int): Long =
            if (bytes == 4) input.readInt().toLong() and 0xffff_ffffL else input.readUnsignedShort().toLong()

        private fun DataInputStream.skipNBytesCompat(count: Long) {
            var left = count
            while (left > 0) {
                val skipped = skip(left)
                if (skipped <= 0) {
                    if (read() < 0) throw java.io.EOFException()
                    left--
                } else left -= skipped
            }
        }
    }
}
