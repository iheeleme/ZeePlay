package com.shilapi.xcertplay.media

import android.media.MediaCodec
import android.media.MediaFormat

/**
 * AAC access units from an APAP stream (an ordinary, non-spatial track on the buffered stream), decoded with the
 * platform's AAC decoder into interleaved 16-bit PCM. Synchronous: one access unit in, whatever PCM is ready out.
 */
class ApapAacDecoder private constructor(private val codec: MediaCodec, val sampleRate: Int, val channels: Int) {
    private val info = MediaCodec.BufferInfo()
    private var pts = 0L
    var outputChannels = channels; private set
    var outputRate = sampleRate; private set

    /** Feeds [unit]; appends ready PCM to [out] and returns the number of shorts added, or -1 on a codec error. */
    fun decode(unit: ByteArray, out: ShortArrayBuilder): Int = runCatching {
        val input = codec.dequeueInputBuffer(INPUT_TIMEOUT_US)
        if (input >= 0) {
            val buffer = codec.getInputBuffer(input)!!
            buffer.clear(); buffer.put(unit)
            codec.queueInputBuffer(input, 0, unit.size, pts, 0)
            pts += 1024L * 1_000_000 / sampleRate
        }
        var added = 0
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                outputChannels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                outputRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                continue
            }
            if (index < 0) break
            val buffer = codec.getOutputBuffer(index)!!
            buffer.position(info.offset); buffer.limit(info.offset + info.size)
            val shorts = buffer.order(java.nio.ByteOrder.nativeOrder()).asShortBuffer()
            added += out.append(shorts)
            codec.releaseOutputBuffer(index, false)
        }
        added
    }.getOrElse { -1 }

    fun close() { runCatching { codec.stop() }; runCatching { codec.release() } }

    class ShortArrayBuilder {
        var data = ShortArray(8192); private set
        var size = 0; private set
        fun clear() { size = 0 }
        fun append(source: java.nio.ShortBuffer): Int {
            val n = source.remaining()
            if (size + n > data.size) data = data.copyOf(maxOf(data.size * 2, size + n))
            source.get(data, size, n); size += n
            return n
        }
    }

    companion object {
        private const val INPUT_TIMEOUT_US = 20_000L

        fun open(cookie: AacCookie, log: (String) -> Unit): ApapAacDecoder? = runCatching {
            val format = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, cookie.sampleRate, cookie.channels)
            format.setByteBuffer("csd-0", java.nio.ByteBuffer.wrap(cookie.audioSpecificConfig))
            val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
            codec.configure(format, null, null, 0)
            codec.start()
            log("APAC player: AAC decoder ${codec.name} for object type ${cookie.objectType}, ${cookie.channels} ch " +
                "${cookie.sampleRate} Hz")
            ApapAacDecoder(codec, cookie.sampleRate, cookie.channels)
        }.onFailure { log("APAC player: AAC decoder failed ${it.javaClass.simpleName} ${it.message?.take(80)}") }.getOrNull()
    }
}
