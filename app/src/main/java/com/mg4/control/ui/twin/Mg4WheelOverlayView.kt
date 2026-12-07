package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.View
import com.mg4.control.R

/**
 * Hardware-accelerated static Canvas overlay drawn over the MG4 steering wheel (`FIT_CENTER`).
 * Display-only callout view: draws boxes around the 3 inner buttons on each spoke
 * (Left: Voice, Lane Assist, Left ★; Right: Phone, Instrument Cluster, Right ★) with
 * straight leader lines pointing outward in opposite directions to each flank's live mapping.
 */
class Mg4WheelOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    data class SldEntry(
        val badge: String,
        val label: String,
        val assigned: Boolean,
    )

    data class KeyMappingRow(
        val keyCode: Int,
        val badge: String,
        val summary: String,
        val sSet: Boolean,
        val lSet: Boolean,
        val dSet: Boolean,
    )

    var leftStarLines: List<String> = listOf("S: —", "L: —", "D: —")
        set(value) { if (field != value) { field = value; invalidate() } }

    var rightStarLines: List<String> = listOf("S: —", "L: —", "D: —")
        set(value) { if (field != value) { field = value; invalidate() } }

    var rightJoyRows: List<KeyMappingRow> = emptyList()
        set(value) { if (field != value) { field = value; invalidate() } }

    var onLeftClusterTapped: (() -> Unit)? = null
    var onRightClusterTapped: (() -> Unit)? = null
    var onKeyTapped: ((Int) -> Unit)? = null

    private val density = resources.displayMetrics.density

    private val accentColor get() = context.getColor(R.color.dash_accent)
    private val accentDimColor get() = context.getColor(R.color.dash_accent_dim)
    private val cardColor get() = context.getColor(R.color.dash_card)
    private val sectionColor get() = context.getColor(R.color.dash_section)
    private val borderColor get() = context.getColor(R.color.dash_border)
    private val primaryColor get() = context.getColor(R.color.text_primary)
    private val secondaryColor get() = context.getColor(R.color.text_secondary)
    private val ecoColor get() = context.getColor(R.color.dash_eco)
    private val ecoDimColor get() = context.getColor(R.color.dash_eco_dim)

    private val spokeBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.6f * density
        pathEffect = DashPathEffect(floatArrayOf(6f * density, 5f * density), 0f)
    }
    private val btnBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 2f * density
    }
    private val btnFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val leaderPath = Path()
    private val cardBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rowBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val cardBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.4f * density
    }
    private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 13.5f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 12.5f * density
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10.5f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
    }
    private val mutedPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11.5f * density
    }

    private val leftHits = mutableListOf<RectF>()
    private val rightHits = mutableListOf<RectF>()
    private val keyHits = mutableListOf<Pair<RectF, Int>>()

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return

        leftHits.clear()
        rightHits.clear()
        keyHits.clear()

        spokeBoxPaint.color = (accentColor and 0x00FFFFFF) or 0x70000000
        cardBgPaint.color = (cardColor and 0x00FFFFFF) or 0xEB000000.toInt()
        rowBgPaint.color = sectionColor
        cardBorderPaint.color = borderColor
        titlePaint.color = accentColor
        bodyPaint.color = primaryColor
        mutedPaint.color = secondaryColor

        // Fit 16:9 steering wheel photo (FIT_CENTER)
        val aspect = 16f / 9f
        val imgW: Float
        val imgH: Float
        if (w / h > aspect) {
            imgH = h
            imgW = h * aspect
        } else {
            imgW = w
            imgH = w / aspect
        }
        val imgX0 = (w - imgW) * 0.5f
        val imgY0 = (h - imgH) * 0.5f
        fun wx(px: Float) = imgX0 + imgW * (px / 1600f)
        fun wy(py: Float) = imgY0 + imgH * (py / 900f)

        val flankW = (w * 0.245f).coerceIn(220f * density, 330f * density)
        val sidePad = (w * 0.02f).coerceAtLeast(14f * density)
        val topStart = 132f * density
        val gap = 12f * density
        val px = 12f * density

        // ── LEFT FLANK: Voice, Lane Assist, Left ★ (17) ───────────────────────
        val voiceCard = RectF(sidePad, topStart, sidePad + flankW, topStart + 76f * density)
        drawOemCard(canvas, voiceCard, context.getString(R.string.spatial_wheel_lbl_voice), context.getString(R.string.spatial_wheel_oem_voice_short))

        val laneCard = RectF(sidePad, voiceCard.bottom + gap, sidePad + flankW, voiceCard.bottom + gap + 76f * density)
        drawOemCard(canvas, laneCard, context.getString(R.string.spatial_wheel_lbl_lane), context.getString(R.string.spatial_wheel_oem_lane_short))

        val leftStarRect = RectF(sidePad, laneCard.bottom + gap, sidePad + flankW, (laneCard.bottom + gap + 132f * density).coerceAtMost(h - 14f * density))
        drawSldCard(canvas, leftStarRect, context.getString(R.string.spatial_wheel_left_star), leftStarLines)

        // ── RIGHT FLANK: Phone, Instrument Cluster (297–301), Right ★ (286) ───
        val rx0 = w - sidePad - flankW
        val phoneCard = RectF(rx0, topStart, rx0 + flankW, topStart + 76f * density)
        drawOemCard(canvas, phoneCard, context.getString(R.string.spatial_wheel_lbl_phone), context.getString(R.string.spatial_wheel_oem_phone_short))

        val rows = rightJoyRows
        val rowH = 26f * density
        val rowGap = 3f * density
        val joyH = (34f * density) + (rows.size * (rowH + rowGap)) + 8f * density
        val joyRect = RectF(rx0, phoneCard.bottom + gap, rx0 + flankW, phoneCard.bottom + gap + joyH)
        canvas.drawRoundRect(joyRect, 16f * density, 16f * density, cardBgPaint)
        canvas.drawRoundRect(joyRect, 16f * density, 16f * density, cardBorderPaint)
        val tagTxt = "297–301"
        val tagW = mutedPaint.measureText(tagTxt) + 8f * density
        canvas.drawText(ellipsize(context.getString(R.string.spatial_wheel_lbl_cluster), titlePaint, joyRect.width() - px * 2 - tagW), joyRect.left + px, joyRect.top + 22f * density, titlePaint)
        canvas.drawText(tagTxt, joyRect.right - px - mutedPaint.measureText(tagTxt), joyRect.top + 22f * density, mutedPaint)

        var cy = joyRect.top + 32f * density
        rows.forEach { row ->
            if (cy + rowH > joyRect.bottom - 4f * density) return@forEach
            val rRect = RectF(joyRect.left + 8f * density, cy, joyRect.right - 8f * density, cy + rowH)
            canvas.drawRoundRect(rRect, 8f * density, 8f * density, rowBgPaint)

            val symRect = RectF(rRect.left + 4f * density, rRect.top + 3f * density, rRect.left + 28f * density, rRect.bottom - 3f * density)
            badgeBgPaint.color = accentDimColor
            canvas.drawRoundRect(symRect, 5.5f * density, 5.5f * density, badgeBgPaint)
            badgeTextPaint.color = accentColor
            canvas.drawText(row.badge, symRect.centerX(), symRect.centerY() + 3.6f * density, badgeTextPaint)

            val chipSz = 15f * density
            val chipGap = 3f * density
            val chipsW = chipSz * 3 + chipGap * 2
            var cx = rRect.right - 6f * density - chipsW
            listOf("S" to row.sSet, "L" to row.lSet, "D" to row.dSet).forEach { (ch, isOn) ->
                val cRect = RectF(cx, rRect.centerY() - chipSz * 0.5f, cx + chipSz, rRect.centerY() + chipSz * 0.5f)
                badgeBgPaint.color = if (isOn) ecoDimColor else cardColor
                canvas.drawRoundRect(cRect, 4f * density, 4f * density, badgeBgPaint)
                badgeTextPaint.color = if (isOn) ecoColor else secondaryColor
                badgeTextPaint.alpha = if (isOn) 255 else 110
                canvas.drawText(ch, cRect.centerX(), cRect.centerY() + 3.4f * density, badgeTextPaint)
                badgeTextPaint.alpha = 255
                cx += chipSz + chipGap
            }

            val actPaint = if (row.sSet || row.lSet || row.dSet) bodyPaint else mutedPaint
            val textX = symRect.right + 8f * density
            val maxActW = (rRect.right - 10f * density - chipsW) - textX
            canvas.drawText(ellipsize(row.summary, actPaint, maxActW), textX, rRect.centerY() + 4f * density, actPaint)
            cy += rowH + rowGap
        }

        val rightStarRect = RectF(rx0, joyRect.bottom + gap, rx0 + flankW, (joyRect.bottom + gap + 132f * density).coerceAtMost(h - 14f * density))
        drawSldCard(canvas, rightStarRect, context.getString(R.string.spatial_wheel_right_star), rightStarLines)

        // ── BUTTON BOXES ON WHEEL + STRAIGHT LEADER LINES OUTWARD ─────────────
        val mutedLine = (secondaryColor and 0x00FFFFFF) or 0xCC000000.toInt()
        val accentLine = (accentColor and 0x00FFFFFF) or 0xE6000000.toInt()

        fun drawBoxAndLeader(box: RectF, isLeft: Boolean, targetCard: RectF, elbowX: Float, highlight: Boolean) {
            val col = if (highlight) accentLine else mutedLine
            btnFillPaint.color = (if (highlight) accentColor else secondaryColor) and 0x00FFFFFF or 0x22000000
            btnBoxPaint.color = col
            canvas.drawRoundRect(box, 5f * density, 5f * density, btnFillPaint)
            canvas.drawRoundRect(box, 5f * density, 5f * density, btnBoxPaint)

            val startX = if (isLeft) box.left else box.right
            val startY = box.centerY()
            val endX = if (isLeft) targetCard.right else targetCard.left
            val endY = targetCard.centerY()

            leaderPath.reset()
            leaderPath.moveTo(startX, startY)
            if (kotlin.math.abs(startY - endY) > 6f * density) {
                leaderPath.lineTo(elbowX, endY)
            }
            leaderPath.lineTo(endX, endY)
            linePaint.color = col
            canvas.drawPath(leaderPath, linePaint)
            dotPaint.color = col
            canvas.drawCircle(endX, endY, 3.8f * density, dotPaint)
        }

        val leftElbow = wx(468f)
        val rightElbow = wx(1132f)

        // Left Spoke: Voice, Lane Assist, Left ★
        drawBoxAndLeader(RectF(wx(584f), wy(402f), wx(632f), wy(430f)), isLeft = true, voiceCard, leftElbow, highlight = false)
        drawBoxAndLeader(RectF(wx(584f), wy(434f), wx(632f), wy(464f)), isLeft = true, laneCard, leftElbow, highlight = false)
        drawBoxAndLeader(RectF(wx(584f), wy(468f), wx(632f), wy(496f)), isLeft = true, leftStarRect, leftElbow, highlight = true)

        // Right Spoke: Phone, Instrument Cluster (+ dashed joystick pad), Right ★
        drawBoxAndLeader(RectF(wx(968f), wy(402f), wx(1016f), wy(430f)), isLeft = false, phoneCard, rightElbow, highlight = false)
        canvas.drawRoundRect(RectF(wx(1020f), wy(415f), wx(1108f), wy(495f)), 8f * density, 8f * density, spokeBoxPaint)
        drawBoxAndLeader(RectF(wx(968f), wy(434f), wx(1016f), wy(464f)), isLeft = false, joyRect, rightElbow, highlight = true)
        drawBoxAndLeader(RectF(wx(968f), wy(468f), wx(1016f), wy(496f)), isLeft = false, rightStarRect, rightElbow, highlight = true)
    }

    private fun drawOemCard(canvas: Canvas, rect: RectF, title: String, subtitle: String) {
        canvas.drawRoundRect(rect, 15f * density, 15f * density, cardBgPaint)
        canvas.drawRoundRect(rect, 15f * density, 15f * density, cardBorderPaint)
        val pad = 12f * density
        val oemW = mutedPaint.measureText("OEM") + 8f * density
        canvas.drawText(ellipsize(title, titlePaint, rect.width() - pad * 2 - oemW), rect.left + pad, rect.top + 24f * density, titlePaint)
        canvas.drawText("OEM", rect.right - pad - mutedPaint.measureText("OEM"), rect.top + 24f * density, mutedPaint)
        canvas.drawText(ellipsize(subtitle, mutedPaint, rect.width() - pad * 2), rect.left + pad, rect.top + 50f * density, mutedPaint)
    }

    private fun drawSldCard(canvas: Canvas, rect: RectF, title: String, lines: List<String>) {
        canvas.drawRoundRect(rect, 16f * density, 16f * density, cardBgPaint)
        canvas.drawRoundRect(rect, 16f * density, 16f * density, cardBorderPaint)
        val pad = 12f * density
        val liveTxt = "Live"
        val liveW = mutedPaint.measureText(liveTxt) + 8f * density
        canvas.drawText(ellipsize(title, titlePaint, rect.width() - pad * 2 - liveW), rect.left + pad, rect.top + 24f * density, titlePaint)
        canvas.drawText(liveTxt, rect.right - pad - mutedPaint.measureText(liveTxt), rect.top + 24f * density, mutedPaint)

        var y = rect.top + 36f * density
        val rowH = 26f * density
        val noneTxt = context.getString(R.string.shortcuts_action_none)
        lines.take(3).forEachIndexed { idx, line ->
            val keyBadge = listOf("S", "L", "D").getOrElse(idx) { "S" }
            val actionText = line.substringAfter(": ").trim()
            val assigned = actionText.isNotEmpty() && actionText != "—" && actionText != noneTxt

            val rRect = RectF(rect.left + 8f * density, y, rect.right - 8f * density, y + rowH)
            canvas.drawRoundRect(rRect, 7f * density, 7f * density, rowBgPaint)

            val bRect = RectF(rRect.left + 4f * density, rRect.top + 3f * density, rRect.left + 24f * density, rRect.bottom - 3f * density)
            badgeBgPaint.color = accentDimColor
            canvas.drawRoundRect(bRect, 5.5f * density, 5.5f * density, badgeBgPaint)
            badgeTextPaint.color = accentColor
            canvas.drawText(keyBadge, bRect.centerX(), bRect.centerY() + 3.6f * density, badgeTextPaint)

            val p = if (assigned) bodyPaint else mutedPaint
            val textX = bRect.right + 8f * density
            canvas.drawText(ellipsize(actionText.ifEmpty { noneTxt }, p, rRect.right - 8f * density - textX), textX, rRect.centerY() + 4f * density, p)
            y += rowH + 4f * density
        }
    }

    private fun ellipsize(text: String, paint: Paint, maxWidth: Float): String {
        if (maxWidth <= 0f || paint.measureText(text) <= maxWidth) return text
        var end = text.length
        while (end > 1 && paint.measureText(text.substring(0, end) + "…") > maxWidth) end--
        return text.substring(0, end) + "…"
    }

    override fun onTouchEvent(event: MotionEvent): Boolean = false
}
