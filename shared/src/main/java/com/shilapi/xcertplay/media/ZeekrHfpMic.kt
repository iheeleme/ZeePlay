package com.shilapi.xcertplay.media

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import com.shilapi.xcertplay.SharedEdition

/**
 * Zeekr (experimental): put a CarPlay call's microphone on the car's Bluetooth-phone voice path.
 *
 * The stock phone (Telecom's SIM call state) sends `hfp_call_enable=true` to the audio HAL, whose HFP path runs the
 * car's own echo/noise processing over 2 or 4 microphones (speech-BT-ECNR-res/cfg_sspe_*_hfp.json). This sends the
 * same parameter during a CarPlay call and records from the car's voice input buses when it lists them, preferring
 * the voice uplink bus. What the car does with it is unknown until tried, so every step is reported.
 */
object ZeekrHfpMic {
    private const val TAG = "DiPlay-HfpMic"
    private const val PREFS = "zeekr_hfp_mic"
    private const val KEY_ENABLED = "enabled"
    private const val ON = "hfp_call_enable=true"
    private const val OFF = "hfp_call_enable=false"
    /** Input buses of the car's audio policy (audio_ar/audio_policy_configuration.xml), in order of preference. */
    val PREFERRED_INPUTS = listOf("BUS30_INPUT_VOICE_UPLINK", "BUS32_INPUT_VOICE_COMMUNICATION")

    @Volatile var enabled: Boolean = false
        private set
    private var calls = 0 // guarded by this

    fun load(context: Context) {
        enabled = SharedEdition.ZEEKR && prefs(context).getBoolean(KEY_ENABLED, false)
    }

    fun set(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, on).apply()
        load(context)
    }

    /** A call's microphone starts: the HFP voice path on (once for overlapping calls); the input to record from. */
    fun begin(audioManager: AudioManager?, report: (String) -> Unit): AudioDeviceInfo? {
        if (!enabled || audioManager == null) return null
        val first = synchronized(this) { calls++ == 0 }
        if (first) {
            val result = runCatching { audioManager.setParameters(ON) }
            note(report, "HFP mic: $ON ${result.exceptionOrNull()?.javaClass?.simpleName ?: "sent"} mode=${audioManager.mode}")
        }
        val inputs = runCatching { audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS).toList() }.getOrDefault(emptyList())
        note(report, "HFP mic: inputs " + inputs.joinToString(" ") { "${it.type}/${it.address.ifEmpty { "-" }}" })
        val pick = PREFERRED_INPUTS.firstNotNullOfOrNull { address -> inputs.firstOrNull { it.address == address } }
        note(report, "HFP mic: record from ${pick?.address ?: "the platform default (no voice bus listed)"}")
        return pick
    }

    /** The call's microphone ended: the HFP voice path off when no other call holds it. */
    fun end(audioManager: AudioManager?, report: (String) -> Unit) {
        if (audioManager == null) return
        val last = synchronized(this) {
            if (calls == 0) return
            --calls == 0
        }
        if (last) {
            val result = runCatching { audioManager.setParameters(OFF) }
            note(report, "HFP mic: $OFF ${result.exceptionOrNull()?.javaClass?.simpleName ?: "sent"}")
        }
    }

    private fun note(report: (String) -> Unit, message: String) {
        Log.i(TAG, message)
        runCatching { report(message) }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
