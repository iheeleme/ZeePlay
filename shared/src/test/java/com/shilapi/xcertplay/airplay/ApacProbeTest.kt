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

    @Test fun spatialChoiceIsTheIndexOrApapAsTheIphoneSentIt() {
        // Zeekr 17.12, index list offered: the iPhone chose index 66 with APAP packets on 103; with the mask, AAC (23).
        assertTrue(ApacProbe.isSpatialChoice(mapOf("audioFormat" to 0L, "audioFormatIndex" to 0x42L, "packetFormatAPAP" to true)))
        assertFalse(ApacProbe.isSpatialChoice(mapOf("audioFormat" to 0x800000L, "audioFormatIndex" to 0x17L, "packetFormatAPAP" to false)))
    }

    @Test fun captureLogsTheFirstFramesWritesNoFileAndClearsOldOnes() {
        val dir = java.nio.file.Files.createTempDirectory("apac").toFile()
        val old = java.io.File(dir, "apac-103-1.bin").apply { writeBytes(ByteArray(10)) }
        val other = java.io.File(dir, "keep.txt").apply { writeText("x") }
        val lines = mutableListOf<String>()
        val capture = ApacCapture(dir, lines::add)
        val rtp = ByteArray(12) { 0x80.toByte() } + byteArrayOf(1, 2, 3)
        capture.record(ByteArray(40), BufferedAudioStream.Frame(7, 1024, rtp))
        capture.record(byteArrayOf(9, 9), null)
        capture.close()
        assertTrue(lines.any { it.contains("frame #1") && it.contains("plen=3") && it.contains("data=010203") })
        assertTrue(lines.any { it.contains("frame #2") && it.contains("did not open") && it.contains("data=0909") })
        assertEquals(null, capture.file)
        assertFalse(old.exists())
        assertTrue(other.exists())
        assertEquals(listOf("keep.txt"), dir.list()!!.toList())
    }
}
