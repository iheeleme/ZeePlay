package com.shilapi.xcertplay.airplay

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** SETRATE / FLUSHBUFFERED media times of an APAP stream, as seen on the car (20.12). */
class ApapMediaTimeTest {
    @Test fun aSessionsFirstSetRateIsInSixMegahertzUnits() {
        // SETRATE {mediaTimeScale=6000000, mediaTimeValue=38496713131}: the queue's first frame was at 307973705.
        assertEquals(307_973_705L, BufferedAudioStream.mediaTimeToRtp(38_496_713_131L, 6_000_000L, 48_000))
        assertEquals(2_707_580_334L, BufferedAudioStream.mediaTimeToRtp(338_447_541_798L, 6_000_000L, 48_000))
    }

    @Test fun aSampleRateScaleIsTheTimestampItself() {
        assertEquals(1_003_137_282L, BufferedAudioStream.mediaTimeToRtp(1_003_137_282L, 48_000L, 48_000))
        assertEquals(5L, BufferedAudioStream.mediaTimeToRtp((1L shl 32) + 5, 48_000L, 48_000))
    }

    @Test fun noValueOrScaleIsNoTime() {
        assertNull(BufferedAudioStream.mediaTimeToRtp(null, 48_000L, 48_000))
        assertNull(BufferedAudioStream.mediaTimeToRtp(1L, null, 48_000))
        assertNull(BufferedAudioStream.mediaTimeToRtp(1L, 0L, 48_000))
    }
}
