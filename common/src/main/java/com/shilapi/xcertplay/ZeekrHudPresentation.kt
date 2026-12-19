/*
 * DiPlay — Zeekr adaptation. GPLv3 (see LICENSE).
 *
 * Minimal Presentation that shows a CarPlay HUD video stream on the Zeekr
 * windshield HUD display. It owns a SurfaceView and hands its Surface to the
 * caller (which registers it with the media sink for the HUD screen stream).
 * Unlike ClusterMapPresentation this carries no BYD/DiLink layout logic — the
 * HUD panel renders the stream 1:1. The rest of the panel stays black, which the
 * projector does not light up; ZeePlay draws nothing of its own on the HUD.
 * A black cover over the stream hides it while nothing is to be shown (no route), and briefly after the
 * content changes so the last frame of the other stream is not seen in the new window.
 * In a stock window the stream's edges fade to black over about the width the stock masks fade over
 * (12–25 px on the 753 px stock band), drawn here, so the window looks like the stock one.
 */
package com.shilapi.xcertplay

import android.app.Presentation
import android.content.Context
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.Display
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.FrameLayout
import com.shilapi.xcertplay.hud.zeekr.ZeekrHudPreset

internal class ZeekrHudPresentation(
    context: Context,
    display: Display,
    /**
     * Roads only, like the stock HUD map: the stream goes through a TextureView whose layer paint drops the
     * dark map background to black (unlit on the projector) and keeps roads, labels and the route.
     */
    private val roadsOnly: Boolean = false,
    private val onSurface: (Surface?) -> Unit,
) : Presentation(context, display) {
    /**
     * Where the CarPlay stream sits on the HUD panel. With [window] (a stock preset window, in the preset's
     * own [windowSpaceWidth] x [windowSpaceHeight] pixels) the stream fills that window, keeping its aspect
     * and centred; otherwise it is placed by the manual size and centre percentages.
     */
    data class Layout(
        val streamWidth: Int,
        val streamHeight: Int,
        val sizePercent: Int,
        val xPercent: Int,
        val yPercent: Int,
        val window: ZeekrHudPreset.Rect? = null,
        val windowSpaceWidth: Int = 0,
        val windowSpaceHeight: Int = 0,
    )

    private var root: FrameLayout? = null
    private var view: android.view.View? = null
    private var cover: android.view.View? = null
    private val edges = ArrayList<android.view.View>(4)
    private var covered = true
    private val uncover = Runnable { cover?.visibility = android.view.View.GONE }

    /** Main thread. Hide the stream (black, unlit on the glass) or show it after a short settle. */
    fun setCovered(on: Boolean) {
        covered = on
        val c = cover ?: return
        c.removeCallbacks(uncover)
        c.visibility = android.view.View.VISIBLE
        if (!on) c.postDelayed(uncover, UNCOVER_DELAY_MS)
    }
    private var layout: Layout? = null
    private var placed: IntArray? = null

    /** Main thread. Re-places the stream; a no-op when nothing changed. */
    fun applyLayout(next: Layout) {
        layout = next
        place()
    }

    private fun place() {
        val frame = root ?: return
        val surface = view ?: return
        val l = layout ?: return
        val pw = frame.width
        val ph = frame.height
        if (pw <= 0 || ph <= 0 || l.streamWidth <= 0 || l.streamHeight <= 0) return
        val next = l.window?.takeIf { l.windowSpaceWidth > 0 && l.windowSpaceHeight > 0 }?.let { stock ->
            val r = stock.scaled(l.windowSpaceWidth, l.windowSpaceHeight, pw, ph)
            val scale = minOf(r.width.toFloat() / l.streamWidth, r.height.toFloat() / l.streamHeight)
            val w = (l.streamWidth * scale).toInt().coerceAtLeast(1)
            val h = (l.streamHeight * scale).toInt().coerceAtLeast(1)
            intArrayOf(r.left + (r.width - w) / 2, r.top + (r.height - h) / 2, w, h)
        } ?: run {
            val fit = minOf(pw.toFloat() / l.streamWidth, ph.toFloat() / l.streamHeight)
            val scale = fit * l.sizePercent.coerceIn(5, 300) / 100f
            val w = (l.streamWidth * scale).toInt().coerceAtLeast(1)
            val h = (l.streamHeight * scale).toInt().coerceAtLeast(1)
            intArrayOf((pw * l.xPercent.coerceIn(0, 100) / 100f - w / 2f).toInt(),
                (ph * l.yPercent.coerceIn(0, 100) / 100f - h / 2f).toInt(), w, h)
        }
        if (placed?.contentEquals(next) == true) return
        placed = next
        placeEdges(if (l.window != null) next else null, pw)
        // A new window means the other stream: keep the old frame out of sight until the new one arrives.
        if (!covered) setCovered(false)
        surface.layoutParams = FrameLayout.LayoutParams(next[2], next[3]).apply {
            gravity = Gravity.TOP or Gravity.START
            leftMargin = next[0]
            topMargin = next[1]
        }
        Log.i(TAG, "HUD layout ${next[2]}x${next[3]} at ${next[0]},${next[1]} on ${pw}x$ph " +
            "(stream ${l.streamWidth}x${l.streamHeight}${if (l.window != null) " stock window" else " size=${l.sizePercent}%"})")
    }

    /** Fade the stream's four edges to black inside [rect] (left, top, w, h); hidden without a rect. */
    private fun placeEdges(rect: IntArray?, panelWidth: Int) {
        if (edges.isEmpty()) return
        if (rect == null) { edges.forEach { it.visibility = android.view.View.GONE }; return }
        val fade = (panelWidth * EDGE_FADE_FRACTION).toInt().coerceIn(2, minOf(rect[2], rect[3]) / 4)
        val (x, y, w, h) = rect.toList()
        val boxes = listOf(
            intArrayOf(x, y, fade, h), intArrayOf(x + w - fade, y, fade, h),
            intArrayOf(x, y, w, fade), intArrayOf(x, y + h - fade, w, fade))
        edges.forEachIndexed { i, v ->
            val b = boxes[i]
            v.layoutParams = FrameLayout.LayoutParams(b[2], b[3]).apply {
                gravity = Gravity.TOP or Gravity.START
                leftMargin = b[0]
                topMargin = b[1]
            }
            v.visibility = android.view.View.VISIBLE
        }
    }

    private var textureSurface: Surface? = null

    /**
     * A TextureView drawn through a "levels" colour matrix: every channel below [ROADS_ONLY_BLACK] of 255
     * becomes 0 and the rest is stretched back to full range. CarPlay's dark map background (land, water,
     * parks) is below it and goes black, which the projector does not light; roads, labels and the route
     * line are brighter and stay. The decoder renders into the SurfaceTexture as into a SurfaceView.
     */
    private var roadsTexture: android.view.TextureView? = null
    private var roadsPaint: android.graphics.Paint? = null
    private var roadsFilterOn = true
    private var invertPaint: android.graphics.Paint? = null
    private var filterMode = FILTER_ROADS

    /**
     * The roads-only filter suits the dark map only: on a light (daytime) map it would leave the bright land
     * lit. Off draws the HUD texture as it is. No-op without roads only.
     */
    fun setRoadsFilter(on: Boolean) = setMapFilter(if (on) FILTER_ROADS else FILTER_NONE)

    /**
     * What the HUD texture is drawn through: [FILTER_ROADS] for a dark map, [FILTER_INVERT] for a light map that
     * should still look dark (the iPhone applies one appearance to every screen, so the HUD cannot be dark on its
     * own while the main screen is light), [FILTER_NONE] as it is. No-op without roads only.
     */
    fun setMapFilter(mode: Int) {
        val tv = roadsTexture ?: return
        if (mode == filterMode) return
        filterMode = mode
        roadsFilterOn = mode == FILTER_ROADS
        tv.setLayerPaint(when (mode) { FILTER_ROADS -> roadsPaint; FILTER_INVERT -> invertPaint; else -> null })
        Log.i(TAG, "HUD map filter $mode")
    }

    private fun roadsOnlyView(): android.view.View {
        val tv = android.view.TextureView(context)
        roadsTexture = tv
        // Levels: below ROADS_ONLY_BLACK goes black, the rest is stretched (times ROADS_ONLY_GAIN) toward white.
        val k = 255f / (255f - ROADS_ONLY_BLACK) * ROADS_ONLY_GAIN
        val off = -ROADS_ONLY_BLACK * k
        val matrix = android.graphics.ColorMatrix(floatArrayOf(
            k, 0f, 0f, 0f, off,
            0f, k, 0f, 0f, off,
            0f, 0f, k, 0f, off,
            0f, 0f, 0f, 1f, 0f,
        ))
        // Then stronger colour, so the route and the car arrow stand out from the grey roads on the projector.
        matrix.postConcat(android.graphics.ColorMatrix().apply { setSaturation(ROADS_ONLY_SATURATION) })
        invertPaint = android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(lightToDarkMatrix()) }
        roadsPaint = android.graphics.Paint().apply { colorFilter = android.graphics.ColorMatrixColorFilter(matrix) }
        tv.setLayerPaint(if (roadsFilterOn) roadsPaint else null)
        tv.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {
                Log.i(TAG, "HUD texture created (roads only)")
                textureSurface = Surface(texture).also(onSurface)
            }
            override fun onSurfaceTextureSizeChanged(texture: android.graphics.SurfaceTexture, width: Int, height: Int) {
                Log.i(TAG, "HUD texture ${width}x$height")
            }
            override fun onSurfaceTextureDestroyed(texture: android.graphics.SurfaceTexture): Boolean {
                Log.i(TAG, "HUD texture destroyed")
                onSurface(null)
                textureSurface?.release()
                textureSurface = null
                return true
            }
            override fun onSurfaceTextureUpdated(texture: android.graphics.SurfaceTexture) = Unit
        }
        return tv
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val surfaceView: android.view.View = if (roadsOnly) roadsOnlyView() else SurfaceView(context).also { sv ->
            sv.holder.addCallback(object : SurfaceHolder.Callback {
                override fun surfaceCreated(holder: SurfaceHolder) {
                    Log.i(TAG, "HUD surface created")
                    onSurface(holder.surface)
                }
                override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                    Log.i(TAG, "HUD surface ${width}x$height")
                }
                override fun surfaceDestroyed(holder: SurfaceHolder) {
                    Log.i(TAG, "HUD surface destroyed")
                    onSurface(null)
                }
            })
        }
        val frame = FrameLayout(context).apply { setBackgroundColor(Color.BLACK) }
        frame.addView(surfaceView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        // Edge fades (left, right, top, bottom), black at the border to clear inwards.
        val orientations = listOf(
            android.graphics.drawable.GradientDrawable.Orientation.LEFT_RIGHT,
            android.graphics.drawable.GradientDrawable.Orientation.RIGHT_LEFT,
            android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP)
        for (o in orientations) {
            val v = android.view.View(context).apply {
                background = android.graphics.drawable.GradientDrawable(o, intArrayOf(Color.BLACK, Color.TRANSPARENT))
                visibility = android.view.View.GONE
            }
            frame.addView(v, FrameLayout.LayoutParams(1, 1))
            edges += v
        }
        // Views drawn after the SurfaceView cover its hole in the window.
        val blank = android.view.View(context).apply {
            setBackgroundColor(Color.BLACK)
            visibility = if (covered) android.view.View.VISIBLE else android.view.View.GONE
        }
        frame.addView(blank, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        cover = blank
        frame.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place() }
        root = frame
        view = surfaceView
        setContentView(frame)
        window?.decorView?.setBackgroundColor(Color.BLACK)
    }

    companion object {
        const val TAG = "Zeekr-HUD"
        private const val UNCOVER_DELAY_MS = 400L
        /** Levels black point for the roads-only HUD map, of 255 (CarPlay's dark land/water sit below it). */
        // 18.12: at 60 a faint haze of the dark map's land still showed; 72 drops it, roads stay.
        const val FILTER_NONE = 0
        const val FILTER_ROADS = 1
        const val FILTER_INVERT = 2

        /**
         * A light map made dark ("smart invert"): brightness inverted, hue kept (negative, then a 180-degree hue
         * turn about the luminance axis), so the near-white background goes black, the blue route stays blue and
         * the grey road edges and dark labels turn light; then a low black point and stronger colour.
         */
        fun lightToDarkMatrix(): android.graphics.ColorMatrix {
            val m = android.graphics.ColorMatrix(floatArrayOf(
                -1f, 0f, 0f, 0f, 255f,
                0f, -1f, 0f, 0f, 255f,
                0f, 0f, -1f, 0f, 255f,
                0f, 0f, 0f, 1f, 0f,
            ))
            val r = 0.213f; val g = 0.715f; val b = 0.072f
            m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                2 * r - 1, 2 * g, 2 * b, 0f, 0f,
                2 * r, 2 * g - 1, 2 * b, 0f, 0f,
                2 * r, 2 * g, 2 * b - 1, 0f, 0f,
                0f, 0f, 0f, 1f, 0f,
            )))
            val k = 255f / (255f - INVERT_BLACK)
            m.postConcat(android.graphics.ColorMatrix(floatArrayOf(
                k, 0f, 0f, 0f, -INVERT_BLACK * k,
                0f, k, 0f, 0f, -INVERT_BLACK * k,
                0f, 0f, k, 0f, -INVERT_BLACK * k,
                0f, 0f, 0f, 1f, 0f,
            )))
            m.postConcat(android.graphics.ColorMatrix().apply { setSaturation(ROADS_ONLY_SATURATION) })
            return m
        }
        // The inverted light map's background lands near 0-25; its road edges and labels well above.
        private const val INVERT_BLACK = 35f
        private const val ROADS_ONLY_BLACK = 72f
        private const val ROADS_ONLY_GAIN = 1.15f
        private const val ROADS_ONLY_SATURATION = 1.6f
        /** Edge fade width as a share of the HUD panel width: 16 px on the 1024 px panel. */
        private const val EDGE_FADE_FRACTION = 16f / 1024f
    }
}
