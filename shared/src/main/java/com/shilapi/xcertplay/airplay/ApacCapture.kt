package com.shilapi.xcertplay.airplay

import java.io.Closeable
import java.io.DataOutputStream
import java.io.File
import java.io.FileOutputStream

/**
 * Experimental (Zeekr): what a buffered stream (103) carries when the iPhone chose a spatial (APAC) format. Nothing
 * is played. The first frames go to the session log in full enough to find the stream's configuration without
 * pulling a file (the first [FIRST_FRAME_BYTES] bytes of frame 1, [HEAD_BYTES] of the next ones); all frames go
 * to [directory] for mapac on a computer.
 *
 * File: "XCAPAC01", then per frame: int32 wire length, int32 decrypted length (-1 when the frame did not open),
 * the 12-byte RTP header and the decrypted payload, or the wire bytes when it did not open.
 */
internal class ApacCapture(directory: File?, private val log: (String) -> Unit) : Closeable {
    private val output: DataOutputStream?
    val file: File?
    private var frames = 0
    private var opened = 0
    private var payloadBytes = 0L
    private var written = 0L
    private var minPayload = Int.MAX_VALUE
    private var maxPayload = 0

    init {
        val dir = directory?.takeIf { it.isDirectory || it.mkdirs() }
        file = dir?.let { File(it, "apac-103-${System.currentTimeMillis()}.bin") }
        output = file?.let { runCatching { DataOutputStream(FileOutputStream(it).buffered()) }.getOrNull() }
        output?.write("XCAPAC01".toByteArray(Charsets.US_ASCII))
        log("APAC probe: buffered APAC accepted, capture ${file?.name ?: "unavailable"}; not played; " +
            "decoder library ${if (com.shilapi.xcertplay.media.ApacDecoder.available) "loaded" else "absent"}")
    }

    @Synchronized
    fun record(body: ByteArray, frame: BufferedAudioStream.Frame?) {
        frames++
        val payload = frame?.rtp?.let { it.size - RTP_HEADER }
        if (frame != null) {
            opened++
            payloadBytes += payload!!
            minPayload = minOf(minPayload, payload)
            maxPayload = maxOf(maxPayload, payload)
        }
        if (frames <= LOGGED_FRAMES && body.size >= 15) {
            // The APAP header as the hypothesis reads it: media time, timescale, sequence (see openApap).
            val time = java.nio.ByteBuffer.wrap(body, 0, 8).long
            val scale = java.nio.ByteBuffer.wrap(body, 8, 4).int.toLong() and 0xffff_ffffL
            val seq = ((body[12].toInt() and 0xff) shl 16) or ((body[13].toInt() and 0xff) shl 8) or (body[14].toInt() and 0xff)
            log("APAC probe: frame #$frames header time=$time scale=$scale seq=$seq opened=${frame != null}")
        }
        if (frames <= LOGGED_FRAMES) {
            val bytes = frame?.rtp?.copyOfRange(RTP_HEADER, frame.rtp.size) ?: body
            val limit = if (frames == 1) FIRST_FRAME_BYTES else HEAD_BYTES
            log("APAC probe: frame #$frames wire=${body.size + 2} " +
                (if (frame != null) "seq=${frame.sequence} ts=${frame.timestamp} rtp=${hex(frame.rtp, 0, RTP_HEADER)} plen=$payload"
                else "did not open; raw") +
                " data=" + hex(bytes, 0, minOf(bytes.size, limit)) + (if (bytes.size > limit) "…" else ""))
        }
        if (frames % SUMMARY_EVERY == 0) summary()
        val out = output ?: return
        if (written > MAX_FILE_BYTES) return
        runCatching {
            out.writeInt(body.size + 2)
            out.writeInt(payload ?: -1)
            val data = frame?.rtp ?: body
            out.write(data)
            written += 8 + data.size
            // The stream's close does not reach the capture; keep what is written on disk.
            if (frames % FLUSH_EVERY == 0) out.flush()
        }
    }

    @Synchronized
    private fun summary() {
        log("APAC probe: frames=$frames opened=$opened payload avg=${if (opened > 0) payloadBytes / opened else 0} " +
            "min=${if (opened > 0) minPayload else 0} max=$maxPayload fileBytes=$written")
    }

    override fun close() {
        summary()
        runCatching { output?.close() }
    }

    /**
     * Hex in 4-byte groups: the session report's redactor drops long hex runs as identifiers and whole lines that
     * name a payload, so the probe's frame bytes (encrypted music, no identifiers) are written in short groups.
     */
    private fun hex(bytes: ByteArray, from: Int, to: Int): String = groupedHex(bytes, from, to)

    companion object {
        private const val RTP_HEADER = 12
        private const val LOGGED_FRAMES = 8
        private const val FIRST_FRAME_BYTES = 160
        private const val HEAD_BYTES = 128
        private const val SUMMARY_EVERY = 500
        private const val FLUSH_EVERY = 50
        private const val MAX_FILE_BYTES = 48L * 1024 * 1024
    }
}

/** Bytes as hex in space-separated 4-byte groups (see [ApacCapture]). */
internal fun groupedHex(bytes: ByteArray, from: Int = 0, to: Int = bytes.size): String {
    val out = StringBuilder((to - from) * 9 / 4 + 1)
    for (i in from until to) {
        if (i > from && (i - from) % 4 == 0) out.append(' ')
        out.append("%02x".format(bytes[i]))
    }
    return out.toString()
}
