package com.mg4.control.service

import android.app.ActivityManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.VisibleForTesting
import com.mg4.control.debug.AppLogger
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.model.FloatingButtons
import com.mg4.control.model.ProjectionKickRule
import java.util.concurrent.CopyOnWriteArraySet

/**
 * Bus partagé de contexte véhicule :
 *  1. **Marche arrière / caméra 360° OEM (Hard-Yield)** : sonde rapide du rapport (≤ 400 ms) et de
 *     l'application caméra OEM au premier plan ; retire immédiatement tous les overlays MG4Control
 *     et met en pause les animations tant que `Gear = R` ou que la vue 360° est active.
 *  2. **Réveil après Suspend-to-RAM** : mutualise l'écoute `ACTION_SCREEN_ON` avec détection du
 *     saut `elapsedRealtime - uptimeMillis >= 60 s` afin que les services (ABRP, panneau HVAC,
 *     cockpit) puissent rétablir leurs liaisons / timers après veille profonde.
 *  3. **Flux rapide rapport + vitesse** : consommé par le cockpit spatial (changement de contexte
 *     Stationnement / Conduite) et la garde de sécurité du Garde-voiture.
 */
object VehicleContextBus {

    private const val TAG = "MG4_CTX"

    const val GEAR_PARK = 1
    const val GEAR_REVERSE = FloatingButtons.GEAR_REVERSE // 2
    const val GEAR_NEUTRAL = 3
    const val GEAR_DRIVE = 4

    /** Cadence de sondage du rapport : ≤ 500 ms (invariant Reverse Hard-Yield). */
    const val POLL_INTERVAL_MS = 400L

    /** Durée minimale de veille réelle (deep sleep) pour émettre un événement de réveil. */
    const val WAKE_MIN_SLEEP_MS = 60_000L

    private val OEM_CAMERA_PACKAGES = setOf(
        "com.saicmotor.avm",
        "com.saicmotor.camera",
        "com.saicmotor.surround",
        "com.saic.avm",
        "com.saic.camera",
        "com.saicmotor.dvr360",
    )

    interface Listener {
        fun onReverseYieldChanged(yielding: Boolean) {}
        fun onGearChanged(gearRaw: Int?, speedKmh: Float?) {}
        fun onSpeedChanged(speedKmh: Float?) {}
        fun onSuspendWake(sleepDurationMs: Long) {}
    }

    private val main = Handler(Looper.getMainLooper())
    private val worker: Handler by lazy {
        Handler(HandlerThread("mg4-ctx-bus").also { it.start() }.looper)
    }
    private val listeners = CopyOnWriteArraySet<Listener>()

    @Volatile private var started = false
    @Volatile private var tour = 0
    @Volatile private var appCtx: Context? = null
    @Volatile private var lastSleepGapMs = 0L
    private var screenReceiver: BroadcastReceiver? = null

    @Volatile var gearRaw: Int? = null
        private set
    @Volatile var speedKmh: Float? = null
        private set
    @Volatile var inReverseYield: Boolean = false
        private set
    @Volatile var lastWakeElapsedMs: Long = 0L
        private set

    fun addListener(listener: Listener) {
        listeners += listener
    }

    fun removeListener(listener: Listener) {
        listeners -= listener
    }

    fun start(ctx: Context) {
        val app = ctx.applicationContext
        appCtx = app
        if (started) return
        started = true
        lastSleepGapMs = currentSleepGapMs()
        registerScreenReceiver(app)
        val t = tour + 1
        tour = t
        worker.post { pollLoop(app, t, tickCount = 0) }
        AppLogger.i(TAG, "VehicleContextBus démarré (sondage ${POLL_INTERVAL_MS} ms)")
    }

    fun stop(ctx: Context) {
        started = false
        tour++
        worker.removeCallbacksAndMessages(null)
        screenReceiver?.let { r ->
            runCatching { ctx.applicationContext.unregisterReceiver(r) }
        }
        screenReceiver = null
        AppLogger.i(TAG, "VehicleContextBus arrêté")
    }

    private fun registerScreenReceiver(app: Context) {
        if (screenReceiver != null) return
        val r = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                onScreenOn()
            }
        }
        runCatching { app.registerReceiver(r, IntentFilter(Intent.ACTION_SCREEN_ON)) }
            .onSuccess { screenReceiver = r }
            .onFailure { AppLogger.w(TAG, "écoute SCREEN_ON impossible : ${it.javaClass.simpleName} ${it.message}") }
    }

    private fun currentSleepGapMs(): Long = SystemClock.elapsedRealtime() - SystemClock.uptimeMillis()

    private fun onScreenOn() {
        val prev = lastSleepGapMs
        val now = currentSleepGapMs()
        lastSleepGapMs = now
        val sleepMs = detectSuspendWake(prev, now) ?: return
        lastWakeElapsedMs = SystemClock.elapsedRealtime()
        AppLogger.i(TAG, "Réveil Suspend-to-RAM détecté (${sleepMs / 1000} s de veille)")
        main.post {
            listeners.forEach { l ->
                runCatching { l.onSuspendWake(sleepMs) }
                    .onFailure { AppLogger.w(TAG, "listener onSuspendWake : ${it.message}") }
            }
        }
    }

    private fun pollLoop(app: Context, t: Int, tickCount: Int) {
        if (!started || tour != t) return
        val g = runCatching { MG4Hardware.readGearRaw() }.getOrNull()
        val spd = runCatching { MG4Hardware.getVehicleSpeedKmh() }.getOrNull()
        // Vérification caméra 360° OEM à chaque 2e battement (800 ms) pour minimiser la charge IPC.
        val fgPkg = if (tickCount % 2 == 0) readForegroundPackage(app) else null
        applyObservedState(g, spd, fgPkg, app)
        worker.postDelayed({ pollLoop(app, t, tickCount + 1) }, POLL_INTERVAL_MS)
    }

    @Suppress("DEPRECATION")
    private fun readForegroundPackage(app: Context): String? = runCatching {
        (app.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getRunningTasks(1).firstOrNull()?.topActivity?.packageName
    }.getOrNull()

    private var lastFgCamera = false

    private fun applyObservedState(gear: Int?, speed: Float?, fgPkg: String?, app: Context?) {
        if (fgPkg != null) {
            lastFgCamera = isOemCameraPackage(fgPkg)
        }
        val prevGear = gearRaw
        val prevSpeed = speedKmh
        val prevYield = inReverseYield
        if (gear != null) gearRaw = gear
        if (speed != null) speedKmh = speed
        val yielding = isReverseGear(gearRaw) || lastFgCamera
        inReverseYield = yielding

        val gearChanged = gear != null && gear != prevGear
        val speedChanged = speed != null && (
            prevSpeed == null ||
                kotlin.math.abs(speed - prevSpeed) >= 0.4f ||
                (speed < 0.2f && prevSpeed >= 0.2f)
            )
        val yieldChanged = yielding != prevYield

        if (!gearChanged && !speedChanged && !yieldChanged) return

        main.post {
            if (yieldChanged) {
                AppLogger.i(TAG, if (yielding) {
                    "Hard-Yield activé (rapport=$gearRaw, camera360=$lastFgCamera) → retrait des overlays"
                } else {
                    "Hard-Yield relâché (rapport=$gearRaw)"
                })
                if (yielding && app != null) {
                    hardYieldOverlays(app)
                } else if (!yielding) {
                    ProjectionHvacZone.setReverseYield(false)
                }
                listeners.forEach { l ->
                    runCatching { l.onReverseYieldChanged(yielding) }
                        .onFailure { AppLogger.w(TAG, "listener onReverseYieldChanged : ${it.message}") }
                }
            }
            if (gearChanged) {
                listeners.forEach { l ->
                    runCatching { l.onGearChanged(gearRaw, speedKmh) }
                        .onFailure { AppLogger.w(TAG, "listener onGearChanged : ${it.message}") }
                }
            }
            if (speedChanged) {
                listeners.forEach { l ->
                    runCatching { l.onSpeedChanged(speedKmh) }
                        .onFailure { AppLogger.w(TAG, "listener onSpeedChanged : ${it.message}") }
                }
            }
        }
    }

    /** Retire immédiatement tous les overlays MG4Control pour céder l'écran à la caméra OEM. */
    private fun hardYieldOverlays(app: Context) {
        runCatching { HvacPopupOverlay.dismissForReverse() }
        runCatching { UpdateOverlay.dismiss(app) }
        runCatching { ProfilePickerOverlay.fermerParRaccourci(app) }
        runCatching { QuickSettingsOverlay.dismissForReverse() }
        runCatching { ChargePopupOverlay.fermer("marche arrière") }
        runCatching { TyrePopupOverlay.fermer("marche arrière") }
        runCatching { VehiclePowerOffOverlay.dismissForReverse(app) }
        runCatching { ProjectionHvacZone.setReverseYield(true) }
    }

    // ── Logique pure (testable sans Android / matériel) ──────────────────────

    fun isReverseGear(gearRaw: Int?): Boolean = gearRaw == GEAR_REVERSE

    fun isParkGear(gearRaw: Int?): Boolean = gearRaw == GEAR_PARK

    fun isDriveGear(gearRaw: Int?): Boolean = gearRaw == GEAR_DRIVE

    fun isOemCameraPackage(pkg: String?): Boolean {
        if (pkg.isNullOrBlank()) return false
        val lower = pkg.lowercase()
        if (lower in OEM_CAMERA_PACKAGES) return true
        return lower.startsWith("com.saic") && (lower.contains("avm") || lower.contains("camera360") || lower.contains("surround"))
    }

    fun shouldYield(gearRaw: Int?, foregroundPkg: String?): Boolean =
        isReverseGear(gearRaw) || isOemCameraPackage(foregroundPkg)

    /**
     * Retourne la durée de veille (en ms) si un réveil Suspend-to-RAM vient d'avoir lieu,
     * sinon `null`. Reprend exactement la règle de [ProjectionKickRule.slept].
     */
    fun detectSuspendWake(
        previousGapMs: Long,
        currentGapMs: Long,
        minSleepMs: Long = WAKE_MIN_SLEEP_MS,
    ): Long? {
        if (!ProjectionKickRule.slept(previousGapMs, currentGapMs, minSleepMs)) return null
        return currentGapMs - previousGapMs
    }

    @VisibleForTesting
    internal fun resetForTest() {
        started = false
        tour++
        gearRaw = null
        speedKmh = null
        inReverseYield = false
        lastFgCamera = false
        lastWakeElapsedMs = 0L
        lastSleepGapMs = 0L
        listeners.clear()
    }

    @VisibleForTesting
    internal fun dispatchStateForTest(gear: Int?, speed: Float?, fgPkg: String?, app: Context? = null) {
        applyObservedState(gear, speed, fgPkg, app)
    }

    @VisibleForTesting
    internal fun dispatchWakeForTest(previousGapMs: Long, currentGapMs: Long): Long? {
        val sleepMs = detectSuspendWake(previousGapMs, currentGapMs) ?: return null
        lastWakeElapsedMs = SystemClock.elapsedRealtime()
        listeners.forEach { it.onSuspendWake(sleepMs) }
        return sleepMs
    }
}
