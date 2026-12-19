/*
 * DiPlay — Zeekr adaptation. GPLv3 (see LICENSE).
 *
 * Host-side orchestrator for the Zeekr windshield HUD, mirroring the engine's
 * ZeekrHudBridge: shows the CarPlay HUD card/map stream on the HUD display,
 * keeps CarPlayNavigationState in step with the phone's guidance (opening the
 * wanted screen while the phone is actively guiding), and drives the AR-HUD
 * route feed over fdbus. It owns its own pump, so the host only needs start()
 * when a session's sink is ready and stop() when it ends.
 *
 * Like the stock navigation: nothing on the HUD while the phone is not guiding; in auto mode the map,
 * switched to the turn card near a manoeuvre (where the stock HUD opens its junction view) and back.
 * The single HUD surface moves between the two streams (decoders detached first).
 */
package com.shilapi.xcertplay

import android.app.Activity
import android.util.Log
import android.view.Surface
import com.shilapi.xcertplay.airplay.AirPlayInfoPlist
import com.shilapi.xcertplay.airplay.CarPlayNavigationState
import com.shilapi.xcertplay.airplay.HudScreen
import com.shilapi.xcertplay.hud.zeekr.ZeekrDisplayRouter
import com.shilapi.xcertplay.hud.zeekr.arhud.ZeekrArHudOutput
import com.shilapi.xcertplay.hud.zeekr.arhud.ZeekrArHudRoute
import com.shilapi.xcertplay.media.AndroidMediaSink
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledExecutorService
import java.util.concurrent.TimeUnit

class ZeekrHudHost(private val activity: Activity, private val sink: AndroidMediaSink) {
    private val arHud = ZeekrArHudOutput { tag, msg -> Log.i(TAG, "$tag: $msg") }
    private var presentation: ZeekrHudPresentation? = null
    @Volatile private var surface: Surface? = null
    private var ticker: ScheduledExecutorService? = null

    /** Show the HUD presentation and start the pump; no-op without a HUD display. */
    fun start() {
        ZeekrDimProjection.watch(activity)
        ZeekrDimProjection.watchCustomKey(activity)
        // One HUD host at a time: a host left from an earlier screen or session is stopped first.
        synchronized(Companion) {
            live?.takeIf { it !== this }?.stop()
            live = this
        }
        val display = ZeekrDisplayRouter.hudDisplay(activity) ?: run {
            Log.i(TAG, "no HUD display; HUD host idle")
            return
        }
        activity.runOnUiThread {
            if (presentation == null) {
                val p = ZeekrHudPresentation(activity, display, ZeekrHudSettings.roadsOnly(activity)) { s -> activity.runOnUiThread { onSurface(s) } }
                p.setOnDismissListener { if (presentation === p) { presentation = null; onSurface(null) } }
                runCatching { p.show(); presentation = p; lastLayout = null; p.setCovered(showing == SHOW_NONE); p.setMapFilter(filterFor(lastNight ?: true)) }
                    .onFailure { Log.w(TAG, "HUD presentation failed: ${it.message}") }
            }
        }
        if (ticker == null) {
            ticker = Executors.newSingleThreadScheduledExecutor { r ->
                Thread(r, "zeekr-hud").apply { isDaemon = true }
            }.also { it.scheduleWithFixedDelay({ runCatching { tick() } }, 500, 700, TimeUnit.MILLISECONDS) }
        }
    }

    /** Supply the current CarPlay route geometry for the AR-HUD (null clears it). */
    fun setArRoute(route: ZeekrArHudRoute?) = arHud.setRoute(route)

    fun stop() {
        synchronized(Companion) { if (live === this) live = null }
        ticker?.shutdownNow()
        ticker = null
        runCatching { arHud.clear() }
        activity.runOnUiThread {
            onSurface(null)
            runCatching { presentation?.dismiss() }
            presentation = null
        }
        CarPlayNavigationState.reset()
        showing = SHOW_NONE
        nearTurn = false
    }

    private fun tick() {
        // Polled here so the HUD stays current while the CarPlay screen is in the background.
        CarPlayNavigationState.setTurnGuidance(com.shilapi.xcertplay.hud.BydNavigationOutputs.turnGuidanceNow())
        arHud.tick(CarPlayNavigationState.guiding)
        apply()
        // No HUD appearance of its own: on this car the iPhone applied each per-display setNightMode to every screen
        // (19.12: the HUD's dark turned the main screen dark, the main screen's light turned the HUD light). The HUD
        // map takes CarPlay's appearance; a light map is drawn dark here unless the HUD follows the theme.
        CarPlayNavigationState.setHudNightMode(null)
        val night = carPlayNight
        if (night != lastNight || ZeekrHudSettings.followTheme(activity) != lastFollow) {
            lastNight = night
            lastFollow = ZeekrHudSettings.followTheme(activity)
            val mode = filterFor(night)
            WheelKeyLog.note("HUD host: appearance ${if (night) "dark" else "light"} filter=$mode")
            activity.runOnUiThread { presentation?.setMapFilter(mode) }
        }
        applyLayout()
    }

    private var lastLayout: ZeekrHudPresentation.Layout? = null
    private var preset: com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset? = null
    private var presetResolved = false
    private var lastPresetNote: String? = null

    /**
     * Placement, live: the stock navigation's window for this model (map or junction window, normal or AR,
     * see ZeekrHudPreset) while "Like the stock navigation" is on, else the manual sliders. No reconnect.
     */
    private fun applyLayout() {
        val shown = showing
        val mode = if (shown != SHOW_NONE) shown
            else if (ZeekrHudSettings.mode(activity) == ZeekrHudSettings.MODE_CARD) ZeekrHudSettings.MODE_CARD
            else ZeekrHudSettings.MODE_MAP
        val card = mode == ZeekrHudSettings.MODE_CARD
        val stream = if (card) AirPlayInfoPlist.CARD_WIDTH to AirPlayInfoPlist.CARD_HEIGHT
            else ZeekrHudSettings.mapStreamSize(activity)
        if (!presetResolved) {
            presetResolved = true
            preset = ZeekrHudSettings.stockPreset(activity)
        }
        val stock = if (ZeekrHudSettings.stockLayout(activity)) preset ?: ZeekrHudSettings.stockPreset(activity)?.also { preset = it } else null
        val hud = if (stock != null) ZeekrHudArMode.state(activity) else ZeekrHudArMode.State(ar = false, sr = false, side = 0)
        val window = stock?.let { if (card) cardWindow(it, hud, stream) else it.mapWindow(hud.ar) }
        val note = "HUD preset: " + (stock?.let { "${it.describe()} -> ${if (card) "junction" else "map"} window ($hud)" }
            ?: if (ZeekrHudSettings.stockLayout(activity)) "none for this HUD display (manual placement)" else "off (manual placement)")
        if (note != lastPresetNote) { lastPresetNote = note; WheelKeyLog.note(note) }
        val next = ZeekrHudPresentation.Layout(
            stream.first, stream.second,
            ZeekrHudSettings.layoutSizePercent(activity, mode),
            ZeekrHudSettings.layoutXPercent(activity, mode),
            ZeekrHudSettings.layoutYPercent(activity, mode),
            window = window,
            windowSpaceWidth = stock?.displayWidth ?: 0,
            windowSpaceHeight = stock?.displayHeight ?: 0,
        )
        if (next == lastLayout) return
        lastLayout = next
        WheelKeyLog.note("HUD host: layout ${if (card) "card" else "map"} ${next.streamWidth}x${next.streamHeight} " +
            (window?.let { "window ${it.left}..${it.right} x ${it.top}..${it.bottom}" }
                ?: "size=${next.sizePercent}% x=${next.xPercent}% y=${next.yPercent}%"))
        activity.runOnUiThread { presentation?.applyLayout(next) }
    }

    /**
     * The junction window for the turn card, as the stock navigation picks it, unless that window (the
     * right-only SR window, the small AR one) would shrink the wide CarPlay card to under 3/4 of its size in
     * the wide junction window: the card is unreadable there, so it takes the wide window instead.
     */
    private fun cardWindow(preset: com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset, hud: ZeekrHudArMode.State,
                           stream: Pair<Int, Int>): com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset.Rect {
        val stock = preset.crossWindow(hud.ar, hud.sr, hud.side)
        fun fit(r: com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset.Rect) =
            minOf(r.width.toDouble() / stream.first, r.height.toDouble() / stream.second)
        return if (fit(stock) < 0.75 * fit(preset.cross)) preset.cross else stock
    }

    private var lastState: String? = null
    private val surfaceLock = Any()
    /** What the HUD shows now: [SHOW_NONE], [ZeekrHudSettings.MODE_MAP] or [ZeekrHudSettings.MODE_CARD]. */
    @Volatile private var showing = SHOW_NONE
    /** The stream type the HUD surface is attached to, or 0. */
    private var boundType = 0
    private var nearTurn = false

    /** The content to show now, from the mode, guidance and (auto) the distance to the manoeuvre. */
    private var lastNight: Boolean? = null
    private var lastFollow: Boolean? = null

    private fun filterFor(night: Boolean) = when {
        night -> ZeekrHudPresentation.FILTER_ROADS
        ZeekrHudSettings.followTheme(activity) -> ZeekrHudPresentation.FILTER_NONE
        else -> ZeekrHudPresentation.FILTER_INVERT
    }
    private var shownAtMs = 0L
    private var nightResends = 0
    private var hudAskedAtMs = 0L
    private var hudNoAnswerLogged = false

    private fun wantedContent(): Int {
        if (!CarPlayNavigationState.guiding) { nearTurn = false; hudAskedAtMs = 0L; return SHOW_NONE }
        // The car's "HUD navigation info" setting off, or the car refused/stopped HUD projection: nothing,
        // as the stock navigation shows nothing on the HUD then (MultiMapUtil.isHUDNaviEnable()).
        val permitted = ZeekrDimProjection.hudPermitted(activity)
        if (permitted == false) return SHOW_NONE
        // Neither the setting nor an answer known (a car without the setting): ask the car first and show
        // nothing until it answers; without an answer within HUD_ANSWER_WAIT_MS the map is shown anyway.
        if (permitted == null) {
            val now = android.os.SystemClock.uptimeMillis()
            if (hudAskedAtMs == 0L) {
                hudAskedAtMs = now
                ZeekrDimProjection.notify(activity, ZeekrDimProjection.ACTION_HUD, false)
            }
            if (now - hudAskedAtMs < HUD_ANSWER_WAIT_MS) return SHOW_NONE
            if (!hudNoAnswerLogged) {
                hudNoAnswerLogged = true
                WheelKeyLog.note("HUD host: no HUD projection answer from the car in ${HUD_ANSWER_WAIT_MS} ms; showing the map")
            }
        }
        return when (ZeekrHudSettings.mode(activity)) {
            ZeekrHudSettings.MODE_CARD -> ZeekrHudSettings.MODE_CARD
            ZeekrHudSettings.MODE_MAP -> if (ZeekrHudSettings.mapEnabled(activity)) ZeekrHudSettings.MODE_MAP else SHOW_NONE
            else -> {
                val d = CarPlayNavigationState.turnGuidance?.distanceMeters
                // Opens for 0 < d <= 300 (0 before the first distance update is "unknown", seen at route
                // start); once open it stays down to 0 at the manoeuvre and up to 400 m.
                nearTurn = d != null && (if (nearTurn) d in 0..ZeekrHudSettings.AUTO_CARD_HIDE_METERS
                    else d in 1..ZeekrHudSettings.AUTO_CARD_SHOW_METERS)
                if (nearTurn) ZeekrHudSettings.MODE_CARD
                else if (ZeekrHudSettings.mapEnabled(activity)) ZeekrHudSettings.MODE_MAP else SHOW_NONE
            }
        }
    }

    private fun apply() {
        // The car reports changes of its HUD setting on the projection callback and the setting is read
        // directly each tick, so nothing is asked again while it says no (the stock navigation does not either).
        val guiding = CarPlayNavigationState.guiding
        val next = wantedContent()
        val card = next == ZeekrHudSettings.MODE_CARD
        val map = next == ZeekrHudSettings.MODE_MAP
        CarPlayNavigationState.setWanted(HudScreen.CARD, card)
        CarPlayNavigationState.setWanted(HudScreen.MAP, map)
        if (next != showing) {
            val before = showing
            showing = next
            WheelKeyLog.note("HUD host: show ${contentName(before)} -> ${contentName(next)}" +
                (CarPlayNavigationState.turnGuidance?.let { " (turn in ${it.distanceMeters} m)" } ?: ""))
            rebind()
            activity.runOnUiThread { presentation?.setCovered(next == SHOW_NONE) }
            // As the stock navigation: projecting on the HUD, with or without the junction view.
            if (next != SHOW_NONE) {
                ZeekrDimProjection.notify(activity, ZeekrDimProjection.ACTION_HUD, next == ZeekrHudSettings.MODE_CARD)
            }
            shownAtMs = if (next != SHOW_NONE) android.os.SystemClock.uptimeMillis() else 0L
            nightResends = 0
        }
        // The dark HUD appearance goes with showUI, but the first HUD map of a session once came out light (the
        // phone-wide appearance, daytime): send it again shortly after the map is up.
        if (shownAtMs != 0L && nightResends < NIGHT_RESEND_MS.size &&
            android.os.SystemClock.uptimeMillis() - shownAtMs >= NIGHT_RESEND_MS[nightResends]) {
            nightResends++
            CarPlayNavigationState.reapplyHudNightMode()
        }
        val state = "guiding=$guiding owns=${CarPlayNavigationState.phoneOwnsGuidance} " +
            "route=${CarPlayNavigationState.routeGuidanceActive} mode=${ZeekrHudSettings.mode(activity)} " +
            "show=${contentName(next)} " +
            "sessions(card=${CarPlayNavigationState.hasSession(HudScreen.CARD)} " +
            "map=${CarPlayNavigationState.hasSession(HudScreen.MAP)}) surface=${surface != null}"
        if (state != lastState) { lastState = state; WheelKeyLog.note("HUD host: $state") }
    }

    private fun onSurface(s: Surface?) {
        synchronized(surfaceLock) {
            val prev = surface
            surface = s
            boundType = 0
            if (s != null) {
                rebind()
            } else if (prev != null) {
                // Release the gone surface from both HUD streams, not only the current one: a card/map stream
                // left holding the destroyed surface kept failing to configure its decoder and requesting keyframes.
                for (type in ALL_HUD_STREAM_TYPES) sink.clearSurface(type, prev)
            }
        }
    }

    /**
     * Attach the HUD surface to the stream of what is shown (the preferred one while nothing is). Moving it
     * from the other stream first waits until that decoder has let go of it, so the two never compete.
     */
    private fun rebind() {
        synchronized(surfaceLock) {
            val s = surface ?: return
            val type = streamType()
            if (type == 0 || type == boundType) return
            if (boundType != 0) {
                for (t in ALL_HUD_STREAM_TYPES) sink.clearSurface(t, s)
                runCatching { sink.beginSurfaceDetach(s, parkMain = false).await() }
                    .onFailure { Log.w(TAG, "HUD surface detach failed: ${it.message}") }
            }
            sink.setSurface(type, s)
            boundType = type
            Log.i(TAG, "HUD surface on stream $type")
        }
    }

    private fun streamType(): Int {
        val content = if (showing != SHOW_NONE) showing
            else if (ZeekrHudSettings.mode(activity) == ZeekrHudSettings.MODE_CARD) ZeekrHudSettings.MODE_CARD
            else ZeekrHudSettings.MODE_MAP
        return when {
            content == ZeekrHudSettings.MODE_CARD && ZeekrHudSettings.cardEnabled(activity) -> AirPlayInfoPlist.STREAM_TYPE_CARD_SCREEN
            content == ZeekrHudSettings.MODE_MAP && ZeekrHudSettings.mapEnabled(activity) -> AirPlayInfoPlist.STREAM_TYPE_MAP_SCREEN
            else -> 0
        }
    }

    private fun contentName(c: Int) = when (c) {
        ZeekrHudSettings.MODE_MAP -> "map"
        ZeekrHudSettings.MODE_CARD -> "card"
        else -> "nothing"
    }

    companion object {
        @Volatile private var live: ZeekrHudHost? = null
        private const val SHOW_NONE = -1
        private const val HUD_ANSWER_WAIT_MS = 3_000L

        /** ZeePlay's current CarPlay appearance (CarPlayHostActivity's night mode), for the HUD screens. */
        @Volatile @JvmStatic var carPlayNight: Boolean = true

        /**
         * Record the HUD screens' appearance now, before the phone-wide setNightMode goes out: that message re-sends
         * the HUD appearance right after it, and between ticks it would otherwise re-send the old one (a flash).
         * Called on the main thread, so it only records; sending here closed the session
         * (NetworkOnMainThreadException, 18.12).
         */
        @JvmStatic fun onCarPlayNight(night: Boolean) {
            carPlayNight = night
        }
        private val NIGHT_RESEND_MS = longArrayOf(1_500L, 4_000L)
        private const val TAG = "Zeekr-HUD"
        private val ALL_HUD_STREAM_TYPES =
            listOf(AirPlayInfoPlist.STREAM_TYPE_CARD_SCREEN, AirPlayInfoPlist.STREAM_TYPE_MAP_SCREEN)
    }
}
