package com.mg4.control.ui.twin

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.mg4.control.BuildConfig
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.service.VehicleContextBus
import kotlin.math.roundToInt

/**
 * Debug-only (`BuildConfig.DEBUG`) floating Simulator Bar attached to the Spatial Cockpit stage
 * for rapid human-in-the-loop verification on head unit / emulator without driving the car.
 *
 * Completely no-ops in release builds.
 */
internal class Mg4V3DebugSimulator(
    private val ctx: Context,
    private val host: FrameLayout,
    private val onStateChanged: (SimOverride?) -> Unit,
    private val onReloadAssets: () -> Unit,
) {
    data class SimOverride(
        val gearRaw: Int = VehicleContextBus.GEAR_PARK,
        val speedKmh: Float = 0f,
        val cruiseZoom: Boolean = false,
        val xray: Boolean = false,
        val lightModeOverride: Boolean? = null,
        val isRhdOverride: Boolean? = null,
        val closures: MG4Hardware.ClosureStates = MG4Hardware.ClosureStates(),
        val lights: MG4Hardware.LightStates = MG4Hardware.LightStates(),
    )

    private var activeOverride: SimOverride? = null
    private var expanded = false

    private var container: LinearLayout? = null
    private var togglePill: TextView? = null
    private var barScroll: HorizontalScrollView? = null
    private var chipRow: LinearLayout? = null

    fun attach() {
        if (!BuildConfig.DEBUG) return

        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.END
            elevation = dp(14).toFloat()
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or Gravity.END,
            ).apply {
                bottomMargin = dp(92)
                marginEnd = dp(16)
            }
        }

        val toggle = TextView(ctx).apply {
            text = "SIM"
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            background = pillBg(active = false)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                expanded = !expanded
                barScroll?.visibility = if (expanded) View.VISIBLE else View.GONE
                if (expanded && activeOverride == null) {
                    activeOverride = SimOverride()
                    onStateChanged(activeOverride)
                }
                rebuildChips()
            }
        }

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(6), dp(6), dp(6), dp(6))
            background = GradientDrawable().apply {
                setColor(0xE010141C.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0x44FFFFFF)
            }
        }

        val scroll = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply {
                bottomMargin = dp(6)
            }
            addView(row)
        }

        wrap.addView(scroll)
        wrap.addView(toggle)
        host.addView(wrap)

        container = wrap
        togglePill = toggle
        barScroll = scroll
        chipRow = row
        rebuildChips()
    }

    fun detach() {
        container?.let { host.removeView(it) }
        container = null
        togglePill = null
        barScroll = null
        chipRow = null
    }

    private fun update(transform: (SimOverride) -> SimOverride) {
        val next = transform(activeOverride ?: SimOverride())
        activeOverride = next
        onStateChanged(next)
        rebuildChips()
    }

    private fun rebuildChips() {
        val row = chipRow ?: return
        row.removeAllViews()
        val s = activeOverride
        togglePill?.background = pillBg(active = s != null)
        togglePill?.text = if (s != null) "SIM ●" else "SIM"
        val cur = s ?: SimOverride()

        // Gear selector
        val gears = listOf(
            "P" to VehicleContextBus.GEAR_PARK,
            "D" to VehicleContextBus.GEAR_DRIVE,
            "N" to VehicleContextBus.GEAR_NEUTRAL,
            "R" to VehicleContextBus.GEAR_REVERSE,
        )
        gears.forEach { (lbl, g) ->
            row.addView(chip("G:$lbl", cur.gearRaw == g) {
                update {
                    val spd = if (g == VehicleContextBus.GEAR_PARK || g == VehicleContextBus.GEAR_REVERSE) 0f else it.speedKmh.coerceAtLeast(25f)
                    it.copy(gearRaw = g, speedKmh = spd, cruiseZoom = if (g == VehicleContextBus.GEAR_PARK) false else it.cruiseZoom)
                }
            })
        }

        // Speed presets
        listOf(0f, 20f, 45f, 80f, 120f).forEach { spd ->
            row.addView(chip("${spd.roundToInt()}k", cur.speedKmh.roundToInt() == spd.roundToInt()) {
                update {
                    val g = if (spd > 0f && it.gearRaw == VehicleContextBus.GEAR_PARK) VehicleContextBus.GEAR_DRIVE else it.gearRaw
                    it.copy(gearRaw = g, speedKmh = spd)
                }
            })
        }

        // Wheel-Zoom & X-Ray
        row.addView(chip("Zoom", cur.cruiseZoom) {
            update {
                val g = if (!it.cruiseZoom && it.gearRaw == VehicleContextBus.GEAR_PARK) VehicleContextBus.GEAR_DRIVE else it.gearRaw
                it.copy(gearRaw = g, cruiseZoom = !it.cruiseZoom)
            }
        })
        row.addView(chip("X-Ray", cur.xray) {
            update { it.copy(xray = !it.xray) }
        })

        // Closures (Parked)
        val c = cur.closures
        row.addView(chip("FL", c.fl) { update { it.copy(closures = it.closures.copy(fl = !it.closures.fl)) } })
        row.addView(chip("FR", c.fr) { update { it.copy(closures = it.closures.copy(fr = !it.closures.fr)) } })
        row.addView(chip("RL", c.rl) { update { it.copy(closures = it.closures.copy(rl = !it.closures.rl)) } })
        row.addView(chip("RR", c.rr) { update { it.copy(closures = it.closures.copy(rr = !it.closures.rr)) } })
        row.addView(chip("Hood", c.bonnet) { update { it.copy(closures = it.closures.copy(bonnet = !it.closures.bonnet)) } })
        row.addView(chip("Boot", c.boot) { update { it.copy(closures = it.closures.copy(boot = !it.closures.boot)) } })

        // Lights (Driving)
        val l = cur.lights
        row.addView(chip("HL", l.headlight) { update { it.copy(lights = it.lights.copy(headlight = !it.lights.headlight)) } })
        row.addView(chip("TL", l.taillight) { update { it.copy(lights = it.lights.copy(taillight = !it.lights.taillight)) } })
        row.addView(chip("Brk", l.brake) { update { it.copy(lights = it.lights.copy(brake = !it.lights.brake)) } })
        row.addView(chip("◀", l.turnLeft) { update { it.copy(lights = it.lights.copy(turnLeft = !it.lights.turnLeft)) } })
        row.addView(chip("▶", l.turnRight) { update { it.copy(lights = it.lights.copy(turnRight = !it.lights.turnRight)) } })

        // Theme & RHD/LHD preview
        val themeLabel = when (cur.lightModeOverride) {
            null -> "Theme:Auto"
            false -> "Theme:Dark"
            true -> "Theme:Light"
        }
        row.addView(chip(themeLabel, cur.lightModeOverride != null) {
            update {
                val next = when (it.lightModeOverride) {
                    null -> false
                    false -> true
                    true -> null
                }
                it.copy(lightModeOverride = next)
            }
        })
        val driveLabel = when (cur.isRhdOverride) {
            null -> "Side:Auto"
            true -> "RHD"
            false -> "LHD"
        }
        row.addView(chip(driveLabel, cur.isRhdOverride != null) {
            update {
                val next = when (it.isRhdOverride) {
                    null -> true
                    true -> false
                    false -> null
                }
                it.copy(isRhdOverride = next)
            }
        })

        // Hot-reload external packs
        row.addView(chip("Reload", false) { onReloadAssets() })

        // Reset back to live vehicle telemetry
        row.addView(chip("Live", s == null) {
            activeOverride = null
            onStateChanged(null)
            rebuildChips()
        })
    }

    private fun chip(label: String, active: Boolean, onClick: () -> Unit): TextView {
        return TextView(ctx).apply {
            text = label
            textSize = 12f
            setTypeface(null, Typeface.BOLD)
            setTextColor(if (active) 0xFFFF8A2A.toInt() else 0xFFE2E8F0.toInt())
            setPadding(dp(9), dp(6), dp(9), dp(6))
            background = pillBg(active)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(5) }
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun pillBg(active: Boolean): GradientDrawable = GradientDrawable().apply {
        setColor(if (active) 0xFF2B1C12.toInt() else 0xCC1A202C.toInt())
        cornerRadius = dp(10).toFloat()
        setStroke(dp(1), if (active) 0xFFFF6D1F.toInt() else 0x33FFFFFF)
    }

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()
}
