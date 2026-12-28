package com.shilapi.xcertplay.media

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AacCookieTest {
    private fun b(vararg v: Int) = ByteArray(v.size) { v[it].toByte() }

    // The 19.12 layout: 03 80 80 80 22 | ES_ID 0000, flags 00 | 04 80 80 80 14 | 40 15 bufsize(3) max(4) avg(4)
    // | 05 80 80 80 02 | 11 90 (AAC-LC, 48 kHz, stereo) | 06 80 80 80 01 02  = 39 bytes
    private val esds = b(0x03, 0x80, 0x80, 0x80, 0x22, 0, 0, 0,
        0x04, 0x80, 0x80, 0x80, 0x14, 0x40, 0x15, 0, 0x18, 0, 0, 4, 0xe2, 0, 0, 4, 0xe2, 0,
        0x05, 0x80, 0x80, 0x80, 0x02, 0x11, 0x90,
        0x06, 0x80, 0x80, 0x80, 0x01, 0x02)

    @Test fun readsTheAudioSpecificConfig() {
        assertEquals(39, esds.size)
        val cookie = AacCookie.parse(esds)!!
        assertArrayEquals(b(0x11, 0x90), cookie.audioSpecificConfig)
        assertEquals(2, cookie.objectType)
        assertEquals(48000, cookie.sampleRate)
        assertEquals(2, cookie.channels)
        assertEquals(true, AacCookie.isEsDescriptor(esds))
    }

    @Test fun aDapaBoxIsNoEsDescriptor() {
        val dapa = b(0, 0, 0, 0x22, 0x64, 0x61, 0x70, 0x61)
        assertEquals(false, AacCookie.isEsDescriptor(dapa))
        assertNull(AacCookie.parse(dapa))
    }

    @Test fun aTruncatedDescriptorIsNull() {
        assertNull(AacCookie.parse(esds.copyOfRange(0, 20)))
    }
}
