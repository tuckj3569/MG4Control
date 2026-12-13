package com.mg4.control.service

import android.content.Context
import android.content.Intent
import com.mg4.control.automation.TurnSignalWatcher
import com.mg4.control.debug.AppLogger
import com.mg4.control.model.TurnSignal

/**
 * WS 10 — Highway Blind-Spot Camera Bridge & Hazard Dashcam Event Trigger.
 *
 * Bridges indicator stalk events from [TurnSignalWatcher] (`0x21409326`) to an installed
 * MG4-360-Camera-App (`com.drivehub.kamera`) via clean broadcast intents:
 *  - Highway Blind-Spot feed (`ACTION_BLIND_SPOT_VIEW`) fires only when enabled (OFF by default),
 *    speed >= [HIGHWAY_MIN_KMH], and Reverse / OEM 360° AVM hard-yield is NOT active.
 *  - Optional Hazard-Light Dashcam Event Save triggers [DashcamRemote.triggerKameraEvent] with
 *    `storage_target = "usb"`.
 *  - Immediately broadcasts `side = "off"` when Reverse / OEM 360° AVM activates.
 */
object BlindSpotMonitor {

    const val TAG = "MG4_BLINDSPOT"
    const val ACTION_BLIND_SPOT_VIEW = "com.drivehub.kamera.action.BLIND_SPOT_VIEW"
    const val HIGHWAY_MIN_KMH = 50f

    private const val PREFS = "mg4_settings"
    const val KEY_ENABLED = "blind_spot_monitor_enabled"
    const val KEY_HAZARD_TRIGGER = "hazard_dashcam_trigger_enabled"

    enum class Side { OFF, LEFT, RIGHT }

    @Volatile private var appCtx: Context? = null
    @Volatile private var activeSide: Side = Side.OFF
    @Volatile private var started: Boolean = false

    fun isEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, false)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
        refresh(ctx)
    }

    fun isHazardTriggerEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_HAZARD_TRIGGER, false)

    fun setHazardTriggerEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_HAZARD_TRIGGER, enabled).apply()
        refresh(ctx)
    }

    /** Pure decision rule — unit-testable without Android. */
    fun resolveBlindSpotSide(
        signal: String?,
        speedKmh: Float?,
        enabled: Boolean,
        reverseYield: Boolean,
        minKmh: Float = HIGHWAY_MIN_KMH,
    ): Side {
        if (!enabled || reverseYield) return Side.OFF
        val spd = speedKmh?.takeIf { it.isFinite() } ?: return Side.OFF
        if (spd < minKmh) return Side.OFF
        return when (signal) {
            TurnSignal.LEFT -> Side.LEFT
            TurnSignal.RIGHT -> Side.RIGHT
            else -> Side.OFF
        }
    }

    private val signalListener: (String) -> Unit = { sig ->
        val ctx = appCtx
        if (ctx != null) {
            if (sig == TurnSignal.HAZARD && isHazardTriggerEnabled(ctx)) {
                DashcamRemote.triggerKameraEvent(ctx, reason = "hazard")
            }
            val next = resolveBlindSpotSide(
                signal = sig,
                speedKmh = VehicleContextBus.speedKmh,
                enabled = isEnabled(ctx),
                reverseYield = VehicleContextBus.inReverseYield,
            )
            applySide(ctx, next)
        }
    }

    private val reverseListener = object : VehicleContextBus.Listener {
        override fun onReverseYieldChanged(yielding: Boolean) {
            val ctx = appCtx ?: return
            if (yielding) {
                applySide(ctx, Side.OFF)
            }
        }
    }

    @Synchronized
    fun refresh(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        val want = isEnabled(app) || isHazardTriggerEnabled(app)
        if (want && !started) {
            started = true
            TurnSignalWatcher.addListener(signalListener)
            VehicleContextBus.addListener(reverseListener)
            AppLogger.i(TAG, "BlindSpotMonitor started (blindSpot=${isEnabled(app)}, hazard=${isHazardTriggerEnabled(app)})")
        } else if (!want && started) {
            started = false
            TurnSignalWatcher.removeListener(signalListener)
            VehicleContextBus.removeListener(reverseListener)
            applySide(app, Side.OFF)
            AppLogger.i(TAG, "BlindSpotMonitor stopped")
        }
    }

    private fun applySide(ctx: Context, next: Side) {
        if (next == activeSide) return
        activeSide = next
        val intent = Intent(ACTION_BLIND_SPOT_VIEW).apply {
            putExtra("side", next.name.lowercase())
            putExtra("storage_target", "usb")
        }
        runCatching { ctx.sendBroadcast(intent) }
            .onFailure { AppLogger.w(TAG, "blind-spot broadcast failed: ${it.message}") }
        AppLogger.i(TAG, "blind-spot side -> ${next.name.lowercase()}")
    }
}
