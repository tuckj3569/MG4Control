package com.mg4.control.util

import android.content.Context
import com.mg4.control.hardware.DriverSide

/**
 * Côté du menu (2026-11-02, Réglages › Interface) : le menu principal et les sous-onglets du côté
 * du conducteur. Auto suit le côté du volant lu dans la configuration de la voiture
 * ([DriverSide]) ; illisible, le menu reste à gauche.
 *
 * Le côté détecté est gardé dans les préférences : l'écran se pose au démarrage sans attendre la
 * connexion à la voiture, puis [MainActivity][com.mg4.control.MainActivity] relit et se recrée si
 * le côté a changé (première ouverture sur un volant à droite).
 */
object NavSide {

    enum class Mode(val key: String) { AUTO("auto"), LEFT("left"), RIGHT("right") }

    private const val PREFS = "mg4_settings"
    private const val KEY_MODE = "nav_side"
    private const val KEY_DETECTED = "nav_side_detected"
    private const val KEY_CONTROL_MODE = "control_side_mode"

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun mode(ctx: Context): Mode {
        val k = prefs(ctx).getString(KEY_MODE, null)
        return Mode.entries.firstOrNull { it.key == k } ?: Mode.AUTO
    }

    fun setMode(ctx: Context, m: Mode) = prefs(ctx).edit().putString(KEY_MODE, m.key).apply()

    /**
     * Côté des commandes (WS 6 : HVAC, bandeau projection, dock cockpit) — découplé du rail de
     * navigation principal : AUTO suit [right], LEFT/RIGHT forcent LHD/RHD de façon persistante
     * (essentiel sur SWI165 où `0x2170421e` peut renvoyer `null`).
     */
    fun controlSideMode(ctx: Context): Mode {
        val k = prefs(ctx).getString(KEY_CONTROL_MODE, null)
        return Mode.entries.firstOrNull { it.key == k } ?: Mode.AUTO
    }

    fun setControlSide(ctx: Context, m: Mode) =
        prefs(ctx).edit().putString(KEY_CONTROL_MODE, m.key).apply()

    /** Le côté du volant détecté à la dernière lecture, `null` si jamais lu. */
    fun detected(ctx: Context): DriverSide.Side? =
        prefs(ctx).getString(KEY_DETECTED, null)?.let { k -> DriverSide.Side.entries.firstOrNull { it.name == k } }

    /** Garde [side] ; vrai s'il a changé. Une lecture `null` (SWI165) n'efface jamais la valeur connue. */
    fun saveDetected(ctx: Context, side: DriverSide.Side?): Boolean {
        if (side == null || side == detected(ctx)) return false
        prefs(ctx).edit().putString(KEY_DETECTED, side.name).apply()
        return true
    }

    /** Vrai si le menu va à droite. */
    fun right(ctx: Context): Boolean = when (mode(ctx)) {
        Mode.RIGHT -> true
        Mode.LEFT -> false
        Mode.AUTO -> detected(ctx) == DriverSide.Side.RIGHT
    }

    /** Vrai si les commandes conducteur (HVAC, bandeau, dock) s'alignent à droite (RHD). */
    fun isControlSideRight(ctx: Context): Boolean = when (controlSideMode(ctx)) {
        Mode.RIGHT -> true
        Mode.LEFT -> false
        Mode.AUTO -> right(ctx)
    }
}
