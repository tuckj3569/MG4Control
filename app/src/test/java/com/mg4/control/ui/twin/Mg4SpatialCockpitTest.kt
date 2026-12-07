package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import androidx.fragment.app.FragmentActivity
import androidx.test.core.app.ApplicationProvider
import com.mg4.control.R
import com.mg4.control.model.Mg4CarColor
import com.mg4.control.service.ChargePopupOverlay
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], qualifiers = "en-w1920dp-h720dp-mdpi")
class Mg4SpatialCockpitTest {

    @Test
    fun `Mg4SpatialPaint resolves distinct dark and light drawables for all colors and angles`() {
        for (color in Mg4CarColor.entries) {
            for (angle in ExteriorAngle.entries) {
                val dark = Mg4SpatialPaint.drawableFor(angle, color, light = false)
                val light = Mg4SpatialPaint.drawableFor(angle, color, light = true)
                assertTrue(dark != 0)
                assertTrue(light != 0)
                assertNotEquals("$angle/$color dark and light should differ", dark, light)
            }
            assertNotEquals(
                Mg4SpatialPaint.keeperDrawableFor(color, light = false),
                Mg4SpatialPaint.keeperDrawableFor(color, light = true),
            )
        }
        assertNotEquals(Mg4SpatialPaint.cabinDrawable(false), Mg4SpatialPaint.cabinDrawable(true))
        assertNotEquals(Mg4SpatialPaint.wheelDrawable(false), Mg4SpatialPaint.wheelDrawable(true))
    }

    @Test
    fun `Mg4WheelOverlayView renders cleanly and is display-only`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.setTheme(R.style.Theme_MG4Control)
        val view = Mg4WheelOverlayView(ctx).apply {
            leftStarLines = listOf("S: One Pedal", "L: None", "D: None")
            rightStarLines = listOf("S: ADAS", "L: None", "D: None")
            rightJoyRows = listOf(
                Mg4WheelOverlayView.KeyMappingRow(297, "↑", "Volume +", sSet = true, lSet = false, dSet = false),
            )
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1920, 720)
        val bmp = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        bmp.recycle()

        val up = MotionEvent.obtain(0L, 10L, MotionEvent.ACTION_UP, 100f, 200f, 0)
        assertFalse(view.onTouchEvent(up))
        up.recycle()
    }

    @Test
    fun `Mg4CabinAirflowOverlayView draws cleanly in RHD and LHD`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val view = Mg4CabinAirflowOverlayView(ctx).apply {
            climateOn = true
            tempC = 23
            faceOn = true
            feetOn = true
            windshieldOn = true
            steeringHeatOn = true
        }
        view.measure(
            View.MeasureSpec.makeMeasureSpec(1920, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(720, View.MeasureSpec.EXACTLY),
        )
        view.layout(0, 0, 1920, 720)
        val bmp = Bitmap.createBitmap(1920, 720, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        view.isRhd = true
        view.draw(canvas)
        view.isRhd = false
        view.draw(canvas)
        bmp.recycle()
    }

    @Test
    fun `Spatial Cockpit inflates and auto-reveals docks on lens switch`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_MG4Control)
        val container = FrameLayout(activity)
        val root = LayoutInflater.from(activity).inflate(R.layout.view_mg4_spatial_cockpit, container, false)
        val controller = Mg4SpatialCockpitController(
            root = root,
            isHostAlive = { true },
            onToggleElk = {},
            onCycleDriveMode = {},
            onNavigateToDestination = {},
        )

        // Initial EXTERIOR lens auto-reveals HUD & bottom dock
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_tap_hud).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_bottom_dock).visibility)

        // Switching to CABIN reveals Cabin spatial hotspots + dock
        controller.switchToLens(TwinLens.CABIN)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_cabin_hud).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_cabin_dock).visibility)

        // Switching to WHEEL reveals Wheel overlay & live power/gauge bar
        controller.switchToLens(TwinLens.WHEEL)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_wheel_overlay).visibility)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_wheel_gauge_bar).visibility)

        // Switching to KEEPER reveals Keeper dock
        controller.switchToLens(TwinLens.KEEPER)
        assertEquals(View.VISIBLE, root.findViewById<View>(R.id.spatial_keeper_overlay).visibility)

        controller.release()
    }

    @Test
    fun `ChargePopupOverlay createInAppView inflates card and cleans up cleanly`() {
        val activity = Robolectric.buildActivity(FragmentActivity::class.java).setup().get()
        activity.setTheme(R.style.Theme_MG4Control)
        var closed = false
        val (card, cleanup) = ChargePopupOverlay.createInAppView(activity) { closed = true }
        assertNotNull(card)
        card.findViewById<View>(R.id.charge_close).performClick()
        assertTrue(closed)
        cleanup()
    }
}
