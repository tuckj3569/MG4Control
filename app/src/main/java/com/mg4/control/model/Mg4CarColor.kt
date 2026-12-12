package com.mg4.control.model

import androidx.annotation.ColorInt
import androidx.annotation.StringRes
import com.mg4.control.R

/**
 * Exterior paint finishes for the MG4 Electric v3.0 Spatial Cockpit.
 * Volcano Orange ([ORANGE]) is bundled as the default finish; additional paint packs
 * are loaded dynamically from `/sdcard/MG4Control/assets/<packId>/`.
 */
enum class Mg4CarColor(
    val packId: String,
    @StringRes val labelRes: Int,
    @ColorInt val swatchColor: Int,
    val bundled: Boolean = false,
) {
    ORANGE("volcano_orange_nfz", R.string.car_color_orange, 0xFFD84308.toInt(), bundled = true),
    BLACK("black_pearl_pbc", R.string.car_color_black, 0xFF1D2026.toInt()),
    WHITE("dover_white_wsb", R.string.car_color_white, 0xFFEEF2F7.toInt()),
    SILVER("sterling_silver_ssa", R.string.car_color_silver, 0xFFB8C0C8.toInt()),
    GREY("camden_grey_pag", R.string.car_color_grey, 0xFF5E6670.toInt()),
    BLUE("brixton_blue_jay", R.string.car_color_blue, 0xFF1E64B7.toInt()),
    RED("diamond_red_rsj", R.string.car_color_red, 0xFFB81D2A.toInt()),
    HUNTER_GREEN("hunter_green_gwh", R.string.car_color_hunter_green, 0xFF1B3022.toInt()),
    PICCADILLY_BLUE("piccadilly_blue_jsh", R.string.car_color_piccadilly_blue, 0xFF081F5C.toInt()),
    IRIS_CYAN("iris_cyan_gwq", R.string.car_color_iris_cyan, 0xFF0E8FA3.toInt());

    companion object {
        val DEFAULT = ORANGE

        fun fromName(name: String?): Mg4CarColor =
            entries.firstOrNull { it.name.equals(name, ignoreCase = true) || it.packId.equals(name, ignoreCase = true) }
                ?: DEFAULT
    }
}
