package com.shilapi.xcertplay.media

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max

/**
 * Experimental (Zeekr): plays a buffered APAC stream with [ApacDecoder], finding what it needs on the way.
 *
 * The stream's framing (packetFormatAPAP) and where its magic cookie travels are not known yet, so the player
 * looks for both and reports every step: a cookie inside the first payloads ([ApacDecoder.findCookies]), then the
 * offset inside each payload where a packet decodes. Decoding and output run on their own thread; packets come in
 * at the buffered stream's pace. PCM goes out as a Float32 AudioTrack in the stream's channel count (5.1, 5.1.2,
 * 7.1, 7.1.4), in the stream's own channel order (the mapping to Android's is checked with the channel test).
 * An ordinary track on the same stream carries an MPEG-4 ES descriptor in field 18 instead ([AacCookie]); its
 * access units go to the platform AAC decoder ([ApapAacDecoder]) and out as 16-bit PCM.
 */
class ApacPlayer(private val log: (String) -> Unit) {
    private val queue = LinkedBlockingQueue<ByteArray>(QUEUE_LIMIT)
    @Volatile private var running = true
    private var decoder: ApacDecoder? = null
    private var payloadOffset = 0
    @Volatile private var track: AudioTrack? = null
    private var out = FloatArray(0)
    private var searched = 0
    private var decoded = 0
    private var failed = 0
    private var dropped = 0
    private var failedInRow = 0
    private var peaks = DoubleArray(0)

    /** One payload (the RTP payload of a buffered frame); dropped when the player falls behind. */
    fun offer(payload: ByteArray) {
        if (!queue.offer(payload)) dropped++
    }

    /**
     * The buffered stream stopped its output (a pause, a flush for a track change or a seek): drop what is queued
     * here too, or up to a second of the old position plays before the new one.
     */
    fun pause() {
        queue.clear()
        releaseTrack()
    }

    /**
     * Stops the thread and releases the output from the caller's thread. The player thread may be inside a blocking
     * write that an interrupt does not end (21.12: after a pause the write waited on a paused track; the stream's
     * close never got a summary, and later sessions of the same process played fractions of a second or nothing
     * until ZeePlay was restarted). Releasing the track ends that write.
     */
    fun stop() {
        running = false
        queue.clear()
        thread.interrupt()
        releaseTrack()
    }

    /**
     * Drops the output: a blocking write on it returns at once, and the next packet opens a new one. Used instead of
     * pause and flush, which left the player thread blocked in write on a paused track with nobody to call play.
     */
    private fun releaseTrack() {
        val old = track ?: return
        track = null
        runCatching { old.pause(); old.flush() }
        runCatching { old.release() }
    }

    private fun run() {
        try {
            if (!ApacDecoder.available) {
                log("APAC player: decoder library absent (build with -Papac=true)")
                return
            }
            while (running) {
                val payload = queue.poll(500, TimeUnit.MILLISECONDS) ?: continue
                handle(payload)
            }
        } catch (_: InterruptedException) {
        } catch (error: Throwable) {
            log("APAC player: stopped (${error.javaClass.simpleName} ${error.message?.take(80)})")
        } finally {
            summary()
            releaseTrack()
            decoder?.close()
            aac?.close()
        }
    }

    private var tlvLogged = 0
    private var tlvFailures = 0
    private var cookie: ByteArray? = null
    private var failedCookie: ByteArray? = null
    private var aac: ApapAacDecoder? = null
    private val pcm = ApapAacDecoder.ShortArrayBuilder()
    private var aacDecoded = 0
    private var aacFailed = 0

    /**
     * First as an APAP field list (cookie in field 18, the access unit after the list); when the payload does not
     * read as one, by searching it for a cookie and a packet start ([findDecoder]).
     */
    private fun handle(payload: ByteArray) {
        val tlv = com.shilapi.xcertplay.airplay.ApapTlv.parse(payload)
        if (tlv == null) {
            if (tlvFailures++ < 3) log("APAC player: payload is not a field list (${payload.size} bytes)")
            if (decoder == null) findDecoder(payload) else play(payload)
            return
        }
        if (tlvLogged++ < 4) log("APAC player: fields ${tlv.summary()}")
        val value = tlv.value(com.shilapi.xcertplay.airplay.ApapTlv.COOKIE)
        if (value != null && !value.contentEquals(cookie) && !value.contentEquals(failedCookie) &&
            AacCookie.isEsDescriptor(value)) {
            // An ordinary track on the same stream (19.12: after an Atmos track, an MPEG-4 ES descriptor).
            decoder?.close(); decoder = null
            aac?.close(); aac = null
            val parsed = AacCookie.parse(value)
            aac = parsed?.let { ApapAacDecoder.open(it, log) }
            if (aac != null) cookie = value else {
                failedCookie = value
                log("APAC player: field 18 (${value.size} bytes, ${hex(value, 16)}…) is an ES descriptor without a " +
                    "usable AAC configuration")
            }
        }
        if (aac != null && (value == null || value.contentEquals(cookie))) {
            if (tlv.accessUnit.isNotEmpty()) playAac(tlv.accessUnit)
            return
        }
        if (value != null && !value.contentEquals(failedCookie) && (decoder == null || !value.contentEquals(cookie))) {
            decoder?.close(); decoder = null
            aac?.close(); aac = null
            // The field as it is and around a 'dapa' tag, then any slice of it that parses as a configuration.
            val candidates = com.shilapi.xcertplay.airplay.ApapTlv.cookieCandidates(value) +
                ApacDecoder.findCookies(value, COOKIE_MAX_OFFSET).map { (o, l, _) -> value.copyOfRange(o, o + l) }
            var firstError: String? = null
            for (candidate in candidates) {
                val next = ApacDecoder.open(candidate)
                if (next == null && firstError == null) firstError = ApacDecoder.lastError()
                if (next != null) {
                    log("APAC player: cookie from field 18 (${candidate.size} bytes, ${hex(candidate, 16)}…): " +
                        "${next.channels} ch ${next.sampleRate} Hz, layout family ${next.layoutFamily}")
                    decoder = next; cookie = value; payloadOffset = 0
                    break
                }
            }
            if (decoder == null) failedCookie = value
            if (decoder == null) log("APAC player: field 18 (${value.size} bytes, ${hex(value, 16)}…) is not an APAC " +
                "cookie: ${(firstError ?: ApacDecoder.lastError()).take(300)}")
        }
        // The first packets after a start carry the field list with no access unit (au=0, 20.12); nothing to decode.
        if (decoder != null && tlv.accessUnit.isNotEmpty()) play(tlv.accessUnit)
    }

    /** Cookies found so far: the bytes, the payload they came in and what followed them there. */
    private class Candidate(val cookie: ByteArray, val payloadIndex: Int, val rest: ByteArray)
    private val candidates = ArrayList<Candidate>()

    /**
     * Look for a cookie in each new payload, then try every cookie found so far on what follows it: the rest of its
     * own payload and each later payload, at each small offset, until a packet decodes.
     */
    private fun findDecoder(payload: ByteArray) {
        if (searched >= SEARCH_PAYLOADS) return
        searched++
        for ((offset, length, channels) in ApacDecoder.findCookies(payload, COOKIE_MAX_OFFSET)) {
            if (candidates.size >= MAX_CANDIDATES) break
            candidates.add(Candidate(payload.copyOfRange(offset, offset + length), searched, payload.copyOfRange(offset + length, payload.size)))
            log("APAC player: cookie candidate in payload #$searched at $offset, $length bytes, $channels ch " +
                "(${hex(payload.copyOfRange(offset, offset + length), 32)}…)")
        }
        for (candidate in candidates) {
            val trial = if (candidate.payloadIndex == searched) candidate.rest else payload
            if (trial.isEmpty()) continue
            val next = ApacDecoder.open(candidate.cookie) ?: continue
            val buffer = FloatArray(1024 * next.channels)
            for (skip in 0..minOf(PACKET_MAX_OFFSET, trial.size - 1)) {
                if (next.decode(trial.copyOfRange(skip, trial.size), buffer) > 0) {
                    log("APAC player: decoding with the cookie from payload #${candidate.payloadIndex}: ${next.channels} ch " +
                        "${next.sampleRate} Hz; packets start at offset $skip of payload #$searched")
                    decoder = next
                    payloadOffset = skip
                    return
                }
            }
            next.close()
        }
        if (searched == SEARCH_PAYLOADS) {
            log("APAC player: no packet decoded in the first $SEARCH_PAYLOADS payloads with ${candidates.size} cookie " +
                "candidate(s); last error: ${ApacDecoder.lastError().take(120)}")
        }
    }

    private fun play(payload: ByteArray) {
        val decoder = decoder ?: return
        if (out.size < 1024 * decoder.channels) out = FloatArray(1024 * decoder.channels)
        val packet = if (payloadOffset == 0) payload else payload.copyOfRange(minOf(payloadOffset, payload.size), payload.size)
        val frames = decoder.decode(packet, out)
        if (frames <= 0) {
            // The first error in full: an inactive feature (bwe2-unavailable, cac-unavailable) names itself there.
            if (failed++ < 5) log("APAC player: packet ${decoded + failed} did not decode ($frames " +
                "${ApacDecoder.lastError().take(if (failed == 1) 400 else 100)})")
            // The configuration may have changed inside the stream (a new track): look for the cookie again.
            if (++failedInRow >= FAILURES_BEFORE_RESEARCH) {
                log("APAC player: $failedInRow packets in a row did not decode; looking for the cookie again")
                decoder.close(); this.decoder = null; candidates.clear(); searched = 0; failedInRow = 0
            }
            return
        }
        failedInRow = 0
        decoded++
        // 7.1 and 7.1.4: APAC carries the side pair (Ls Rs) before the rear pair (Rls Rrs); Android's 7.1 and 7.1.4
        // (like mapac's WAV export, which reorders [0,1,2,3,6,7,4,5,…]) have the rear pair first. 5.1.2 comes out
        // L R C LFE Ls Rs Ltf Rtf, which is Android's order already.
        val n = decoder.channels
        if (n == 12 || (n == 8 && !decoder.isFiveOneTwo)) for (f in 0 until frames) {
            val o = f * n
            val s0 = out[o + 4]; val s1 = out[o + 5]
            out[o + 4] = out[o + 6]; out[o + 5] = out[o + 7]
            out[o + 6] = s0; out[o + 7] = s1
        }
        if (peaks.size != decoder.channels) peaks = DoubleArray(decoder.channels)
        for (i in 0 until frames * decoder.channels) {
            val c = i % decoder.channels
            peaks[c] = max(peaks[c], abs(out[i].toDouble()))
        }
        track?.takeIf { it.channelCount != decoder.channels || it.audioFormat != AudioFormat.ENCODING_PCM_FLOAT ||
            trackFiveOneTwo != decoder.isFiveOneTwo }?.let { it.release(); track = null }
        val output = track ?: openTrack(decoder)?.also { track = it } ?: return
        write(output) { it.write(out, 0, frames * decoder.channels, AudioTrack.WRITE_BLOCKING) }
        if (decoded % SUMMARY_EVERY == 0) summary()
    }

    private fun playAac(unit: ByteArray) {
        val aac = aac ?: return
        pcm.clear()
        val shorts = aac.decode(unit, pcm)
        if (shorts < 0) {
            if (aacFailed++ < 5) log("APAC player: AAC unit ${aacDecoded + aacFailed} did not decode (${unit.size} bytes)")
            return
        }
        if (shorts == 0) return
        aacDecoded++
        val channels = aac.outputChannels
        if (peaks.size != channels) peaks = DoubleArray(channels)
        for (i in 0 until shorts) {
            val c = i % channels
            peaks[c] = max(peaks[c], abs(pcm.data[i] / 32768.0))
        }
        track?.takeIf { it.channelCount != channels || it.audioFormat != AudioFormat.ENCODING_PCM_16BIT }
            ?.let { it.release(); track = null }
        val output = track ?: openTrack(channels, aac.outputRate, AudioFormat.ENCODING_PCM_16BIT)?.also { track = it } ?: return
        write(output) { it.write(pcm.data, 0, shorts, AudioTrack.WRITE_BLOCKING) }
        if (aacDecoded % SUMMARY_EVERY == 0) summary()
    }

    private var trackFiveOneTwo = false

    /** Plays and writes; a track released meanwhile by [pause] or [stop] only drops this packet. */
    private inline fun write(output: AudioTrack, block: (AudioTrack) -> Int) {
        val written = runCatching {
            if (output.playState != AudioTrack.PLAYSTATE_PLAYING) output.play()
            block(output)
        }.getOrDefault(AudioTrack.ERROR_DEAD_OBJECT)
        if (written < 0 && track === output) track = null
    }

    private fun openTrack(decoder: ApacDecoder): AudioTrack? =
        openTrack(decoder.channels, decoder.sampleRate, AudioFormat.ENCODING_PCM_FLOAT, decoder.isFiveOneTwo)
            .also { trackFiveOneTwo = decoder.isFiveOneTwo }

    private fun openTrack(channels: Int, sampleRate: Int, encoding: Int, fiveOneTwo: Boolean = false): AudioTrack? {
        if (encoding != AudioFormat.ENCODING_PCM_FLOAT) trackFiveOneTwo = false
        // 8 channels are 7.1 (family 128, index 67) or Atmos 5.1.2 (194, index 66). 20.12: 7.1 went out with the
        // 5.1.2 mask, so its rear pair was played as the top pair.
        val mask = when (channels) {
            1 -> AudioFormat.CHANNEL_OUT_MONO
            2 -> AudioFormat.CHANNEL_OUT_STEREO
            6 -> AudioFormat.CHANNEL_OUT_5POINT1
            8 -> if (fiveOneTwo && Build.VERSION.SDK_INT >= 32) AudioFormat.CHANNEL_OUT_5POINT1POINT2
                else AudioFormat.CHANNEL_OUT_7POINT1_SURROUND
            12 -> if (Build.VERSION.SDK_INT >= 32) AudioFormat.CHANNEL_OUT_7POINT1POINT4 else 0
            else -> 0
        }
        if (mask == 0) {
            log("APAC player: no output for $channels channels")
            return null
        }
        return runCatching {
            val format = AudioFormat.Builder().setEncoding(encoding)
                .setSampleRate(sampleRate).setChannelMask(mask).build()
            val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
            val bytes = sampleRate / 2 * channels * (if (encoding == AudioFormat.ENCODING_PCM_FLOAT) 4 else 2)
            AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                .setBufferSizeInBytes(bytes).setTransferMode(AudioTrack.MODE_STREAM).build().also {
                    it.play()
                    log("APAC player: output $channels ch ${if (encoding == AudioFormat.ENCODING_PCM_FLOAT) "float" else "pcm16"} $sampleRate Hz mask=0x${Integer.toHexString(mask)} " +
                        "routed=${it.routedDevice?.let { d -> "${d.type}/${d.address}" }}")
                }
        }.onFailure { log("APAC player: output failed ${it.javaClass.simpleName} ${it.message?.take(80)}") }.getOrNull()
    }

    private fun summary() {
        val levels = peaks.joinToString(" ") { if (it <= 0.0) "-inf" else "%.0f".format(20 * log10(it)) }
        log("APAC player: decoded=$decoded failed=$failed aac=$aacDecoded/$aacFailed dropped=$dropped peak dBFS per channel=[$levels]")
        peaks.fill(0.0)
    }

    private fun hex(bytes: ByteArray, limit: Int) = com.shilapi.xcertplay.airplay.groupedHex(bytes, 0, minOf(limit, bytes.size))

    // Last, so every field above is set before the thread can read it.
    private val thread = Thread({ run() }, "apac-player").apply { isDaemon = true; start() }

    companion object {
        private const val QUEUE_LIMIT = 512
        private const val SEARCH_PAYLOADS = 16
        private const val MAX_CANDIDATES = 8
        private const val FAILURES_BEFORE_RESEARCH = 20
        private const val COOKIE_MAX_OFFSET = 64
        private const val PACKET_MAX_OFFSET = 16
        private const val SUMMARY_EVERY = 500
    }
}
