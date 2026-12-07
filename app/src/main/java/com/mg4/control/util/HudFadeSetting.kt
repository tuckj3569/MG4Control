package com.mg4.control.util

import android.content.Context
import kotlin.math.roundToInt

/**
 * Auto-fade duration for the Tap-Car TPMS & Charge HUD overlay on the Spatial Cockpit
 * exterior stage. Persisted in `mg4_settings` so the user can tune it from Settings > Interface.
 */
object HudFadeSetting {

    private const val PREFS = "mg4_settings"
    private const val KEY_SECONDS = "spatial_hud_fade_s"

    const val MIN_SECONDS = 4
    const val MAX_SECONDS = 8
    const val DEFAULT_SECONDS = 4

    fun seconds(context: Context): Int =
        clamp(context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt(KEY_SECONDS, DEFAULT_SECONDS))

    fun millis(context: Context): Long = seconds(context) * 1_000L

    fun set(context: Context, seconds: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putInt(KEY_SECONDS, clamp(seconds))
            .apply()
    }

    fun fromSlider(value: Float): Int = clamp(value.roundToInt())

    fun clamp(seconds: Int): Int = seconds.coerceIn(MIN_SECONDS, MAX_SECONDS)
}
