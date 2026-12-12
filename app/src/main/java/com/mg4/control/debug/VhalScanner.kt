package com.mg4.control.debug

import android.content.Context
import android.os.Environment
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.util.FirmwareInfo
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Hybrid VHAL + SAIC Katman 4/5 scanner (WS 12).
 *
 * Enumerates readable `CarPropertyManager`, `CarBMSManager`, and `AAD` property IDs plus probes
 * SAIC vendor SDK managers (`VehicleSettingManager`, `VehicleConditionManager`) via safe
 * reflection, then exports a timestamped report to USB storage (or Downloads fallback).
 */
object VhalScanner {

    private const val TAG = "MG4_VHAL_SCAN"

    data class ScanResult(
        val propertyCount: Int,
        val katmanHits: Int,
        val savedPath: String?,
        val reportText: String,
    )

    fun scanAndExport(ctx: Context): ScanResult {
        val sb = StringBuilder()
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        sb.appendLine("=== MG4Control Hybrid VHAL & SAIC Katman Scan ===")
        sb.appendLine("Timestamp: $stamp")
        sb.appendLine("Firmware: ${runCatching { FirmwareInfo.getGeneration().name }.getOrDefault("UNKNOWN")}")
        sb.appendLine()

        var propCount = 0
        val car = MG4Hardware.car()
        val cpm = MG4Hardware.carPropertyManager()

        sb.appendLine("--- CarPropertyManager.getPropertyList() ---")
        propCount += dumpPropertyList(cpm, sb)

        for (mgrName in listOf("bms", "advanced_assisted_driving", "hvac", "cabin")) {
            val mgr = car?.let {
                runCatching { it.javaClass.getMethod("getCarManager", String::class.java).invoke(it, mgrName) }.getOrNull()
            }
            if (mgr != null) {
                sb.appendLine()
                sb.appendLine("--- CarManager[$mgrName] (${mgr.javaClass.name}) ---")
                propCount += dumpPropertyList(mgr, sb)
            }
        }

        sb.appendLine()
        sb.appendLine("--- SAIC Katman 4/5 SDK Reflection Probe ---")
        val katmanClasses = listOf(
            "com.saicmotor.sdk.vehiclesetting.VehicleSettingManager",
            "com.saicmotor.sdk.vehiclecondition.VehicleConditionManager",
            "com.saicmotor.sdk.car.SaicCarManager",
            "com.saicmotor.sdk.hvac.HvacManager",
        )
        var katmanHits = 0
        for (clsName in katmanClasses) {
            val cls = runCatching { Class.forName(clsName) }.getOrNull()
            if (cls != null) {
                katmanHits++
                val methods = cls.declaredMethods.map { it.name }.distinct().sorted().take(40)
                sb.appendLine("FOUND $clsName (${cls.declaredMethods.size} methods): ${methods.joinToString(", ")}")
            } else {
                sb.appendLine("ABSENT $clsName")
            }
        }

        val text = sb.toString()
        val saved = exportTextFile(ctx, "mg4_vhal_scan_$stamp.txt", text)
        AppLogger.i(TAG, "VHAL scan done: props=$propCount katman=$katmanHits file=${saved ?: "none"}")
        return ScanResult(propCount, katmanHits, saved, text)
    }

    private fun dumpPropertyList(manager: Any?, sb: StringBuilder): Int {
        if (manager == null) {
            sb.appendLine("(manager unavailable)")
            return 0
        }
        val list = runCatching {
            manager.javaClass.getMethod("getPropertyList").invoke(manager) as? List<*>
        }.getOrNull()
        if (list == null) {
            sb.appendLine("(getPropertyList unsupported on ${manager.javaClass.simpleName})")
            return 0
        }
        var count = 0
        for (item in list) {
            item ?: continue
            val propId = runCatching { item.javaClass.getMethod("getPropertyId").invoke(item) as? Int }.getOrNull()
            val areaIds = runCatching {
                (item.javaClass.getMethod("getAreaIds").invoke(item) as? IntArray)?.joinToString(",")
            }.getOrNull()
            val access = runCatching { item.javaClass.getMethod("getAccess").invoke(item) }.getOrNull()
            if (propId != null) {
                sb.appendLine(String.format(Locale.US, "0x%08x | access=%s | areas=[%s]", propId, access ?: "?", areaIds ?: ""))
                count++
            }
        }
        sb.appendLine("Total listed: $count")
        return count
    }

    /** Writes a diagnostic report to USB storage when mounted, else Downloads/MG4Control, else app external dir. */
    fun exportTextFile(ctx: Context, filename: String, content: String): String? {
        val candidates = mutableListOf<File>()
        // Prefer mounted USB stick on SAIC AAOS head units
        listOf("/storage", "/mnt/media_rw").forEach { rootPath ->
            runCatching {
                File(rootPath).listFiles()?.forEach { dir ->
                    if (dir.isDirectory && dir.canWrite() &&
                        !dir.name.equals("emulated", ignoreCase = true) &&
                        !dir.name.equals("self", ignoreCase = true)
                    ) {
                        candidates += File(dir, "MG4Control")
                    }
                }
            }
        }
        runCatching {
            val dl = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
            if (dl != null) candidates += File(dl, "MG4Control")
        }
        ctx.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS)?.let { candidates += it }
        candidates += File(ctx.filesDir, "exports")

        for (dir in candidates) {
            val ok = runCatching {
                if (!dir.exists()) dir.mkdirs()
                val f = File(dir, filename)
                f.writeText(content, Charsets.UTF_8)
                f.absolutePath
            }.getOrNull()
            if (ok != null) return ok
        }
        return null
    }
}
