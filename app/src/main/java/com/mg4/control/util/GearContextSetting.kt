package com.mg4.control.util

import android.content.Context
import com.mg4.control.service.VehicleContextBus

/**
 * Réglage WS 8 — Contexte automatique selon le rapport engagé (Réglages › Interface, actif par défaut) :
 *  - `Gear = P` : bandeau Stationnement (charge / ETA, Garde-voiture, aération) ;
 *  - `Gear = D` : HUD Conduite épuré (mini-lecteur média côté conducteur, mode / régén / préchauffage batterie) ;
 *  - `Gear = R` : Hard-Yield immédiat (animations en pause, modales fermées).
 */
object GearContextSetting {
    private const val PREFS = "mg4_settings"
    const val KEY_ENABLED = "gear_auto_context_enabled"

    fun isEnabled(ctx: Context): Boolean =
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY_ENABLED, true)

    fun setEnabled(ctx: Context, enabled: Boolean) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY_ENABLED, enabled).apply()
    }
}

/** Règle pure de contexte selon le rapport — testable sans Android. */
object GearContextPolicy {
    enum class ContextMode { DEFAULT, PARK, DRIVING, REVERSE }

    fun resolve(gearRaw: Int?, autoEnabled: Boolean, reverseYield: Boolean = false): ContextMode = when {
        reverseYield || VehicleContextBus.isReverseGear(gearRaw) -> ContextMode.REVERSE
        !autoEnabled -> ContextMode.DEFAULT
        VehicleContextBus.isParkGear(gearRaw) -> ContextMode.PARK
        VehicleContextBus.isDriveGear(gearRaw) -> ContextMode.DRIVING
        else -> ContextMode.DEFAULT
    }

    /** Pillule Charge & ETA visible en charge ou en Stationnement (WS 7). */
    fun showChargingEtaPill(isCharging: Boolean, gearRaw: Int?): Boolean =
        isCharging || VehicleContextBus.isParkGear(gearRaw)

    /** Préchauffage batterie accessible même en conduite (`Gear = D`) (WS 7). */
    fun allowBatteryPreHeat(hasBatteryHeating: Boolean): Boolean = hasBatteryHeating
}
