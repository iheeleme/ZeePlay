package com.shilapi.xcertplay.network

import android.content.Context
import android.net.wifi.SoftApConfiguration
import android.net.wifi.WifiConfiguration
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import com.shilapi.xcertplay.adb.AdbKeys
import com.shilapi.xcertplay.adb.LocalAdb
import com.shilapi.xcertplay.orchestration.ManualHotspotSecurity
import java.util.concurrent.atomic.AtomicReference

/** The hotspot details saved on the car, read back from its own configuration. */
data class CarHotspotSavedCredentials(
    val ssid: String,
    val passphrase: String,
    val security: ManualHotspotSecurity,
)

/**
 * Reads the car's saved hotspot configuration without touching it. Android 7.1 reads from the app:
 * getWifiApConfiguration is hidden, but its only service-side gate is ACCESS_WIFI_STATE and the
 * stored WifiConfiguration still carries the raw SSID and passphrase. Android 11+ first tries the
 * local SoftApConfiguration, as Zeekr projection does, then the same legacy WifiConfiguration on
 * Android 8 to 10 or when the newer API is unavailable. If the firmware hides or denies both local
 * APIs, use the shell helper with its NETWORK_SETTINGS permission. WPA3 is preserved unchanged.
 */
object CarHotspotConfigRead {
    enum class Reason { UNSUPPORTED_SDK, ADB_UNAVAILABLE, UNAVAILABLE }

    data class Outcome(
        val credentials: CarHotspotSavedCredentials? = null,
        val reason: Reason? = null,
        val access: LocalAdb.Access? = null,
    )

    /**
     * [mayAsk]: an unknown DiPlay key is offered to adbd, which shows the car's approval prompt, and
     * the read waits for the driver's answer. Only for a read the driver started themselves.
     */
    fun read(context: Context, sdk: Int = Build.VERSION.SDK_INT, mayAsk: Boolean = false, log: (String) -> Unit): Outcome {
        if (!CarHotspotConfigWrite.supported(sdk)) {
            log("car hotspot config: unsupported Android $sdk")
            return Outcome(reason = Reason.UNSUPPORTED_SDK)
        }
        if (sdk <= Build.VERSION_CODES.N_MR1) return readWithApp(context, log)
        // Projection on Zeekr 7.2.3 reads the local AP config for the QR credentials. TCAM's
        // display-name callback is not proof of the password/security of this Android AP.
        return readModernOrFallback({
            val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            WifiManager::class.java.getMethod("getSoftApConfiguration").invoke(wifi) as? SoftApConfiguration
        }, {
            readWithAdb(LocalAdb(AdbKeys.load(context)), context.applicationInfo.sourceDir, mayAsk, log)
        }, log)
    }

    /**
     * The Zeekr read path: read the car's saved hotspot directly, with no ADB fallback and no write.
     * A platform-signed build reads the raw IWifiManager binder first, then the public
     * [getSoftApConfiguration] wrapper (Android 11+). An unprivileged one simply cannot, and the
     * caller then keeps manual entry. Android 7.1 and Android 8 to 10 (or a failed newer read) still
     * read the legacy WifiConfiguration, matching Zeekr projection's own fallback order.
     */
    fun readLocalOnly(context: Context, sdk: Int = Build.VERSION.SDK_INT, log: (String) -> Unit): Outcome {
        if (!CarHotspotConfigWrite.supported(sdk)) {
            log("car hotspot config: unsupported Android $sdk")
            return Outcome(reason = Reason.UNSUPPORTED_SDK)
        }
        if (sdk <= Build.VERSION_CODES.N_MR1) return readWithApp(context, log)
        return readLocalOutcome(
            // The stock Zeekr receiver reads through the raw IWifiManager binder, and a platform-signed
            // build is granted NETWORK_SETTINGS by signature, so this succeeds in-process where the public
            // WifiManager wrapper returns null on this firmware (seen as configReadable=false). Try it first.
            readBinder = { readViaBinder(log) },
            readModern = {
                val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
                WifiManager::class.java.getMethod("getSoftApConfiguration").invoke(wifi) as? SoftApConfiguration
            },
            readLegacy = { readWithApp(context, log) },
            log = log,
        )
    }

    /**
     * Local read order shared with Zeekr projection: raw binder, public SoftApConfiguration, then the
     * legacy WifiConfiguration. Split out so the fallback chain is testable without a platform signature.
     */
    internal fun readLocalOutcome(
        readBinder: () -> CarHotspotSavedCredentials?,
        readModern: () -> SoftApConfiguration?,
        readLegacy: () -> Outcome,
        log: (String) -> Unit,
    ): Outcome {
        readBinder()?.let { return Outcome(it) }
        return readModernOrFallback(readModern, readLegacy, log)
    }

    /**
     * Reads the saved SoftApConfiguration through the raw IWifiManager binder, as the stock receiver
     * and our own shell helper do: ServiceManager.getService("wifi") -> IWifiManager.Stub.asInterface
     * -> getSoftApConfiguration(). In-process; works on a platform-signed build (hidden-API exempt),
     * API 30+. Null on any failure so the caller keeps manual entry. The car is never written to.
     */
    internal fun readViaBinder(log: (String) -> Unit): CarHotspotSavedCredentials? = try {
        val binder = Class.forName("android.os.ServiceManager")
            .getMethod("getService", String::class.java).invoke(null, "wifi") as? IBinder
        val wifi = binder?.let {
            Class.forName("android.net.wifi.IWifiManager\$Stub")
                .getMethod("asInterface", IBinder::class.java).invoke(null, it)
        }
        // Without the platform signature Android hides this method from reflection instead of throwing.
        val method = wifi?.javaClass?.methods
            ?.firstOrNull { m -> m.name == "getSoftApConfiguration" && m.parameterTypes.isEmpty() }
        val config = method?.invoke(wifi)
        if (config == null) {
            log("car hotspot config: binder read " + when {
                binder == null -> "found no wifi service"
                wifi == null -> "got no IWifiManager"
                method == null -> "cannot see getSoftApConfiguration (hidden API: build not platform-signed for this device?)"
                else -> "returned no configuration"
            })
            null
        } else {
            val type = config.javaClass
            val ssid = softApSsid(config, type)
            val passphrase = type.methods.firstOrNull { it.name == "getPassphrase" }?.invoke(config) as? String ?: ""
            val security = type.methods.firstOrNull { it.name == "getSecurityType" }?.invoke(config) as? Int
            savedCredentials(ssid, passphrase, security?.let(::securityOf), log)
        }
    } catch (error: Throwable) {
        // Never log framework reply text: OEM errors may include the AP credentials.
        log("car hotspot config: binder read unavailable (${causeName(error)})")
        null
    }

    /** The real failure behind a reflective call (e.g. SecurityException), by class name only. */
    private fun causeName(error: Throwable): String {
        val cause = (error as? java.lang.reflect.InvocationTargetException)?.targetException ?: error
        return cause.javaClass.simpleName
    }

    /** SSID off a SoftApConfiguration: getSsid() (API 30, may be quoted), else getWifiSsid() (API 31+). */
    private fun softApSsid(config: Any, type: Class<*>): String? {
        (type.methods.firstOrNull { it.name == "getSsid" && it.parameterTypes.isEmpty() }?.invoke(config) as? String)
            ?.removeSurrounding("\"")?.takeIf { it.isNotBlank() }?.let { return it }
        return try {
            val wifiSsid = type.methods.firstOrNull { it.name == "getWifiSsid" && it.parameterTypes.isEmpty() }?.invoke(config)
                ?: return null
            val bytes = wifiSsid.javaClass.methods
                .firstOrNull { it.name == "getBytes" && it.parameterTypes.isEmpty() }?.invoke(wifiSsid) as? ByteArray
            if (bytes != null) String(bytes, Charsets.UTF_8) else wifiSsid.toString().removeSurrounding("\"")
        } catch (_: Throwable) {
            null
        }
    }

    /** Read locally first; permission/hidden-API failures retain the explicit ADB import path. */
    internal fun readModernOrFallback(
        read: () -> SoftApConfiguration?,
        fallback: () -> Outcome,
        log: (String) -> Unit,
    ): Outcome {
        val credentials = try {
            val config = read()
            savedCredentials(config?.ssid, config?.passphrase.orEmpty(),
                config?.securityType?.let(::securityOf), log)
        } catch (error: Exception) {
            // Never log framework reply text here: OEM errors may include the AP credentials.
            log("car hotspot config: local read unavailable (${causeName(error)})")
            null
        }
        return if (credentials != null) Outcome(credentials) else fallback()
    }

    private fun readWithApp(context: Context, log: (String) -> Unit): Outcome {
        val wifi = context.applicationContext.getSystemService(WifiManager::class.java)
            ?: return Outcome(reason = Reason.UNAVAILABLE).also { log("car hotspot config: no Wi-Fi manager") }
        val managerType = WifiManager::class.java
        return readApp({ managerType.getMethod("getWifiApConfiguration").invoke(wifi) as? WifiConfiguration }, log)
    }

    internal fun readApp(read: () -> WifiConfiguration?, log: (String) -> Unit): Outcome = try {
        val config = read()
        val keyManagement = config?.allowedKeyManagement
        val credentials = savedCredentials(
            ssid = config?.SSID,
            passphrase = config?.preSharedKey ?: "",
            security = when {
                keyManagement == null -> null
                keyManagement.get(WifiConfiguration.KeyMgmt.WPA2_PSK) -> ManualHotspotSecurity.WPA2
                keyManagement.cardinality() == 0 || keyManagement.get(WifiConfiguration.KeyMgmt.NONE) ->
                    ManualHotspotSecurity.OPEN
                else -> null
            },
            log = log)
        if (credentials == null) Outcome(reason = Reason.UNAVAILABLE) else Outcome(credentials)
    } catch (error: Exception) {
        log("car hotspot config: app read failed ${CarHotspotTethering.describe(error)}")
        Outcome(reason = Reason.UNAVAILABLE)
    }

    /** Uses and closes [adb]. Asking adds the driver's approval time to the read's 15 s. */
    internal fun readWithAdb(adb: LocalAdb, apk: String, mayAsk: Boolean, log: (String) -> Unit): Outcome {
        val outcome = AtomicReference<Outcome?>()
        val approval = if (mayAsk) LocalAdb.APPROVAL_TIMEOUT_MS * 1_000_000L else 0L
        val deadline = System.nanoTime() + 15_000_000_000L + approval
        CarHotspotAdbFallback.bounded(deadline, { false },
            abort = { adb.cancelPendingOperations() }) {
            adb.use {
                val access = if (System.nanoTime() >= deadline) null else adb.connect(mayAsk = mayAsk)
                if (access != LocalAdb.Access.READY) {
                    outcome.set(Outcome(reason = Reason.ADB_UNAVAILABLE, access = access))
                    false
                } else {
                    val timeout = ((deadline - System.nanoTime()) / 1_000_000L).coerceIn(1_000, 30_000).toInt()
                    outcome.set(readAdb(adb::shell, apk, timeout, log))
                    outcome.get()?.credentials != null
                }
            }
        }
        return outcome.get()
            ?: Outcome(reason = Reason.UNAVAILABLE).also { log("car hotspot config: ADB read did not finish") }
    }

    internal fun readAdb(
        shell: (String, Int) -> String?,
        apk: String,
        timeoutMillis: Int,
        log: (String) -> Unit,
    ): Outcome {
        val reply = CarHotspotStartMain.parseApConfigRead(
            shell(CarHotspotStartMain.apConfigReadCommand(apk), timeoutMillis))
        if (reply == null || !reply.startsWith("ok")) {
            log("car hotspot config: shell read failed: ${reply ?: "no reply"}")
            return Outcome(reason = Reason.UNAVAILABLE)
        }
        val credentials = savedCredentials(
            ssid = CarHotspotStartMain.apConfigSsid(reply),
            passphrase = CarHotspotStartMain.apConfigPassphrase(reply),
            security = CarHotspotStartMain.apConfigSecurity(reply)?.let { securityOf(it) },
            log = log)
        return if (credentials == null) Outcome(reason = Reason.UNAVAILABLE) else Outcome(credentials)
    }

    /** The SoftApConfiguration security constants of Android 11: 0 open, 1 WPA2, 2 transition, 3 SAE. */
    internal fun securityOf(securityType: Int): ManualHotspotSecurity? = when (securityType) {
        0 -> ManualHotspotSecurity.OPEN
        1 -> ManualHotspotSecurity.WPA2
        2 -> ManualHotspotSecurity.WPA3_TRANSITION
        3 -> ManualHotspotSecurity.WPA3
        else -> null
    }

    private fun savedCredentials(
        ssid: String?,
        passphrase: String,
        security: ManualHotspotSecurity?,
        log: (String) -> Unit,
    ): CarHotspotSavedCredentials? {
        if (ssid.isNullOrBlank()) {
            log("car hotspot config: the car saved no hotspot name")
            return null
        }
        if (security == null) {
            log("car hotspot config: the car saved an unsupported security mode")
            return null
        }
        if (security == ManualHotspotSecurity.OPEN && passphrase.isNotEmpty()) {
            log("car hotspot config: an open hotspot with a passphrase")
            return null
        }
        if (security != ManualHotspotSecurity.OPEN && passphrase.isBlank()) {
            log("car hotspot config: a secured hotspot without a passphrase")
            return null
        }
        return CarHotspotSavedCredentials(ssid, passphrase, security)
    }
}
