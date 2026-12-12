package com.mg4.control.util

import android.content.Context
import com.mg4.control.model.Mg4CarColor

/**
 * Persists the user's chosen MG4 body color for the Spatial Cockpit.
 * Defaults to [Mg4CarColor.ORANGE] (Volcano Orange, bundled default).
 */
object CarColorSetting {

    private const val PREFS = "mg4_settings"
    const val KEY = "car_color"

    fun get(ctx: Context?): Mg4CarColor {
        val saved = ctx?.getSharedPreferences(PREFS, Context.MODE_PRIVATE)?.getString(KEY, null)
        return Mg4CarColor.fromName(saved)
    }

    fun set(ctx: Context, color: Mg4CarColor) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY, color.name)
            .apply()
    }
}
