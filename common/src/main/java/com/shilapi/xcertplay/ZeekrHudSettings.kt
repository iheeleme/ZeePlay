/*
 * DiPlay — Zeekr adaptation. GPLv3 (see LICENSE).
 *
 * Persisted toggles for the Zeekr windshield HUD (CarPlay card/map). Default: like the stock navigation,
 * the CarPlay map in the stock HUD map window for this model (ZeekrHudPreset), nothing while not guiding;
 * the car draws its own turn arrow and distance from ZeePlay's guidance. The CarPlay turn card (alone, or
 * near a manoeuvre in auto mode) is a choice: on the 001 its text was too small to read on the HUD.
 */
package com.shilapi.xcertplay

import android.content.Context

object ZeekrHudSettings {
    private const val PREFS = "zeekr_hud"
    private const val KEY_MAP = "hud_map_enabled"
    private const val KEY_CARD = "hud_card_enabled"
    private const val KEY_SIZE = "hud_map_size_percent"
    private const val KEY_MARKER_H = "hud_map_marker_h"
    private const val KEY_MARKER_V = "hud_map_marker_v"
    private const val KEY_LAYOUT_SIZE = "hud_layout_size_percent"
    private const val KEY_LAYOUT_X = "hud_layout_x_percent"
    private const val KEY_LAYOUT_Y = "hud_layout_y_percent"
    private const val KEY_FOLLOW_THEME = "hud_follow_theme"
    private const val KEY_ROADS_ONLY = "hud_roads_only"
    private const val KEY_MODE = "hud_mode"
    private const val KEY_STOCK = "hud_stock_layout"

    /** CarPlay map stream (drawn by the iPhone). */
    const val MODE_MAP = 0
    /** CarPlay turn card stream (drawn by the iPhone). */
    const val MODE_CARD = 1
    /**
     * Like the stock navigation: the map, switching to the turn card near a manoeuvre (the stock junction
     * view) and back after it. Both HUD streams are offered to the iPhone. Takes the stored value of the
     * removed compact arrow.
     */
    const val MODE_AUTO = 2

    /** Stream size on the HUD panel, percent of the largest aspect-correct fit. */
    val layoutSizePercents = (20..150 step 5).toList()
    /** Stream centre on the HUD panel, percent of the panel; 50 = centre. */
    val layoutPositionPercents = (0..100 step 1).toList()

    private const val KEY_DEFAULTS = "hud_defaults_version"
    /**
     * Bumped when the defaults change for everyone: on the first read after an update the saved HUD mode
     * and placement are reset to the defaults (auto mode, the car's stock preset), so earlier choices and
     * slider positions do not keep the HUD away from the stock layout. The driver can change them again.
     */
    // 2: auto mode and the stock preset; 3: the map only (the turn card was unreadable on the 001's HUD).
    // 4: the placement sliders removed, saved positions dropped.
    private const val DEFAULTS_VERSION = 4

    private fun prefs(c: Context) = c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).also { p ->
        if (p.getInt(KEY_DEFAULTS, 0) < DEFAULTS_VERSION) {
            val edit = p.edit().putInt(KEY_DEFAULTS, DEFAULTS_VERSION)
                .putInt(KEY_MODE, MODE_MAP).remove(KEY_CARD).putBoolean(KEY_MAP, true)
                .putBoolean(KEY_STOCK, true)
            for (suffix in listOf("_map", "_card")) {
                edit.remove(KEY_LAYOUT_SIZE + suffix).remove(KEY_LAYOUT_X + suffix).remove(KEY_LAYOUT_Y + suffix)
            }
            edit.apply()
        }
    }

    /**
     * The HUD content: [MODE_MAP] (like the stock navigation) by default; installs from before the mode
     * setting keep a turn-card choice.
     */
    // The CarPlay turn card is no longer offered on the HUD: the car draws its own turn arrow (TBT) from
    // ZeePlay's guidance, as with the stock navigation, which shows no turn card. Always the map.
    @Suppress("UNUSED_PARAMETER")
    fun mode(c: Context): Int = MODE_MAP
    fun setMode(c: Context, mode: Int) = prefs(c).edit()
        .putInt(KEY_MODE, if (mode == MODE_MAP || mode == MODE_CARD) mode else MODE_AUTO).apply()
    /** The map stream is offered to the iPhone (map or auto mode). */
    fun mapEnabled(c: Context): Boolean = mode(c) != MODE_CARD && prefs(c).getBoolean(KEY_MAP, true)
    /** The turn card stream is offered to the iPhone (card or auto mode). */
    fun cardEnabled(c: Context): Boolean = mode(c) != MODE_MAP
    fun autoEnabled(c: Context): Boolean = mode(c) == MODE_AUTO

    /** Auto mode: the turn card opens this close to the manoeuvre and closes past [AUTO_CARD_HIDE_METERS]. */
    const val AUTO_CARD_SHOW_METERS = 300
    const val AUTO_CARD_HIDE_METERS = 400

    /**
     * Place the HUD content where the stock navigation shows its own (the model's map or junction window,
     * normal or AR; see ZeekrHudPreset). On by default; moving a placement slider turns it off, and
     * "Like the stock navigation" turns it back on.
     */
    // Always: the manual placement sliders are gone; a HUD display without a stock preset keeps the default
    // size and centre (ZeekrHudPresentation's manual path).
    @Suppress("UNUSED_PARAMETER")
    fun stockLayout(c: Context): Boolean = true
    fun setStockLayout(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_STOCK, on).apply()

    /** The stock preset for this car's HUD display while [stockLayout] is on, else null. */
    fun stockPreset(c: Context): com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset? {
        if (!com.shilapi.xcertplay.host.BuildConfig.IS_ZEEKR || !stockLayout(c)) return null
        val display = com.shilapi.xcertplay.hud.zeekr.ZeekrDisplayRouter.hudDisplay(c) ?: return null
        val size = android.graphics.Point().also { display.getRealSize(it) }
        return com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset.select(
            com.shilapi.xcertplay.hud.zeekr.ZeekrClusterPreset.readVehicleType(), size.x, size.y)
    }
    fun sizePercent(c: Context): Int = prefs(c).getInt(KEY_SIZE, 100)
    fun markerHorizontal(c: Context): Int = prefs(c).getInt(KEY_MARKER_H, 0)
    fun markerVertical(c: Context): Int = prefs(c).getInt(KEY_MARKER_V, 0)
    /**
     * Where the stock Zeekr navigation (com.zeekr.automap) draws its HUD map on the 1024x576 panel: a
     * 753x188 band at (135, 193), i.e. centred (49.95% / 49.83%). Only this band is projected.
     */
    const val STOCK_REGION_LEFT = 135
    const val STOCK_REGION_TOP = 193
    const val STOCK_REGION_WIDTH = 753
    const val STOCK_REGION_HEIGHT = 188

    // Manual placement is kept per HUD mode: the streams have different shapes, so each remembers its own
    // size and position. Defaults put each mode wholly inside the stock band, centred: the turn card
    // (624x272) at 40% is 410x179, the map (240x224 stream) at 30% is 185x173.
    private fun suffix(mode: Int) = if (mode == MODE_CARD) "_card" else "_map"
    private fun defaultSizePercent(mode: Int) = if (mode == MODE_CARD) 40 else 30
    private const val DEFAULT_X_PERCENT = 50
    private const val DEFAULT_Y_PERCENT = 50
    fun layoutSizePercent(c: Context, mode: Int): Int =
        prefs(c).getInt(KEY_LAYOUT_SIZE + suffix(mode), defaultSizePercent(mode))
    fun layoutXPercent(c: Context, mode: Int): Int =
        prefs(c).getInt(KEY_LAYOUT_X + suffix(mode), DEFAULT_X_PERCENT)
    fun layoutYPercent(c: Context, mode: Int): Int = prefs(c).getInt(KEY_LAYOUT_Y + suffix(mode), DEFAULT_Y_PERCENT)

    /** Back to the stock navigation's placement for every mode (drops the driver's saved size/position). */
    fun resetLayoutToStock(c: Context) {
        val edit = prefs(c).edit().putBoolean(KEY_STOCK, true)
        for (mode in MODE_MAP..MODE_CARD) {
            edit.remove(KEY_LAYOUT_SIZE + suffix(mode))
            edit.remove(KEY_LAYOUT_X + suffix(mode))
            edit.remove(KEY_LAYOUT_Y + suffix(mode))
        }
        edit.apply()
    }

    /**
     * Pixel size advertised to the iPhone for the HUD map: the size it is shown at on the 1024x576
     * panel, so CarPlay lays the map out for that size and it is shown 1:1 instead of shrunk.
     * Rounded to 16; applied at the next connection.
     */
    fun mapStreamSize(c: Context): Pair<Int, Int> {
        stockPreset(c)?.let { return it.mapStreamSize() }
        val pct = layoutSizePercent(c, MODE_MAP).coerceIn(38, 150)
        fun r16(v: Int) = ((v + 8) / 16) * 16
        return r16(640 * pct / 100).coerceAtLeast(240) to r16(576 * pct / 100).coerceAtLeast(208)
    }
    /**
     * The HUD map in the CarPlay appearance ZeePlay uses (its theme setting: light, dark, or automatic from the
     * car, which turns dark in a tunnel and light again outside). Off: the HUD always dark. On by default.
     */
    // Off by default (18.12): a light map lights the whole HUD; like the stock HUD it stays dark, roads only.
    fun followTheme(c: Context): Boolean = prefs(c).getBoolean(KEY_FOLLOW_THEME, false)
    /** Roads only on the HUD map, like the stock HUD: the dark map background dropped to black. On by default. */
    fun roadsOnly(c: Context): Boolean = prefs(c).getBoolean(KEY_ROADS_ONLY, true)
    fun setRoadsOnly(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_ROADS_ONLY, on).apply()

    fun setMapEnabled(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_MAP, on).apply()
    fun setCardEnabled(c: Context, on: Boolean) = setMode(c, if (on) MODE_CARD else MODE_MAP)
    fun setSizePercent(c: Context, v: Int) = prefs(c).edit().putInt(KEY_SIZE, v).apply()
    fun setMarkerHorizontal(c: Context, v: Int) = prefs(c).edit().putInt(KEY_MARKER_H, v).apply()
    fun setMarkerVertical(c: Context, v: Int) = prefs(c).edit().putInt(KEY_MARKER_V, v).apply()
    // A slider the driver moves means a placement of their own: the stock placement turns off.
    fun setLayoutSizePercent(c: Context, mode: Int, v: Int) =
        prefs(c).edit().putInt(KEY_LAYOUT_SIZE + suffix(mode), v).putBoolean(KEY_STOCK, false).apply()
    fun setLayoutXPercent(c: Context, mode: Int, v: Int) =
        prefs(c).edit().putInt(KEY_LAYOUT_X + suffix(mode), v).putBoolean(KEY_STOCK, false).apply()
    fun setLayoutYPercent(c: Context, mode: Int, v: Int) =
        prefs(c).edit().putInt(KEY_LAYOUT_Y + suffix(mode), v).putBoolean(KEY_STOCK, false).apply()
    fun setFollowTheme(c: Context, on: Boolean) = prefs(c).edit().putBoolean(KEY_FOLLOW_THEME, on).apply()
}
