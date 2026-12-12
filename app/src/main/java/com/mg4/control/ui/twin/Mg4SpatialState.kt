package com.mg4.control.ui.twin

import androidx.annotation.DrawableRes
import com.mg4.control.R

/** Active Spatial Cockpit lens shown edge-to-edge on the Dashboard stage. */
enum class TwinLens {
    EXTERIOR,
    CABIN,
    WHEEL,
    KEEPER,
}

/** Active v3.0 exterior stage mode inside [TwinLens.EXTERIOR]. */
enum class ExteriorMode {
    PARKED,
    DRIVING,
    CRUISING_WHEEL,
}

/** Legacy camera angle enum preserved for UI pill bindings during transition. */
enum class ExteriorAngle {
    FRONT,
    SIDE,
    REAR,
}

/**
 * Steering-wheel button mapper raster resolver (converted to WebP in v3.0).
 * Exterior, Cabin, and Parked car visuals are served by [V3AssetPackLoader].
 */
object Mg4SpatialPaint {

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
