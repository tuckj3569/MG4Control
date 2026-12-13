package com.mg4.control.ui.widget

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import com.mg4.control.model.BatteryHealthAnalyzer
import com.mg4.control.model.BatteryHealthReport
import com.mg4.control.model.PackSample
import java.util.Locale
import kotlin.math.abs

/**
 * Hardware-accelerated dual-graph Canvas view for WS 12 Adaptive Battery Health Report:
 *  - Top Graph: HV Voltage Sag vs Load (kW) scatter + DCIR regression line.
 *  - Bottom Graph (Adaptive): Cell Balance Delta bar indicator (<20 mV green, 20-40 mV amber,
 *    >40 mV red) if exposed by BMS, automatically swapping to Pack Voltage vs SoC curve when
 *    pack-level only.
 */
class BatteryHealthChartView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    private var report: BatteryHealthReport? = null
    private var samples: List<PackSample> = emptyList()

    private val d = resources.displayMetrics.density
    private val cardBg = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF121822.toInt()
    }
    private val borderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * d
        color = 0xFF2B3648.toInt()
    }
    private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * d
        color = 0x4464748B
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFE2E8F0.toInt()
        textSize = 13f * d
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF94A3B8.toInt()
        textSize = 11f * d
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0xFF00E5FF.toInt()
    }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2.5f * d
        strokeCap = Paint.Cap.ROUND
        color = 0xFFFF9500.toInt()
    }
    private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val curvePath = Path()

    fun setData(report: BatteryHealthReport, samples: List<PackSample>) {
        this.report = report
        this.samples = samples
        invalidate()
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = resolveSize((780 * d).toInt(), widthMeasureSpec)
        val h = resolveSize((320 * d).toInt(), heightMeasureSpec)
        setMeasuredDimension(w, h)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        val pad = 8f * d
        val gap = 10f * d
        val boxH = ((h - pad * 2f - gap) / 2f).coerceAtLeast(40f)

        rect.set(pad, pad, w - pad, pad + boxH)
        drawVoltageSagGraph(canvas, rect)

        rect.set(pad, pad + boxH + gap, w - pad, h - pad)
        drawAdaptiveBottomGraph(canvas, rect)
    }

    private fun drawVoltageSagGraph(canvas: Canvas, bounds: RectF) {
        canvas.drawRoundRect(bounds, 12f * d, 12f * d, cardBg)
        canvas.drawRoundRect(bounds, 12f * d, 12f * d, borderPaint)

        val rep = report
        val dcirBadge = rep?.estimatedResistanceMohm?.let {
            String.format(Locale.US, "DCIR %.0f mΩ · Sag@100A %.1f V", it, rep.voltageSagAt100A ?: 0f)
        } ?: "Drive / charge to build load curve"
        canvas.drawText("HV Voltage Sag vs Load (kW)", bounds.left + 14f * d, bounds.top + 20f * d, titlePaint)
        canvas.drawText(dcirBadge, bounds.left + 14f * d, bounds.top + 36f * d, subPaint)

        val gx0 = bounds.left + 16f * d
        val gy0 = bounds.top + 46f * d
        val gx1 = bounds.right - 16f * d
        val gy1 = bounds.bottom - 14f * d
        if (gx1 <= gx0 || gy1 <= gy0) return

        for (i in 0..2) {
            val y = gy0 + (gy1 - gy0) * (i / 2f)
            canvas.drawLine(gx0, y, gx1, y, gridPaint)
        }

        val valid = samples.filter { it.voltageV in 200f..500f && it.currentA.isFinite() }
        if (valid.isEmpty()) {
            canvas.drawText("No HV samples yet", gx0 + 8f * d, (gy0 + gy1) / 2f, subPaint)
            return
        }

        val kws = valid.map { abs(it.voltageV * it.currentA) / 1000f }
        val minKw = (kws.minOrNull() ?: 0f).coerceAtMost(0f)
        val maxKw = (kws.maxOrNull() ?: 50f).coerceAtLeast(minKw + 10f)
        val minV = (valid.minOf { it.voltageV } - 2f)
        val maxV = (valid.maxOf { it.voltageV } + 2f).coerceAtLeast(minV + 4f)

        var firstX = 0f; var firstY = 0f
        var lastX = 0f; var lastY = 0f
        val sorted = valid.sortedBy { abs(it.voltageV * it.currentA) }
        sorted.forEachIndexed { idx, s ->
            val kw = abs(s.voltageV * s.currentA) / 1000f
            val x = gx0 + ((kw - minKw) / (maxKw - minKw)) * (gx1 - gx0)
            val y = gy1 - ((s.voltageV - minV) / (maxV - minV)) * (gy1 - gy0)
            canvas.drawCircle(x, y, 3.8f * d, dotPaint)
            if (idx == 0) { firstX = x; firstY = y }
            if (idx == sorted.lastIndex) { lastX = x; lastY = y }
        }
        if (sorted.size >= 2) {
            canvas.drawLine(firstX, firstY, lastX, lastY, linePaint)
        }
    }

    private fun drawAdaptiveBottomGraph(canvas: Canvas, bounds: RectF) {
        canvas.drawRoundRect(bounds, 12f * d, 12f * d, cardBg)
        canvas.drawRoundRect(bounds, 12f * d, 12f * d, borderPaint)

        val rep = report
        val deltaMv = rep?.cellBalanceDeltaMv
        val gx0 = bounds.left + 16f * d
        val gy0 = bounds.top + 46f * d
        val gx1 = bounds.right - 16f * d
        val gy1 = bounds.bottom - 14f * d
        if (gx1 <= gx0 || gy1 <= gy0) return

        if (deltaMv != null && deltaMv.isFinite()) {
            val band = BatteryHealthAnalyzer.cellHealthBand(deltaMv)
            val col = when (band) {
                BatteryHealthAnalyzer.CellHealthBand.HEALTHY -> 0xFF00E676.toInt()
                BatteryHealthAnalyzer.CellHealthBand.BALANCE_RECOMMENDED -> 0xFFFFB300.toInt()
                BatteryHealthAnalyzer.CellHealthBand.WEAK_CELL_WARNING -> 0xFFFF3B30.toInt()
            }
            canvas.drawText("Cell Balance Delta (mV)", bounds.left + 14f * d, bounds.top + 20f * d, titlePaint)
            canvas.drawText(
                String.format(Locale.US, "ΔCell %.1f mV · %s", deltaMv, band.name.replace('_', ' ')),
                bounds.left + 14f * d,
                bounds.top + 36f * d,
                subPaint,
            )
            barPaint.color = 0x3364748B
            val barH = (gy1 - gy0).coerceAtMost(26f * d)
            val barTop = gy0 + ((gy1 - gy0) - barH) / 2f
            canvas.drawRoundRect(gx0, barTop, gx1, barTop + barH, 8f * d, 8f * d, barPaint)
            val frac = (deltaMv / 60f).coerceIn(0.05f, 1f)
            barPaint.color = col
            canvas.drawRoundRect(gx0, barTop, gx0 + (gx1 - gx0) * frac, barTop + barH, 8f * d, 8f * d, barPaint)
        } else {
            canvas.drawText("Adaptive Pack Voltage vs SoC Trend", bounds.left + 14f * d, bounds.top + 20f * d, titlePaint)
            canvas.drawText(rep?.cellBalanceSource ?: "Pack-level VHAL fallback", bounds.left + 14f * d, bounds.top + 36f * d, subPaint)
            for (i in 0..2) {
                val y = gy0 + (gy1 - gy0) * (i / 2f)
                canvas.drawLine(gx0, y, gx1, y, gridPaint)
            }
            val pts = samples.filter { it.socPercent != null && it.voltageV in 200f..500f }.sortedBy { it.socPercent }
            if (pts.isEmpty()) {
                canvas.drawText("Awaiting SoC + HV pack samples", gx0 + 8f * d, (gy0 + gy1) / 2f, subPaint)
                return
            }
            val minV = pts.minOf { it.voltageV } - 2f
            val maxV = (pts.maxOf { it.voltageV } + 2f).coerceAtLeast(minV + 4f)
            curvePath.reset()
            pts.forEachIndexed { idx, s ->
                val soc = (s.socPercent ?: 0f).coerceIn(0f, 100f)
                val x = gx0 + (soc / 100f) * (gx1 - gx0)
                val y = gy1 - ((s.voltageV - minV) / (maxV - minV)) * (gy1 - gy0)
                if (idx == 0) curvePath.moveTo(x, y) else curvePath.lineTo(x, y)
                canvas.drawCircle(x, y, 3.2f * d, dotPaint)
            }
            linePaint.color = 0xFF00E676.toInt()
            if (pts.size >= 2) canvas.drawPath(curvePath, linePaint)
            linePaint.color = 0xFFFF9500.toInt()
        }
    }
}
