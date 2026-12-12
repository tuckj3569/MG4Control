package com.mg4.control.debug

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.mg4.control.model.BatteryHealthAnalyzer
import com.mg4.control.model.Mg4CarColor
import com.mg4.control.model.PackSample
import com.mg4.control.ui.twin.ExteriorMode
import com.mg4.control.ui.twin.V3AssetPackLoader
import com.mg4.control.ui.twin.V3DrivingState
import com.mg4.control.service.VehicleContextBus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class DebugAndAssetPackTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var ctx: Context

    @Before
    fun setup() {
        ctx = ApplicationProvider.getApplicationContext()
        ctx.getSharedPreferences("mg4_settings", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun `debug mode defaults off and parses proc stat cpu delta`() {
        assertFalse(DebugModeManager.isEnabled(ctx))
        DebugModeManager.setEnabled(ctx, true)
        assertTrue(DebugModeManager.isEnabled(ctx))
        DebugModeManager.setEnabled(ctx, false)
        assertFalse(DebugModeManager.isEnabled(ctx))

        val s1 = DebugModeManager.parseProcStatCpu("cpu  1000 0 500 8500 0 0 0 0 0 0")
        val s2 = DebugModeManager.parseProcStatCpu("cpu  1250 0 750 9000 0 0 0 0 0 0")
        assertNotNull(s1)
        assertNotNull(s2)
        // dTotal = 1000, dIdle = 500 -> 50% CPU
        assertEquals(50f, DebugModeManager.computeCpuPercent(s1!!, s2!!)!!, 0.1f)
        assertNull(DebugModeManager.parseProcStatCpu("not_a_cpu_line"))
    }

    @Test
    fun `battery health analyzer computes DCIR slope and adapts when cell VHAL absent`() {
        val idle = listOf(
            PackSample(1L, 380.0f, 1.0f, socPercent = 70f),
            PackSample(2L, 379.9f, 3.0f, socPercent = 70f),
        )
        assertNull(BatteryHealthAnalyzer.estimateInternalResistanceMohm(idle))

        // Synthetic 80 mOhm pack: V = 380 - 0.08 * I
        val loaded = listOf(
            PackSample(1L, 380.0f, 0f, socPercent = 75f),
            PackSample(2L, 376.0f, 50f, socPercent = 75f),
            PackSample(3L, 372.0f, 100f, socPercent = 74.8f),
        )
        val dcir = BatteryHealthAnalyzer.estimateInternalResistanceMohm(loaded)
        assertNotNull(dcir)
        assertEquals(80f, dcir!!, 1.0f)

        val reportNoCells = BatteryHealthAnalyzer.buildReport(loaded, nominalKwh = 61.7f, cellDeltaMv = null)
        assertEquals(8.0f, reportNoCells.voltageSagAt100A!!, 0.2f)
        assertNull(reportNoCells.cellBalanceDeltaMv)
        assertTrue(reportNoCells.cellBalanceSource.contains("no cell VHAL"))
        val export = BatteryHealthAnalyzer.formatExport(reportNoCells)
        assertTrue(export.contains("80.0 mOhm"))
        assertTrue(export.contains("Not exposed by firmware"))

        val reportWithCells = BatteryHealthAnalyzer.buildReport(loaded, nominalKwh = 61.7f, cellDeltaMv = 14f)
        assertEquals(14f, reportWithCells.cellBalanceDeltaMv!!, 0.01f)
        assertEquals("BMS cell delta", reportWithCells.cellBalanceSource)
    }

    @Test
    fun `v3 asset pack loader validates pack ids paths and install status`() {
        assertTrue(V3AssetPackLoader.isValidPackId("hunter_green_gwh"))
        assertFalse(V3AssetPackLoader.isValidPackId("../escape"))
        assertTrue(V3AssetPackLoader.isValidRelativeFile("drive_body_dark.webp"))
        assertFalse(V3AssetPackLoader.isValidRelativeFile("../secret.txt"))

        val root = tempFolder.newFolder("assets")
        assertEquals(V3AssetPackLoader.PackInstallStatus.BUNDLED, V3AssetPackLoader.inspectPackStatus(Mg4CarColor.ORANGE, root))
        assertEquals(V3AssetPackLoader.PackInstallStatus.NOT_INSTALLED, V3AssetPackLoader.inspectPackStatus(Mg4CarColor.HUNTER_GREEN, root))

        val packDir = File(root, Mg4CarColor.HUNTER_GREEN.packId).apply { mkdirs() }
        val partial = File(packDir, "drive_body_dark.webp").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        assertEquals(partial.canonicalFile, V3AssetPackLoader.resolveExternalFile(Mg4CarColor.HUNTER_GREEN.packId, "drive_body_dark.webp", root))
        assertEquals(V3AssetPackLoader.PackInstallStatus.PARTIAL, V3AssetPackLoader.inspectPackStatus(Mg4CarColor.HUNTER_GREEN, root))

        // V3DrivingState wheel blur hysteresis & exterior mode
        assertFalse(V3DrivingState.resolveWheelBlur(30f, currentlyBlurred = false))
        assertTrue(V3DrivingState.resolveWheelBlur(31f, currentlyBlurred = false))
        assertTrue(V3DrivingState.resolveWheelBlur(27f, currentlyBlurred = true))
        assertFalse(V3DrivingState.resolveWheelBlur(26.9f, currentlyBlurred = true))
        assertEquals(ExteriorMode.PARKED, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_PARK, false, false))
        assertEquals(ExteriorMode.DRIVING, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_DRIVE, false, false))
        assertEquals(ExteriorMode.CRUISING_WHEEL, V3DrivingState.resolveExteriorMode(VehicleContextBus.GEAR_DRIVE, true, false))
    }
}
