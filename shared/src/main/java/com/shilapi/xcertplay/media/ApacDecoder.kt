package com.shilapi.xcertplay.media

import java.io.Closeable

/**
 * Experimental (Zeekr): the independent APAC decoder from mapac (apac-core, MIT AND Apache-2.0), through
 * native/apac-jni. One decoder per stream, built from the stream's magic cookie; each packet decodes to 1024
 * frames of interleaved Float32 in the stream's own channel order.
 *
 * The library is only in builds made with -Papac=true (it needs Rust and cargo-ndk); [available] is false
 * otherwise, and nothing else in the app depends on it.
 */
class ApacDecoder private constructor(private var handle: Long) : Closeable {
    val sampleRate: Int
    val channels: Int
    val framesPerPacket: Int

    init {
        val info = nativeInfo(handle)
        sampleRate = info.getOrElse(0) { 0 }
        channels = info.getOrElse(1) { 0 }
        framesPerPacket = info.getOrElse(2) { 0 }
    }

    /** Decodes [packet] into [out] (at least 1024 × [channels]); the frames written, or a negative error. */
    @Synchronized
    fun decode(packet: ByteArray, out: FloatArray): Int = if (handle == 0L) -1 else nativeDecode(handle, packet, out)

    @Synchronized
    override fun close() {
        if (handle != 0L) nativeClose(handle)
        handle = 0
    }

    companion object {
        val available: Boolean by lazy { runCatching { System.loadLibrary("apac_jni") }.isSuccess }

        /** A decoder for [cookie], or null with the reason in [lastError]. */
        fun open(cookie: ByteArray): ApacDecoder? {
            if (!available) return null
            val handle = nativeOpen(cookie)
            return if (handle == 0L) null else ApacDecoder(handle)
        }

        fun lastError(): String = if (available) runCatching { nativeLastError() }.getOrDefault("") else "library not built"

        @JvmStatic private external fun nativeOpen(cookie: ByteArray): Long
        @JvmStatic private external fun nativeInfo(handle: Long): IntArray
        @JvmStatic private external fun nativeDecode(handle: Long, packet: ByteArray, out: FloatArray): Int
        @JvmStatic private external fun nativeClose(handle: Long)
        @JvmStatic private external fun nativeLastError(): String
    }
}
