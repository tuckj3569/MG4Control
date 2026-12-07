package com.mg4.control.model

import androidx.annotation.ColorInt
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import com.mg4.control.R

/**
 * Exterior paint finishes for the MG4 Electric shown in the top Dashboard hero card.
 * Pebble Black ([BLACK]) is the default finish.
 */
enum class Mg4CarColor(
    @DrawableRes val drawableRes: Int,
    @StringRes val labelRes: Int,
    @ColorInt val swatchColor: Int,
) {
    BLACK(R.drawable.mg4_car_black, R.string.car_color_black, 0xFF1D2026.toInt()),
    WHITE(R.drawable.mg4_car_white, R.string.car_color_white, 0xFFEEF2F7.toInt()),
    SILVER(R.drawable.mg4_car_silver, R.string.car_color_silver, 0xFFB8C0C8.toInt()),
    GREY(R.drawable.mg4_car_grey, R.string.car_color_grey, 0xFF5E6670.toInt()),
    BLUE(R.drawable.mg4_car_blue, R.string.car_color_blue, 0xFF1E64B7.toInt()),
    ORANGE(R.drawable.mg4_car_orange, R.string.car_color_orange, 0xFFF55800.toInt()),
    RED(R.drawable.mg4_car_red, R.string.car_color_red, 0xFFB81D2A.toInt());

    companion object {
        val DEFAULT = BLACK

        fun fromName(name: String?): Mg4CarColor =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) } ?: DEFAULT
    }
}
