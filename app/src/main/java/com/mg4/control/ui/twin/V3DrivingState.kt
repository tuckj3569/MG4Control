package com.mg4.control.ui.twin

import com.mg4.control.service.VehicleContextBus

/**
 * Pure Kotlin state rules for the v3.0 2.5D Spatial Cockpit stage (unit-testable without Android).
 */
object V3DrivingState {

    const val DEFAULT_TIRE_RADIUS_M = 0.3505f
    const val BLUR_ENTER_KMH = 31f
    const val BLUR_EXIT_KMH = 27f
    const val AUTO_CRUISE_ENTER_KMH = 50f
    const val AUTO_CRUISE_EXIT_KMH = 45f
    const val AUTO_CRUISE_SUSTAIN_MS = 2_000L
    const val DOLLY_DURATION_MS = 200L
    const val DOLLY_FRAME_COUNT = 6

    /**
     * Applies 31 km/h up / 27 km/h down hysteresis to prevent wheel sprite flicker around 30 km/h.
     */
    fun resolveWheelBlur(
        speedKmh: Float,
        currentlyBlurred: Boolean,
        enterKmh: Float = BLUR_ENTER_KMH,
        exitKmh: Float = BLUR_EXIT_KMH,
    ): Boolean {
        val spd = speedKmh.coerceAtLeast(0f)
        return when {
            currentlyBlurred -> spd >= exitKmh
            else -> spd >= enterKmh
        }
    }

    /**
     * Smoothly eases [currentKmh] toward [targetKmh] using exponential damping (`tau ~ 0.22s`).
     */
    fun smoothSpeedKmh(currentKmh: Float, targetKmh: Float, dtSec: Float): Float {
        val t = targetKmh.coerceAtLeast(0f)
        val c = currentKmh.coerceAtLeast(0f)
        if (dtSec <= 0f) return c
        val diff = t - c
        if (kotlin.math.abs(diff) < 0.08f) return t
        val alpha = 1f - kotlin.math.exp((-dtSec / 0.22f).toDouble()).toFloat()
        return (c + diff * alpha).coerceAtLeast(0f)
    }

    /**
     * Caps visual angular speed before the 31 km/h blur-sprite swap so 5-spoke wheels
     * don't hit backwards wagon-wheel aliasing on 30-45 fps head-unit panels.
     */
    fun effectiveVisualSpinSpeedKmh(speedKmh: Float): Float {
        val s = speedKmh.coerceAtLeast(0f)
        return when {
            s <= 14f -> s
            s < 32f -> 14f + (s - 14f) * 0.45f
            else -> 22.1f + (s - 32f) * 0.25f
        }
    }

    /**
     * Advances wheel rotation in degrees from vehicle speed (`km/h`), elapsed time (`s`), and tire radius (`m`).
     */
    fun advanceWheelAngleDeg(
        currentDeg: Float,
        speedKmh: Float,
        dtSec: Float,
        tireRadiusM: Float = DEFAULT_TIRE_RADIUS_M,
    ): Float {
        if (speedKmh <= 0.05f || dtSec <= 0f || tireRadiusM <= 0.05f) return normalizeDeg(currentDeg)
        val speedMps = speedKmh / 3.6f
        val omegaRadPerSec = speedMps / tireRadiusM
        val deltaDeg = Math.toDegrees((omegaRadPerSec * dtSec).toDouble()).toFloat()
        return normalizeDeg(currentDeg + deltaDeg)
    }

    fun normalizeDeg(deg: Float): Float {
        var r = deg % 360f
        if (r < 0f) r += 360f
        return r
    }

    /**
     * Resolves the active [ExteriorMode] inside [TwinLens.EXTERIOR]:
     * - `Gear == P` (or unknown/standby) -> [ExteriorMode.PARKED]
     * - `Gear != P` (D/N) -> [ExteriorMode.CRUISING_WHEEL] if zoom is active, else [ExteriorMode.DRIVING]
     * - `Gear == R` -> stays parked/paused while Reverse Hard-Yield takes over.
     */
    fun resolveExteriorMode(
        gearRaw: Int?,
        manualCruiseZoom: Boolean,
        autoCruiseZoomActive: Boolean,
    ): ExteriorMode = when {
        gearRaw == null || VehicleContextBus.isParkGear(gearRaw) || VehicleContextBus.isReverseGear(gearRaw) ->
            ExteriorMode.PARKED
        manualCruiseZoom || autoCruiseZoomActive ->
            ExteriorMode.CRUISING_WHEEL
        else ->
            ExteriorMode.DRIVING
    }

    /**
     * Returns the micro-dolly frame index `0..frameCount-1` for [elapsedMs], or `null` when complete.
     */
    fun dollyFrameIndex(
        elapsedMs: Long,
        durationMs: Long = DOLLY_DURATION_MS,
        frameCount: Int = DOLLY_FRAME_COUNT,
        reverse: Boolean = false,
    ): Int? {
        if (frameCount <= 0 || durationMs <= 0L || elapsedMs >= durationMs) return null
        val t = (elapsedMs.coerceAtLeast(0L).toFloat() / durationMs.toFloat()).coerceIn(0f, 0.9999f)
        val idx = (t * frameCount).toInt().coerceIn(0, frameCount - 1)
        return if (reverse) (frameCount - 1 - idx) else idx
    }

    /**
     * Tracks optional steady-cruise auto Wheel-Zoom:
     * triggers after sustaining > [enterKmh] for [sustainMs] while in Drive without braking,
     * and exits immediately on tap, braking, gear leaving Drive, or deceleration below [exitKmh].
     */
    class AutoCruiseZoomTracker(
        private val enterKmh: Float = AUTO_CRUISE_ENTER_KMH,
        private val exitKmh: Float = AUTO_CRUISE_EXIT_KMH,
        private val sustainMs: Long = AUTO_CRUISE_SUSTAIN_MS,
    ) {
        private var aboveSinceMs: Long? = null
        private var dismissedUntilReset: Boolean = false

        var active: Boolean = false
            private set

        fun update(
            nowMs: Long,
            speedKmh: Float,
            braking: Boolean,
            enabled: Boolean,
            inDriveGear: Boolean,
        ): Boolean {
            if (!enabled || !inDriveGear) {
                reset()
                return false
            }
            if (braking) {
                active = false
                aboveSinceMs = null
                return false
            }
            if (active) {
                if (speedKmh < exitKmh) {
                    active = false
                    aboveSinceMs = null
                }
                return active
            }
            if (speedKmh < exitKmh) {
                dismissedUntilReset = false
                aboveSinceMs = null
                return false
            }
            if (dismissedUntilReset) return false
            if (speedKmh >= enterKmh) {
                val started = aboveSinceMs
                if (started == null) {
                    aboveSinceMs = nowMs
                } else if (nowMs - started >= sustainMs) {
                    active = true
                }
            } else {
                aboveSinceMs = null
            }
            return active
        }

        fun dismissByTap() {
            active = false
            aboveSinceMs = null
            dismissedUntilReset = true
        }

        fun reset() {
            active = false
            aboveSinceMs = null
            dismissedUntilReset = false
        }
    }
}
