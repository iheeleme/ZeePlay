package com.shilapi.xcertplay.airplay

import java.io.Closeable
import java.math.BigInteger
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicBoolean

/**
 * CarPlay timing-port clock sync.
 *
 * The accessory drives a two-way RTCP-style exchange with the phone: PT_REQUEST (210) carries our
 * transmit timestamp and PT_RESPONSE (211) echoes it while adding the phone's receive and
 * transmit stamps. The resulting offset and round-trip time steer a local monotonic clock onto
 * the phone's media-clock domain, which /feedback reports.
 */
class NtpClock(private val log: (String) -> Unit = {}) : Closeable {
    private val running = AtomicBoolean(false)
    private val socketLock = Any()
    private val clockLock = Any()

    private var socket: DatagramSocket? = null
    private var receiver: Thread? = null
    private var sender: Thread? = null
    // Written by the session thread, read by the receive thread.
    @Volatile private var peer: InetSocketAddress? = null

    private var clockOffsetNs = wallClockNtpOffsetNs(System.nanoTime())
    private val delays = DoubleArray(DELAY_WINDOW) { Double.POSITIVE_INFINITY }
    private var delayIndex = 0
    private var pickCount = PICK_COUNT
    private var pickRtt = Double.POSITIVE_INFINITY
    private var pickOffset = 0.0
    private var pendingT1: BigInteger? = null
    private var synced = false

    /** Whether a timing exchange with the phone has set the clock; before that see [source]. */
    val isSynced: Boolean get() = synchronized(clockLock) { synced }

    /**
     * What the clock runs on. Until the timing exchange answers it is an estimate of the phone's clock, from the
     * previous session or from the screen stream's frame times, and only without either the wall clock: the phone
     * counts its own uptime, so an anchor in wall-clock time starts the music some 57 years ahead, and it stays
     * silent (20-22.12: every session whose timing port never answered).
     */
    enum class Source(val label: String) {
        WALL("wall clock"), PREVIOUS("previous session"), VIDEO("video frame times"), TIMING("timing port")
    }
    var source = Source.WALL
        get() = synchronized(clockLock) { field }
        private set

    private var phoneId = ""
    private var videoOffsetNs: Long? = null
    private var videoCompared = false

    // For the log only: why the timing port did not answer.
    private var requests = 0
    private var responses = 0
    private var foreignResponses = 0
    private var unmatchedResponses = 0
    private var phoneRequests = 0
    private var sendFailure: String? = null

    fun listen(): Int {
        check(!running.getAndSet(true)) { "NtpClock is already running" }
        val bound = DatagramSocket(null)
        bound.reuseAddress = true
        bound.bind(InetSocketAddress(InetAddress.getByName("::"), 0))
        synchronized(socketLock) { socket = bound }
        receiver = Thread(::runReceiver, "airplay-ntp-rx").apply { isDaemon = true; start() }
        return bound.localPort
    }

    /** [phoneId] (the iPhone's deviceID) finds the clock a previous session with the same phone had. */
    fun start(peerAddress: InetAddress, port: Int, phoneId: String = "") {
        require(port > 0) { "timing port must be positive" }
        peer = InetSocketAddress(peerAddress, port)
        synchronized(clockLock) {
            this.phoneId = phoneId
            val now = System.nanoTime()
            lastKnown?.takeIf { !synced && phoneId.isNotEmpty() && it.phoneId == phoneId && now - it.atNanos < KNOWN_FOR_NS }
                ?.let { seed(it.offsetNs, Source.PREVIOUS) }
        }
        sender = Thread(::runSender, "airplay-ntp-tx").apply { isDaemon = true; start() }
    }

    /** Now in the phone's synchronized clock domain, as an unsigned NTP64 value. */
    fun syncedNtp(): BigInteger = synchronized(clockLock) {
        ntpFromNanos(System.nanoTime() + clockOffsetNs)
    }

    /**
     * A screen frame's time ([senderNanos], NTP from the header) and its arrival ([arrivalNanos], System.nanoTime).
     * Until the timing port answers, and without a previous session's clock, the clock follows the least delayed
     * frame. Once synced, the first frame's difference is logged, to check that both clocks are the same one.
     */
    fun noteVideoTime(senderNanos: Long, arrivalNanos: Long) {
        if (senderNanos <= 0L) return
        var line: String? = null
        synchronized(clockLock) {
            if (videoCompared && synced) return
            // The timing port counts the phone's uptime from 1970 in NTP's 1900 epoch; a bare uptime gets the epoch.
            val ntpNanos = if (senderNanos < NTP_EPOCH_OFFSET * 1_000_000_000L)
                senderNanos + NTP_EPOCH_OFFSET * 1_000_000_000L else senderNanos
            val offset = ntpNanos - arrivalNanos
            if (synced || source == Source.PREVIOUS) {
                if (!videoCompared) line = "Timing: video frame times differ from the clock (${source.label}) by " +
                    "${(offset - clockOffsetNs) / 1_000_000L} ms"
                videoCompared = true
            } else {
                val best = videoOffsetNs
                if (best == null || offset > best) {
                    videoOffsetNs = offset
                    seed(offset, Source.VIDEO)
                    if (best == null) line = "Timing: no answer yet; the clock follows the video frame times"
                }
            }
        }
        line?.let(log)
    }

    /** Sets an estimated clock. A step makes the exchange in flight and the samples taken so far meaningless. */
    private fun seed(offsetNs: Long, from: Source) {
        if (Math.abs(offsetNs - clockOffsetNs) > STEP_THRESHOLD_SEC * 1e9) {
            pendingT1 = null
            pickCount = PICK_COUNT
            pickRtt = Double.POSITIVE_INFINITY
            delays.fill(Double.POSITIVE_INFINITY)
            delayIndex = 0
        }
        clockOffsetNs = offsetNs
        source = from
    }

    private fun logUnanswered() {
        val line = synchronized(clockLock) {
            if (synced || requests !in UNANSWERED_LOGGED_AT) return
            val family = when (val address = peer?.address) {
                is java.net.Inet6Address -> if (address.isLinkLocalAddress) "IPv6 link-local" else "IPv6"
                null -> "none"
                else -> "IPv4"
            }
            "Timing: not synced after $requests requests: responses=$responses fromOtherAddress=$foreignResponses " +
                "unmatched=$unmatchedResponses phoneRequests=$phoneRequests sendFailure=${sendFailure ?: "none"} " +
                "peer=$family; clock from ${source.label}"
        }
        log(line)
    }

    override fun close() {
        running.set(false)
        synchronized(socketLock) {
            socket?.close()
            socket = null
        }
        sender?.interrupt()
        receiver?.interrupt()
    }

    private fun runSender() {
        while (running.get()) {
            try {
                sendRequest()
                logUnanswered()
                Thread.sleep(REQUEST_INTERVAL_MS)
            } catch (_: InterruptedException) {
                return
            } catch (error: Exception) {
                synchronized(clockLock) { sendFailure = "${error.javaClass.simpleName} ${error.message?.take(60) ?: ""}".trim() }
                logUnanswered()
                try {
                    Thread.sleep(REQUEST_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    return
                }
            }
        }
    }

    private fun sendRequest() {
        val destination = peer ?: return
        val packet = ByteArray(NTP_PACKET_BYTES)
        packet[0] = 0x80.toByte()
        packet[1] = PT_REQUEST.toByte()
        writeU16Be(packet, 2, 7)
        val t1 = synchronized(clockLock) { requests++; syncedNtp().also { pendingT1 = it } }
        ntpBytes(t1).copyInto(packet, NTP_TRANSMIT_OFFSET)
        currentSocket()?.send(DatagramPacket(packet, packet.size, destination))
    }

    private fun runReceiver() {
        val buffer = ByteArray(RECEIVE_BUFFER_BYTES)
        while (running.get()) {
            val sock = currentSocket() ?: return
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                sock.receive(packet)
            } catch (_: Exception) {
                if (running.get()) continue else return
            }
            val message = packet.data.copyOf(packet.length)
            val address = packet.address
            if (message.size >= NTP_PACKET_BYTES && address != null) {
                // A failed reply to one packet must not end the receiver: the clock would never sync again.
                runCatching { handleMessage(message, InetSocketAddress(address, packet.port)) }
                    .onFailure { log("Timing: packet not handled (${it.javaClass.simpleName})") }
            }
        }
    }

    private fun handleMessage(message: ByteArray, source: InetSocketAddress) {
        when (message[1].toInt() and 0xff) {
            PT_REQUEST -> {
                synchronized(clockLock) { phoneRequests++ }
                respondToRequest(message, source)
            }
            PT_RESPONSE -> if (source.address == peer?.address) handleResponse(message)
                else synchronized(clockLock) { foreignResponses++ }
        }
    }

    private fun respondToRequest(request: ByteArray, source: InetSocketAddress) {
        val response = ByteArray(NTP_PACKET_BYTES)
        response[0] = 0x80.toByte()
        response[1] = PT_RESPONSE.toByte()
        writeU16Be(response, 2, 7)
        request.copyInto(response, NTP_ORIGINATE_OFFSET, NTP_TRANSMIT_OFFSET, NTP_PACKET_BYTES)
        ntpBytes(syncedNtp()).copyInto(response, NTP_RECEIVE_OFFSET)
        ntpBytes(syncedNtp()).copyInto(response, NTP_TRANSMIT_OFFSET)
        currentSocket()?.send(DatagramPacket(response, response.size, source))
    }

    private fun handleResponse(response: ByteArray) {
        val first = synchronized(clockLock) {
            val before = synced
            responses++
            applyResponse(response)
            if (synced) lastKnown = Known(phoneId, clockOffsetNs, System.nanoTime())
            if (!before && synced) "Timing: synced after $requests requests" else null
        }
        first?.let(log)
    }

    /** Under [clockLock]: a screen frame may set the clock between a request and its response. */
    private fun applyResponse(response: ByteArray) {
        val t4 = syncedNtp()
        val t1 = readNtp(response, NTP_ORIGINATE_OFFSET)
        val t2 = readNtp(response, NTP_RECEIVE_OFFSET)
        val t3 = readNtp(response, NTP_TRANSMIT_OFFSET)

        val pending = pendingT1
        if (pending == null || pending != t1) { unmatchedResponses++; return }
        pendingT1 = null

        val offset = t2.subtract(t1).add(t3.subtract(t4)).toDouble() * 0.5 / TWO32_DOUBLE
        val rtt = t4.subtract(t1).subtract(t3.subtract(t2)).toDouble() / TWO32_DOUBLE
        if (rtt < 0.0) return

        if (rtt < pickRtt) {
            pickRtt = rtt
            pickOffset = offset
        }
        if (--pickCount > 0) return

        val selectedRtt = pickRtt
        val selectedOffset = pickOffset
        pickCount = PICK_COUNT
        pickRtt = Double.POSITIVE_INFINITY

        val useSample = delays.all { selectedRtt <= it }
        delays[delayIndex] = selectedRtt
        delayIndex = (delayIndex + 1) % DELAY_WINDOW
        if (useSample) applyOffset(selectedOffset)
    }

    private fun applyOffset(offsetSec: Double) {
        val stepping = !synced || Math.abs(offsetSec) > STEP_THRESHOLD_SEC
        val applied = if (stepping) offsetSec else offsetSec * SLEW_GAIN
        clockOffsetNs += Math.round(applied * 1e9)
        if (stepping) {
            delays.fill(Double.POSITIVE_INFINITY)
            delayIndex = 0
            pendingT1 = null
            synced = true
            source = Source.TIMING
        }
    }

    private fun currentSocket(): DatagramSocket? = synchronized(socketLock) { socket }

    /** The clock of the last synced session: the phone's clock minus System.nanoTime. */
    private class Known(val phoneId: String, val offsetNs: Long, val atNanos: Long)

    internal companion object {
        /**
         * Reconnects within one drive kept the same offset within 0.1 s for 20 minutes (20.12). The phone's clock
         * stops while it sleeps, so an older one is not used.
         */
        private const val KNOWN_FOR_NS = 10L * 60 * 1_000_000_000L
        @Volatile private var lastKnown: Known? = null
        internal fun forgetPrevious() { lastKnown = null }

        private val UNANSWERED_LOGGED_AT = setOf(3, 10, 30, 120)
        const val PT_REQUEST = 210
        const val PT_RESPONSE = 211
        const val NTP_PACKET_BYTES = 32
        const val NTP_ORIGINATE_OFFSET = 8
        const val NTP_RECEIVE_OFFSET = 16
        const val NTP_TRANSMIT_OFFSET = 24
        const val REQUEST_INTERVAL_MS = 1_000L
        const val RECEIVE_BUFFER_BYTES = 2_048
        const val STEP_THRESHOLD_SEC = 0.128
        const val SLEW_GAIN = 1.0 / 8.0
        const val DELAY_WINDOW = 8
        const val PICK_COUNT = 2
        const val TWO32_DOUBLE = 0x1_0000_0000L.toDouble()
    }
}

private const val NTP_EPOCH_OFFSET = 2_208_988_800L
private val TWO32 = BigInteger.ONE.shiftLeft(32)
private val NANOS_PER_SECOND = BigInteger.valueOf(1_000_000_000L)

private fun wallClockNtpOffsetNs(monoNs: Long): Long {
    val ntpNs = ntp64Now()
        .and(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE))
        .multiply(NANOS_PER_SECOND)
        .shiftRight(32)
    return ntpNs.subtract(BigInteger.valueOf(monoNs)).toLong()
}

private fun ntp64Now(): BigInteger {
    val seconds = System.currentTimeMillis() / 1000.0 + NTP_EPOCH_OFFSET
    val whole = Math.floor(seconds).toLong()
    val fraction = Math.floor((seconds - whole) * TWO32.toDouble()).toLong()
    return BigInteger.valueOf(whole).shiftLeft(32).or(BigInteger.valueOf(fraction))
}

private fun ntpFromNanos(ns: Long): BigInteger {
    val seconds = BigInteger.valueOf(Math.floorDiv(ns, 1_000_000_000L))
    val nanos = BigInteger.valueOf(Math.floorMod(ns, 1_000_000_000L))
    return seconds.shiftLeft(32).or(nanos.shiftLeft(32).divide(NANOS_PER_SECOND))
}

private fun ntpBytes(value: BigInteger): ByteArray {
    val bytes = value.and(BigInteger.ONE.shiftLeft(64).subtract(BigInteger.ONE)).toByteArray()
    return ByteArray(8).also { target ->
        val source = if (bytes.size > 8) bytes.copyOfRange(bytes.size - 8, bytes.size) else bytes
        source.copyInto(target, target.size - source.size)
    }
}

private fun readNtp(value: ByteArray, offset: Int): BigInteger =
    BigInteger(1, value.copyOfRange(offset, offset + 8))

private fun writeU16Be(target: ByteArray, offset: Int, value: Int) {
    target[offset] = ((value ushr 8) and 0xff).toByte()
    target[offset + 1] = (value and 0xff).toByte()
}
