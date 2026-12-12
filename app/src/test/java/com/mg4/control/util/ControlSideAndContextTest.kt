package com.mg4.control.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mg4.control.service.MediaMiniPlayerController
import com.mg4.control.service.VehicleContextBus
import com.mg4.control.ui.twin.Mg4CabinAirflowOverlayView
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ControlSideAndContextTest {

    private lateinit var ctx: Context

    @Before
    fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("mg4_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `control side override stays decoupled from cabin detection and survives null VHAL`() {
        NavSide.setControlSide(ctx, NavSide.Mode.RIGHT)
        assertEquals(NavSide.Mode.RIGHT, NavSide.controlSideMode(ctx))
        assertTrue(NavSide.isControlSideRight(ctx))

        // Simulating SWI165 firmware where 0x2170421e returns null must not overwrite manual RHD
        NavSide.saveDetected(ctx, null)
        assertEquals(NavSide.Mode.RIGHT, NavSide.controlSideMode(ctx))
        assertTrue(NavSide.isControlSideRight(ctx))

        NavSide.setControlSide(ctx, NavSide.Mode.LEFT)
        assertFalse(NavSide.isControlSideRight(ctx))
    }

    @Test
    fun `gear context policy resolves park driving reverse and disabled states`() {
        assertEquals(
            GearContextPolicy.ContextMode.PARK,
            GearContextPolicy.resolve(VehicleContextBus.GEAR_PARK, autoEnabled = true, reverseYield = false),
        )
        assertEquals(
            GearContextPolicy.ContextMode.DRIVING,
            GearContextPolicy.resolve(VehicleContextBus.GEAR_DRIVE, autoEnabled = true, reverseYield = false),
        )
        assertEquals(
            GearContextPolicy.ContextMode.REVERSE,
            GearContextPolicy.resolve(VehicleContextBus.GEAR_REVERSE, autoEnabled = true, reverseYield = false),
        )
        // Reverse hard-yield wins even when auto-context is toggled off
        assertEquals(
            GearContextPolicy.ContextMode.REVERSE,
            GearContextPolicy.resolve(VehicleContextBus.GEAR_DRIVE, autoEnabled = false, reverseYield = true),
        )
        assertEquals(
            GearContextPolicy.ContextMode.DEFAULT,
            GearContextPolicy.resolve(VehicleContextBus.GEAR_DRIVE, autoEnabled = false, reverseYield = false),
        )
    }

    @Test
    fun `charging eta pill and drive battery preheat policies`() {
        assertTrue(GearContextPolicy.showChargingEtaPill(isCharging = true, gearRaw = VehicleContextBus.GEAR_DRIVE))
        assertTrue(GearContextPolicy.showChargingEtaPill(isCharging = false, gearRaw = VehicleContextBus.GEAR_PARK))
        assertFalse(GearContextPolicy.showChargingEtaPill(isCharging = false, gearRaw = VehicleContextBus.GEAR_DRIVE))
        assertTrue(GearContextPolicy.allowBatteryPreHeat(hasBatteryHeating = true))
        assertFalse(GearContextPolicy.allowBatteryPreHeat(hasBatteryHeating = false))
    }

    @Test
    fun `media mini player formats text-only track metadata cleanly`() {
        assertEquals(
            "Midnight City · M83",
            MediaMiniPlayerController.formatLine(
                MediaMiniPlayerController.TrackInfo("Midnight City", "M83", playing = true, hasSession = true),
                "Media",
            ),
        )
        assertEquals(
            "Podcast Ep 1",
            MediaMiniPlayerController.formatLine(
                MediaMiniPlayerController.TrackInfo("Podcast Ep 1", "", playing = false, hasSession = true),
                "Media",
            ),
        )
        assertEquals(
            "Media",
            MediaMiniPlayerController.formatLine(
                MediaMiniPlayerController.TrackInfo("", "", playing = false, hasSession = false),
                "Media",
            ),
        )
    }

    @Test
    fun `cabin airflow thermal stops and fan speed scaling`() {
        assertArrayEquals(Mg4CabinAirflowOverlayView.STOPS_HEATING, Mg4CabinAirflowOverlayView.thermalStops(24))
        assertArrayEquals(Mg4CabinAirflowOverlayView.STOPS_COOLING, Mg4CabinAirflowOverlayView.thermalStops(19))
        assertArrayEquals(Mg4CabinAirflowOverlayView.STOPS_AMBIENT, Mg4CabinAirflowOverlayView.thermalStops(21))

        assertEquals(0, Mg4CabinAirflowOverlayView.effectiveFanLevel(0))
        assertEquals(3, Mg4CabinAirflowOverlayView.effectiveFanLevel(15))
        assertEquals(7, Mg4CabinAirflowOverlayView.effectiveFanLevel(9))
        assertEquals(0f, Mg4CabinAirflowOverlayView.speedDpPerSec(0), 0.01f)
        assertTrue(Mg4CabinAirflowOverlayView.speedDpPerSec(7) > Mg4CabinAirflowOverlayView.speedDpPerSec(1))
    }
}
