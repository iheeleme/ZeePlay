package com.shilapi.xcertplay.airplay

import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.nio.ByteBuffer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** The clock before the timing port answers (22.12: anchors in wall-clock time left buffered music silent). */
class NtpClockEstimateTest {
    private val phoneHost = InetAddress.getByName("127.0.0.1")

    @Before @After fun forget() = NtpClock.forgetPrevious()

    private fun phoneSeconds(ntp: NtpClock) = ntp.syncedNtp().shiftRight(32).toLong() - EPOCH

    @Test fun withoutAnythingItIsTheWallClock() {
        val ntp = NtpClock()
        assertEquals(NtpClock.Source.WALL, ntp.source)
        assertTrue(Math.abs(phoneSeconds(ntp) - System.currentTimeMillis() / 1000) <= 1)
    }

    @Test fun videoFrameTimesSetTheClockAndTheLeastDelayedFrameWins() {
        val lines = mutableListOf<String>()
        val ntp = NtpClock(lines::add)
        val now = System.nanoTime()
        ntp.noteVideoTime((EPOCH + UPTIME) * NS, now + 40_000_000L) // 40 ms late
        ntp.noteVideoTime((EPOCH + UPTIME) * NS, now)
        ntp.noteVideoTime((EPOCH + UPTIME) * NS, now + 90_000_000L)
        assertEquals(NtpClock.Source.VIDEO, ntp.source)
        assertFalse(ntp.isSynced)
        assertTrue("${phoneSeconds(ntp)}", phoneSeconds(ntp) - UPTIME in 0..1)
        assertEquals(1, lines.size)
    }

    @Test fun aBareUptimeGetsTheEpoch() {
        val ntp = NtpClock()
        ntp.noteVideoTime(UPTIME * NS, System.nanoTime())
        assertTrue("${phoneSeconds(ntp)}", phoneSeconds(ntp) - UPTIME in 0..1)
    }

    @Test fun aSyncedSessionLeavesItsClockForTheNextWithTheSamePhone() {
        // NtpClock listens on "::", as in the car.
        org.junit.Assume.assumeTrue("no IPv6", runCatching {
            DatagramSocket(InetSocketAddress(InetAddress.getByName("::"), 0)).close(); true
        }.getOrDefault(false))
        val first = NtpClock()
        val phone = DatagramSocket(InetSocketAddress(phoneHost, 0))
        try {
            phone.soTimeout = 3000
            val port = first.listen()
            first.start(phoneHost, phone.localPort, "phone-a")
            val started = System.nanoTime()
            // A frame between the exchanges steps the clock; the sync must still come out right.
            repeat(3) { round ->
                val request = DatagramPacket(ByteArray(64), 64)
                phone.receive(request)
                if (round == 0) first.noteVideoTime((EPOCH + 5) * NS, System.nanoTime())
                val stamp = ((EPOCH + UPTIME) shl 32) + (((System.nanoTime() - started) shl 32) / NS)
                val response = ByteArray(32)
                response[0] = 0x80.toByte(); response[1] = 211.toByte()
                ByteBuffer.wrap(response).putLong(8, ByteBuffer.wrap(request.data).getLong(24)).putLong(16, stamp).putLong(24, stamp)
                phone.send(DatagramPacket(response, 32, phoneHost, port))
            }
            val deadline = System.nanoTime() + 2 * NS
            while (!first.isSynced && System.nanoTime() < deadline) Thread.sleep(20)
            assertTrue(first.isSynced)
            assertEquals(NtpClock.Source.TIMING, first.source)
            assertTrue("${phoneSeconds(first)}", phoneSeconds(first) - UPTIME in 0..5)
        } finally { first.close() }

        val same = NtpClock(); val other = NtpClock()
        try {
            same.start(phoneHost, phone.localPort, "phone-a")
            other.start(phoneHost, phone.localPort, "phone-b")
            assertEquals(NtpClock.Source.PREVIOUS, same.source)
            assertTrue("${phoneSeconds(same)}", phoneSeconds(same) - UPTIME in 0..6)
            assertEquals(NtpClock.Source.WALL, other.source)
        } finally { same.close(); other.close(); phone.close() }
    }

    private companion object {
        const val EPOCH = 2_208_988_800L
        const val NS = 1_000_000_000L
        const val UPTIME = 453_062L
    }
}
