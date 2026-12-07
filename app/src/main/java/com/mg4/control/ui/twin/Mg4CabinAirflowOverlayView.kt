package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.View

/**
 * Hardware-accelerated static Canvas overlay drawn on top of `mg4_cabin_rhd_dark` in the Cabin lens.
 * Shows crisp directional HVAC airflow vectors (windshield, face, feet) colored cool cyan (<= 22 C)
 * or warm amber (>= 23 C), plus an amber heated steering wheel rim indicator when active.
 *
 * Zero looping animations — repaints only when HVAC state changes.
 * Mirrors horizontally automatically for LHD vehicles (`isRhd = false`).
 */
class Mg4CabinAirflowOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var climateOn: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var tempC: Int = 21
        set(value) { if (field != value) { field = value; invalidate() } }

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

    private val density = resources.displayMetrics.density

    private val flowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 3.5f * density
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

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        canvas.save()
        if (!isRhd) {
            canvas.scale(-1f, 1f, w * 0.5f, h * 0.5f)
        }

        if (steeringHeatOn) {
            // Steering wheel sits right-of-center on panoramic RHD dashboard render.
            val cx = w * 0.705f
            val cy = h * 0.56f
            val rx = w * 0.102f
            val ry = h * 0.175f
            canvas.drawOval(cx - rx, cy - ry, cx + rx, cy + ry, wheelHeatPaint)
        }

        if (climateOn) {
            val tint = if (tempC >= 23) 0xD9FFB300.toInt() else 0xD900E5FF.toInt()
            flowPaint.color = tint
            arrowPaint.color = tint

            if (windshieldOn) {
                drawCurvedArrow(canvas, w * 0.34f, h * 0.44f, w * 0.31f, h * 0.33f, w * 0.35f, h * 0.24f)
                drawCurvedArrow(canvas, w * 0.50f, h * 0.43f, w * 0.50f, h * 0.32f, w * 0.50f, h * 0.23f)
                drawCurvedArrow(canvas, w * 0.66f, h * 0.44f, w * 0.69f, h * 0.33f, w * 0.65f, h * 0.24f)
            }

            if (faceOn) {
                drawCurvedArrow(canvas, w * 0.28f, h * 0.54f, w * 0.25f, h * 0.50f, w * 0.20f, h * 0.53f)
                drawCurvedArrow(canvas, w * 0.47f, h * 0.53f, w * 0.49f, h * 0.49f, w * 0.53f, h * 0.53f)
                drawCurvedArrow(canvas, w * 0.72f, h * 0.54f, w * 0.76f, h * 0.50f, w * 0.81f, h * 0.53f)
            }

            if (feetOn) {
                drawCurvedArrow(canvas, w * 0.35f, h * 0.68f, w * 0.33f, h * 0.75f, w * 0.29f, h * 0.82f)
                drawCurvedArrow(canvas, w * 0.65f, h * 0.68f, w * 0.67f, h * 0.75f, w * 0.71f, h * 0.82f)
            }
        }

        canvas.restore()
    }

    private fun drawCurvedArrow(
        canvas: Canvas,
        x0: Float, y0: Float,
        cx: Float, cy: Float,
        x1: Float, y1: Float,
    ) {
        path.reset()
        path.moveTo(x0, y0)
        path.quadTo(cx, cy, x1, y1)
        canvas.drawPath(path, flowPaint)

        // Arrowhead aligned with tangent (cx, cy) -> (x1, y1)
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
}
