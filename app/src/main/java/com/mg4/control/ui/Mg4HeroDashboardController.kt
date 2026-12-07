package com.mg4.control.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.mg4.control.R
import com.mg4.control.hardware.EnergyReader
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.hardware.TyreProbe
import com.mg4.control.hardware.TyreProbe.Roue
import com.mg4.control.model.ChargeType
import com.mg4.control.model.DistanceUnit
import com.mg4.control.model.DriveMode
import com.mg4.control.model.EnergySnapshot
import com.mg4.control.model.Mg4CarColor
import com.mg4.control.model.RegenLevel
import com.mg4.control.model.TyrePressure
import com.mg4.control.model.WindowAutoCloseTrigger
import com.mg4.control.service.TyrePopupOverlay
import com.mg4.control.util.CarColorSetting
import com.mg4.control.util.DistanceSetting
import com.mg4.control.util.FirmwareInfo
import com.mg4.control.util.TyreUnitSetting
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Manages the top MG4 hero status dashboard inside [DashboardFragment]:
 * - Displays the MG4 Electric studio render (Pebble Black by default) with a 7-color picker
 *   persisted via [CarColorSetting].
 * - Syncs live READY / charging status, active drive mode, regeneration level, battery SoC,
 *   estimated range, climate setpoint, outside temperature, and 4-wheel tyre pressures.
 */
class Mg4HeroDashboardController(
    private val root: View,
    private val isHostAlive: () -> Boolean,
    private val onSnapshot: ((HeroSnapshot) -> Unit)? = null,
) {
    data class HeroSnapshot(
        val ready: Boolean? = null,
        val energy: EnergySnapshot? = null,
        val climate: MG4Hardware.ClimateState? = null,
        val outsideTempC: Float? = null,
        val steeringHeat: Boolean? = null,
        val seatLeft: Int? = null,
        val seatRight: Int? = null,
        val tyres: TyreProbe.Pneus? = null,
        val distanceUnit: DistanceUnit = DistanceUnit.KM,
        val tyreUnit: TyrePressure.PressureUnit = TyrePressure.PressureUnit.BAR,
    )

    private val ctx: Context = root.context
    private val handler = Handler(Looper.getMainLooper())
    private var polling = false

    private val carImage: ImageView? = root.findViewById(R.id.hero_car_image)
    private val colorNameView: TextView? = root.findViewById(R.id.hero_car_color_name)
    private val swatchContainer: LinearLayout? = root.findViewById(R.id.hero_color_swatches)

    private val statusPill: TextView? = root.findViewById(R.id.hero_status_pill)
    private val driveModeBadge: TextView? = root.findViewById(R.id.hero_drive_mode_badge)
    private val regenBadge: TextView? = root.findViewById(R.id.hero_regen_badge)

    private val socValue: TextView? = root.findViewById(R.id.hero_soc_value)
    private val rangeValue: TextView? = root.findViewById(R.id.hero_range_value)
    private val powerValue: TextView? = root.findViewById(R.id.hero_power_value)
    private val socBar: ProgressBar? = root.findViewById(R.id.hero_soc_bar)

    private val climateValue: TextView? = root.findViewById(R.id.hero_climate_value)
    private val outsideTemp: TextView? = root.findViewById(R.id.hero_outside_temp)
    private val heatBadge: TextView? = root.findViewById(R.id.hero_heat_badge)

    private val tyreRow: View? = root.findViewById(R.id.hero_tyre_row)
    private val tyreViews: List<Pair<TextView?, Int>> = listOf(
        root.findViewById<TextView>(R.id.hero_tyre_fl) to R.string.hero_tyre_fl,
        root.findViewById<TextView>(R.id.hero_tyre_fr) to R.string.hero_tyre_fr,
        root.findViewById<TextView>(R.id.hero_tyre_rl) to R.string.hero_tyre_rl,
        root.findViewById<TextView>(R.id.hero_tyre_rr) to R.string.hero_tyre_rr,
    )
    private val tyreUnitView: TextView? = root.findViewById(R.id.hero_tyre_unit)

    private val swatchRings = mutableMapOf<Mg4CarColor, FrameLayout>()
    var selectedColor: Mg4CarColor = CarColorSetting.get(ctx)
        private set

    private var lastSteeringHeat: Boolean? = null
    private var lastSeatLeft: Int? = null
    private var lastSeatRight: Int? = null

    private val colorPrimary by lazy { ctx.getColor(R.color.text_primary) }
    private val colorSecondary by lazy { ctx.getColor(R.color.text_secondary) }
    private val colorAccent by lazy { ctx.getColor(R.color.dash_accent) }
    private val colorAccentDim by lazy { ctx.getColor(R.color.dash_accent_dim) }
    private val colorEco by lazy { ctx.getColor(R.color.dash_eco) }
    private val colorEcoDim by lazy { ctx.getColor(R.color.dash_eco_dim) }
    private val colorWarn by lazy { ctx.getColor(R.color.dash_warn) }
    private val colorWarnDim by lazy { ctx.getColor(R.color.dash_warn_dim) }
    private val colorDanger by lazy { ctx.getColor(R.color.dash_danger) }
    private val colorSection by lazy { ctx.getColor(R.color.dash_section) }
    private val colorSnow by lazy { ctx.getColor(R.color.mode_snow) }
    private val colorOnSnow by lazy { ctx.getColor(R.color.mode_on_snow) }

    private val pollRunnable = object : Runnable {
        override fun run() {
            if (!polling || !isHostAlive()) return
            refreshTelemetry()
            handler.postDelayed(this, POLL_INTERVAL_MS)
        }
    }

    init {
        buildColorSwatches()
        applyCarColor(selectedColor, animate = false)
        tyreRow?.setOnClickListener {
            runCatching { TyrePopupOverlay.toggle(ctx) }
        }
    }

    fun startPolling() {
        stopPolling()
        polling = true
        handler.post(pollRunnable)
    }

    fun stopPolling() {
        polling = false
        handler.removeCallbacks(pollRunnable)
    }

    fun selectCarColor(color: Mg4CarColor, animate: Boolean = true) {
        if (color == selectedColor && swatchRings.isNotEmpty()) {
            CarColorSetting.set(ctx, color)
            return
        }
        selectedColor = color
        CarColorSetting.set(ctx, color)
        applyCarColor(color, animate)
    }

    fun updateDriveMode(mode: DriveMode) {
        val badge = driveModeBadge ?: return
        val label = when (mode) {
            DriveMode.ECO -> ctx.getString(R.string.drive_eco)
            DriveMode.NORMAL -> ctx.getString(R.string.drive_normal)
            DriveMode.SPORT -> ctx.getString(R.string.drive_sport)
            DriveMode.SNOW -> ctx.getString(R.string.drive_snow)
            DriveMode.CUSTOM -> ctx.getString(R.string.drive_custom)
        }
        val (bg, fg) = when (mode) {
            DriveMode.ECO -> colorEcoDim to colorEco
            DriveMode.SPORT -> colorWarnDim to colorWarn
            DriveMode.SNOW -> colorSnow to colorOnSnow
            DriveMode.NORMAL, DriveMode.CUSTOM -> colorAccentDim to colorAccent
        }
        badge.text = label
        badge.backgroundTintList = ColorStateList.valueOf(bg)
        badge.setTextColor(fg)
    }

    fun updateRegen(level: RegenLevel) {
        val badge = regenBadge ?: return
        badge.text = when (level) {
            RegenLevel.OFF -> ctx.getString(R.string.regen_off)
            RegenLevel.LOW -> ctx.getString(R.string.regen_low)
            RegenLevel.MEDIUM -> ctx.getString(R.string.regen_medium)
            RegenLevel.HIGH -> ctx.getString(R.string.regen_high)
            RegenLevel.ADAPTIVE -> ctx.getString(R.string.regen_adaptive_short)
            RegenLevel.ONE_PEDAL -> ctx.getString(R.string.regen_one_pedal)
        }
        val active = level != RegenLevel.OFF
        badge.backgroundTintList = ColorStateList.valueOf(if (active) colorAccentDim else colorSection)
        badge.setTextColor(if (active) colorAccent else colorSecondary)
    }

    fun updateClimateState(state: MG4Hardware.ClimateState?) {
        val view = climateValue ?: return
        if (state == null) {
            view.text = "—"
            view.setTextColor(colorPrimary)
            return
        }
        val reglages = state.reglages()
        if (state.powerOn == false) {
            view.text = ctx.getString(R.string.hero_climate_off)
            view.setTextColor(colorSecondary)
            return
        }
        val tempText = state.tempC?.let { "$it°" } ?: "--°"
        val suffix = when {
            reglages.enAuto -> ctx.getString(R.string.clim_auto).uppercase(locale())
            state.acOn == true -> ctx.getString(R.string.clim_ac)
            else -> null
        }
        view.text = if (suffix != null) "$tempText · $suffix" else tempText
        view.setTextColor(colorPrimary)
    }

    fun updateHeatState(steeringOn: Boolean? = lastSteeringHeat, leftSeat: Int? = lastSeatLeft, rightSeat: Int? = lastSeatRight) {
        lastSteeringHeat = steeringOn
        lastSeatLeft = leftSeat
        lastSeatRight = rightSeat
        val badge = heatBadge ?: return
        val parts = mutableListOf<String>()
        if ((leftSeat ?: 0) > 0) parts += "${ctx.getString(R.string.hero_seat_l_short)} $leftSeat"
        if ((rightSeat ?: 0) > 0) parts += "${ctx.getString(R.string.hero_seat_r_short)} $rightSeat"
        if (steeringOn == true) parts += ctx.getString(R.string.hero_wheel_short)
        if (parts.isEmpty()) {
            badge.visibility = View.GONE
        } else {
            badge.text = parts.joinToString(" · ")
            badge.visibility = View.VISIBLE
        }
    }

    fun refreshTelemetry() {
        CoroutineScope(Dispatchers.IO).launch {
            val distUnit = DistanceSetting.unitReading(ctx)
            val energy = runCatching { EnergyReader.read() }.getOrNull()
            val ready = runCatching {
                WindowAutoCloseTrigger.readyFromRaw(MG4Hardware.readEptReadyRaw())
            }.getOrNull()
            val climate = if (MG4Hardware.hasClimateControl()) {
                runCatching { MG4Hardware.getClimateState() }.getOrNull()
            } else null
            val outsideC = energy?.outsideTempC ?: runCatching { MG4Hardware.getOutsideTempCelsius() }.getOrNull()
            val hasHeat = FirmwareInfo.hasHeatFeatures()
            val steeringHeat = if (hasHeat) runCatching { MG4Hardware.getSteeringHeatOrNull() }.getOrNull() else null
            val seatL = if (hasHeat) runCatching { MG4Hardware.getSeatHeatLeftOrNull() }.getOrNull() else null
            val seatR = if (hasHeat) runCatching { MG4Hardware.getSeatHeatRightOrNull() }.getOrNull() else null
            val tyres = runCatching { TyreProbe.pneusRecents() }.getOrNull()
            val tyreUnit = TyreUnitSetting.unit(ctx, tyres?.uniteCombine)

            val snapshot = HeroSnapshot(
                ready = ready,
                energy = energy,
                climate = climate,
                outsideTempC = outsideC,
                steeringHeat = steeringHeat,
                seatLeft = seatL,
                seatRight = seatR,
                tyres = tyres,
                distanceUnit = distUnit,
                tyreUnit = tyreUnit,
            )
            withContext(Dispatchers.Main) {
                if (!isHostAlive()) return@withContext
                applySnapshot(snapshot)
                onSnapshot?.invoke(snapshot)
            }
        }
    }

    internal fun applySnapshot(snapshot: HeroSnapshot) {
        val loc = locale()

        // 1. READY / Charging status pill
        val energy = snapshot.energy
        val charging = energy?.charging == true
        when {
            charging -> {
                val typeLabel = when (energy?.chargeType) {
                    ChargeType.DC -> "DC"
                    ChargeType.AC -> "AC"
                    null -> null
                }
                statusPill?.text = if (typeLabel != null) {
                    ctx.getString(R.string.hero_status_charging_type, typeLabel)
                } else {
                    ctx.getString(R.string.hero_status_charging)
                }
                statusPill?.backgroundTintList = ColorStateList.valueOf(colorAccentDim)
                statusPill?.setTextColor(colorAccent)
            }
            snapshot.ready == true -> {
                statusPill?.text = ctx.getString(R.string.hero_status_ready)
                statusPill?.backgroundTintList = ColorStateList.valueOf(colorEcoDim)
                statusPill?.setTextColor(colorEco)
            }
            else -> {
                statusPill?.text = ctx.getString(R.string.hero_status_standby)
                statusPill?.backgroundTintList = ColorStateList.valueOf(colorSection)
                statusPill?.setTextColor(colorSecondary)
            }
        }

        // 2. Battery SoC, Range & Power
        val soc = energy?.socPercent
        if (soc != null) {
            val pct = soc.roundToInt().coerceIn(0, 100)
            socValue?.text = "$pct %"
            socBar?.progress = pct
            val barColor = when {
                charging -> colorAccent
                pct < 20 -> colorDanger
                pct < 40 -> colorWarn
                else -> colorEco
            }
            socBar?.progressTintList = ColorStateList.valueOf(barColor)
        } else {
            socValue?.text = "— %"
            socBar?.progress = 0
            socBar?.progressTintList = ColorStateList.valueOf(colorEco)
        }

        val rangeKm = energy?.rangeKm
        if (rangeKm != null) {
            val converted = snapshot.distanceUnit.fromKm(rangeKm.toFloat()).roundToInt()
            rangeValue?.text = "$converted ${snapshot.distanceUnit.short}"
        } else {
            rangeValue?.text = "— ${snapshot.distanceUnit.short}"
        }

        val power = energy?.powerKw
        if (power != null && power.isFinite()) {
            val sign = if (power >= 0.05f) "+" else ""
            powerValue?.text = String.format(loc, "%s%.1f kW", sign, power)
            powerValue?.setTextColor(if (power >= 0f) colorEco else colorAccent)
            powerValue?.visibility = View.VISIBLE
        } else {
            powerValue?.visibility = View.GONE
        }

        // 3. Climate & Outside temperature
        updateClimateState(snapshot.climate)
        val outC = snapshot.outsideTempC
        val outStr = if (outC != null && outC.isFinite()) String.format(loc, "%.1f °C", outC) else "—"
        outsideTemp?.text = ctx.getString(R.string.hero_outside_fmt, outStr)
        updateHeatState(snapshot.steeringHeat, snapshot.seatLeft, snapshot.seatRight)

        // 4. 4-Tyre pressure strip
        val pneus = snapshot.tyres
        val order = listOf(Roue.AVANT_GAUCHE, Roue.AVANT_DROITE, Roue.ARRIERE_GAUCHE, Roue.ARRIERE_DROITE)
        val kpas = order.map { pneus?.roues?.get(it)?.pression }
        val codes = order.map { pneus?.roues?.get(it)?.etat }
        val display = TyrePressure.display(kpas, codes, snapshot.tyreUnit, loc)
        tyreUnitView?.text = display.unit
        tyreViews.forEachIndexed { idx, (tv, prefixRes) ->
            tv ?: return@forEachIndexed
            val prefix = ctx.getString(prefixRes)
            val valText = display.values.getOrNull(idx) ?: "–"
            tv.text = "$prefix $valText"
            val alert = display.alerts.getOrNull(idx) ?: TyrePressure.Alert.NO_VALUE
            tv.setTextColor(
                when (alert) {
                    TyrePressure.Alert.ALERT -> colorDanger
                    TyrePressure.Alert.NO_VALUE -> colorSecondary
                    else -> colorPrimary
                }
            )
        }
    }

    private fun buildColorSwatches() {
        val container = swatchContainer ?: return
        container.removeAllViews()
        swatchRings.clear()
        val ringPx = dp(32)
        val dotPx = dp(22)
        val marginPx = dp(4)
        val strokeColor = ctx.getColor(R.color.dash_border)

        Mg4CarColor.entries.forEach { carColor ->
            val ring = FrameLayout(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(ringPx, ringPx).apply {
                    marginStart = marginPx
                    marginEnd = marginPx
                }
                background = ctx.getDrawable(R.drawable.bg_car_swatch_ring)
                isClickable = true
                isFocusable = true
                contentDescription = ctx.getString(R.string.hero_color_picker_desc, ctx.getString(carColor.labelRes))
                setOnClickListener { selectCarColor(carColor, animate = true) }
            }
            val dot = View(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(dotPx, dotPx, Gravity.CENTER)
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(carColor.swatchColor)
                    setStroke(dp(1), strokeColor)
                }
            }
            ring.addView(dot)
            container.addView(ring)
            swatchRings[carColor] = ring
        }
    }

    private fun applyCarColor(color: Mg4CarColor, animate: Boolean) {
        val label = ctx.getString(color.labelRes)
        colorNameView?.text = label
        carImage?.contentDescription = label
        if (animate && carImage != null) {
            carImage.animate().cancel()
            carImage.animate()
                .alpha(0.3f)
                .setDuration(75L)
                .withEndAction {
                    carImage.setImageResource(color.drawableRes)
                    carImage.animate().alpha(1f).setDuration(120L).start()
                }
                .start()
        } else {
            carImage?.alpha = 1f
            carImage?.setImageResource(color.drawableRes)
        }
        swatchRings.forEach { (entry, ring) ->
            val active = entry == color
            ring.background = ctx.getDrawable(
                if (active) R.drawable.bg_car_swatch_ring_active else R.drawable.bg_car_swatch_ring
            )
            ring.isSelected = active
        }
    }

    private fun locale(): Locale = ctx.resources.configuration.locales[0] ?: Locale.getDefault()

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    companion object {
        private const val POLL_INTERVAL_MS = 3_000L
    }
}
