package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.DataInputStream
import java.nio.ByteBuffer

class ApapFramingTest {
    private fun stream(vararg frames: ByteArray, prefix: Int, countsItself: Boolean): DataInputStream {
        val out = java.io.ByteArrayOutputStream()
        for (frame in frames) {
            val length = frame.size + if (countsItself) prefix else 0
            out.write(if (prefix == 4) ByteBuffer.allocate(4).putInt(length).array()
                else byteArrayOf((length shr 8).toByte(), length.toByte()))
            out.write(frame)
        }
        return DataInputStream(ByteArrayInputStream(out.toByteArray()).buffered())
    }

    @Test fun fourByteLengthCountingItselfAsTheStreamStartedWithZeroes() {
        val a = ByteArray(300) { 1 }
        val b = ByteArray(280) { 2 }
        val lines = mutableListOf<String>()
        val input = stream(a, b, prefix = 4, countsItself = true)
        val framing = ApapFraming.detect(input, lines::add)
        assertNotNull(framing)
        assertEquals(4, framing!!.prefixBytes)
        assertArrayEquals(a, framing.next(input))
        assertArrayEquals(b, framing.next(input))
        assertTrue(lines.first().startsWith("Buffered audio: APAP head (256 bytes)=00000130 01"))
    }

    @Test fun twoByteLengthWithoutItself() {
        val a = ByteArray(40) { 3 }
        val b = ByteArray(50) { 4 }
        val input = stream(a, b, prefix = 2, countsItself = false)
        val framing = ApapFraming.detect(input) {}
        assertEquals(2, framing!!.prefixBytes)
        assertArrayEquals(a, framing.next(input))
    }
}
