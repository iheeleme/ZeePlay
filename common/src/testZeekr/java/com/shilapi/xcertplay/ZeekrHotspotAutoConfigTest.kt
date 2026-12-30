package com.shilapi.xcertplay

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.Switch
import android.widget.TextView
import com.shilapi.xcertplay.host.R
import com.shilapi.xcertplay.network.CarHotspotConfigRead
import com.shilapi.xcertplay.network.CarHotspotSavedCredentials
import com.shilapi.xcertplay.network.CarHotspotSettings
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import com.shilapi.xcertplay.orchestration.WirelessHotspotMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.util.ReflectionHelpers

/** The car's current hotspot is read from the connection setup page and adopted without another tap. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [32], qualifiers = "en", manifest = Config.NONE)
class ZeekrHotspotAutoConfigTest {
    private val app: Context get() = RuntimeEnvironment.getApplication()
    private val controllers = mutableListOf<ActivityController<DiPlayActivity>>()

    @Before fun setUp() {
        for (name in listOf("xcertplay_airplay", "diplay_car_hotspot", "diplay")) {
            app.getSharedPreferences(name, 0).edit().clear().commit()
        }
        CarPlayBackgroundSession.clear()
        CarHotspotSettings.setEnabled(app, false)
        CarHotspotSettings.setConfigWrite(app, true)
        AirPlayPersistence.saveAutoStartOnBoot(app, false)
        DiPlayPreferences.saveAutoConnect(app, false)
        ZeekrHotspotAutoRead.resetForTest()
    }

    @After fun tearDown() {
        controllers.forEach { runCatching { it.get().finish() } }
        controllers.clear()
        shadowOf(Looper.getMainLooper()).idle()
        AppAppearanceRuntime.resetForTest()
        CarPlayBackgroundSession.clear()
        for (name in listOf("xcertplay_airplay", "diplay_car_hotspot", "diplay")) {
            app.getSharedPreferences(name, 0).edit().clear().commit()
        }
        ZeekrHotspotAutoRead.resetForTest()
    }

    private fun carHotspot(ssid: String, passphrase: String, security: ManualHotspotSecurity) =
        CarHotspotConfigRead.Outcome(CarHotspotSavedCredentials(ssid, passphrase, security))

    private fun unavailable() = CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.UNAVAILABLE)

    private fun openConnection(reader: (Context) -> CarHotspotConfigRead.Outcome): DiPlayActivity {
        val controller = Robolectric.buildActivity(
            DiPlayActivity::class.java,
            Intent(app, DiPlayActivity::class.java).putExtra("page", "connection"),
        ).create()
        val activity = controller.get()
        // Run the read inline so the test sees the same result the car would deliver, without thread timing.
        ReflectionHelpers.setField(activity, "carHotspotReader", reader)
        ReflectionHelpers.setField(activity, "carHotspotReadStarter", { runnable: Runnable -> runnable.run() })
        controllers += controller
        controller.start().resume().visible()
        shadowOf(Looper.getMainLooper()).idle()
        return activity
    }

    @Test fun enteringConnectionSetupAdoptsTheCarsCurrentHotspotAndFillsTheEditForm() {
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.MANUAL)
        var reads = 0
        val activity = openConnection {
            reads++
            carHotspot("Zeekr-007", "car-secret", ManualHotspotSecurity.WPA3_TRANSITION)
        }
        assertEquals(1, reads)
        assertEquals("Zeekr-007", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("car-secret", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertEquals(ManualHotspotSecurity.WPA3_TRANSITION, AirPlayPersistence.loadManualHotspotSecurity(app))
        assertEquals(WirelessHotspotMode.MANUAL, AirPlayPersistence.loadWirelessHotspotMode(app))

        val shown = texts(activity)
        assertTrue(shown.toString(), shown.any {
            it.startsWith(activity.getString(R.string.edit_saved_hotspot_prefix) + "Zeekr-007")
        })
        assertFalse(shown.toString(), shown.contains(activity.getString(R.string.save_hotspot_details_and_use_this_mode)))
        assertFalse(shown.toString(), shown.contains(activity.getString(R.string.settings_car_hotspot_config_manual_fallback)))

        button(activity, activity.getString(R.string.edit_saved_hotspot_prefix) + "Zeekr-007").performClick()
        shadowOf(Looper.getMainLooper()).idle()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        assertNotNull(dialog)
        val inputs = descendants(dialog.window!!.decorView).filterIsInstance<EditText>().toList()
        assertEquals("Zeekr-007", inputs[0].text.toString())
        assertEquals("car-secret", inputs[1].text.toString())
        val security = descendants(dialog.window!!.decorView).filterIsInstance<Button>()
            .first { it.text.startsWith(activity.getString(R.string.security)) }
        assertTrue(security.text.toString(), security.text.contains(activity.getString(R.string.wpa3_transition)))
    }

    @Test fun aFailedAutoReadKeepsTheSwitchOnAndLeavesManualEntry() {
        val activity = openConnection { unavailable() }
        assertEquals("", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertTrue(CarHotspotSettings.configWrite(app))
        val shown = texts(activity)
        assertTrue(shown.toString(), shown.contains(activity.getString(R.string.save_hotspot_details_and_use_this_mode)))
        assertTrue(shown.toString(), shown.contains(activity.getString(R.string.settings_car_hotspot_config_manual_fallback)))
        val switch = descendants(activity.findViewById(android.R.id.content)).filterIsInstance<Switch>()
            .single { it.contentDescription == activity.getString(R.string.settings_car_hotspot_config_title) }
        assertTrue(switch.isChecked)
    }

    @Test fun choosingTheCarHotspotRetriesAFailedReadAndDirectlyUsesTheCarsData() {
        AirPlayPersistence.saveWirelessHotspotMode(app, WirelessHotspotMode.WIFI_P2P)
        var reads = 0
        val activity = openConnection {
            reads++
            if (reads == 1) unavailable() else carHotspot("Zeekr-007", "car-secret", ManualHotspotSecurity.WPA2)
        }
        assertEquals(1, reads)
        val manual = descendants(activity.findViewById(android.R.id.content)).filterIsInstance<Button>()
            .first { it.text.contains(activity.getString(R.string.settings_built_in_car_hotspot_recommended)) }
        manual.performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(2, reads)
        assertEquals("Zeekr-007", AirPlayPersistence.loadManualHotspotSsid(app))
        assertEquals("car-secret", AirPlayPersistence.loadManualHotspotPassphrase(app))
        assertEquals(ManualHotspotSecurity.WPA2, AirPlayPersistence.loadManualHotspotSecurity(app))
        assertEquals(WirelessHotspotMode.MANUAL, AirPlayPersistence.loadWirelessHotspotMode(app))
        assertFalse(ReflectionHelpers.getField<Boolean>(activity, "pendingCarHotspotSetup"))
        val shown = texts(activity)
        assertTrue(shown.toString(), shown.any {
            it.startsWith(activity.getString(R.string.edit_saved_hotspot_prefix) + "Zeekr-007")
        })
        assertFalse(shown.toString(), shown.contains(activity.getString(R.string.save_hotspot_details_and_use_this_mode)))
    }

    private fun button(activity: DiPlayActivity, text: String): Button =
        descendants(activity.findViewById(android.R.id.content)).filterIsInstance<Button>()
            .single { it.text.toString() == text }

    private fun texts(activity: DiPlayActivity): List<String> =
        descendants(activity.findViewById(android.R.id.content)).filterIsInstance<TextView>()
            .map { it.text.toString() }.toList()

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }
}
