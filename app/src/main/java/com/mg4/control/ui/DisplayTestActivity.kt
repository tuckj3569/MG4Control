package com.mg4.control.ui

import android.app.Activity
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.view.Choreographer
import android.view.View
import android.view.WindowManager

/**
 * Minimal full-screen 1920x720 display & refresh-rate test activity.
 * Measures real Choreographer FPS, frame-time jitter, and renders a smooth
 * vsync sweep bar so head-unit panel refresh rate is immediately visible.
 */
class DisplayTestActivity : Activity() {

    private lateinit var testView: DisplayTestView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        testView = DisplayTestView(this)
        setContentView(testView)
    }

    override fun onResume() {
        super.onResume()
        testView.start()
    }

    override fun onPause() {
        testView.stop()
        super.onPause()
    }

    private class DisplayTestView(context: Context) : View(context), Choreographer.FrameCallback {

        private val bgPaint = Paint().apply { color = 0xFF0B0E14.toInt() }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFFFF6D1F.toInt() }
        private val gridPaint = Paint().apply {
            color = 0x22FFFFFF
            strokeWidth = 2f
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textSize = 44f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }
        private val infoPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFFCBD5E1.toInt()
            textSize = 30f
            typeface = Typeface.MONOSPACE
        }
        private val fpsPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xFF22C55E.toInt()
            textSize = 64f
            typeface = Typeface.create(Typeface.MONOSPACE, Typeface.BOLD)
        }

        private var running = false
        private var lastFrameNanos = 0L
        private var frameCount = 0
        private var windowStartNanos = 0L
        private var measuredFps = 0f
        private var lastFrameMs = 0f
        private var maxFrameMs = 0f
        private var sweepX = 0f

        fun start() {
            if (running) return
            running = true
            lastFrameNanos = 0L
            windowStartNanos = 0L
            frameCount = 0
            Choreographer.getInstance().postFrameCallback(this)
        }

        fun stop() {
            running = false
            Choreographer.getInstance().removeFrameCallback(this)
        }

        override fun doFrame(frameTimeNanos: Long) {
            if (!running) return
            if (lastFrameNanos > 0L) {
                val dtNanos = frameTimeNanos - lastFrameNanos
                lastFrameMs = dtNanos / 1_000_000f
                if (lastFrameMs > maxFrameMs) maxFrameMs = lastFrameMs
                val dtSec = (dtNanos / 1_000_000_000f).coerceIn(0.001f, 0.1f)
                val w = width.toFloat().coerceAtLeast(1f)
                sweepX = (sweepX + w * 0.65f * dtSec) % w
            }
            lastFrameNanos = frameTimeNanos

            if (windowStartNanos == 0L) {
                windowStartNanos = frameTimeNanos
            }
            frameCount++
            val elapsedNanos = frameTimeNanos - windowStartNanos
            if (elapsedNanos >= 500_000_000L) {
                measuredFps = frameCount * 1_000_000_000f / elapsedNanos
                frameCount = 0
                windowStartNanos = frameTimeNanos
                maxFrameMs = lastFrameMs
            }

            invalidate()
            Choreographer.getInstance().postFrameCallback(this)
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            canvas.drawRect(0f, 0f, w, h, bgPaint)

            // Center crosshairs
            canvas.drawLine(w * 0.5f, 0f, w * 0.5f, h, gridPaint)
            canvas.drawLine(0f, h * 0.5f, w, h * 0.5f, gridPaint)

            // Smooth vsync sweep bar
            canvas.drawRect(sweepX, 0f, sweepX + 18f, h, barPaint)

            val dm = DisplayMetrics()
            @Suppress("DEPRECATION")
            val disp = (context.getSystemService(Context.WINDOW_SERVICE) as WindowManager).defaultDisplay
            @Suppress("DEPRECATION")
            disp.getRealMetrics(dm)
            val reportedHz = disp.refreshRate
            val modeStr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                val m = disp.mode
                "${m.physicalWidth}x${m.physicalHeight} @ ${"%.1f".format(m.refreshRate)} Hz"
            } else {
                "${dm.widthPixels}x${dm.heightPixels} @ ${"%.1f".format(reportedHz)} Hz"
            }

            canvas.drawText("MG4 1920x720 DISPLAY & REFRESH TEST", 48f, 84f, titlePaint)
            canvas.drawText(String.format("%.1f FPS", measuredFps), 48f, 175f, fpsPaint)
            canvas.drawText("View: ${width}x${height}   Real: ${dm.widthPixels}x${dm.heightPixels}   Density: ${dm.density}", 48f, 240f, infoPaint)
            canvas.drawText("Display Mode: $modeStr", 48f, 290f, infoPaint)
            canvas.drawText(String.format("Frame: %.2f ms   Peak (0.5s): %.2f ms", lastFrameMs, maxFrameMs), 48f, 340f, infoPaint)
        }
    }
}
