package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigInteger

class ApacProbeTest {
    private val base = AirPlayConfig(
        deviceName = "test",
        deviceId = "02:00:00:00:00:02",
        btMac = "02:00:00:00:00:02",
        sourceVersion = "366.0",
        main = AirPlayDisplayConfig(widthPixels = 1280, heightPixels = 720),
        mainBufferedAudio = true,
    )

    private fun music(config: AirPlayConfig, type: Int): Map<*, *> =
        (BplistCodec.decode(BplistCodec.encode(AirPlayInfoPlist.build(config))) as Map<*, *>)["audioFormats"]
            .let { it as List<*> }.map { it as Map<*, *> }.single { (it["type"] as Number).toInt() == type && it["audioType"] == "media" }

    @Test fun offIsUnchanged() {
        for (type in listOf(102, BufferedAudioStream.STREAM_TYPE)) {
            val entry = music(base, type)
            assertFalse(entry.containsKey(ApacProbe.EXTENDED_KEY))
            assertTrue(entry["audioOutputFormats"] is Long)
        }
    }

    @Test fun wideMaskKeepsAacAndAddsBits65And66() {
        for (type in listOf(102, BufferedAudioStream.STREAM_TYPE)) {
            val aac = music(base, type)["audioOutputFormats"] as Long
            val wide = music(base.copy(apacOffer = ApacProbe.WIDE_MASK), type)["audioOutputFormats"] as BigInteger
            assertEquals(BigInteger.valueOf(aac).setBit(65).setBit(66), wide)
        }
    }

    @Test fun indexListKeepsTheMaskAndListsTheCandidatesThenAac() {
        val aac = music(base, 102)["audioOutputFormats"] as Long
        val entry = music(base.copy(apacOffer = ApacProbe.INDEX_LIST), 102)
        assertEquals(aac, entry["audioOutputFormats"])
        assertEquals(listOf(66L, 65L, java.lang.Long.numberOfTrailingZeros(aac).toLong()), entry[ApacProbe.EXTENDED_KEY])
    }

    @Test fun otherStreamsAreNotOffered() {
        val info = AirPlayInfoPlist.build(base.copy(apacOffer = ApacProbe.WIDE_MASK))
        val others = (info["audioFormats"] as List<*>).map { it as Map<*, *> }.filterNot { it["audioType"] == "media" && it["type"] != 100 }
        assertTrue(others.all { it["audioOutputFormats"] is Int && !it.containsKey(ApacProbe.EXTENDED_KEY) })
    }

    @Test fun setupLineHidesTheKeyAndShowsWideFormats() {
        val line = ApacProbe.setupLine(102, mapOf("shk" to ByteArray(32) { 7 }, "audioFormat" to BigInteger.ONE.shiftLeft(66), "ct" to 8))
        assertEquals("APAC probe: setup type=102 audioFormat=0x40000000000000000 ct=8 shk=<32 bytes>", line)
        assertTrue(ApacProbe.isWide(BigInteger.ONE.shiftLeft(66)))
        assertFalse(ApacProbe.isWide(0x800000L))
    }
}
