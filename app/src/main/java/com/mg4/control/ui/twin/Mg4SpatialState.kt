package com.mg4.control.ui.twin

import androidx.annotation.DrawableRes
import com.mg4.control.R
import com.mg4.control.model.Mg4CarColor

/** Active Spatial Cockpit lens shown edge-to-edge on the Dashboard stage. */
enum class TwinLens {
    EXTERIOR,
    CABIN,
    WHEEL,
    KEEPER,
}

/** Exterior camera angles available inside the MG4 Essence lens. */
enum class ExteriorAngle {
    FRONT,
    SIDE,
    REAR,
}

/**
 * Multi-angle dark & daylight studio paint resolver for the MG4 Spatial Cockpit.
 * Serves matched dark-studio (#0B0E14) and daylight-studio (#F2F5FA) renders across all 7 colors.
 */
object Mg4SpatialPaint {

    @DrawableRes
    fun drawableFor(angle: ExteriorAngle, color: Mg4CarColor, light: Boolean = false): Int = when (angle) {
        ExteriorAngle.FRONT -> if (light) when (color) {
            Mg4CarColor.BLACK  -> R.drawable.mg4_car_black_light
            Mg4CarColor.WHITE  -> R.drawable.mg4_car_white_light
            Mg4CarColor.SILVER -> R.drawable.mg4_car_silver_light
            Mg4CarColor.GREY   -> R.drawable.mg4_car_grey_light
            Mg4CarColor.BLUE   -> R.drawable.mg4_car_blue_light
            Mg4CarColor.ORANGE -> R.drawable.mg4_car_orange_light
            Mg4CarColor.RED    -> R.drawable.mg4_car_red_light
        } else color.drawableRes

        ExteriorAngle.SIDE -> if (light) when (color) {
            Mg4CarColor.BLACK  -> R.drawable.mg4_side_black_light
            Mg4CarColor.WHITE  -> R.drawable.mg4_side_white_light
            Mg4CarColor.SILVER -> R.drawable.mg4_side_silver_light
            Mg4CarColor.GREY   -> R.drawable.mg4_side_grey_light
            Mg4CarColor.BLUE   -> R.drawable.mg4_side_blue_light
            Mg4CarColor.ORANGE -> R.drawable.mg4_side_orange_light
            Mg4CarColor.RED    -> R.drawable.mg4_side_red_light
        } else when (color) {
            Mg4CarColor.BLACK  -> R.drawable.mg4_side_black
            Mg4CarColor.WHITE  -> R.drawable.mg4_side_white
            Mg4CarColor.SILVER -> R.drawable.mg4_side_silver
            Mg4CarColor.GREY   -> R.drawable.mg4_side_grey
            Mg4CarColor.BLUE   -> R.drawable.mg4_side_blue
            Mg4CarColor.ORANGE -> R.drawable.mg4_side_orange
            Mg4CarColor.RED    -> R.drawable.mg4_side_red
        }

        ExteriorAngle.REAR -> if (light) when (color) {
            Mg4CarColor.BLACK  -> R.drawable.mg4_rear_black_light
            Mg4CarColor.WHITE  -> R.drawable.mg4_rear_white_light
            Mg4CarColor.SILVER -> R.drawable.mg4_rear_silver_light
            Mg4CarColor.GREY   -> R.drawable.mg4_rear_grey_light
            Mg4CarColor.BLUE   -> R.drawable.mg4_rear_blue_light
            Mg4CarColor.ORANGE -> R.drawable.mg4_rear_orange_light
            Mg4CarColor.RED    -> R.drawable.mg4_rear_red_light
        } else when (color) {
            Mg4CarColor.BLACK  -> R.drawable.mg4_rear_black
            Mg4CarColor.WHITE  -> R.drawable.mg4_rear_white
            Mg4CarColor.SILVER -> R.drawable.mg4_rear_silver
            Mg4CarColor.GREY   -> R.drawable.mg4_rear_grey
            Mg4CarColor.BLUE   -> R.drawable.mg4_rear_blue
            Mg4CarColor.ORANGE -> R.drawable.mg4_rear_orange
            Mg4CarColor.RED    -> R.drawable.mg4_rear_red
        }
    }

    @DrawableRes
    fun keeperDrawableFor(color: Mg4CarColor, light: Boolean = false): Int = if (light) when (color) {
        Mg4CarColor.BLACK  -> R.drawable.mg4_keeper_black_light
        Mg4CarColor.WHITE  -> R.drawable.mg4_keeper_white_light
        Mg4CarColor.SILVER -> R.drawable.mg4_keeper_silver_light
        Mg4CarColor.GREY   -> R.drawable.mg4_keeper_grey_light
        Mg4CarColor.BLUE   -> R.drawable.mg4_keeper_blue_light
        Mg4CarColor.ORANGE -> R.drawable.mg4_keeper_orange_light
        Mg4CarColor.RED    -> R.drawable.mg4_keeper_red_light
    } else when (color) {
        Mg4CarColor.BLACK  -> R.drawable.mg4_keeper_black
        Mg4CarColor.WHITE  -> R.drawable.mg4_keeper_white
        Mg4CarColor.SILVER -> R.drawable.mg4_keeper_silver
        Mg4CarColor.GREY   -> R.drawable.mg4_keeper_grey
        Mg4CarColor.BLUE   -> R.drawable.mg4_keeper_blue
        Mg4CarColor.ORANGE -> R.drawable.mg4_keeper_orange
        Mg4CarColor.RED    -> R.drawable.mg4_keeper_red
    }

    @DrawableRes
    fun cabinDrawable(light: Boolean): Int =
        if (light) R.drawable.mg4_cabin_rhd_light else R.drawable.mg4_cabin_rhd_dark

    @DrawableRes
    fun wheelDrawable(light: Boolean): Int =
        if (light) R.drawable.mg4_wheel_light else R.drawable.mg4_wheel_dark

    @DrawableRes
    fun wheelClusterDrawable(isRight: Boolean, light: Boolean): Int = when {
        isRight && light -> R.drawable.mg4_wheel_right_cluster_light
        isRight -> R.drawable.mg4_wheel_right_cluster
        light -> R.drawable.mg4_wheel_left_cluster_light
        else -> R.drawable.mg4_wheel_left_cluster
    }
}
