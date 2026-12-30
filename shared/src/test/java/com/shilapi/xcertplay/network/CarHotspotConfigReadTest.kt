package com.shilapi.xcertplay.network

import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiConfiguration
import android.util.Base64
import com.shilapi.xcertplay.adb.FakeAdbd
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import java.security.KeyPairGenerator
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], manifest = Config.NONE)
class CarHotspotConfigReadTest {
    private val logs = mutableListOf<String>()
    private fun log(message: String) { logs += message }

    private fun reply(ssid: String, passphrase: String, security: Int): String {
        val b64 = { value: String -> Base64.encodeToString(value.toByteArray(), Base64.NO_WRAP) }
        return "ok|${b64(ssid)}|${b64(passphrase)}|$security"
    }

    private val key by lazy { KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair() }

    // The import switch is the driver's own tap. Without asking, a car that had never seen DiPlay's
    // key answered "not approved" and showed no prompt (Galaxy Note20, Android 13).
    @Test fun aReadThatMayAskOffersTheKeyAndReadsTheCarHotspot() {
        val adbd = FakeAdbd(key, knowsKey = false, approves = true,
            output = "DIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("Car-Hotspot", "secret-pass", 1)}\n")
        val outcome = CarHotspotConfigRead.readWithAdb(LocalAdb(key, port = adbd.port), "/data/app/diplay.apk",
            mayAsk = true, log = ::log)
        assertTrue(adbd.offeredKey)
        assertEquals(CarHotspotSavedCredentials("Car-Hotspot", "secret-pass", ManualHotspotSecurity.WPA2), outcome.credentials)
        assertEquals(1, adbd.opened.size)
    }

    @Test fun aReadThatMayNotAskLeavesAnUnknownKeyUnapproved() {
        val adbd = FakeAdbd(key, knowsKey = false, approves = true)
        val outcome = CarHotspotConfigRead.readWithAdb(LocalAdb(key, port = adbd.port), "/data/app/diplay.apk",
            mayAsk = false, log = ::log)
        assertFalse(adbd.offeredKey)
        assertEquals(CarHotspotConfigRead.Reason.ADB_UNAVAILABLE, outcome.reason)
        assertEquals(LocalAdb.Access.NOT_APPROVED, outcome.access)
    }

    @Test fun adbReadCarriesTheSavedCredentials() {
        val outcome = CarHotspotConfigRead.readAdb(
            { _, _ -> "noise\nDIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("Car-Hotspot", "pass|word", 1)}\n" },
            "/data/app/diplay.apk", 4_000, ::log)
        assertEquals(CarHotspotSavedCredentials("Car-Hotspot", "pass|word", ManualHotspotSecurity.WPA2), outcome.credentials)
        assertNull(outcome.reason)
    }

    @Test fun adbReadMapsEverySecurityTypeTheCarCanSave() {
        listOf(
            0 to ManualHotspotSecurity.OPEN,
            1 to ManualHotspotSecurity.WPA2,
            2 to ManualHotspotSecurity.WPA3_TRANSITION,
            3 to ManualHotspotSecurity.WPA3,
        ).forEach { (type, security) ->
            val outcome = CarHotspotConfigRead.readAdb(
                { _, _ -> "DIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("Car", if (security == ManualHotspotSecurity.OPEN) "" else "pass", type)}" },
                "", 4_000, ::log)
            assertEquals(security, outcome.credentials?.security)
        }
    }

    @Test fun securedHotspotsWithoutAPassphraseAreRejected() {
        val outcome = CarHotspotConfigRead.readAdb(
            { _, _ -> "DIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("Car", "", 1)}" }, "", 4_000, ::log)
        assertNull(outcome.credentials)
        assertEquals(CarHotspotConfigRead.Reason.UNAVAILABLE, outcome.reason)
        assertTrue(logs.last().contains("without a passphrase"))
    }

    @Test fun openHotspotsWithAPassphraseAreRejected() {
        val outcome = CarHotspotConfigRead.readAdb(
            { _, _ -> "DIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("Car", "pass", 0)}" }, "", 4_000, ::log)
        assertNull(outcome.credentials)
        assertTrue(logs.last().contains("an open hotspot with a passphrase"))
    }

    @Test fun unnamedOrUnknownSecurityRepliesAreRejected() {
        val unnamed = CarHotspotConfigRead.readAdb(
            { _, _ -> "DIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("", "pass", 1)}" }, "", 4_000, ::log)
        assertNull(unnamed.credentials)
        val unknownSecurity = CarHotspotConfigRead.readAdb(
            { _, _ -> "DIPLAY_HOTSPOT_APCONFIG_READ_V1|${reply("Car", "pass", 9)}" }, "", 4_000, ::log)
        assertNull(unknownSecurity.credentials)
        assertTrue(logs.last().contains("unsupported security mode"))
    }

    @Test fun shellFailuresAndSilenceAreUnavailable() {
        val failed = CarHotspotConfigRead.readAdb(
            { _, _ -> "DIPLAY_HOTSPOT_APCONFIG_READ_V1|error rejected" }, "", 4_000, ::log)
        assertEquals(CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.UNAVAILABLE), failed)
        val silent = CarHotspotConfigRead.readAdb({ _, _ -> null }, "", 4_000, ::log)
        assertEquals(CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.UNAVAILABLE), silent)
        assertTrue(logs.last().contains("no reply"))
    }

    @Test fun appReadReturnsTheStoredConfiguration() {
        val config = WifiConfiguration().apply {
            SSID = "Car-Hotspot"
            preSharedKey = "password1"
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA2_PSK)
        }
        val outcome = CarHotspotConfigRead.readApp({ config }, ::log)
        assertEquals(CarHotspotSavedCredentials("Car-Hotspot", "password1", ManualHotspotSecurity.WPA2), outcome.credentials)
        assertNull(outcome.reason)
    }

    @Test fun appReadMapsOpenNetworksAndRejectsExoticKeyManagement() {
        val open = WifiConfiguration().apply {
            SSID = "Car"
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
        }
        assertEquals(CarHotspotSavedCredentials("Car", "", ManualHotspotSecurity.OPEN),
            CarHotspotConfigRead.readApp({ open }, ::log).credentials)
        val enterprise = WifiConfiguration().apply {
            SSID = "Car"
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.IEEE8021X)
        }
        assertNull(CarHotspotConfigRead.readApp({ enterprise }, ::log).credentials)
        assertNull(CarHotspotConfigRead.readApp({ null }, ::log).credentials)
    }

    @Test @Config(sdk = [31])
    fun localProjectionCredentialsNeedNoAdbAndKeepSecurity() {
        val builder = SoftApConfiguration.Builder()
        builder.javaClass.getMethod("setSsid", String::class.java).invoke(builder, "Car-007")
        val config = builder.setPassphrase("password1", SoftApConfiguration.SECURITY_TYPE_WPA3_SAE_TRANSITION).build()
        val outcome = CarHotspotConfigRead.readModernOrFallback({ config }, { fail("Unexpected ADB"); error("ADB") }, ::log)
        assertEquals(CarHotspotSavedCredentials("Car-007", "password1", ManualHotspotSecurity.WPA3_TRANSITION), outcome.credentials)
        assertFalse(logs.any { it.contains("password1") })
    }

    @Test @Config(sdk = [31])
    fun localReadDenialOrMissingCredentialsUsesAdb() {
        val expected = CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.ADB_UNAVAILABLE)
        var calls = 0
        val fallback = { calls++; expected }
        assertEquals(expected, CarHotspotConfigRead.readModernOrFallback({ throw SecurityException("password1") }, fallback, ::log))
        assertEquals(expected, CarHotspotConfigRead.readModernOrFallback({ null }, fallback, ::log))
        assertEquals(2, calls)
        assertFalse(logs.any { it.contains("password1") })
    }

    @Test fun unsupportedSecurityTypesDoNotMap() {
        assertNull(CarHotspotConfigRead.securityOf(9))
        assertEquals(ManualHotspotSecurity.WPA3_TRANSITION, CarHotspotConfigRead.securityOf(2))
    }

    @Test fun localReadUsesTheBinderFirstAndSkipsTheOtherPaths() {
        val expected = CarHotspotSavedCredentials("Binder-AP", "password1", ManualHotspotSecurity.WPA2)
        val outcome = CarHotspotConfigRead.readLocalOutcome(
            readBinder = { expected },
            readModern = { throw AssertionError("The public read must not run after a successful binder read") },
            readLegacy = { throw AssertionError("The legacy read must not run after a successful binder read") },
            log = ::log,
        )
        assertEquals(expected, outcome.credentials)
        assertNull(outcome.reason)
    }

    @Test fun localReadFallsBackToTheLegacyWifiConfigurationWhenTheNewerApiIsMissing() {
        val legacy = WifiConfiguration().apply {
            SSID = "Car-Legacy"
            preSharedKey = "password1"
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.WPA2_PSK)
        }
        var modernCalls = 0
        val outcome = CarHotspotConfigRead.readLocalOutcome(
            readBinder = { null },
            readModern = { modernCalls++; null },
            readLegacy = { CarHotspotConfigRead.readApp({ legacy }, ::log) },
            log = ::log,
        )
        assertEquals(1, modernCalls)
        assertEquals(CarHotspotSavedCredentials("Car-Legacy", "password1", ManualHotspotSecurity.WPA2), outcome.credentials)
        assertFalse(logs.any { it.contains("password1") })
    }

    @Test fun localReadFallsBackToTheLegacyWifiConfigurationWhenTheNewerApiIsDenied() {
        val legacy = WifiConfiguration().apply {
            SSID = "Car-Legacy"
            allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE)
        }
        var legacyCalls = 0
        val outcome = CarHotspotConfigRead.readLocalOutcome(
            readBinder = { null },
            readModern = { throw SecurityException("password1") },
            readLegacy = {
                legacyCalls++
                CarHotspotConfigRead.readApp({ legacy }, ::log)
            },
            log = ::log,
        )
        assertEquals(1, legacyCalls)
        assertEquals(CarHotspotSavedCredentials("Car-Legacy", "", ManualHotspotSecurity.OPEN), outcome.credentials)
        assertTrue(logs.any { it.contains("local read unavailable (SecurityException)") })
        assertFalse(logs.any { it.contains("password1") })
    }

    @Test fun localReadReportsUnavailableWhenEveryLocalPathFails() {
        val outcome = CarHotspotConfigRead.readLocalOutcome(
            readBinder = { null },
            readModern = { null },
            readLegacy = { CarHotspotConfigRead.Outcome(reason = CarHotspotConfigRead.Reason.UNAVAILABLE) },
            log = ::log,
        )
        assertNull(outcome.credentials)
        assertEquals(CarHotspotConfigRead.Reason.UNAVAILABLE, outcome.reason)
    }
}
