package com.mg4.control.service

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import androidx.test.core.app.ApplicationProvider
import com.mg4.control.R
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.model.BatteryHealthAnalyzer
import com.mg4.control.model.ClusterModule
import com.mg4.control.model.Mg4CarColor
import com.mg4.control.model.PackSample
import com.mg4.control.model.TurnSignal
import com.mg4.control.shortcut.ShortcutAction
import com.mg4.control.ui.ShortcutCatalog
import com.mg4.control.ui.ShortcutIcons
import com.mg4.control.ui.widget.BatteryHealthChartView
import com.mg4.control.ui.widget.ClusterGaugeView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Phase2And3IntegrationTest {

    @Test
    fun `blind spot monitor requires highway speed and yields immediately in reverse`() {
        assertEquals(
            BlindSpotMonitor.Side.OFF,
            BlindSpotMonitor.resolveBlindSpotSide(TurnSignal.LEFT, 80f, enabled = false, reverseYield = false),
        )
        assertEquals(
            BlindSpotMonitor.Side.OFF,
            BlindSpotMonitor.resolveBlindSpotSide(TurnSignal.LEFT, 35f, enabled = true, reverseYield = false),
        )
        assertEquals(
            BlindSpotMonitor.Side.LEFT,
            BlindSpotMonitor.resolveBlindSpotSide(TurnSignal.LEFT, 70f, enabled = true, reverseYield = false),
        )
        assertEquals(
            BlindSpotMonitor.Side.RIGHT,
            BlindSpotMonitor.resolveBlindSpotSide(TurnSignal.RIGHT, 110f, enabled = true, reverseYield = false),
        )
        // Reverse / OEM 360 AVM hard-yield always wins
        assertEquals(
            BlindSpotMonitor.Side.OFF,
            BlindSpotMonitor.resolveBlindSpotSide(TurnSignal.LEFT, 80f, enabled = true, reverseYield = true),
        )
        assertEquals(
            BlindSpotMonitor.Side.OFF,
            BlindSpotMonitor.resolveBlindSpotSide(TurnSignal.HAZARD, 80f, enabled = true, reverseYield = false),
        )
    }

    @Test
    fun `dashcam event trigger shortcut action is registered in catalog and icons`() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        assertEquals(ShortcutAction.DASHCAM_EVENT_TRIGGER, ShortcutAction.fromId(59))
        assertTrue(ShortcutIcons.of(ShortcutAction.DASHCAM_EVENT_TRIGGER) != 0)
        assertTrue(ShortcutCatalog.items(ctx).any { it.action == ShortcutAction.DASHCAM_EVENT_TRIGGER })
    }

    @Test
    fun `media track progress fraction clamps cleanly`() {
        assertEquals(0f, MediaMiniPlayerController.TrackInfo("A", "B", true, true, null, 0L, 0L).progressFraction, 0.001f)
        assertEquals(0.5f, MediaMiniPlayerController.TrackInfo("A", "B", true, true, null, 60_000L, 120_000L).progressFraction, 0.001f)
        assertEquals(1f, MediaMiniPlayerController.TrackInfo("A", "B", true, true, null, 200_000L, 120_000L).progressFraction, 0.001f)
    }

    @Test
    fun `battery health bands exports and canvas chart render cleanly in both modes`() {
        assertEquals(BatteryHealthAnalyzer.CellHealthBand.HEALTHY, BatteryHealthAnalyzer.cellHealthBand(14f))
        assertEquals(BatteryHealthAnalyzer.CellHealthBand.BALANCE_RECOMMENDED, BatteryHealthAnalyzer.cellHealthBand(28f))
        assertEquals(BatteryHealthAnalyzer.CellHealthBand.WEAK_CELL_WARNING, BatteryHealthAnalyzer.cellHealthBand(45f))

        val samples = listOf(
            PackSample(1000L, 382f, 5f, socPercent = 80f),
            PackSample(2000L, 376f, 80f, socPercent = 79f),
            PackSample(3000L, 370f, 155f, socPercent = 78f),
        )
        val repNoCells = BatteryHealthAnalyzer.buildReport(samples, cellDeltaMv = null)
        val repWithCells = BatteryHealthAnalyzer.buildReport(samples, cellDeltaMv = 14f)

        val json = BatteryHealthAnalyzer.formatJsonExport(repWithCells, samples)
        assertTrue(json.contains("\"cellBalanceDeltaMv\": 14.00"))
        val csv = BatteryHealthAnalyzer.formatCsvExport(samples)
        assertTrue(csv.startsWith("timestamp_ms,voltage_v,current_a,load_kw,soc_pct"))
        val html = BatteryHealthAnalyzer.formatHtmlExport(repWithCells)
        assertTrue(html.contains("<!doctype html>"))
        assertTrue(html.contains("14.0 mV"))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val chart = BatteryHealthChartView(ctx)
        chart.measure(
            View.MeasureSpec.makeMeasureSpec(800, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(320, View.MeasureSpec.EXACTLY),
        )
        chart.layout(0, 0, 800, 320)
        val bmp = Bitmap.createBitmap(800, 320, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        chart.setData(repNoCells, samples)
        chart.draw(canvas)
        chart.setData(repWithCells, samples)
        chart.draw(canvas)
        bmp.recycle()
    }

    @Test
    fun `cluster gauge syncs all car paint colors readably and draws birds-eye closure takeover`() {
        for (color in Mg4CarColor.entries) {
            val accent = ClusterGaugeView.readableClusterAccent(color.swatchColor)
            val hsv = FloatArray(3)
            Color.colorToHSV(accent, hsv)
            assertTrue("Accent for $color should stay readable on dark cluster", hsv[2] >= 0.58f)
        }
        assertFalse(ClusterGaugeView.hasAnyClosureOpen(MG4Hardware.ClosureStates()))
        assertTrue(ClusterGaugeView.hasAnyClosureOpen(MG4Hardware.ClosureStates(fl = true)))
        assertTrue(ClusterGaugeView.hasAnyClosureOpen(MG4Hardware.ClosureStates(boot = true)))

        val ctx = ApplicationProvider.getApplicationContext<Context>()
        ctx.setTheme(R.style.Theme_MG4Control)
        val gauge = ClusterGaugeView(ctx)
        gauge.measure(
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(260, View.MeasureSpec.EXACTLY),
        )
        gauge.layout(0, 0, 260, 260)
        val bmp = Bitmap.createBitmap(260, 260, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)

        // Normal power gauge with Hunter Green accent
        gauge.montrer(
            ClusterGaugeView.Contenu(
                module = ClusterModule.POWER,
                kw = 24.5f,
                kmh = 65f,
                pastille = null,
                moyenneWhKm = 165f,
                recupWh = 220f,
                carAccentColor = Mg4CarColor.HUNTER_GREEN.swatchColor,
                closures = MG4Hardware.ClosureStates(),
                socPct = 74f,
            ),
            animationMs = 0L,
        )
        gauge.draw(canvas)

        // Bird's-Eye Takeover when FL door + boot are open
        gauge.montrer(
            ClusterGaugeView.Contenu(
                module = ClusterModule.POWER,
                kw = -6.2f,
                kmh = 0f,
                pastille = null,
                moyenneWhKm = 165f,
                recupWh = 220f,
                carAccentColor = Mg4CarColor.ORANGE.swatchColor,
                closures = MG4Hardware.ClosureStates(fl = true, boot = true),
                socPct = 74f,
            ),
            animationMs = 0L,
        )
        gauge.draw(canvas)
        bmp.recycle()
    }
}
