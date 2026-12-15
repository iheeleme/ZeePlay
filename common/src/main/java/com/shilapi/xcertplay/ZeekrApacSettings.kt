package com.shilapi.xcertplay

import android.content.Context
import com.shilapi.xcertplay.airplay.ApacProbe
import com.shilapi.xcertplay.host.BuildConfig
import java.io.File

/** Experimental (Zeekr): how the spatial-audio offer of [ApacProbe] is made; off by default. */
object ZeekrApacSettings {
    private const val PREFS = "zeekr_apac"
    private const val KEY_MODE = "offer_mode"

    fun mode(context: Context): Int {
        if (!BuildConfig.IS_ZEEKR) return ApacProbe.OFF
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_MODE, ApacProbe.OFF)
            .takeIf { it in ApacProbe.OFF..ApacProbe.INDEX_LIST } ?: ApacProbe.OFF
    }

    fun setMode(context: Context, mode: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt(KEY_MODE, mode).apply()
    }

    /** Captures go to the app's external files (adb pull /sdcard/Android/data/<package>/files/apac-probe). */
    fun captureDirectory(context: Context): File? =
        if (mode(context) == ApacProbe.OFF) null else context.getExternalFilesDir("apac-probe")
}
