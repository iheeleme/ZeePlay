package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ApapTlvTest {
    @Test fun readsFieldsUntilZeroThenTheAccessUnit() {
        val cookie = ByteArray(130) { it.toByte() }
        // id 2 len 1 value 66; id 18 len 130 (ULEB 0x82 0x01); id 0; AU 3 bytes
        val payload = byteArrayOf(2, 1, 66, 18, 0x82.toByte(), 0x01) + cookie + byteArrayOf(0, 7, 8, 9)
        val tlv = ApapTlv.parse(payload)!!
        assertArrayEquals(byteArrayOf(66), tlv.value(2))
        assertArrayEquals(cookie, tlv.value(ApapTlv.COOKIE))
        assertArrayEquals(byteArrayOf(7, 8, 9), tlv.accessUnit)
        assertEquals("2:1 18:130 au=3", tlv.summary())
    }

    @Test fun aLengthPastTheEndIsNoList() {
        assertNull(ApapTlv.parse(byteArrayOf(5, 40, 1, 2)))
    }

    @Test fun aDapaBoxAlsoOffersItsBody() {
        val box = byteArrayOf(0, 0, 0, 12) + "dapa".toByteArray() + byteArrayOf(1, 2, 3, 4)
        val candidates = ApapTlv.cookieCandidates(box)
        assertEquals(2, candidates.size)
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), candidates[1])
    }

    @Test fun openApapRejectsWhatDoesNotAuthenticate() {
        assertNull(BufferedAudioStream.openApap(ByteArray(32), ByteArray(15 + 16 + 8 + 10)))
    }
}
