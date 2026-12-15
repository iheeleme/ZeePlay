package com.shilapi.xcertplay

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.Build
import android.os.Handler
import android.os.Looper
import kotlin.math.PI
import kotlin.math.min
import kotlin.math.sin

/**
 * Zeekr (experimental): a short tone in each channel of a 7.1.4 media track, one channel at a time, to hear whether
 * the car's amplifier really feeds 12 speakers from an app (the media bus reports 12 channels, mask 0xb58fc).
 */
internal object ZeekrChannelTest {
    /** Interleaved order of a 7.1.4 track: the channel mask bits, lowest first. */
    val CHANNELS = listOf(
        "FL front left", "FR front right", "C center", "LFE subwoofer",
        "BL back left", "BR back right", "SL side left", "SR side right",
        "TFL top front left", "TFR top front right", "TBL top back left", "TBR top back right",
    )
    private const val RATE = 48_000
    private const val TONE_MS = 1_400
    private const val GAP_MS = 500
    private const val AMPLITUDE = 0.25

    @Volatile private var running: Thread? = null

    val isRunning: Boolean get() = running != null

    fun stop() { running?.interrupt() }

    /** Plays all channels in turn; [onStep] (main thread) gets the 0-based channel, or -1 when done. */
    fun start(onStep: (Int) -> Unit) {
        if (running != null || Build.VERSION.SDK_INT < 32) return
        val main = Handler(Looper.getMainLooper())
        val thread = Thread({
            var track: AudioTrack? = null
            try {
                val mask = AudioFormat.CHANNEL_OUT_7POINT1POINT4
                val format = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(RATE)
                    .setChannelMask(mask).build()
                val attributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                val size = AudioTrack.getMinBufferSize(RATE, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(16_384)
                track = AudioTrack.Builder().setAudioAttributes(attributes).setAudioFormat(format)
                    .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
                track.play()
                WheelKeyLog.note("Channel test: start channels=${track.channelCount} routed=" +
                    "${track.routedDevice?.let { "${it.type}/${it.address}" }}")
                for (channel in CHANNELS.indices) {
                    if (Thread.currentThread().isInterrupted) break
                    main.post { onStep(channel) }
                    WheelKeyLog.note("Channel test: ${channel + 1}/${CHANNELS.size} ${CHANNELS[channel]}")
                    // The subwoofer gets a low tone; a 440 Hz tone may be filtered out of it.
                    write(track, channel, if (channel == 3) 60.0 else 440.0, TONE_MS)
                    write(track, -1, 0.0, GAP_MS)
                }
                track.stop()
            } catch (e: Exception) {
                WheelKeyLog.note("Channel test: failed ${e.javaClass.simpleName} ${e.message?.take(80)}")
            } finally {
                runCatching { track?.release() }
                running = null
                main.post { onStep(-1) }
            }
        }, "zeekr-channel-test")
        running = thread
        thread.start()
    }

    /** [channel] -1 writes silence. A 20 ms fade at each end keeps the tone free of clicks. */
    private fun write(track: AudioTrack, channel: Int, hz: Double, ms: Int) {
        val count = CHANNELS.size
        val frames = RATE * ms / 1000
        val fade = RATE / 50
        val chunk = 1024
        val buffer = ShortArray(chunk * count)
        var frame = 0
        while (frame < frames) {
            if (Thread.currentThread().isInterrupted) return
            val n = min(chunk, frames - frame)
            buffer.fill(0)
            if (channel >= 0) for (i in 0 until n) {
                val f = frame + i
                val envelope = min(1.0, min(f, frames - 1 - f).toDouble() / fade)
                buffer[i * count + channel] = (sin(2 * PI * hz * f / RATE) * AMPLITUDE * envelope * Short.MAX_VALUE).toInt().toShort()
            }
            track.write(buffer, 0, n * count)
            frame += n
        }
    }
}
