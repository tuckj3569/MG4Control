package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.PorterDuffXfermode
import android.graphics.Rect
import android.graphics.RectF
import android.os.SystemClock
import android.util.AttributeSet
import android.view.Choreographer
import android.view.View
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.model.Mg4CarColor
import com.mg4.control.model.TyrePressure
import kotlin.math.max

/**
 * Hardware-accelerated 2D Canvas compositor for the MG4Control v3.0 2.5D vehicle stage.
 *
 * Renders all four 2.5D views from [V3AssetPackLoader] in `1920×720` reference space scaled via
 * uniform `CENTER_CROP` projection:
 * - **Driving** (`EXTERIOR` + `DRIVING`): car body + affine-projected 256×256 spinning wheels
 *   with `31↑/27↓ km/h` motion-blur swap + `PorterDuff.Mode.ADD` cropped light glows.
 * - **Cruising Wheel-Zoom** (`EXTERIOR` + `CRUISING_WHEEL`): `~200 ms` 6-frame forward/reverse
 *   micro-dolly bridge (evicted post-transition) + low-angle quarter + 512×512 hero wheel sprite.
 * - **Cabin/HVAC** (`CABIN`): pre-warmed nose-UP overhead cabin mirrored via `scaleX(-1)` for LHD
 *   + 5 cropped thermal glow masks (defrost, zone air, driver/passenger seats, heated wheel).
 * - **Parked / Keeper** (`EXTERIOR` + `PARKED`, or `KEEPER`): static perspective + 6 back-to-front
 *   feathered ajar closure overlays + toggleable HV Battery & 4-wheel TPMS X-Ray overlays.
 */
class Mg4V3StageView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    var lens: TwinLens = TwinLens.EXTERIOR
        set(value) {
            if (field != value) {
                field = value
                cancelDolly(evict = true)
                syncAnimationLoop()
                invalidate()
            }
        }

    var exteriorMode: ExteriorMode = ExteriorMode.PARKED
        private set

    var carColor: Mg4CarColor = Mg4CarColor.DEFAULT
        set(value) {
            if (field != value) {
                field = value
                manifest = V3AssetPackLoader.getManifest(context, value)
                invalidate()
            }
        }

    var lightMode: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var isRhd: Boolean = true
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var speedKmh: Float = 0f
        set(value) {
            val clamped = value.coerceAtLeast(0f)
            if (field != clamped) {
                field = clamped
                val nextBlur = V3DrivingState.resolveWheelBlur(clamped, wheelBlurred)
                if (nextBlur != wheelBlurred) {
                    wheelBlurred = nextBlur
                }
                syncAnimationLoop()
                invalidate()
            }
        }

    var closures: MG4Hardware.ClosureStates = MG4Hardware.ClosureStates()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    var lights: MG4Hardware.LightStates = MG4Hardware.LightStates()
        set(value) {
            if (field != value) {
                field = value
                syncAnimationLoop()
                invalidate()
            }
        }

    var xrayEnabled: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    /** Optional per-wheel TPMS alert status [FL, FR, RL, RR] used to tint X-Ray wheel haloes. */
    var tyreAlerts: List<TyrePressure.Alert> = emptyList()
        set(value) {
            if (field != value) {
                field = value
                invalidate()
            }
        }

    // Cabin thermal glow state
    var cabinClimateOn: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var cabinTempC: Int = 21
        set(value) { if (field != value) { field = value; invalidate() } }
    var cabinFanLevel: Int = 3
        set(value) { if (field != value) { field = value; invalidate() } }
    var cabinDefrostFront: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }
    var cabinDriverSeatHeat: Int = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    var cabinPassengerSeatHeat: Int = 0
        set(value) { if (field != value) { field = value; invalidate() } }
    var cabinSteeringHeat: Boolean = false
        set(value) { if (field != value) { field = value; invalidate() } }

    var pausedForReverse: Boolean = false
        set(value) {
            if (field != value) {
                field = value
                if (value) cancelDolly(evict = true)
                syncAnimationLoop()
                invalidate()
            }
        }

    internal var wheelBlurred: Boolean = false
        private set

    internal var wheelAngleDeg: Float = 0f
        private set

    private var smoothedSpeedKmh: Float = 0f
    private var blurBlend: Float = 0f

    private var manifest: V3AssetPackLoader.V3Manifest? = V3AssetPackLoader.getManifest(context, carColor)

    // Micro-dolly bridge state
    private var dollyActive: Boolean = false
    private var dollyReverse: Boolean = false
    private var dollyStartMs: Long = 0L
    private var dollyDurationMs: Long = V3DrivingState.DOLLY_DURATION_MS

    // Reusable drawing primitives (zero per-frame allocations)
    private val basePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val additivePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
        xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
    }
    private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val xrayPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val stageMatrix = Matrix()
    private val wheelMatrix = Matrix()
    private val projMatrix = Matrix()
    private val projValues = FloatArray(9)
    private val dstRect = RectF()
    private val srcRect = Rect()

    private var stageScale = 1f
    private var stageOffsetX = 0f
    private var stageOffsetY = 0f

    private var frameLoopRunning = false
    private var lastFrameNanos = 0L

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!shouldRunFrameLoop()) {
                frameLoopRunning = false
                return
            }
            val dtSec = if (lastFrameNanos > 0L) {
                ((frameTimeNanos - lastFrameNanos) / 1_000_000_000.0f).coerceIn(0.004f, 0.1f)
            } else {
                0.016f
            }
            lastFrameNanos = frameTimeNanos

            val tireRadius = manifest?.tireRadiusM ?: V3DrivingState.DEFAULT_TIRE_RADIUS_M
            smoothedSpeedKmh = V3DrivingState.smoothSpeedKmh(smoothedSpeedKmh, speedKmh, dtSec)
            val targetBlur = if (wheelBlurred) 1f else 0f
            if (blurBlend != targetBlur) {
                val step = dtSec / 0.18f
                blurBlend = if (blurBlend < targetBlur) {
                    (blurBlend + step).coerceAtMost(1f)
                } else {
                    (blurBlend - step).coerceAtLeast(0f)
                }
            }
            if (lens == TwinLens.EXTERIOR &&
                (exteriorMode == ExteriorMode.DRIVING || exteriorMode == ExteriorMode.CRUISING_WHEEL) &&
                smoothedSpeedKmh > 0.15f
            ) {
                val spinKmh = V3DrivingState.effectiveVisualSpinSpeedKmh(smoothedSpeedKmh)
                wheelAngleDeg = V3DrivingState.advanceWheelAngleDeg(wheelAngleDeg, spinKmh, dtSec, tireRadius)
            }

            if (dollyActive) {
                val elapsed = SystemClock.uptimeMillis() - dollyStartMs
                val m = manifest
                val frameCount = m?.cruising?.dolly?.frames(lightMode)?.size ?: V3DrivingState.DOLLY_FRAME_COUNT
                val idx = V3DrivingState.dollyFrameIndex(elapsed, dollyDurationMs, frameCount, dollyReverse)
                if (idx == null) {
                    finishDolly()
                }
            }

            invalidate()
            if (shouldRunFrameLoop()) {
                Choreographer.getInstance().postFrameCallback(this)
            } else {
                frameLoopRunning = false
            }
        }
    }

    /**
     * Switches [exteriorMode], running the 6-frame `~200 ms` micro-dolly bridge when moving
     * between [ExteriorMode.DRIVING] and [ExteriorMode.CRUISING_WHEEL].
     */
    fun setExteriorMode(newMode: ExteriorMode, animateDolly: Boolean = true) {
        val prev = exteriorMode
        if (prev == newMode) return
        exteriorMode = newMode

        val isBridge = animateDolly &&
            !pausedForReverse &&
            lens == TwinLens.EXTERIOR &&
            ((prev == ExteriorMode.DRIVING && newMode == ExteriorMode.CRUISING_WHEEL) ||
                (prev == ExteriorMode.CRUISING_WHEEL && newMode == ExteriorMode.DRIVING))

        if (isBridge) {
            val m = ensureManifest()
            dollyReverse = (prev == ExteriorMode.CRUISING_WHEEL)
            dollyDurationMs = m?.cruising?.dolly?.durationMs ?: V3DrivingState.DOLLY_DURATION_MS
            dollyStartMs = SystemClock.uptimeMillis()
            dollyActive = true
            V3AssetPackLoader.preloadDollyFrames(context, carColor.packId, lightMode) {
                invalidate()
            }
        } else {
            cancelDolly(evict = true)
        }
        syncAnimationLoop()
        invalidate()
    }

    fun reloadFromPack() {
        manifest = V3AssetPackLoader.getManifest(context, carColor)
        invalidate()
    }

    /**
     * Maps a point `(mx, my)` from `1920×720` manifest space into this view's pixel space,
     * optionally mirroring horizontally around stage center (used for Cabin LHD hotspots).
     */
    fun mapManifestPointToView(mx: Float, my: Float, mirrorX: Boolean = false): Pair<Float, Float> {
        val m = ensureManifest()
        val refW = (m?.width ?: 1920).toFloat()
        val refH = (m?.height ?: 720).toFloat()
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return (mx / refW) to (my / refH)
        updateStageTransform(vw, vh, refW, refH)
        val effectiveX = if (mirrorX) (refW - mx) else mx
        return (stageOffsetX + effectiveX * stageScale) to (stageOffsetY + my * stageScale)
    }

    fun currentManifest(): V3AssetPackLoader.V3Manifest? = ensureManifest()

    private fun ensureManifest(): V3AssetPackLoader.V3Manifest? {
        if (manifest == null) {
            manifest = V3AssetPackLoader.getManifest(context, carColor)
        }
        return manifest
    }

    private fun finishDolly() {
        dollyActive = false
        V3AssetPackLoader.evictDollyFrames(carColor.packId)
    }

    private fun cancelDolly(evict: Boolean) {
        if (dollyActive) {
            dollyActive = false
            if (evict) V3AssetPackLoader.evictDollyFrames(carColor.packId)
        }
    }

    private fun shouldRunFrameLoop(): Boolean {
        if (!isAttachedToWindow || visibility != VISIBLE || pausedForReverse) return false
        if (dollyActive) return true
        if (lens != TwinLens.EXTERIOR) return false
        val spinning = (exteriorMode == ExteriorMode.DRIVING || exteriorMode == ExteriorMode.CRUISING_WHEEL) &&
            (speedKmh > 0.15f || smoothedSpeedKmh > 0.15f || blurBlend in 0.01f..0.99f)
        val blinking = exteriorMode == ExteriorMode.DRIVING && (lights.turnLeft || lights.turnRight)
        return spinning || blinking
    }

    private fun syncAnimationLoop() {
        if (shouldRunFrameLoop()) {
            if (!frameLoopRunning) {
                frameLoopRunning = true
                lastFrameNanos = 0L
                Choreographer.getInstance().removeFrameCallback(frameCallback)
                Choreographer.getInstance().postFrameCallback(frameCallback)
            }
        } else if (frameLoopRunning) {
            frameLoopRunning = false
            Choreographer.getInstance().removeFrameCallback(frameCallback)
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        syncAnimationLoop()
    }

    override fun onDetachedFromWindow() {
        frameLoopRunning = false
        Choreographer.getInstance().removeFrameCallback(frameCallback)
        cancelDolly(evict = true)
        super.onDetachedFromWindow()
    }

    override fun onVisibilityChanged(changedView: View, visibility: Int) {
        super.onVisibilityChanged(changedView, visibility)
        syncAnimationLoop()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val vw = width.toFloat()
        val vh = height.toFloat()
        if (vw <= 0f || vh <= 0f) return

        val m = ensureManifest() ?: return
        val refW = m.width.toFloat()
        val refH = m.height.toFloat()
        updateStageTransform(vw, vh, refW, refH)

        when (lens) {
            TwinLens.CABIN -> drawCabin(canvas, m, refW, refH, vw, vh)
            TwinLens.KEEPER -> drawParked(canvas, m, refW, refH, allowXray = false)
            TwinLens.EXTERIOR -> when {
                dollyActive -> drawDolly(canvas, m, refW, refH)
                exteriorMode == ExteriorMode.DRIVING -> drawDriving(canvas, m, refW, refH)
                exteriorMode == ExteriorMode.CRUISING_WHEEL -> drawCruising(canvas, m, refW, refH)
                else -> drawParked(canvas, m, refW, refH, allowXray = true)
            }
            TwinLens.WHEEL -> Unit
        }
    }

    private fun updateStageTransform(vw: Float, vh: Float, refW: Float, refH: Float) {
        stageScale = max(vw / refW, vh / refH)
        stageOffsetX = (vw - refW * stageScale) * 0.5f
        stageOffsetY = (vh - refH * stageScale) * 0.5f
        stageMatrix.setScale(stageScale, stageScale)
        stageMatrix.postTranslate(stageOffsetX, stageOffsetY)
    }

    private fun resolveBitmap(relativeFile: String): Bitmap? {
        val packId = carColor.packId
        val cached = V3AssetPackLoader.getCachedBitmap(packId, relativeFile)
        if (cached != null) return cached
        V3AssetPackLoader.loadBitmapAsync(context, packId, relativeFile) { bmp ->
            if (bmp != null) invalidate()
        }
        return null
    }

    private fun drawFullFrame(canvas: Canvas, bmp: Bitmap, refW: Float, refH: Float, paint: Paint = basePaint) {
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(
            stageOffsetX,
            stageOffsetY,
            stageOffsetX + refW * stageScale,
            stageOffsetY + refH * stageScale,
        )
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    private fun drawCropped(canvas: Canvas, layer: V3AssetPackLoader.CroppedLayer, paint: Paint) {
        val bmp = resolveBitmap(layer.file) ?: return
        srcRect.set(0, 0, bmp.width, bmp.height)
        dstRect.set(
            stageOffsetX + layer.x * stageScale,
            stageOffsetY + layer.y * stageScale,
            stageOffsetX + (layer.x + layer.w) * stageScale,
            stageOffsetY + (layer.y + layer.h) * stageScale,
        )
        canvas.drawBitmap(bmp, srcRect, dstRect, paint)
    }

    private fun drawProjectedWheel(
        canvas: Canvas,
        bmp: Bitmap,
        proj: V3AssetPackLoader.WheelProjection,
        angleDeg: Float,
    ) {
        val halfW = (bmp.width * 0.5f).coerceAtLeast(1f)
        val halfH = (bmp.height * 0.5f).coerceAtLeast(1f)

        projValues[0] = proj.uX / halfW
        projValues[1] = proj.vX / halfH
        projValues[2] = proj.centerX
        projValues[3] = proj.uY / halfW
        projValues[4] = proj.vY / halfH
        projValues[5] = proj.centerY
        projValues[6] = 0f
        projValues[7] = 0f
        projValues[8] = 1f
        projMatrix.setValues(projValues)

        wheelMatrix.setTranslate(-halfW, -halfH)
        wheelMatrix.postRotate(angleDeg)
        wheelMatrix.postConcat(projMatrix)
        wheelMatrix.postConcat(stageMatrix)

        canvas.drawBitmap(bmp, wheelMatrix, basePaint)
    }

    // ── View 1: Driving ──────────────────────────────────────────────────────

    private fun drawDriving(canvas: Canvas, m: V3AssetPackLoader.V3Manifest, refW: Float, refH: Float) {
        resolveBitmap(m.driving.base.forTheme(lightMode))?.let { baseBmp ->
            drawFullFrame(canvas, baseBmp, refW, refH)
        }

        val sprites = m.driving.wheelSprites
        drawCrossfadedWheel(canvas, sprites, m.driving.rl, wheelAngleDeg)
        drawCrossfadedWheel(canvas, sprites, m.driving.fl, wheelAngleDeg)

        val blinkPhaseOn = ((SystemClock.uptimeMillis() / TURN_BLINK_HALF_PERIOD_MS) % 2L) == 0L
        val glows = m.driving.glows
        if (lights.headlight) glows["headlight"]?.forTheme(lightMode)?.let { drawAdditiveGlow(canvas, it) }
        if (lights.taillight) glows["taillight"]?.forTheme(lightMode)?.let { drawAdditiveGlow(canvas, it) }
        if (lights.brake) glows["brake"]?.forTheme(lightMode)?.let { drawAdditiveGlow(canvas, it) }
        if (lights.turnLeft && blinkPhaseOn) glows["turn_l"]?.forTheme(lightMode)?.let { drawAdditiveGlow(canvas, it) }
        if (lights.turnRight && blinkPhaseOn) glows["turn_r"]?.forTheme(lightMode)?.let { drawAdditiveGlow(canvas, it) }
    }

    private fun drawCrossfadedWheel(
        canvas: Canvas,
        sprites: V3AssetPackLoader.WheelSpriteSet,
        proj: V3AssetPackLoader.WheelProjection,
        angleDeg: Float,
    ) {
        val spinFile = sprites.file(lightMode, blurred = false)
        val blurFile = sprites.file(lightMode, blurred = true)
        if (blurBlend <= 0.01f) {
            basePaint.alpha = 255
            resolveBitmap(spinFile)?.let { drawProjectedWheel(canvas, it, proj, angleDeg) }
        } else if (blurBlend >= 0.99f) {
            basePaint.alpha = 255
            resolveBitmap(blurFile)?.let { drawProjectedWheel(canvas, it, proj, angleDeg) }
        } else {
            val spinAlpha = ((1f - blurBlend) * 255f).toInt().coerceIn(0, 255)
            val blurAlpha = (blurBlend * 255f).toInt().coerceIn(0, 255)
            basePaint.alpha = spinAlpha
            resolveBitmap(spinFile)?.let { drawProjectedWheel(canvas, it, proj, angleDeg) }
            basePaint.alpha = blurAlpha
            resolveBitmap(blurFile)?.let { drawProjectedWheel(canvas, it, proj, angleDeg) }
            basePaint.alpha = 255
        }
    }

    private fun drawAdditiveGlow(canvas: Canvas, layer: V3AssetPackLoader.CroppedLayer) {
        additivePaint.alpha = if (lightMode) 215 else 255
        drawCropped(canvas, layer, additivePaint)
    }

    // ── View 2: Cruising Wheel-Zoom + Micro-Dolly ────────────────────────────

    private fun drawDolly(canvas: Canvas, m: V3AssetPackLoader.V3Manifest, refW: Float, refH: Float) {
        val frames = m.cruising.dolly.frames(lightMode)
        val elapsed = SystemClock.uptimeMillis() - dollyStartMs
        val idx = V3DrivingState.dollyFrameIndex(elapsed, dollyDurationMs, frames.size, dollyReverse)
        if (idx == null) {
            finishDolly()
            if (exteriorMode == ExteriorMode.CRUISING_WHEEL) {
                drawCruising(canvas, m, refW, refH)
            } else {
                drawDriving(canvas, m, refW, refH)
            }
            return
        }
        val frameBmp = resolveBitmap(frames[idx])
        if (frameBmp != null) {
            drawFullFrame(canvas, frameBmp, refW, refH)
        } else {
            // Fallback to destination base while frame decodes
            val fallbackFile = if (exteriorMode == ExteriorMode.CRUISING_WHEEL) {
                m.cruising.base.forTheme(lightMode)
            } else {
                m.driving.base.forTheme(lightMode)
            }
            resolveBitmap(fallbackFile)?.let { drawFullFrame(canvas, it, refW, refH) }
        }
    }

    private fun drawCruising(canvas: Canvas, m: V3AssetPackLoader.V3Manifest, refW: Float, refH: Float) {
        resolveBitmap(m.cruising.base.forTheme(lightMode))?.let { baseBmp ->
            drawFullFrame(canvas, baseBmp, refW, refH)
        }
        drawCrossfadedWheel(canvas, m.cruising.wheelSprites, m.cruising.heroWheel, wheelAngleDeg)
    }

    // ── View 3: Cabin / HVAC ─────────────────────────────────────────────────

    private fun drawCabin(
        canvas: Canvas,
        m: V3AssetPackLoader.V3Manifest,
        refW: Float,
        refH: Float,
        vw: Float,
        vh: Float,
    ) {
        val nativeRhd = m.cabin.nativeDrive.equals("rhd", ignoreCase = true)
        val mirror = (isRhd != nativeRhd)

        canvas.save()
        if (mirror) {
            canvas.scale(-1f, 1f, vw * 0.5f, vh * 0.5f)
        }

        resolveBitmap(m.cabin.base.forTheme(lightMode))?.let { baseBmp ->
            drawFullFrame(canvas, baseBmp, refW, refH)
        }

        val thermalColor = when {
            cabinTempC >= 23 -> COLOR_THERMAL_WARM
            cabinTempC <= 20 -> COLOR_THERMAL_COOL
            else -> COLOR_THERMAL_NEUTRAL
        }

        val effFan = Mg4CabinAirflowOverlayView.effectiveFanLevel(cabinFanLevel)
        if (cabinClimateOn && effFan > 0) {
            m.cabin.glows["zone_air"]?.let { layer ->
                val alpha = (95 + effFan * 20).coerceIn(110, 235)
                drawTintedMask(canvas, layer, thermalColor, alpha)
            }
        }
        if (cabinDefrostFront) {
            m.cabin.glows["defrost_front"]?.let { layer ->
                drawTintedMask(canvas, layer, thermalColor, 225)
            }
        }
        if (cabinDriverSeatHeat > 0) {
            m.cabin.glows["seat_drv"]?.let { layer ->
                val alpha = seatHeatAlpha(cabinDriverSeatHeat)
                drawTintedMask(canvas, layer, COLOR_SEAT_HEAT, alpha)
            }
        }
        if (cabinPassengerSeatHeat > 0) {
            m.cabin.glows["seat_pas"]?.let { layer ->
                val alpha = seatHeatAlpha(cabinPassengerSeatHeat)
                drawTintedMask(canvas, layer, COLOR_SEAT_HEAT, alpha)
            }
        }
        if (cabinSteeringHeat) {
            m.cabin.glows["wheel"]?.let { layer ->
                drawTintedMask(canvas, layer, COLOR_WHEEL_HEAT, 225)
            }
        }

        canvas.restore()
    }

    private fun drawTintedMask(canvas: Canvas, layer: V3AssetPackLoader.CroppedLayer, color: Int, alpha: Int) {
        tintPaint.colorFilter = PorterDuffColorFilter(color, PorterDuff.Mode.MULTIPLY)
        tintPaint.alpha = alpha.coerceIn(0, 255)
        drawCropped(canvas, layer, tintPaint)
        tintPaint.colorFilter = null
        tintPaint.alpha = 255
    }

    private fun seatHeatAlpha(level: Int): Int = when (level.coerceIn(0, 3)) {
        1 -> 130
        2 -> 190
        3 -> 245
        else -> 0
    }

    // ── View 4: Parked + Closures + X-Ray ────────────────────────────────────

    private fun drawParked(
        canvas: Canvas,
        m: V3AssetPackLoader.V3Manifest,
        refW: Float,
        refH: Float,
        allowXray: Boolean,
    ) {
        resolveBitmap(m.parked.base.forTheme(lightMode))?.let { baseBmp ->
            drawFullFrame(canvas, baseBmp, refW, refH)
        }

        // Back-to-front painter's order for the 6 ajar closure crops
        for (key in CLOSURE_DRAW_ORDER) {
            val open = when (key) {
                "fl" -> closures.fl
                "fr" -> closures.fr
                "rl" -> closures.rl
                "rr" -> closures.rr
                "bonnet" -> closures.bonnet
                "boot" -> closures.boot
                else -> false
            }
            if (open) {
                m.parked.closures[key]?.forTheme(lightMode)?.let { layer ->
                    drawCropped(canvas, layer, basePaint)
                }
            }
        }

        if (allowXray && xrayEnabled) {
            drawXrayLayer(canvas, m.parked.xray["battery"], alert = false)
            val tpmsKeys = listOf("tpms_fl", "tpms_fr", "tpms_rl", "tpms_rr")
            tpmsKeys.forEachIndexed { idx, key ->
                val isAlert = tyreAlerts.getOrNull(idx) == TyrePressure.Alert.ALERT
                drawXrayLayer(canvas, m.parked.xray[key], alert = isAlert)
            }
        }
    }

    private fun drawXrayLayer(
        canvas: Canvas,
        layer: V3AssetPackLoader.CroppedLayer?,
        alert: Boolean,
    ) {
        layer ?: return
        if (lightMode) {
            xrayPaint.xfermode = null
            xrayPaint.alpha = 190
        } else {
            xrayPaint.xfermode = PorterDuffXfermode(PorterDuff.Mode.ADD)
            xrayPaint.alpha = 230
        }
        xrayPaint.colorFilter = if (alert) {
            PorterDuffColorFilter(COLOR_TPMS_ALERT, PorterDuff.Mode.MULTIPLY)
        } else {
            null
        }
        drawCropped(canvas, layer, xrayPaint)
        xrayPaint.colorFilter = null
        xrayPaint.xfermode = null
        xrayPaint.alpha = 255
    }

    companion object {
        private val CLOSURE_DRAW_ORDER = listOf("rr", "rl", "fr", "boot", "fl", "bonnet")
        private const val TURN_BLINK_HALF_PERIOD_MS = 330L

        private val COLOR_THERMAL_COOL = Color.parseColor("#38D9FF")
        private val COLOR_THERMAL_WARM = Color.parseColor("#FF7A1A")
        private val COLOR_THERMAL_NEUTRAL = Color.parseColor("#B8C7D9")
        private val COLOR_SEAT_HEAT = Color.parseColor("#FF5722")
        private val COLOR_WHEEL_HEAT = Color.parseColor("#FFB300")
        private val COLOR_TPMS_ALERT = Color.parseColor("#FF3B30")
    }
}
