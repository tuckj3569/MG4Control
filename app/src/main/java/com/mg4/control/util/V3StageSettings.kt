package com.mg4.control.util

import android.content.Context

/**
 * Settings for the v3.0 2.5D Spatial Cockpit stage.
 */
object V3StageSettings {
    private const val PREFS = "mg4_settings"
    const val KEY_AUTO_CRUISE_ZOOM = "v3_auto_cruise_zoom"

    /**
     * Optional auto-zoom into Cruising Wheel-Zoom after 2 s above 50 km/h (off by default).
     */
    fun isAutoCruiseZoomEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getBoolean(KEY_AUTO_CRUISE_ZOOM, false)

    fun setAutoCruiseZoomEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putBoolean(KEY_AUTO_CRUISE_ZOOM, enabled)
            .apply()
    }
}
