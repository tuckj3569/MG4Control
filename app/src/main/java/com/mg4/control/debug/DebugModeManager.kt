package com.mg4.control.debug

import android.app.ActivityManager
import android.content.Context
import com.mg4.control.hardware.EnergyReader
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.model.BatteryHealthAnalyzer
import com.mg4.control.model.BatteryHealthReport
import com.mg4.control.model.PackSample
import com.mg4.control.stats.StatsStore
import java.io.File
import java.util.Locale

/**
 * Opt-in Settings Debug Mode manager (WS 12).
 *
 * Strictly `false` by default with ZERO background polling overhead when disabled.
 * Diagnostics, `/proc/stat` CPU readings, RAM usage, and HV Pack voltage/current samples are
 * captured strictly on-demand while the user opens Live Diagnostics or Battery Health Report.
 */
object DebugModeManager {

    private const val PREFS = "mg4_settings"
    const val KEY_DEBUG_MODE = "debug_mode_enabled"
    private const val MAX_PACK_SAMPLES = 40

    data class CpuSample(val idle: Long, val total: Long)

    data class LiveDiagnostics(
        val cpuPercent: Float?,
        val ramUsedMb: Long,
        val ramTotalMb: Long,
        val socPercent: Float?,
        val packVoltageV: Float?,
        val packCurrentA: Float?,
        val estimatedUsableKwh: Float?,
        val gearRaw: Int?,
        val speedKmh: Float?,
    )

    private var lastCpuSample: CpuSample? = null
    private val packSamples = ArrayDeque<PackSample>(MAX_PACK_SAMPLES)

    fun isEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_DEBUG_MODE, false)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_DEBUG_MODE, enabled).apply()
        if (!enabled) {
            synchronized(packSamples) { packSamples.clear() }
            lastCpuSample = null
        }
    }

    /** Parses the first `cpu ...` line of `/proc/stat`. Pure helper for unit tests. */
    fun parseProcStatCpu(line: String?): CpuSample? {
        if (line.isNullOrBlank()) return null
        val tokens = line.trim().split(Regex("\\s+"))
        if (tokens.size < 5 || !tokens[0].startsWith("cpu")) return null
        val nums = tokens.drop(1).mapNotNull { it.toLongOrNull() }
        if (nums.size < 4) return null
        val idle = nums[3] + (nums.getOrNull(4) ?: 0L)
        val total = nums.sum()
        if (total <= 0L) return null
        return CpuSample(idle = idle, total = total)
    }

    fun computeCpuPercent(prev: CpuSample, curr: CpuSample): Float? {
        val dTotal = curr.total - prev.total
        val dIdle = curr.idle - prev.idle
        if (dTotal <= 0L) return null
        val busy = (dTotal - dIdle).coerceIn(0L, dTotal)
        return (busy * 100f) / dTotal.toFloat()
    }

    private fun readCpuPercent(): Float? {
        val line = runCatching { File("/proc/stat").bufferedReader().use { it.readLine() } }.getOrNull()
        val curr = parseProcStatCpu(line) ?: return null
        val prev = lastCpuSample
        lastCpuSample = curr
        return if (prev != null) computeCpuPercent(prev, curr) else null
    }

    /** Call off main thread (performs binder reads & `/proc/stat` read). */
    fun readLiveDiagnostics(ctx: Context): LiveDiagnostics {
        val am = ctx.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val mi = ActivityManager.MemoryInfo()
        var ramUsedMb = 0L
        var ramTotalMb = 0L
        if (am != null) {
            am.getMemoryInfo(mi)
            ramTotalMb = mi.totalMem / (1024L * 1024L)
            ramUsedMb = ((mi.totalMem - mi.availMem).coerceAtLeast(0L)) / (1024L * 1024L)
        }
        val cpu = readCpuPercent()
        val dbg = runCatching { EnergyReader.chargeDebug() }.getOrNull()
        val gear = runCatching { MG4Hardware.readGearRaw() }.getOrNull()
        val speed = runCatching { MG4Hardware.getVehicleSpeedKmh() }.getOrNull()
        val nominalKwh = runCatching { StatsStore(ctx).settings().effectiveCapacityKwh }.getOrNull()
            ?: BatteryHealthAnalyzer.DEFAULT_NOMINAL_KWH
        val usableKwh = dbg?.soc?.takeIf { it in 0f..100f }?.let { nominalKwh * (it / 100f) }

        if (dbg?.volts != null && dbg.amperes != null) {
            recordPackSample(
                PackSample(
                    timestampMs = System.currentTimeMillis(),
                    voltageV = dbg.volts,
                    currentA = dbg.amperes,
                    socPercent = dbg.soc,
                ),
            )
        }

        return LiveDiagnostics(
            cpuPercent = cpu,
            ramUsedMb = ramUsedMb,
            ramTotalMb = ramTotalMb,
            socPercent = dbg?.soc,
            packVoltageV = dbg?.volts,
            packCurrentA = dbg?.amperes,
            estimatedUsableKwh = usableKwh,
            gearRaw = gear,
            speedKmh = speed,
        )
    }

    fun recordPackSample(sample: PackSample) {
        synchronized(packSamples) {
            while (packSamples.size >= MAX_PACK_SAMPLES) {
                packSamples.removeFirst()
            }
            packSamples.addLast(sample)
        }
    }

    fun snapshotPackSamples(): List<PackSample> = synchronized(packSamples) { packSamples.toList() }

    fun buildBatteryHealthReport(ctx: Context): BatteryHealthReport {
        val dbg = runCatching { EnergyReader.chargeDebug() }.getOrNull()
        if (dbg?.volts != null && dbg.amperes != null) {
            recordPackSample(
                PackSample(
                    timestampMs = System.currentTimeMillis(),
                    voltageV = dbg.volts,
                    currentA = dbg.amperes,
                    socPercent = dbg.soc,
                ),
            )
        }
        val nominalKwh = runCatching { StatsStore(ctx).settings().effectiveCapacityKwh }.getOrNull()
            ?: BatteryHealthAnalyzer.DEFAULT_NOMINAL_KWH
        val snapshot = synchronized(packSamples) { packSamples.toList() }
        return BatteryHealthAnalyzer.buildReport(snapshot, nominalKwh = nominalKwh)
    }

    fun formatDiagnosticsText(d: LiveDiagnostics): String = buildString {
        appendLine("CPU: ${d.cpuPercent?.let { String.format(Locale.US, "%.1f %%", it) } ?: "sampling…"}")
        appendLine("RAM: ${d.ramUsedMb} / ${d.ramTotalMb} MB")
        appendLine("SoC: ${d.socPercent?.let { String.format(Locale.US, "%.1f %%", it) } ?: "—"}  ·  Usable: ${d.estimatedUsableKwh?.let { String.format(Locale.US, "%.1f kWh", it) } ?: "—"}")
        appendLine("HV Pack: ${d.packVoltageV?.let { String.format(Locale.US, "%.1f V", it) } ?: "—"}  /  ${d.packCurrentA?.let { String.format(Locale.US, "%.1f A", it) } ?: "—"}")
        appendLine("Gear raw: ${d.gearRaw ?: "—"}  ·  Speed: ${d.speedKmh?.let { String.format(Locale.US, "%.1f km/h", it) } ?: "—"}")
    }
}
