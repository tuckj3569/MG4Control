package com.mg4.control.model

import java.util.Locale
import kotlin.math.abs

/**
 * Adaptive Battery Health Report model (WS 12).
 *
 * Uses HV Pack Voltage (`0x2160f406`) and Pack Current (`0x2160f407`) load transitions to estimate
 * DC internal resistance (`ΔV / ΔI`, in mΩ) and voltage sag at 100 A. When the head unit firmware
 * exposes individual cell voltage deltas, those are included directly; otherwise the report adapts
 * gracefully to load-sag & charge-curve consistency without fabricating unsupported metrics.
 */
data class PackSample(
    val timestampMs: Long,
    val voltageV: Float,
    val currentA: Float,
    val socPercent: Float? = null,
    val packTempC: Float? = null,
)

data class BatteryHealthReport(
    val timestampMs: Long,
    val sampleCount: Int,
    val socPercent: Float?,
    val packVoltageV: Float?,
    val packCurrentA: Float?,
    val estimatedResistanceMohm: Float?,
    val voltageSagAt100A: Float?,
    val cellBalanceDeltaMv: Float?,
    val cellBalanceSource: String,
    val estimatedUsableKwh: Float?,
    val summaryLine: String,
)

object BatteryHealthAnalyzer {

    /** Minimum current span (A) required for a meaningful DCIR (ΔV / ΔI) estimate. */
    const val MIN_CURRENT_SPAN_A = 15f

    /** Default MG4 Essence 64 usable pack capacity (kWh). */
    const val DEFAULT_NOMINAL_KWH = 61.7f

    /**
     * Estimates DC internal resistance in milliohms (`mΩ`) via least-squares slope of `V(I)` across
     * valid samples. Returns `null` if fewer than 2 samples or if current spread is below
     * [MIN_CURRENT_SPAN_A] (avoids division by noise at idle).
     */
    fun estimateInternalResistanceMohm(samples: List<PackSample>): Float? {
        val valid = samples.filter {
            it.voltageV.isFinite() && it.voltageV in 200f..500f &&
                it.currentA.isFinite() && abs(it.currentA) <= 600f
        }
        if (valid.size < 2) return null

        val minI = valid.minOf { it.currentA }
        val maxI = valid.maxOf { it.currentA }
        if (maxI - minI < MIN_CURRENT_SPAN_A) return null

        val meanI = valid.map { it.currentA.toDouble() }.average()
        val meanV = valid.map { it.voltageV.toDouble() }.average()
        var num = 0.0
        var den = 0.0
        for (s in valid) {
            val di = s.currentA - meanI
            val dv = s.voltageV - meanV
            num += di * dv
            den += di * di
        }
        if (den <= 1e-6) return null
        val resistanceOhms = abs(num / den)
        val mohm = (resistanceOhms * 1000.0).toFloat()
        return mohm.takeIf { it.isFinite() && it in 5f..500f }
    }

    fun buildReport(
        samples: List<PackSample>,
        nominalKwh: Float = DEFAULT_NOMINAL_KWH,
        cellDeltaMv: Float? = null,
        nowMs: Long = System.currentTimeMillis(),
    ): BatteryHealthReport {
        val latest = samples.lastOrNull()
        val dcirMohm = estimateInternalResistanceMohm(samples)
        val sag100A = dcirMohm?.let { (it / 1000f) * 100f }
        val usable = latest?.socPercent?.takeIf { it in 0f..100f }?.let { nominalKwh * (it / 100f) }
        val cellSource = if (cellDeltaMv != null && cellDeltaMv.isFinite()) {
            "BMS cell delta"
        } else {
            "Load sag model (no cell VHAL)"
        }
        val summary = buildString {
            append("SoC ")
            append(latest?.socPercent?.let { String.format(Locale.US, "%.1f%%", it) } ?: "—")
            append(" · ")
            append(latest?.voltageV?.let { String.format(Locale.US, "%.1f V", it) } ?: "— V")
            if (dcirMohm != null) {
                append(String.format(Locale.US, " · DCIR %.0f mΩ", dcirMohm))
            }
            if (cellDeltaMv != null && cellDeltaMv.isFinite()) {
                append(String.format(Locale.US, " · ΔCell %.0f mV", cellDeltaMv))
            }
        }
        return BatteryHealthReport(
            timestampMs = nowMs,
            sampleCount = samples.size,
            socPercent = latest?.socPercent,
            packVoltageV = latest?.voltageV,
            packCurrentA = latest?.currentA,
            estimatedResistanceMohm = dcirMohm,
            voltageSagAt100A = sag100A,
            cellBalanceDeltaMv = cellDeltaMv?.takeIf { it.isFinite() },
            cellBalanceSource = cellSource,
            estimatedUsableKwh = usable,
            summaryLine = summary,
        )
    }

    fun formatExport(report: BatteryHealthReport): String = buildString {
        appendLine("=== MG4Control Battery Health Report ===")
        appendLine("Timestamp (ms): ${report.timestampMs}")
        appendLine("Samples analyzed: ${report.sampleCount}")
        appendLine("SoC: ${report.socPercent?.let { String.format(Locale.US, "%.1f %%", it) } ?: "N/A"}")
        appendLine("HV Pack Voltage: ${report.packVoltageV?.let { String.format(Locale.US, "%.2f V", it) } ?: "N/A"}")
        appendLine("HV Pack Current: ${report.packCurrentA?.let { String.format(Locale.US, "%.2f A", it) } ?: "N/A"}")
        appendLine("Est. Remaining Energy: ${report.estimatedUsableKwh?.let { String.format(Locale.US, "%.2f kWh", it) } ?: "N/A"}")
        appendLine("Est. Internal Resistance (DCIR): ${report.estimatedResistanceMohm?.let { String.format(Locale.US, "%.1f mOhm", it) } ?: "Insufficient load delta (drive/charge to sample)"}")
        appendLine("Voltage Sag @ 100A: ${report.voltageSagAt100A?.let { String.format(Locale.US, "%.2f V", it) } ?: "N/A"}")
        appendLine("Cell Balance Delta: ${report.cellBalanceDeltaMv?.let { String.format(Locale.US, "%.1f mV", it) } ?: "Not exposed by firmware"} [${report.cellBalanceSource}]")
    }

    enum class CellHealthBand { HEALTHY, BALANCE_RECOMMENDED, WEAK_CELL_WARNING }

    /** WS 12 thresholds: <20 mV green, 20-40 mV amber, >40 mV red. */
    fun cellHealthBand(deltaMv: Float): CellHealthBand = when {
        deltaMv < 20f -> CellHealthBand.HEALTHY
        deltaMv <= 40f -> CellHealthBand.BALANCE_RECOMMENDED
        else -> CellHealthBand.WEAK_CELL_WARNING
    }

    fun formatJsonExport(report: BatteryHealthReport, samples: List<PackSample>): String = buildString {
        fun num(v: Float?): String = v?.takeIf { it.isFinite() }?.let { String.format(Locale.US, "%.2f", it) } ?: "null"
        append("{\n")
        append("  \"timestampMs\": ${report.timestampMs},\n")
        append("  \"sampleCount\": ${report.sampleCount},\n")
        append("  \"socPercent\": ${num(report.socPercent)},\n")
        append("  \"packVoltageV\": ${num(report.packVoltageV)},\n")
        append("  \"packCurrentA\": ${num(report.packCurrentA)},\n")
        append("  \"estimatedUsableKwh\": ${num(report.estimatedUsableKwh)},\n")
        append("  \"estimatedResistanceMohm\": ${num(report.estimatedResistanceMohm)},\n")
        append("  \"voltageSagAt100A\": ${num(report.voltageSagAt100A)},\n")
        append("  \"cellBalanceDeltaMv\": ${num(report.cellBalanceDeltaMv)},\n")
        append("  \"cellBalanceSource\": \"${report.cellBalanceSource.replace("\"", "'")}\",\n")
        append("  \"samples\": [\n")
        samples.forEachIndexed { idx, s ->
            val comma = if (idx < samples.lastIndex) "," else ""
            append("    {\"ts\":${s.timestampMs},\"v\":${num(s.voltageV)},\"a\":${num(s.currentA)},\"soc\":${num(s.socPercent)}}$comma\n")
        }
        append("  ]\n}\n")
    }

    fun formatCsvExport(samples: List<PackSample>): String = buildString {
        appendLine("timestamp_ms,voltage_v,current_a,load_kw,soc_pct")
        for (s in samples) {
            val kw = (s.voltageV * s.currentA) / 1000f
            val soc = s.socPercent?.let { String.format(Locale.US, "%.1f", it) } ?: ""
            appendLine(String.format(Locale.US, "%d,%.2f,%.2f,%.2f,%s", s.timestampMs, s.voltageV, s.currentA, kw, soc))
        }
    }

    fun formatHtmlExport(report: BatteryHealthReport): String = buildString {
        val dcirStr = report.estimatedResistanceMohm?.let { String.format(Locale.US, "%.1f m&Omega;", it) } ?: "N/A"
        val sagStr = report.voltageSagAt100A?.let { String.format(Locale.US, "%.2f V", it) } ?: "N/A"
        val cellStr = report.cellBalanceDeltaMv?.let { String.format(Locale.US, "%.1f mV", it) } ?: "Not exposed"
        append(
            """
            <!doctype html>
            <html lang="en"><head><meta charset="utf-8"><title>MG4Control Battery Health Report</title>
            <style>body{font-family:sans-serif;background:#0b0e14;color:#e2e8f0;padding:24px}table{border-collapse:collapse;width:100%;max-width:640px}td,th{border:1px solid #334155;padding:8px 12px;text-align:left}th{background:#1e293b}</style>
            </head><body>
            <h1>MG4Control Battery Health Report</h1>
            <p>${report.summaryLine}</p>
            <table>
            <tr><th>Metric</th><th>Value</th></tr>
            <tr><td>Samples Analyzed</td><td>${report.sampleCount}</td></tr>
            <tr><td>SoC</td><td>${report.socPercent?.let { String.format(Locale.US, "%.1f %%", it) } ?: "N/A"}</td></tr>
            <tr><td>HV Pack Voltage / Current</td><td>${report.packVoltageV?.let { String.format(Locale.US, "%.2f V", it) } ?: "N/A"} / ${report.packCurrentA?.let { String.format(Locale.US, "%.2f A", it) } ?: "N/A"}</td></tr>
            <tr><td>Estimated Usable Energy</td><td>${report.estimatedUsableKwh?.let { String.format(Locale.US, "%.2f kWh", it) } ?: "N/A"}</td></tr>
            <tr><td>Estimated Internal Resistance (DCIR)</td><td>$dcirStr</td></tr>
            <tr><td>Voltage Sag @ 100A</td><td>$sagStr</td></tr>
            <tr><td>Cell Balance Delta</td><td>$cellStr (${report.cellBalanceSource})</td></tr>
            </table>
            </body></html>
            """.trimIndent(),
        )
    }
}
