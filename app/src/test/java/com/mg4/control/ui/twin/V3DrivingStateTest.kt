package com.mg4.control.ui.twin

import com.mg4.control.service.VehicleContextBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class V3DrivingStateTest {

    @Test
    fun `wheel motion-blur swap enforces 31 up and 27 down hysteresis`() {
        var blurred = false
        blurred = V3DrivingState.resolveWheelBlur(29.5f, blurred)
        assertFalse(blurred)
        blurred = V3DrivingState.resolveWheelBlur(30.9f, blurred)
        assertFalse(blurred)
        blurred = V3DrivingState.resolveWheelBlur(31.0f, blurred)
        assertTrue(blurred)

        // Stays blurred inside hysteresis band [27..31)
        blurred = V3DrivingState.resolveWheelBlur(30.0f, blurred)
        assertTrue(blurred)
        blurred = V3DrivingState.resolveWheelBlur(27.0f, blurred)
        assertTrue(blurred)

        // Drops out below 27 km/h
        blurred = V3DrivingState.resolveWheelBlur(26.9f, blurred)
        assertFalse(blurred)
    }

    @Test
    fun `wheel angular integration matches tire radius physics`() {
        // v = 3.6 km/h = 1.0 m/s, r = 0.3505 m -> omega = 2.853067 rad/s -> ~163.47 deg/s
        val next = V3DrivingState.advanceWheelAngleDeg(0f, speedKmh = 3.6f, dtSec = 1.0f, tireRadiusM = 0.3505f)
        assertEquals(163.47f, next, 0.2f)

        // Zero speed does not advance
        assertEquals(42f, V3DrivingState.advanceWheelAngleDeg(42f, 0f, 0.5f), 0.001f)

        // Wraps cleanly within [0, 360)
        val wrapped = V3DrivingState.advanceWheelAngleDeg(350f, speedKmh = 36f, dtSec = 0.1f, tireRadiusM = 0.3505f)
        assertTrue(wrapped in 0f..360f)
    }

    @Test
    fun `exterior mode resolves Parked vs Driving vs Cruising from gear and zoom flags`() {
        assertEquals(ExteriorMode.PARKED, V3DrivingState.resolveExteriorMode(null, manualCruiseZoom = true, autoCruiseZoomActive = true))
        assertEquals(ExteriorMode.PARKED, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_PARK, manualCruiseZoom = true, autoCruiseZoomActive = false))
        assertEquals(ExteriorMode.PARKED, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_REVERSE, manualCruiseZoom = true, autoCruiseZoomActive = false))
        assertEquals(ExteriorMode.DRIVING, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_DRIVE, manualCruiseZoom = false, autoCruiseZoomActive = false))
        assertEquals(ExteriorMode.CRUISING_WHEEL, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_DRIVE, manualCruiseZoom = true, autoCruiseZoomActive = false))
        assertEquals(ExteriorMode.CRUISING_WHEEL, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_DRIVE, manualCruiseZoom = false, autoCruiseZoomActive = true))
    }

    @Test
    fun `micro-dolly frame indexer maps 200ms forward and reverse cleanly`() {
        assertEquals(0, V3DrivingState.dollyFrameIndex(0L, 200L, 6, reverse = false))
        assertEquals(3, V3DrivingState.dollyFrameIndex(100L, 200L, 6, reverse = false))
        assertEquals(5, V3DrivingState.dollyFrameIndex(199L, 200L, 6, reverse = false))
        assertNull(V3DrivingState.dollyFrameIndex(200L, 200L, 6, reverse = false))

        assertEquals(5, V3DrivingState.dollyFrameIndex(0L, 200L, 6, reverse = true))
        assertEquals(0, V3DrivingState.dollyFrameIndex(199L, 200L, 6, reverse = true))
        assertNull(V3DrivingState.dollyFrameIndex(200L, 200L, 6, reverse = true))
    }

    @Test
    fun `AutoCruiseZoomTracker triggers after 2s above 50 kmh and exits on tap, brake, or decel`() {
        val tracker = V3DrivingState.AutoCruiseZoomTracker()

        // Disabled -> never triggers
        assertFalse(tracker.update(0L, 80f, braking = false, enabled = false, inDriveGear = true))

        // Enabled -> requires 2000ms sustained >= 50 km/h
        assertFalse(tracker.update(1000L, 55f, braking = false, enabled = true, inDriveGear = true))
        assertFalse(tracker.update(2500L, 60f, braking = false, enabled = true, inDriveGear = true))
        assertTrue(tracker.update(3000L, 60f, braking = false, enabled = true, inDriveGear = true))

        // Braking exits immediately
        assertFalse(tracker.update(3500L, 58f, braking = true, enabled = true, inDriveGear = true))

        // Re-sustain triggers again
        assertFalse(tracker.update(4000L, 62f, braking = false, enabled = true, inDriveGear = true))
        assertTrue(tracker.update(6100L, 62f, braking = false, enabled = true, inDriveGear = true))

        // Tap dismisses until speed drops below 45 km/h
        tracker.dismissByTap()
        assertFalse(tracker.update(9000L, 70f, braking = false, enabled = true, inDriveGear = true))
        assertFalse(tracker.update(9500L, 40f, braking = false, enabled = true, inDriveGear = true))
        assertFalse(tracker.update(10000L, 60f, braking = false, enabled = true, inDriveGear = true))
        assertTrue(tracker.update(12100L, 60f, braking = false, enabled = true, inDriveGear = true))

        // Deceleration below 45 exits
        assertFalse(tracker.update(12500L, 44f, braking = false, enabled = true, inDriveGear = true))
    }
}
