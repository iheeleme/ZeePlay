package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

/** 16-byte integers (marker 0x14), for format bitfields wider than 64 bits. */
class BplistCodecWideIntTest {
    @Test
    fun decodesPythonPlistlibSixteenByteInteger() {
        // plistlib writes 2^63 as a 16-byte integer, as CoreFoundation does for unsigned values above Long.MAX_VALUE.
        val hex = "62706c6973743030d1010251661400000000000000008000000000000000080b0d000000000000010100000000000000" +
            "030000000000000000000000000000001e"
        val bytes = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

        val root = BplistCodec.decode(bytes) as Map<*, *>

        assertEquals(BigInteger.ONE.shiftLeft(63), root["f"])
    }

    @Test
    fun roundTripsBitsAbove64() {
        val bits = BigInteger.ONE.shiftLeft(66).or(BigInteger.ONE.shiftLeft(65)).or(BigInteger.ONE.shiftLeft(23))

        val encoded = BplistCodec.encode(linkedMapOf("audioOutputFormats" to bits))
        val root = BplistCodec.decode(encoded) as Map<*, *>

        assertEquals(bits, root["audioOutputFormats"])
        val marker = encoded.indexOfFirst { it == 0x14.toByte() }
        assertTrue("16-byte integer marker", marker > 0)
        val field = encoded.copyOfRange(marker + 1, marker + 17)
        assertEquals(bits, BigInteger(1, field))
    }

    @Test
    fun sixteenByteIntegerThatFitsComesBackAsLong() {
        val bytes = BplistCodec.encode(linkedMapOf("n" to BigInteger.ONE.shiftLeft(70)))
        // Clear bit 70 (byte 7 of the 16) so the stored value is zero, then check the narrow read.
        val marker = bytes.indexOfFirst { it == 0x14.toByte() }
        bytes[marker + 1 + 7] = 0
        bytes[marker + 16] = 5

        assertEquals(5L, (BplistCodec.decode(bytes) as Map<*, *>)["n"])
    }

    @Test
    fun exactly128BitsIsTheLimit() {
        val max = BigInteger.ONE.shiftLeft(128).subtract(BigInteger.ONE)
        assertEquals(max, (BplistCodec.decode(BplistCodec.encode(linkedMapOf("m" to max))) as Map<*, *>)["m"])
        val failure = runCatching { BplistCodec.encode(linkedMapOf("m" to BigInteger.ONE.shiftLeft(128))) }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
    }
}
