package com.mg4.control.service

import android.os.Looper
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28])
class VehicleContextBusTest {

    @Before
    fun setUp() {
        VehicleContextBus.resetForTest()
    }

    @After
    fun tearDown() {
        VehicleContextBus.resetForTest()
    }

    @Test
    fun `reverse gear and oem 360 camera packages trigger hard-yield`() {
        assertTrue(VehicleContextBus.isReverseGear(VehicleContextBus.GEAR_REVERSE))
        assertFalse(VehicleContextBus.isReverseGear(VehicleContextBus.GEAR_PARK))
        assertFalse(VehicleContextBus.isReverseGear(VehicleContextBus.GEAR_DRIVE))
        assertFalse(VehicleContextBus.isReverseGear(null))

        assertTrue(VehicleContextBus.isOemCameraPackage("com.saicmotor.avm"))
        assertTrue(VehicleContextBus.isOemCameraPackage("com.saicmotor.camera"))
        assertTrue(VehicleContextBus.isOemCameraPackage("com.saic.surroundview"))
        assertFalse(VehicleContextBus.isOemCameraPackage("com.mg4.control"))
        assertFalse(VehicleContextBus.isOemCameraPackage("com.waze"))
        assertFalse(VehicleContextBus.isOemCameraPackage(null))

        assertTrue(VehicleContextBus.shouldYield(VehicleContextBus.GEAR_REVERSE, "com.mg4.control"))
        assertTrue(VehicleContextBus.shouldYield(VehicleContextBus.GEAR_DRIVE, "com.saicmotor.avm"))
        assertFalse(VehicleContextBus.shouldYield(VehicleContextBus.GEAR_DRIVE, "com.mg4.control"))
    }

    @Test
    fun `suspend-to-ram wake detection requires minimum deep-sleep gap`() {
        assertNull(VehicleContextBus.detectSuspendWake(previousGapMs = 10_000L, currentGapMs = 40_000L))
        assertEquals(60_000L, VehicleContextBus.detectSuspendWake(previousGapMs = 10_000L, currentGapMs = 70_000L))
        assertEquals(300_000L, VehicleContextBus.detectSuspendWake(previousGapMs = 0L, currentGapMs = 300_000L))
    }

    @Test
    fun `bus dispatches reverse yield, gear transitions, and suspend wake to listeners`() {
        val yields = mutableListOf<Boolean>()
        val gears = mutableListOf<Pair<Int?, Float?>>()
        val wakes = mutableListOf<Long>()
        val listener = object : VehicleContextBus.Listener {
            override fun onReverseYieldChanged(yielding: Boolean) { yields += yielding }
            override fun onGearChanged(gearRaw: Int?, speedKmh: Float?) { gears += (gearRaw to speedKmh) }
            override fun onSuspendWake(sleepDurationMs: Long) { wakes += sleepDurationMs }
        }
        VehicleContextBus.addListener(listener)

        VehicleContextBus.dispatchStateForTest(VehicleContextBus.GEAR_PARK, 0f, "com.mg4.control")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(VehicleContextBus.inReverseYield)
        assertEquals(listOf(VehicleContextBus.GEAR_PARK to 0f), gears)
        assertTrue(yields.isEmpty())

        VehicleContextBus.dispatchStateForTest(VehicleContextBus.GEAR_REVERSE, 3f, "com.mg4.control")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(VehicleContextBus.inReverseYield)
        assertEquals(listOf(true), yields)

        VehicleContextBus.dispatchStateForTest(VehicleContextBus.GEAR_DRIVE, 15f, "com.mg4.control")
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(VehicleContextBus.inReverseYield)
        assertEquals(listOf(true, false), yields)
        assertEquals(3, gears.size)

        // OEM 360 camera while in Drive still yields
        VehicleContextBus.dispatchStateForTest(VehicleContextBus.GEAR_DRIVE, 5f, "com.saicmotor.avm")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(VehicleContextBus.inReverseYield)
        assertEquals(listOf(true, false, true), yields)

        // Suspend-to-RAM wake event
        assertNull(VehicleContextBus.dispatchWakeForTest(1_000L, 10_000L))
        assertEquals(120_000L, VehicleContextBus.dispatchWakeForTest(1_000L, 121_000L))
        assertEquals(listOf(120_000L), wakes)

        VehicleContextBus.removeListener(listener)
    }
}
