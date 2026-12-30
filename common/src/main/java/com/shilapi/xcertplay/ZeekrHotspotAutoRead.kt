/*
 * ZeePlay — Zeekr adaptation. GPLv3 (see LICENSE).
 *
 * Keeps the saved car hotspot details in step with the car on the Zeekr edition: when hotspot import is
 * on (the default there), the car's own hotspot is read directly before connecting and whenever the app
 * comes back, so the driver never types the name or password. Read-only; nothing is written to the car.
 * Without the platform signature the read fails quietly and the saved (hand-entered) details are used.
 */
package com.shilapi.xcertplay

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.shilapi.xcertplay.host.BuildConfig
import com.shilapi.xcertplay.network.CarHotspotConfigRead
import com.shilapi.xcertplay.network.CarHotspotSettings

internal object ZeekrHotspotAutoRead {
    private const val TAG = "DiPlay-Hotspot"
    private const val MIN_INTERVAL_MS = 30_000L
    private val intervalLock = Any()
    @Volatile private var lastRunMs = 0L
    @Volatile private var lastNote: String? = null

    /** What one auto-read got from the car and whether saving it changed DiPlay's stored details. */
    internal data class Result(
        val outcome: CarHotspotConfigRead.Outcome,
        val changed: Boolean,
    ) {
        val credentials get() = outcome.credentials
    }

    /** True when the saved manual hotspot details changed. At most one read per 30 s. */
    fun refresh(context: Context, nowMs: Long = SystemClock.elapsedRealtime()): Boolean =
        sync(context, nowMs = nowMs, force = false)?.changed ?: false

    /**
     * Reads the car's current hotspot and saves it as DiPlay's manual hotspot. Returns null when the
     * feature is off, this is not the Zeekr edition, or a non-forced read is still inside the 30 s
     * throttle. A failed read is a non-null result with no credentials; saved details are kept.
     *
     * [force] is for a read the configuration screen needs now (first setup, reopening the page, the
     * driver turning the switch on). [reader] lets tests supply the car details without a signature.
     */
    internal fun sync(
        context: Context,
        nowMs: Long = SystemClock.elapsedRealtime(),
        force: Boolean = false,
        reader: (Context) -> CarHotspotConfigRead.Outcome = { app ->
            CarHotspotConfigRead.readLocalOnly(app, log = { Log.i(TAG, it) })
        },
    ): Result? {
        if (!BuildConfig.IS_ZEEKR || !CarHotspotSettings.configWrite(context)) return null
        synchronized(intervalLock) {
            if (!force && lastRunMs != 0L && nowMs - lastRunMs < MIN_INTERVAL_MS) return null
            lastRunMs = nowMs
        }
        val app = context.applicationContext
        val read = runCatching { reader(app) }.getOrNull()
        val outcome = read ?: CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.UNAVAILABLE)
        val car = outcome.credentials
        if (car == null) {
            note("car hotspot auto-read: credentials=false reason=${outcome.reason}")
            return Result(outcome, changed = false)
        }
        val changed = car.ssid != AirPlayPersistence.loadManualHotspotSsid(app) ||
            car.passphrase != AirPlayPersistence.loadManualHotspotPassphrase(app) ||
            car.security != AirPlayPersistence.loadManualHotspotSecurity(app)
        if (changed) {
            AirPlayPersistence.saveManualHotspotSsid(app, car.ssid)
            AirPlayPersistence.saveManualHotspotPassphrase(app, car.passphrase)
            AirPlayPersistence.saveManualHotspotSecurity(app, car.security)
        }
        // Never the name or password: only whether they were read and changed.
        note("car hotspot auto-read: credentials=true changed=$changed")
        return Result(outcome, changed)
    }

    private fun note(message: String) {
        if (message == lastNote) return
        lastNote = message
        WheelKeyLog.note(message)
    }

    internal fun resetForTest() {
        synchronized(intervalLock) { lastRunMs = 0L }
        lastNote = null
    }
}
