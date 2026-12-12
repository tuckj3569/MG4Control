package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.SystemClock
import android.util.AttributeSet
import android.view.View

/**
 * Hardware-accelerated Canvas overlay drawn on top of the cabin studio render in the Cabin lens (WS 5).
 *
 * - 3-stop thermal streamline gradients (heating `#FF3B30→#FF9500`, cooling `#00E5FF→#1E88E5`,
 *   ambient `#CBD5E1→#64748B`) with a baked dark contrast backing stroke (zero live blur).
 * - Flow dash speed scales smoothly with fan level 1–7 (`fanLevel == 0` or `!climateOn` hides flow).
 * - Immediately pauses animation when [pausedForReverse] is true, view is hidden, or detached.
 * - Mirrors horizontally automatically for LHD vehicles (`isRhd = false`).
 */
class Mg4CabinAirflowOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var climateOn: Boolean = false
        set(value) { if (field != value) { field = value; syncAnimation(); invalidate() } }

    var tempC: Int = 21
        set(value) { if (field != value) { field = value; invalidate() } }

    var fanLevel: Int = 3
        set(value) { if (field != value) { field = value; syncAnimation(); invalidate() } }

    var faceOn: Boolean = true
        set(value) { if (field != value) { field = value; invalidate() } }

    var feetOn: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var windshieldOn: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var steeringHeatOn: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var isRhd: Boolean = true
        set(value) { if (field != value) { field = value; invalidate() } }

    var pausedForReverse: Boolean = false
        set(value) { if (field != value) { field = value; syncAnimation(); invalidate() } }

    private val density = resources.displayMetrics.density

    /** Baked dark contrast stroke behind thermal streamlines (no live blur filter). */
    private val contrastBackingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 6.5f * density
        color = 0x7A0B0E14
    }

    private val flowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3.6f * density
    }

    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val wheelHeatPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 4.5f * density
        color = 0xCCFFB300.toInt()
    }

    private val path = Path()
    private val dashIntervals = floatArrayOf(18f * density, 10f * density)
    private var dashPhasePx = 0f
    private var lastTickMs = 0L
    private var animating = false

    private val frameTick = object : Runnable {
        override fun run() {
            if (!shouldAnimate()) {
                animating = false
                return
            }
            val now = SystemClock.uptimeMillis()
            val dtSec = ((now - lastTickMs).coerceIn(16L, 120L)) / 1000f
            lastTickMs = now
            val speedPxPerSec = speedDpPerSec(effectiveFanLevel(fanLevel)) * density
            val period = dashIntervals[0] + dashIntervals[1]
            dashPhasePx = (dashPhasePx - speedPxPerSec * dtSec) % period
            if (dashPhasePx < 0f) dashPhasePx += period
            invalidate()
            postDelayed(this, FRAME_STEP_MS)
        }
    }

    private fun shouldAnimate(): Boolean =
        isAttachedToWindow &&
            visibility == VISIBLE &&
            !pausedForReverse &&
            climateOn &&
            effectiveFanLevel(fanLevel) > 0 &&
            (windshieldOn || faceOn || feetOn)

    private fun syncAnimation() {
        if (shouldAnimate()) {
            if (!animating) {
                animating = true
                lastTickMs = SystemClock.uptimeMillis()
                removeCallbacks(frameTick)
                postDelayed(frameTick, FRAME_STEP_MS)
            }
        } else if (animating) {
            animating = false
            removeCallbacks(frameTick)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimation()
    }

    override fun onDetachedFromWindow() {
        animating = false
        removeCallbacks(frameTick)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimation()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.save()
        if (!isRhd) {
            canvas.scale(-1f, 1f, w * 0.5f, h * 0.5f)
        }

        // Note: Heated steering wheel halo is rendered by Cycles cabin_glow_wheel.webp in Mg4V3StageView;
        // draw subtle overhead rim accent only when needed for high contrast on small displays.
        if (steeringHeatOn) {
            val cx = w * 0.551f
            val cy = h * 0.248f
            val r = h * 0.052f
            canvas.drawCircle(cx, cy, r, wheelHeatPaint)
        }

        val fanEff = effectiveFanLevel(fanLevel)
        if (climateOn && fanEff > 0) {
            val stops = thermalStops(tempC)
            val dash = DashPathEffect(dashIntervals, dashPhasePx)
            flowPaint.pathEffect = dash
            contrastBackingPaint.pathEffect = dash
            arrowPaint.color = stops[0]

            // Top-down orthographic nose-UP MG4 cabin geometry (x = 0.43..0.57, dash y = 0.22, seats y = 0.51)
            if (windshieldOn) {
                drawCurvedArrow(canvas, w * 0.468f, h * 0.20f, w * 0.462f, h * 0.155f, w * 0.470f, h * 0.105f, stops)
                drawCurvedArrow(canvas, w * 0.500f, h * 0.195f, w * 0.500f, h * 0.150f, w * 0.500f, h * 0.100f, stops)
                drawCurvedArrow(canvas, w * 0.532f, h * 0.20f, w * 0.538f, h * 0.155f, w * 0.530f, h * 0.105f, stops)
            }

            if (faceOn) {
                drawCurvedArrow(canvas, w * 0.455f, h * 0.245f, w * 0.448f, h * 0.355f, w * 0.452f, h * 0.465f, stops)
                drawCurvedArrow(canvas, w * 0.500f, h * 0.250f, w * 0.500f, h * 0.365f, w * 0.500f, h * 0.480f, stops)
                drawCurvedArrow(canvas, w * 0.545f, h * 0.245f, w * 0.552f, h * 0.355f, w * 0.548f, h * 0.465f, stops)
            }

            if (feetOn) {
                drawCurvedArrow(canvas, w * 0.458f, h * 0.285f, w * 0.442f, h * 0.420f, w * 0.455f, h * 0.565f, stops)
                drawCurvedArrow(canvas, w * 0.542f, h * 0.285f, w * 0.558f, h * 0.420f, w * 0.545f, h * 0.565f, stops)
            }
        }

        canvas.restore()
    }

    private fun drawCurvedArrow(
        canvas: Canvas,
        x0: Float, y0: Float,
        cx: Float, cy: Float,
        x1: Float, y1: Float,
        stops: IntArray,
    ) {
        path.reset()
        path.moveTo(x0, y0)
        path.quadTo(cx, cy, x1, y1)
        canvas.drawPath(path, contrastBackingPaint)
        flowPaint.shader = LinearGradient(
            x0, y0, x1, y1,
            stops,
            floatArrayOf(0f, 0.5f, 1f),
            Shader.TileMode.CLAMP,
        )
        canvas.drawPath(path, flowPaint)

        val dx = x1 - cx
        val dy = y1 - cy
        val len = kotlin.math.hypot(dx.toDouble(), dy.toDouble()).toFloat().coerceAtLeast(1f)
        val ux = dx / len
        val uy = dy / len
        val head = 9f * density
        val px = -uy * (head * 0.55f)
        val py = ux * (head * 0.55f)

        path.reset()
        path.moveTo(x1 + ux * (head * 0.35f), y1 + uy * (head * 0.35f))
        path.lineTo(x1 - ux * head + px, y1 - uy * head + py)
        path.lineTo(x1 - ux * head - px, y1 - uy * head - py)
        path.close()
        canvas.drawPath(path, arrowPaint)
    }

    companion object {
        /** ~24 fps cap to keep MT2712 GPU/CPU overhead negligible. */
        private const val FRAME_STEP_MS = 42L

        val STOPS_HEATING = intArrayOf(0xFFFF3B30.toInt(), 0xFFFF6B00.toInt(), 0xFFFF9500.toInt())
        val STOPS_COOLING = intArrayOf(0xFF00E5FF.toInt(), 0xFF00B0FF.toInt(), 0xFF1E88E5.toInt())
        val STOPS_AMBIENT = intArrayOf(0xFFCBD5E1.toInt(), 0xFF94A3B8.toInt(), 0xFF64748B.toInt())

        fun thermalStops(tempC: Int): IntArray = when {
            tempC >= 23 -> STOPS_HEATING
            tempC <= 20 -> STOPS_COOLING
            else -> STOPS_AMBIENT
        }

        /** Maps raw SAIC fan level (0 = off, 1..7 = manual, 15 = AUTO -> 3) to 0..7. */
        fun effectiveFanLevel(fanLevel: Int): Int = when {
            fanLevel <= 0 -> 0
            fanLevel == 15 -> 3
            else -> fanLevel.coerceIn(1, 7)
        }

        /** Dash travel speed in dp/s scaled linearly across fan levels 1..7. */
        fun speedDpPerSec(effectiveFan: Int): Float =
            if (effectiveFan <= 0) 0f else 18f + (effectiveFan.coerceIn(1, 7) * 11f)
    }
}
