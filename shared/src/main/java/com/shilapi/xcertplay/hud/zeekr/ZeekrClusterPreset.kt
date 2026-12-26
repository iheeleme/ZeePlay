/*
 * ZeePlay — Zeekr instrument-cluster map presets. GPLv3 (see LICENSE).
 *
 * Where the car shows a navigation map on the instrument cluster, per Zeekr model, taken from the
 * stock navigation (com.zeekr.automap) for interoperability: its MultiCarCompat picks a per-model
 * DimParamsBean (cluster panel and map size), and the cluster map manager moves the car position with
 * setMapProjectionCenter. The visible part is not the map size: the stock map fills the panel and a mask
 * image leaves a window open. The windows below were measured from the transparent area of those masks;
 * the arrow points are the projection centres the stock navigation sets.
 *
 * ZeePlay gives the iPhone that window as the cluster stream's safe area, so Apple Maps keeps the map
 * content and the car inside the part of the panel the car shows. Where Apple Maps puts the car inside
 * the safe area is the iPhone's choice; [arrowXFraction]/[arrowYFraction] are the stock reference only.
 */
package com.shilapi.xcertplay.hud.zeekr

import com.shilapi.xcertplay.airplay.AirPlayInsets
import kotlin.math.abs
import kotlin.math.roundToInt

data class ZeekrClusterPreset(
    val name: String,
    val panelWidth: Int,
    val panelHeight: Int,
    /** The visible map window on the panel, in panel pixels (right/bottom exclusive). */
    val windowLeft: Int,
    val windowTop: Int,
    val windowRight: Int,
    val windowBottom: Int,
    /** Where the stock navigation puts the car, as a fraction of the panel. */
    val arrowXFraction: Double,
    val arrowYFraction: Double,
    /**
     * The junction ("cross") image window near a turn (dim_map_cross_mask_*), in panel pixels; the CarPlay
     * turn card goes there. Null where the stock cross view has no mask of its own (the map window is used).
     */
    val crossLeft: Int? = null,
    val crossTop: Int? = null,
    val crossRight: Int? = null,
    val crossBottom: Int? = null,
    /**
     * The cluster's centre-map layout (the stock "navi theme": dim_map_mask_navi_theme_*), where the car
     * shows a large map in the middle of the cluster: its window and the stock car position (projection
     * centre). Null where the stock navigation has no such layout for this panel.
     */
    val centerWindow: IntArray? = null,
    val centerArrowXFraction: Double = 0.5,
    val centerArrowYFraction: Double = 0.65,
    /**
     * The stock mask's soft edge for each layout, in panel pixels: [outer] is where the mask starts to let
     * the map through, [inner] where it is fully clear (left, top, right, bottom). Measured from the stock
     * navigation V1230 masks (dim_map_mask_night_s8295 at 2x, dim_map_mask_navi_theme_night).
     */
    val sideFade: Fade? = null,
    val centerFade: Fade? = null,
) {
    data class Fade(val outer: IntArray, val inner: IntArray)

    /**
     * How far to move the whole cluster stream on the panel so that its car (placed by the side-layout
     * safe area at the stock side car position) lands on the stock centre-layout car position, in panel
     * pixels; (0, 0) without a centre layout. Everything the iPhone draws around the car (map, turn card in
     * the junction area) moves with it into the centre window, live, without a new stream setup.
     */
    fun centerShift(): Pair<Int, Int> {
        if (centerWindow == null) return 0 to 0
        return ((centerArrowXFraction - arrowXFraction) * panelWidth).roundToInt() to
            ((centerArrowYFraction - arrowYFraction) * panelHeight).roundToInt()
    }

    /** The map window as insets of a stream of [streamWidth] x [streamHeight] that shows the whole panel. */
    fun safeArea(streamWidth: Int, streamHeight: Int): AirPlayInsets =
        insets(streamWidth, streamHeight, windowLeft, windowTop, windowRight, windowBottom)

    /**
     * The safe area for what the cluster shows: for the map, the part of the map window centred on the stock
     * car position (Apple Maps keeps the car at the safe area's centre, so it lands where the stock car is);
     * for the turn card, the junction window. With [autoCard] (the map switched to the turn card near a
     * manoeuvre, as the stock junction view) the car-centred part is taken from the junction window, which
     * is larger, so the card shown in the same safe area is not squeezed; the car stays where it was.
     */
    fun safeArea(streamWidth: Int, streamHeight: Int, turnCard: Boolean, autoCard: Boolean = false): AirPlayInsets {
        if (turnCard) {
            return insets(streamWidth, streamHeight, crossLeft ?: windowLeft, crossTop ?: windowTop,
                crossRight ?: windowRight, crossBottom ?: windowBottom)
        }
        val left = if (autoCard) crossLeft ?: windowLeft else windowLeft
        val top = if (autoCard) crossTop ?: windowTop else windowTop
        val right = if (autoCard) crossRight ?: windowRight else windowRight
        val bottom = if (autoCard) crossBottom ?: windowBottom else windowBottom
        val cx = (arrowXFraction * panelWidth).roundToInt().coerceIn(left + 1, right - 1)
        val cy = (arrowYFraction * panelHeight).roundToInt().coerceIn(top + 1, bottom - 1)
        val halfW = minOf(cx - left, right - cx)
        val halfH = minOf(cy - top, bottom - cy)
        return insets(streamWidth, streamHeight, cx - halfW, cy - halfH, cx + halfW, cy + halfH)
    }

    private fun insets(streamWidth: Int, streamHeight: Int, left: Int, top: Int, right: Int, bottom: Int): AirPlayInsets {
        val sx = streamWidth.toDouble() / panelWidth
        val sy = streamHeight.toDouble() / panelHeight
        return AirPlayInsets(
            top = (top * sy).roundToInt(),
            bottom = ((panelHeight - bottom) * sy).roundToInt(),
            left = (left * sx).roundToInt(),
            right = ((panelWidth - right) * sx).roundToInt(),
        )
    }

    /** Whether a measured panel has this preset's shape (±5 % in each direction). */
    fun fits(width: Int, height: Int): Boolean =
        width > 0 && height > 0 &&
            abs(width - panelWidth) <= panelWidth * 0.05 && abs(height - panelHeight) <= panelHeight * 0.05

    fun describe(): String =
        "$name ${panelWidth}x$panelHeight window $windowLeft..$windowRight x $windowTop..$windowBottom " +
            "stockArrow=${"%.1f".format(arrowXFraction * 100)}%,${"%.1f".format(arrowYFraction * 100)}%"

    companion object {
        /**
         * 2560 x 536 cluster: DefaultCarParamImpl (the 001, vehicle type DC1E-A2-BASE, and every model class
         * that does not override the cluster). Mask dim_map_mask_*_s8295; projection centre 0.78125 / 0.668
         * (the map is on the right of the cluster).
         */
        val WIDE = ZeekrClusterPreset("wide", 2560, 536, 1794, 161, 2206, 414, 0.78125, 0.668,
            crossLeft = 1750, crossTop = 116, crossRight = 2250, crossBottom = 456,
            // dim_map_mask_navi_theme_s8295: clear from x 845 to 1715 over the full height; centre 0.5 / 0.65.
            centerWindow = intArrayOf(845, 0, 1715, 536),
            sideFade = Fade(intArrayOf(1784, 125, 2245, 465), intArrayOf(1858, 198, 2174, 392)),
            // The stock navi-theme mask (dim_map_mask_navi_theme_s8295, V1230) ramps from black at x 464 / 2095 to
            // clear at 847 / 1712, but the cluster shows the centre map only inside 845..1715, so that ramp is
            // hidden. A 160 px ramp inside the window's edges, as the car showed it (photos 17.12).
            centerFade = Fade(intArrayOf(845, 0, 1715, 536), intArrayOf(1005, 0, 1555, 536)))

        /** 1920 x 720 cluster: EF4SCarParamImpl (EF models). Mask dim_map_mask_*_ef4s; centre 0.83645 / 0.601. */
        val EF = ZeekrClusterPreset("EF", 1920, 720, 1408, 233, 1803, 467, 0.83645, 0.601,
            crossLeft = 1356, crossTop = 180, crossRight = 1856, crossBottom = 520)

        /**
         * 1920 x 480 cluster: BX1ECarParamImpl. A 456 x 280 map 54 px from the right and 70 px from the bottom
         * with a transparent mask, so the whole map rectangle is the window. The car sits at the stock
         * centre 0.78125 / 0.668 of that map.
         */
        val BX1E = ZeekrClusterPreset("BX1E", 1920, 480, 1410, 130, 1866, 410,
            (1410 + 456 * 0.78125) / 1920, (130 + 280 * 0.668) / 480)

        val all = listOf(WIDE, EF, BX1E)

        /**
         * The preset for the measured cluster panel, or null (manual marker placement). The three stock
         * cluster panels differ in size, so the panel alone picks the stock geometry; the vehicle type is
         * only reported.
         */
        fun select(panelWidth: Int, panelHeight: Int): ZeekrClusterPreset? =
            all.firstOrNull { it.fits(panelWidth, panelHeight) }

        /**
         * The car's vehicle type, read where ECARX's Device.getVehicleType() reads it. On the 001 it is
         * "DC1E-A2-BASE". Best effort: null when the property is not there or cannot be read.
         */
        fun readVehicleType(): String? = VEHICLE_TYPE_PROPERTIES.firstNotNullOfOrNull { key ->
            runCatching {
                Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
                    .invoke(null, key) as? String
            }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        }

        private val VEHICLE_TYPE_PROPERTIES = listOf("persist.sys.vehicle", "persist.sys.vehiclecode")
    }
}
