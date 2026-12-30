package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.network.CarHotspotConfigRead
import com.shilapi.xcertplay.network.CarHotspotSavedCredentials
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], manifest = Config.NONE)
class ZeekrHotspotAutoReadTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()

    private fun credentials(ssid: String, passphrase: String, security: ManualHotspotSecurity) =
        CarHotspotConfigRead.Outcome(CarHotspotSavedCredentials(ssid, passphrase, security))

    private fun unavailable() = CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.UNAVAILABLE)

    @Before fun setUp() {
        for (name in listOf("xcertplay_airplay", "diplay_car_hotspot", "diplay")) {
            app.getSharedPreferences(name, 0).edit().clear().commit()
        }
        CarHotspotSettings.setEnabled(app, false)
        CarHotspotSettings.setConfigWrite(app, true)
        ZeekrHotspotAutoRead.resetForTest()
    }

    @After fun tearDown() {
        ZeekrHotspotAutoRead.resetForTest()
    }

    @Test fun aForcedReadAdoptsTheCarsCurrentHotspotAndPreservesItsSecurity() {
        var calls = 0
        val result = ZeekrHotspotAutoRead.sync(app, nowMs = 1_000, force = true) {
            calls++
            credentials("Zeekr-007", "car-secret", ManualHotspotSecurity.WPA3_TRANSITION)
        }
        assertEquals(1, calls)
        assertNotNull(result)
        assertTrue(result!!.changed)
        assertEquals("Zeekr-007", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("car-secret", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertEquals(ManualHotspotSecurity.WPA3_TRANSITION, AirPlayPersistence.loadManualHotspotSecurity(app))
    }

    @Test fun aReadWithinThirtySecondsIsSkippedUnlessForced() {
        var calls = 0
        val reader: (Context) -> CarHotspotConfigRead.Outcome = {
            calls++
            credentials("Zeekr-007", "car-secret", ManualHotspotSecurity.WPA2)
        }
        val first = ZeekrHotspotAutoRead.sync(app, nowMs = 10_000, force = false, reader = reader)
        assertTrue(first!!.changed)
        assertEquals(1, calls)
        assertNull(ZeekrHotspotAutoRead.sync(app, nowMs = 20_000, force = false, reader = reader))
        assertEquals(1, calls)
        assertNotNull(ZeekrHotspotAutoRead.sync(app, nowMs = 20_000, force = true, reader = reader))
        assertEquals(2, calls)
        assertFalse(ZeekrHotspotAutoRead.refresh(app, nowMs = 25_000))
        assertEquals(2, calls)
    }

    @Test fun aLaterBackgroundReadReportsNoChangeWhenTheCarIsUnchanged() {
        var calls = 0
        val reader: (Context) -> CarHotspotConfigRead.Outcome = {
            calls++
            credentials("Zeekr-007", "car-secret", ManualHotspotSecurity.WPA2)
        }
        assertTrue(ZeekrHotspotAutoRead.sync(app, nowMs = 1_000, reader = reader)!!.changed)
        val later = ZeekrHotspotAutoRead.sync(app, nowMs = 31_001, reader = reader)
        assertEquals(2, calls)
        assertNotNull(later)
        assertFalse(later!!.changed)
        assertEquals("Zeekr-007", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("car-secret", AirPlayPersistence.loadManualHotspotPassphrase(app))
    }

    @Test fun openHotspotsAreAdoptedWithAnEmptyPassphrase() {
        val result = ZeekrHotspotAutoRead.sync(app, force = true) {
            credentials("Zeekr-Open", "", ManualHotspotSecurity.OPEN)
        }
        assertTrue(result!!.changed)
        assertEquals("Zeekr-Open", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertEquals(ManualHotspotSecurity.OPEN, AirPlayPersistence.loadManualHotspotSecurity(app))
    }

    @Test fun aFailedReadKeepsTheSavedDetailsAndLeavesTheSwitchOn() {
        AirPlayPersistence.saveManualHotspotSsid(app, "Saved-AP")
        AirPlayPersistence.saveManualHotspotPassphrase(app, "old-secret")
        AirPlayPersistence.saveManualHotspotSecurity(app, ManualHotspotSecurity.WPA2)
        val result = ZeekrHotspotAutoRead.sync(app, force = true) { unavailable() }
        assertNotNull(result)
        assertNull(result!!.credentials)
        assertFalse(result.changed)
        assertEquals("Saved-AP", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("old-secret", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertEquals(ManualHotspotSecurity.WPA2, AirPlayPersistence.loadManualHotspotSecurity(app))
        assertTrue(CarHotspotSettings.configWrite(app))
        assertFalse(WheelKeyLog.report(false).any { it.contains("old-secret") })
    }

    @Test fun aThrownReaderIsReportedAsUnavailableWithoutTouchingTheSavedDetails() {
        AirPlayPersistence.saveManualHotspotSsid(app, "Saved-AP")
        AirPlayPersistence.saveManualHotspotPassphrase(app, "old-secret")
        val result = ZeekrHotspotAutoRead.sync(app, force = true) { throw IllegalStateException("password leaked") }
        assertNull(result!!.credentials)
        assertEquals(CarHotspotConfigRead.Reason.UNAVAILABLE, result.outcome.reason)
        assertEquals("Saved-AP", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("old-secret", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertFalse(WheelKeyLog.report(false).any { it.contains("old-secret") || it.contains("password leaked") })
    }

    @Test fun theSwitchOffMeansNoReadAtAll() {
        CarHotspotSettings.setConfigWrite(app, false)
        var calls = 0
        val result = ZeekrHotspotAutoRead.sync(app, force = true) {
            calls++
            credentials("Zeekr-007", "car-secret", ManualHotspotSecurity.WPA2)
        }
        assertNull(result)
        assertEquals(0, calls)
        assertEquals("", AirPlayPersistence.loadManualHotspotSsid(app))
    }
}
