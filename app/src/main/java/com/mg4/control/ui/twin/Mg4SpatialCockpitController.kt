package com.mg4.control.ui.twin

import android.app.AlertDialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.DashPathEffect
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.mg4.control.BuildConfig
import com.mg4.control.R
import com.mg4.control.accessibility.AdvancedShortcuts
import com.mg4.control.accessibility.KeyCaptureService
import com.mg4.control.automation.AcKeepOff
import com.mg4.control.debug.AppLogger
import com.mg4.control.hardware.EnergyReader
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.hardware.PowerWindows
import com.mg4.control.hardware.TyreProbe.Roue
import com.mg4.control.model.AirFlow
import com.mg4.control.model.ChargeCurrent
import com.mg4.control.model.ChargePortLock
import com.mg4.control.model.DriveMode
import com.mg4.control.model.DrivingProfile
import com.mg4.control.model.Mg4CarColor
import com.mg4.control.model.PowerWindow
import com.mg4.control.model.PreClimateMode
import com.mg4.control.model.PreClimatePlan
import com.mg4.control.model.PreClimateSafetyGate
import com.mg4.control.model.RegenLevel
import com.mg4.control.model.TyrePressure
import com.mg4.control.model.WindowCommand
import com.mg4.control.profile.ActiveProfile
import com.mg4.control.profile.ProfileManager
import com.mg4.control.service.ChargeMonitor
import com.mg4.control.service.ChargePopupOverlay
import com.mg4.control.service.ClusterModuleOverlay
import com.mg4.control.service.HvacPopupOverlay
import com.mg4.control.service.MG4ControlService
import com.mg4.control.service.MediaMiniPlayerController
import com.mg4.control.service.OverlayKit
import com.mg4.control.service.PreClimate
import com.mg4.control.service.PreClimatePopupOverlay
import com.mg4.control.service.TyrePopupOverlay
import com.mg4.control.service.VehicleContextBus
import com.mg4.control.shortcut.PressType
import com.mg4.control.shortcut.ShortcutAction
import com.mg4.control.stats.StatsStore
import com.mg4.control.ui.AppDialog
import com.mg4.control.ui.CustomShortcutDialog
import com.mg4.control.ui.Mg4HeroDashboardController
import com.mg4.control.ui.ProfileEditFragment
import com.mg4.control.ui.RuleChooser
import com.mg4.control.ui.SettingsFragment
import com.mg4.control.ui.ShortcutCatalog
import com.mg4.control.ui.ShortcutIcons
import com.mg4.control.ui.WheelKeys
import com.mg4.control.ui.WindowAutoClosePanel
import com.mg4.control.util.CarColorSetting
import com.mg4.control.model.ClusterModuleDefs
import com.mg4.control.util.ClusterModuleSettings
import com.mg4.control.util.ClusterProfiles
import com.mg4.control.util.CustomShortcutSettings
import com.mg4.control.util.DashcamApp
import com.mg4.control.util.GearContextPolicy
import com.mg4.control.util.GearContextSetting
import com.mg4.control.util.HudFadeSetting
import com.mg4.control.util.NavSide
import com.mg4.control.util.PreClimateSettings
import com.mg4.control.util.V3StageSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Native Kotlin controller for the Edge-to-Edge Full-Screen Spatial Cockpit inside DashboardFragment.
 *
 * Parity with the web simulator (`docs/`):
 * - Single-row `14dp` hovering top bar with contextual start-zone pill, 4 icon lens pills,
 *   Power On pill, Paint Color dot -> 7-tile modal, Active Profile pill -> [Mg4ProfileModal], Settings pill
 * - Auto-mirrors top-left/top-right clusters based on [NavSide.right]
 * - Exterior 4-corner TPMS chips (`TyrePopupOverlay.toggle`) + bottom Charge chip (`ChargePopupOverlay.toggle`)
 * - Reordered bottom dock (`Driving · Safety · Vents · Battery`) with enriched Vent/Windows & Battery/Stats modals
 *   and `"Save to active profile"` CTA inside section modals
 * - Cabin long-press `spatial_cabin_vent` -> Windows modal, and `spatial_cabin_menu` -> `Keep A/C Off` + `HVAC Pop-up` + `page_dash_comfort`
 * - Wheel `FIT_CENTER` uncropped display, top 7" Gauge bar (`ClusterSettingsDialog.showStandalone`), and full interactive
 *   zoomed cluster mapper (Capture toggle, 15s `+ Learn Firmware Key`, Profile scope, S/L/D editor + 300ms Double warning, Test S/L/D)
 * - Keeper live subtitles from [PreClimateSettings]/[DashcamApp], `PreClimatePopupOverlay.openScheduled`, and Stop Keeper / Power Off
 */
class Mg4SpatialCockpitController(
    private val root: View,
    private val isHostAlive: () -> Boolean,
    private val onToggleElk: () -> Unit,
    private val onCycleDriveMode: () -> Unit,
    private val onNavigateToDestination: (Int) -> Unit,
) {
    private val ctx: Context = root.context
    private val handler = Handler(Looper.getMainLooper())
    private val classicPrefs by lazy { ctx.getSharedPreferences("mg4_shortcuts", Context.MODE_PRIVATE) }

    private var currentLens: TwinLens = TwinLens.EXTERIOR
    private var currentAngle: ExteriorAngle = ExteriorAngle.FRONT
    private var selectedColor: Mg4CarColor = CarColorSetting.get(ctx)

    private var ventActive: Boolean = false
    private var lastSnapshot: Mg4HeroDashboardController.HeroSnapshot? = null
    private var lastDriveMode: DriveMode = DriveMode.NORMAL
    private var lastRegen: RegenLevel = RegenLevel.MEDIUM
    private var lastElkEnabled: Boolean = true

    private var activeModal: AlertDialog? = null

    // WS 6 / WS 7 / WS 8: Programmatic HUD pills & gear-context state
    private val spatialRoot: FrameLayout? = (root as? FrameLayout) ?: root.findViewById(R.id.spatial_cockpit_root)
    private var chargingEtaPill: LinearLayout? = null
    private var chargingEtaText: TextView? = null
    private var chargingPreHeatBtn: TextView? = null
    private var musicMiniPill: LinearLayout? = null
    private var musicArtView: ImageView? = null
    private var musicTrackText: TextView? = null
    private var musicArtistText: TextView? = null
    private var musicProgressTrack: FrameLayout? = null
    private var musicProgressFill: View? = null
    private var musicPlayPauseBtn: TextView? = null
    private var musicExpandedForCruise: Boolean = false
    private var cabinPreHeatState: TextView? = null
    private var batteryHeatingOn: Boolean = false
    private var occluded: Boolean = false
    private var lastGearRaw: Int? = VehicleContextBus.gearRaw
    private var lastSpeedKmh: Float = VehicleContextBus.speedKmh ?: 0f
    private var lastContextMode: GearContextPolicy.ContextMode = GearContextPolicy.ContextMode.DEFAULT
    private var bottomDockMirroredForRhd: Boolean = false

    // v3.0 2.5D stage state
    private var manualCruiseZoom: Boolean = false
    private var xrayEnabled: Boolean = false
    private val autoCruiseZoomTracker = V3DrivingState.AutoCruiseZoomTracker()
    private var lastClosures: MG4Hardware.ClosureStates = MG4Hardware.ClosureStates()
    private var lastLights: MG4Hardware.LightStates = MG4Hardware.LightStates()
    private var simOverride: Mg4V3DebugSimulator.SimOverride? = null
    private var debugSimulator: Mg4V3DebugSimulator? = null
    private var debugReloadReceiver: BroadcastReceiver? = null

    private val vehicleContextListener = object : VehicleContextBus.Listener {
        override fun onReverseYieldChanged(active: Boolean) {
            handler.post {
                if (!isHostAlive()) return@post
                cabinOverlay?.pausedForReverse = active
                v3Stage?.pausedForReverse = active
                if (active) {
                    activeModal?.dismiss()
                    activeModal = null
                    chargingEtaPill?.visibility = View.GONE
                    musicMiniPill?.visibility = View.GONE
                } else {
                    applyGearContext()
                    syncV3Stage(animateDolly = false)
                }
            }
        }

        override fun onGearChanged(gearRaw: Int?, speedKmh: Float?) {
            handler.post {
                if (!isHostAlive()) return@post
                lastGearRaw = gearRaw
                if (speedKmh != null) lastSpeedKmh = speedKmh
                if (gearRaw == null || VehicleContextBus.isParkGear(gearRaw)) {
                    manualCruiseZoom = false
                    autoCruiseZoomTracker.reset()
                }
                applyGearContext()
                syncV3Stage(animateDolly = true)
            }
        }

        override fun onSpeedChanged(speedKmh: Float?) {
            handler.post {
                if (!isHostAlive() || speedKmh == null || simOverride != null) return@post
                lastSpeedKmh = speedKmh
                syncV3Stage(animateDolly = false)
            }
        }
    }

    // Stage views
    private val stageHitTarget: View? = root.findViewById(R.id.spatial_stage_hit_target)
    private val v3Stage: Mg4V3StageView? = root.findViewById(R.id.spatial_v3_stage)
    private val stageImage: ImageView? = root.findViewById(R.id.spatial_stage_image)
    private val paintTintOverlay: View? = root.findViewById(R.id.spatial_paint_tint_overlay)
    private val cabinOverlay: Mg4CabinAirflowOverlayView? = root.findViewById(R.id.spatial_cabin_overlay)
    private val wheelOverlay: Mg4WheelOverlayView? = root.findViewById(R.id.spatial_wheel_overlay)

    // Top hovering bar: contextual start zone, lens pills, driver-side nav corner
    private val topLeft: View? = root.findViewById(R.id.spatial_top_left)
    private val navCorner: View? = root.findViewById(R.id.spatial_nav_corner)
    private val angleGroup: View? = root.findViewById(R.id.spatial_angle_group)
    private val angleFront: TextView? = root.findViewById(R.id.spatial_angle_front)
    private val angleSide: TextView? = root.findViewById(R.id.spatial_angle_side)
    private val angleRear: TextView? = root.findViewById(R.id.spatial_angle_rear)
    private val btnWheelZoom: TextView? = root.findViewById(R.id.spatial_btn_wheel_zoom)
    private val btnXray: TextView? = root.findViewById(R.id.spatial_btn_xray)
    private val cabinBadge: TextView? = root.findViewById(R.id.spatial_cabin_badge)
    private val wheelShortcutsBtn: View? = root.findViewById(R.id.spatial_wheel_shortcuts_btn)
    private val keeperDefaultsBtn: View? = root.findViewById(R.id.spatial_keeper_defaults_btn)

    private val btnPowerOn: View? = root.findViewById(R.id.spatial_btn_power_on)
    private val btnColorDot: View? = root.findViewById(R.id.spatial_btn_color_dot)
    private val colorDotView: View? = root.findViewById(R.id.spatial_color_dot_view)
    private val btnProfiles: MaterialButton? = root.findViewById(R.id.spatial_btn_profiles)
    private val btnSettings: View? = root.findViewById(R.id.spatial_btn_settings)

    private val pillExterior: TextView? = root.findViewById(R.id.spatial_pill_exterior)
    private val pillCabin: TextView? = root.findViewById(R.id.spatial_pill_cabin)
    private val pillWheel: TextView? = root.findViewById(R.id.spatial_pill_wheel)
    private val pillKeeper: View? = root.findViewById(R.id.spatial_pill_keeper)
    private val pillKeeperLabel: TextView? = root.findViewById(R.id.spatial_pill_keeper_label)
    private val keeperReadyBadge: TextView? = root.findViewById(R.id.spatial_keeper_ready_badge)

    // Tap-Car HUD
    private val tapHud: View? = root.findViewById(R.id.spatial_tap_hud)
    private val hudChargeChip: View? = root.findViewById(R.id.spatial_hud_charge_chip)
    private val hudSoc: TextView? = root.findViewById(R.id.spatial_hud_soc)
    private val hudRange: TextView? = root.findViewById(R.id.spatial_hud_range)
    private val hudPower: TextView? = root.findViewById(R.id.spatial_hud_power)
    private val hudOutside: TextView? = root.findViewById(R.id.spatial_hud_outside)
    private val hudTyreFl: TextView? = root.findViewById(R.id.spatial_hud_tyre_fl)
    private val hudTyreFr: TextView? = root.findViewById(R.id.spatial_hud_tyre_fr)
    private val hudTyreRl: TextView? = root.findViewById(R.id.spatial_hud_tyre_rl)
    private val hudTyreRr: TextView? = root.findViewById(R.id.spatial_hud_tyre_rr)
    private val hudTyreUnit: TextView? = root.findViewById(R.id.spatial_hud_tyre_unit)

    // Contextual overlays per lens + tap-to-reveal auto-fading Cabin dock & spatial hotspots
    private val cabinHint: View? = root.findViewById(R.id.spatial_cabin_hint)
    private val cabinHud: View? = root.findViewById(R.id.spatial_cabin_hud)
    private val cabinHsDefrost: TextView? = root.findViewById(R.id.spatial_cabin_hs_defrost)
    private val cabinHsScreen: TextView? = root.findViewById(R.id.spatial_cabin_hs_screen)
    private val cabinHsWheel: TextView? = root.findViewById(R.id.spatial_cabin_hs_wheel)
    private val cabinHsSeatLeft: TextView? = root.findViewById(R.id.spatial_cabin_hs_seat_left)
    private val cabinHsSeatRight: TextView? = root.findViewById(R.id.spatial_cabin_hs_seat_right)
    private val cabinDock: View? = root.findViewById(R.id.spatial_cabin_dock)
    private val cabinTempDown: View? = root.findViewById(R.id.spatial_cabin_temp_down)
    private val cabinTempVal: TextView? = root.findViewById(R.id.spatial_cabin_temp_val)
    private val cabinTempUp: View? = root.findViewById(R.id.spatial_cabin_temp_up)
    private val cabinSeatDrv: View? = root.findViewById(R.id.spatial_cabin_seat_drv)
    private val cabinSeatDrvState: TextView? = root.findViewById(R.id.spatial_cabin_seat_drv_state)
    private val cabinSeatPas: View? = root.findViewById(R.id.spatial_cabin_seat_pas)
    private val cabinSeatPasState: TextView? = root.findViewById(R.id.spatial_cabin_seat_pas_state)
    private val cabinWheel: View? = root.findViewById(R.id.spatial_cabin_wheel)
    private val cabinWheelState: TextView? = root.findViewById(R.id.spatial_cabin_wheel_state)
    private val cabinVent: View? = root.findViewById(R.id.spatial_cabin_vent)
    private val cabinVentState: TextView? = root.findViewById(R.id.spatial_cabin_vent_state)
    private val cabinClim: View? = root.findViewById(R.id.spatial_cabin_clim)
    private val cabinClimState: TextView? = root.findViewById(R.id.spatial_cabin_clim_state)
    private val cabinMenu: View? = root.findViewById(R.id.spatial_cabin_menu)

    // Wheel Gauge bar
    private val wheelGaugeBar: View? = root.findViewById(R.id.spatial_wheel_gauge_bar)
    private val wheelClusterGroup: View? = root.findViewById(R.id.spatial_wheel_cluster_group)
    private val wheelPowerVal: TextView? = root.findViewById(R.id.spatial_wheel_power_val)
    private val wheelPowerBar: View? = root.findViewById(R.id.spatial_wheel_power_bar)
    private val wheelPowerRegen: View? = root.findViewById(R.id.spatial_wheel_power_regen)
    private val wheelPowerDrive: View? = root.findViewById(R.id.spatial_wheel_power_drive)
    private val wheelGaugeToggle: TextView? = root.findViewById(R.id.spatial_wheel_gauge_toggle)
    private val wheelGaugeMod: TextView? = root.findViewById(R.id.spatial_wheel_gauge_mod)
    private val wheelGaugeNext: View? = root.findViewById(R.id.spatial_wheel_gauge_next)
    private val wheelGaugeConfig: View? = root.findViewById(R.id.spatial_wheel_gauge_config)

    // Keeper bottom dock
    private val keeperOverlay: View? = root.findViewById(R.id.spatial_keeper_overlay)
    private val keeperPrecond: View? = root.findViewById(R.id.spatial_keeper_precond)
    private val keeperPrecondSub: TextView? = root.findViewById(R.id.spatial_keeper_precond_sub)
    private val keeperDog: View? = root.findViewById(R.id.spatial_keeper_dog)
    private val keeperDogSub: TextView? = root.findViewById(R.id.spatial_keeper_dog_sub)
    private val keeperCamping: View? = root.findViewById(R.id.spatial_keeper_camping)
    private val keeperCampingSub: TextView? = root.findViewById(R.id.spatial_keeper_camping_sub)
    private val keeperSurv: View? = root.findViewById(R.id.spatial_keeper_surv)
    private val keeperSurvSub: TextView? = root.findViewById(R.id.spatial_keeper_surv_sub)
    private val keeperSchedule: View? = root.findViewById(R.id.spatial_keeper_schedule)
    private val keeperTurnOff: TextView? = root.findViewById(R.id.spatial_keeper_turn_off)

    // Bottom hovering quick dock (Driving · Safety · Vents · Battery)
    private val bottomDock: View? = root.findViewById(R.id.spatial_bottom_dock)
    private val dockDriving: View? = root.findViewById(R.id.spatial_dock_driving)
    private val dockDrivingState: TextView? = root.findViewById(R.id.spatial_dock_driving_state)
    private val dockSafety: View? = root.findViewById(R.id.spatial_dock_safety)
    private val dockSafetyState: TextView? = root.findViewById(R.id.spatial_dock_safety_state)
    private val dockVents: View? = root.findViewById(R.id.spatial_dock_vents)
    private val dockVentsState: TextView? = root.findViewById(R.id.spatial_dock_vents_state)
    private val dockBattery: View? = root.findViewById(R.id.spatial_dock_battery)
    private val dockBatteryState: TextView? = root.findViewById(R.id.spatial_dock_battery_state)

    // Bound DashboardFragment hardware sections hosted inside centered AppDialogs
    private val pageDrive: ViewGroup? = root.findViewById(R.id.page_dash_drive)
    private val pageSafety: ViewGroup? = root.findViewById(R.id.page_dash_safety)
    private val pageComfort: ViewGroup? = root.findViewById(R.id.page_dash_comfort)

    private val colorPrimary by lazy { ctx.getColor(R.color.text_primary) }
    private val colorSecondary by lazy { ctx.getColor(R.color.text_secondary) }
    private val colorAccent by lazy { ctx.getColor(R.color.dash_accent) }
    private val colorEco by lazy { ctx.getColor(R.color.dash_eco) }
    private val colorWarn by lazy { ctx.getColor(R.color.dash_warn) }
    private val colorDanger by lazy { ctx.getColor(R.color.dash_danger) }

    private val hideExteriorRunnable = Runnable { hideExteriorReveal() }
    private val hideCabinRunnable = Runnable { hideCabinDock() }
    private val hideKeeperRunnable = Runnable { hideKeeperDock() }

    private fun isLightMode(): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) != Configuration.UI_MODE_NIGHT_YES

    init {
        attachHudOverlayPills()
        applyHandedness()
        updateColorDot()
        bindNavCorner()
        bindLensPills()
        bindExteriorControls()
        bindTapHudInteractions()
        bindStageInteractions()
        bindCabinDock()
        bindWheelInteractions()
        bindKeeperCards()
        bindBottomDock()
        refreshActiveProfilePill()
        refreshWheelSummaries()
        refreshWheelGaugeBar()
        refreshKeeperDock()
        V3AssetPackLoader.prewarmCabin(ctx, selectedColor, isLightMode())
        attachDebugTools()
        renderLens()
        applyGearContext()
        triggerLensAutoReveal()
        VehicleContextBus.addListener(vehicleContextListener)
    }

    fun setOccluded(paused: Boolean) {
        if (occluded == paused) return
        occluded = paused
        val halt = paused || VehicleContextBus.inReverseYield
        cabinOverlay?.pausedForReverse = halt
        v3Stage?.pausedForReverse = halt
        if (!paused) {
            syncV3Stage(animateDolly = false)
            applyGearContext()
        }
    }

    fun release() {
        VehicleContextBus.removeListener(vehicleContextListener)
        cabinOverlay?.pausedForReverse = true
        v3Stage?.pausedForReverse = true
        debugSimulator?.detach()
        debugSimulator = null
        debugReloadReceiver?.let { r -> runCatching { ctx.unregisterReceiver(r) } }
        debugReloadReceiver = null
        handler.removeCallbacks(hideExteriorRunnable)
        handler.removeCallbacks(hideCabinRunnable)
        handler.removeCallbacks(hideKeeperRunnable)
        KeyCaptureService.listener = null
        activeModal?.dismiss()
        activeModal = null
    }

    private fun attachDebugTools() {
        if (!BuildConfig.DEBUG) return
        spatialRoot?.let { host ->
            debugSimulator = Mg4V3DebugSimulator(
                ctx = ctx,
                host = host,
                onStateChanged = { override ->
                    simOverride = override
                    syncV3Stage(animateDolly = true)
                    layoutCabinHotspots()
                },
                onReloadAssets = { reloadV3Assets() },
            ).also { it.attach() }
        }
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                handler.post {
                    if (isHostAlive()) reloadV3Assets()
                }
            }
        }
        runCatching {
            androidx.core.content.ContextCompat.registerReceiver(
                ctx,
                receiver,
                IntentFilter(ACTION_DEBUG_RELOAD_ASSETS),
                androidx.core.content.ContextCompat.RECEIVER_EXPORTED,
            )
            debugReloadReceiver = receiver
        }
    }

    private fun reloadV3Assets() {
        V3AssetPackLoader.reloadAll()
        V3AssetPackLoader.prewarmCabin(ctx, selectedColor, effectiveLightMode())
        v3Stage?.reloadFromPack()
        syncV3Stage(animateDolly = false)
        Toast.makeText(ctx, "v3.0 assets reloaded", Toast.LENGTH_SHORT).show()
    }

    fun switchToLens(lens: TwinLens) {
        if (currentLens == lens) {
            renderLens()
            triggerLensAutoReveal()
            return
        }
        currentLens = lens
        hideExteriorReveal(immediate = true)
        hideCabinDock(immediate = true)
        hideKeeperDock(immediate = true)
        renderLens()
        triggerLensAutoReveal()
    }

    private fun triggerLensAutoReveal() {
        when (currentLens) {
            TwinLens.EXTERIOR -> {
                fadeViewIn(tapHud)
                fadeViewIn(bottomDock)
                scheduleExteriorHide()
            }
            TwinLens.CABIN -> {
                fadeViewIn(cabinHud)
                fadeViewIn(cabinDock)
                scheduleCabinHide()
            }
            TwinLens.KEEPER -> {
                refreshKeeperDock()
                fadeViewIn(keeperOverlay)
                scheduleKeeperHide()
            }
            TwinLens.WHEEL -> {
                wheelGaugeBar?.let { bar ->
                    bar.animate().cancel()
                    bar.alpha = 0f
                    bar.animate().alpha(1f).setDuration(220L).start()
                }
            }
        }
    }

    fun refreshActiveProfilePill() {
        val activeId = ActiveProfile.id(ctx)
        val profile = activeId?.let { ProfileManager(ctx).getById(it) }
        btnProfiles?.apply {
            text = profile?.name ?: ctx.getString(R.string.nav_profiles)
            setTextColor(if (profile != null) colorEco else colorPrimary)
        }
    }

    fun openProfileModal() {
        activeModal?.dismiss()
        activeModal = Mg4ProfileModal.show(
            ctx = ctx,
            isHostAlive = isHostAlive,
            onOpenProfileEditor = { onNavigateToDestination(R.id.profileEditFragment) },
            onChanged = {
                refreshActiveProfilePill()
                refreshWheelSummaries()
                refreshWheelGaugeBar()
            },
        ).also { dlg ->
            dlg.setOnDismissListener {
                if (activeModal === dlg) activeModal = null
                refreshActiveProfilePill()
            }
        }
    }

    // ── Live state sync from DashboardFragment / Mg4HeroDashboardController ──

    fun onTelemetrySnapshot(snapshot: Mg4HeroDashboardController.HeroSnapshot) {
        lastSnapshot = snapshot
        val loc = locale()

        // Power-On pill visible only when vehicle is OFF and hardware supports ignition awareness
        val isReady = snapshot.ready == true || PreClimate.etat != null
        btnPowerOn?.visibility = if (snapshot.ready == false && MG4Hardware.hasVehiclePowerOff()) {
            View.VISIBLE
        } else {
            View.GONE
        }

        // Update Keeper pill READY / OFF badge
        keeperReadyBadge?.apply {
            text = ctx.getString(if (isReady) R.string.spatial_keeper_ready else R.string.spatial_keeper_off)
            setTextColor(if (isReady) colorEco else colorSecondary)
            setBackgroundResource(if (isReady) R.drawable.bg_spatial_badge_ready else R.drawable.bg_spatial_badge_off)
        }
        if (currentLens == TwinLens.KEEPER) {
            refreshKeeperDock()
        }

        // Update Battery & Stats dock pill summary
        val energy = snapshot.energy
        val socStr = energy?.socPercent?.let { "${it.roundToInt().coerceIn(0, 100)}%" } ?: "— %"
        val rangeStr = energy?.rangeKm?.let {
            val v = snapshot.distanceUnit.fromKm(it.toFloat()).roundToInt()
            "$v ${snapshot.distanceUnit.short}"
        }
        dockBatteryState?.text = if (rangeStr != null) "$socStr · $rangeStr" else socStr
        dockBatteryState?.setTextColor(
            when {
                energy?.charging == true -> colorAccent
                (energy?.socPercent ?: 100f) < 20f -> colorDanger
                (energy?.socPercent ?: 100f) < 40f -> colorWarn
                else -> colorEco
            }
        )

        // Update Tap-Car HUD fields
        hudSoc?.text = socStr
        hudRange?.text = rangeStr ?: "— ${snapshot.distanceUnit.short}"
        val power = energy?.powerKw
        if (power != null && power.isFinite()) {
            val sign = if (power >= 0.05f) "+" else ""
            hudPower?.text = String.format(loc, "%s%.1f kW", sign, power)
            hudPower?.visibility = View.VISIBLE
        } else {
            hudPower?.visibility = View.GONE
        }
        updateWheelPowerGauge(power, loc)
        val outC = snapshot.outsideTempC
        hudOutside?.text = if (outC != null && outC.isFinite()) {
            ctx.getString(R.string.hero_outside_fmt, String.format(loc, "%.1f °C", outC))
        } else ""

        val pneus = snapshot.tyres
        val order = listOf(Roue.AVANT_GAUCHE, Roue.AVANT_DROITE, Roue.ARRIERE_GAUCHE, Roue.ARRIERE_DROITE)
        val kpas = order.map { pneus?.roues?.get(it)?.pression }
        val codes = order.map { pneus?.roues?.get(it)?.etat }
        val display = TyrePressure.display(kpas, codes, snapshot.tyreUnit, loc)
        hudTyreUnit?.text = display.unit
        val tyreTargets = listOf(
            hudTyreFl to R.string.hero_tyre_fl,
            hudTyreFr to R.string.hero_tyre_fr,
            hudTyreRl to R.string.hero_tyre_rl,
            hudTyreRr to R.string.hero_tyre_rr,
        )
        tyreTargets.forEachIndexed { idx, (tv, labelRes) ->
            tv ?: return@forEachIndexed
            val valText = display.values.getOrNull(idx) ?: "–"
            tv.text = "${ctx.getString(labelRes)} $valText ${display.unit}".trim()
            val alert = display.alerts.getOrNull(idx) ?: TyrePressure.Alert.NO_VALUE
            tv.setTextColor(
                when (alert) {
                    TyrePressure.Alert.ALERT -> colorDanger
                    TyrePressure.Alert.NO_VALUE -> colorSecondary
                    else -> colorPrimary
                }
            )
        }

        // Update Cabin badge & HVAC Canvas overlay (shows outside temp matching spatial-twin.js)
        val clim = snapshot.climate
        val rhd = effectiveIsRhd()
        val tempStr = snapshot.outsideTempC?.takeIf { it.isFinite() }?.let { "${it.roundToInt()}°C" }
            ?: clim?.tempC?.let { "$it°C" }
            ?: "—°C"
        cabinBadge?.text = "${if (rhd) "RHD" else "LHD"} · $tempStr"

        val parts = clim?.airFlow?.let { AirFlow.partsOf(it) }
        cabinOverlay?.apply {
            isRhd = rhd
            climateOn = clim?.powerOn == true
            tempC = clim?.tempC ?: 21
            fanLevel = clim?.fanLevel ?: 3
            faceOn = parts?.face ?: true
            feetOn = parts?.feet ?: false
            windshieldOn = parts?.windshield ?: (clim?.defrostFront == true)
            steeringHeatOn = snapshot.steeringHeat == true
            pausedForReverse = VehicleContextBus.inReverseYield
        }
        v3Stage?.apply {
            tyreAlerts = display.alerts
            cabinClimateOn = clim?.powerOn == true
            cabinTempC = clim?.tempC ?: 21
            cabinFanLevel = clim?.fanLevel ?: 3
            cabinDefrostFront = clim?.defrostFront == true
            cabinDriverSeatHeat = (if (rhd) snapshot.seatRight else snapshot.seatLeft) ?: 0
            cabinPassengerSeatHeat = (if (rhd) snapshot.seatLeft else snapshot.seatRight) ?: 0
            cabinSteeringHeat = snapshot.steeringHeat == true
        }

        // Sync tap-to-reveal Cabin climate dock pills
        val drvSeat = (if (rhd) snapshot.seatRight else snapshot.seatLeft) ?: 0
        val pasSeat = (if (rhd) snapshot.seatLeft else snapshot.seatRight) ?: 0
        cabinTempVal?.text = clim?.tempC?.let { "$it°" } ?: "—°"
        cabinSeatDrvState?.apply {
            text = if (drvSeat > 0) ctx.getString(R.string.climate_level_1).replace("1", "$drvSeat") else "OFF"
            setTextColor(if (drvSeat > 0) colorWarn else colorSecondary)
        }
        cabinSeatPasState?.apply {
            text = if (pasSeat > 0) ctx.getString(R.string.climate_level_1).replace("1", "$pasSeat") else "OFF"
            setTextColor(if (pasSeat > 0) colorWarn else colorSecondary)
        }
        val steerOn = snapshot.steeringHeat == true
        cabinWheelState?.apply {
            text = if (steerOn) "ON" else "OFF"
            setTextColor(if (steerOn) colorWarn else colorSecondary)
        }
        val climOn = clim?.powerOn == true
        val climSummary = when {
            !climOn -> "OFF"
            clim?.autoOn == true || clim?.fanLevel == 15 -> "AUTO"
            clim?.fanLevel != null -> "Fan ${clim.fanLevel}"
            else -> "ON"
        }
        cabinClimState?.apply {
            text = climSummary
            setTextColor(if (climOn) colorAccent else colorSecondary)
        }

        // Sync interactive Cabin spatial hotspots
        val hasClim = MG4Hardware.hasClimateControl()
        val defOn = clim?.defrostFront == true
        cabinHsDefrost?.apply {
            visibility = if (hasClim) View.VISIBLE else View.GONE
            text = "${ctx.getString(R.string.spatial_cabin_defrost)} · ${if (defOn) "ON" else "OFF"}"
            setTextColor(if (defOn) colorAccent else colorPrimary)
            setBackgroundResource(if (defOn) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
        }
        cabinHsScreen?.apply {
            val tStr = clim?.tempC?.let { "$it°C" } ?: "—°C"
            text = "$tStr · $climSummary"
            setTextColor(if (climOn) colorAccent else colorSecondary)
            setBackgroundResource(if (climOn) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
        }
        cabinHsWheel?.apply {
            text = "${ctx.getString(R.string.spatial_cabin_dock_wheel)} · ${if (steerOn) "ON" else "OFF"}"
            setTextColor(if (steerOn) colorWarn else colorPrimary)
        }
        val leftSeatVal = snapshot.seatLeft ?: 0
        val rightSeatVal = snapshot.seatRight ?: 0
        val leftSeatTitle = ctx.getString(if (rhd) R.string.spatial_cabin_dock_seat_pas else R.string.spatial_cabin_dock_seat_drv)
        val rightSeatTitle = ctx.getString(if (rhd) R.string.spatial_cabin_dock_seat_drv else R.string.spatial_cabin_dock_seat_pas)
        cabinHsSeatLeft?.apply {
            text = "$leftSeatTitle · ${if (leftSeatVal > 0) "Lv $leftSeatVal" else "OFF"}"
            setTextColor(if (leftSeatVal > 0) colorWarn else colorPrimary)
        }
        cabinHsSeatRight?.apply {
            text = "$rightSeatTitle · ${if (rightSeatVal > 0) "Lv $rightSeatVal" else "OFF"}"
            setTextColor(if (rightSeatVal > 0) colorWarn else colorPrimary)
        }
        layoutCabinHotspots()
        snapshot.gearRaw?.let { lastGearRaw = it }
        snapshot.speedKmh?.let { lastSpeedKmh = it }
        if (simOverride == null) {
            CoroutineScope(Dispatchers.IO).launch {
                val c = runCatching { MG4Hardware.readClosureStates() }.getOrDefault(lastClosures)
                val l = runCatching { MG4Hardware.readLightStates() }.getOrDefault(lastLights)
                if (c != lastClosures || l != lastLights) {
                    lastClosures = c
                    lastLights = l
                    handler.post { if (isHostAlive()) syncV3Stage(animateDolly = false) }
                }
            }
        }
        if (MG4Hardware.hasBatteryHeating()) {
            CoroutineScope(Dispatchers.IO).launch {
                val on = runCatching { MG4Hardware.isBatteryHeatingOn() == true }.getOrDefault(batteryHeatingOn)
                if (on != batteryHeatingOn) {
                    batteryHeatingOn = on
                    handler.post { if (isHostAlive()) refreshBatteryPreHeatUi() }
                }
            }
        }
        refreshChargingEtaPill()
        refreshMusicMiniPill()
        applyGearContext()
        syncV3Stage(animateDolly = true)
    }

    fun onDriveModeChanged(mode: DriveMode) {
        lastDriveMode = mode
        refreshDrivingPill()
    }

    fun onRegenChanged(level: RegenLevel) {
        lastRegen = level
        refreshDrivingPill()
    }

    fun onElkChanged(enabled: Boolean) {
        lastElkEnabled = enabled
        dockSafetyState?.apply {
            text = ctx.getString(if (enabled) R.string.spatial_elk_on else R.string.spatial_elk_off)
            setTextColor(if (enabled) colorWarn else colorEco)
        }
    }

    fun selectCarColor(color: Mg4CarColor) {
        selectedColor = color
        CarColorSetting.set(ctx, color)
        updateColorDot()
        applyStageVisual()
    }

    // ── Top bar & Paint Color Modal ──────────────────────────────────────────

    fun applyHandedness() {
        val controlRight = NavSide.isControlSideRight(ctx)
        (topLeft?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = Gravity.TOP or if (controlRight) Gravity.START else Gravity.END
            topLeft.layoutParams = lp
        }
        (navCorner?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = Gravity.TOP or if (controlRight) Gravity.END else Gravity.START
            navCorner.layoutParams = lp
        }
        (bottomDock as? LinearLayout)?.let { dock ->
            if (controlRight != bottomDockMirroredForRhd) {
                mirrorHorizontalLinearLayout(dock, gapPx = dp(10))
                bottomDockMirroredForRhd = controlRight
            }
        }
        (chargingEtaPill?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = Gravity.BOTTOM or if (controlRight) Gravity.START else Gravity.END
            chargingEtaPill?.layoutParams = lp
        }
        (musicMiniPill?.layoutParams as? FrameLayout.LayoutParams)?.let { lp ->
            lp.gravity = Gravity.BOTTOM or if (controlRight) Gravity.END else Gravity.START
            musicMiniPill?.layoutParams = lp
        }
    }

    private fun mirrorHorizontalLinearLayout(container: LinearLayout, gapPx: Int) {
        val children = (0 until container.childCount).map { container.getChildAt(it) }
        if (children.size < 2) return
        container.removeAllViews()
        children.reversed().forEachIndexed { idx, child ->
            (child.layoutParams as? LinearLayout.LayoutParams)?.let { lp ->
                lp.marginEnd = if (idx < children.lastIndex) gapPx else 0
                lp.marginStart = 0
                child.layoutParams = lp
            }
            container.addView(child)
        }
    }

    private fun updateColorDot() {
        colorDotView?.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(selectedColor.swatchColor)
            setStroke(dp(1), ctx.getColor(R.color.dash_border))
        }
    }

    private fun bindNavCorner() {
        btnPowerOn?.setOnClickListener {
            confirmAndPowerOffVehicle()
        }
        btnColorDot?.setOnClickListener { openColorModal() }
        btnProfiles?.setOnClickListener { openProfileModal() }
        btnSettings?.setOnClickListener {
            SettingsFragment.initialCategory = null
            onNavigateToDestination(R.id.settingsFragment)
        }
        wheelShortcutsBtn?.setOnClickListener {
            openWheelMappingMenu()
        }
        keeperDefaultsBtn?.setOnClickListener {
            SettingsFragment.initialCategory = "keeper"
            onNavigateToDestination(R.id.settingsFragment)
        }
    }

    private fun openColorModal() {
        activeModal?.dismiss()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        card.addView(buildModalHeader(ctx.getString(R.string.spatial_paint_modal_title)) { activeModal?.dismiss() })

        val grid = com.mg4.control.ui.FlowRow(ctx, 10f).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(14) }
        }
        val borderDefault = ctx.getColor(R.color.dash_border)
        Mg4CarColor.entries.forEach { carColor ->
            val active = carColor == selectedColor
            val status = V3AssetPackLoader.inspectPackStatus(carColor)
            val (statusRes, statusColor) = when (status) {
                V3AssetPackLoader.PackInstallStatus.BUNDLED -> R.string.spatial_pack_bundled to colorAccent
                V3AssetPackLoader.PackInstallStatus.INSTALLED -> R.string.spatial_pack_installed to colorEco
                V3AssetPackLoader.PackInstallStatus.PARTIAL -> R.string.spatial_pack_partial to colorWarn
                V3AssetPackLoader.PackInstallStatus.NOT_INSTALLED -> R.string.spatial_pack_not_installed to colorSecondary
            }
            val tile = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(if (active) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
                setPadding(dp(12), dp(10), dp(14), dp(10))
                minimumWidth = dp(215)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    selectCarColor(carColor)
                    activeModal?.dismiss()
                }
            }
            tile.addView(View(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(dp(22), dp(22)).apply { marginEnd = dp(10) }
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(carColor.swatchColor)
                    setStroke(dp(1), if (active) colorAccent else borderDefault)
                }
            })
            val labelCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
            }
            labelCol.addView(TextView(ctx).apply {
                text = ctx.getString(carColor.labelRes)
                setTextColor(if (active) colorAccent else colorPrimary)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            })
            labelCol.addView(TextView(ctx).apply {
                text = ctx.getString(statusRes)
                setTextColor(statusColor)
                textSize = 11f
                setTypeface(null, Typeface.BOLD)
            })
            tile.addView(labelCol)
            grid.addView(tile)
        }
        card.addView(grid)
        card.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.spatial_pack_path_hint)
            setTextColor(colorSecondary)
            textSize = 12f
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(12) }
        })
        activeModal = AppDialog.afficher(ctx, card, 820f, annulable = true)
    }

    // ── Lens & Exterior controls ─────────────────────────────────────────────

    private fun bindLensPills() {
        pillExterior?.setOnClickListener { switchToLens(TwinLens.EXTERIOR) }
        pillCabin?.setOnClickListener { switchToLens(TwinLens.CABIN) }
        pillWheel?.setOnClickListener { switchToLens(TwinLens.WHEEL) }
        pillKeeper?.setOnClickListener { switchToLens(TwinLens.KEEPER) }
    }

    private fun bindExteriorControls() {
        angleFront?.setOnClickListener { switchAngle(ExteriorAngle.FRONT) }
        angleSide?.setOnClickListener { switchAngle(ExteriorAngle.SIDE) }
        angleRear?.setOnClickListener { switchAngle(ExteriorAngle.REAR) }
        btnWheelZoom?.setOnClickListener {
            if (autoCruiseZoomTracker.active && !manualCruiseZoom) {
                autoCruiseZoomTracker.dismissByTap()
            } else {
                manualCruiseZoom = !manualCruiseZoom
            }
            syncV3Stage(animateDolly = true)
        }
        btnXray?.setOnClickListener {
            xrayEnabled = !xrayEnabled
            syncV3Stage(animateDolly = false)
        }
    }

    private fun bindTapHudInteractions() {
        val openTyres: (View) -> Unit = {
            scheduleExteriorHide()
            runCatching { TyrePopupOverlay.toggle(ctx) }
        }
        val toggleXrayLong: (View) -> Boolean = {
            xrayEnabled = !xrayEnabled
            syncV3Stage(animateDolly = false)
            true
        }
        hudTyreFl?.setOnClickListener(openTyres)
        hudTyreFr?.setOnClickListener(openTyres)
        hudTyreRl?.setOnClickListener(openTyres)
        hudTyreRr?.setOnClickListener(openTyres)
        hudTyreFl?.setOnLongClickListener(toggleXrayLong)
        hudTyreFr?.setOnLongClickListener(toggleXrayLong)
        hudTyreRl?.setOnLongClickListener(toggleXrayLong)
        hudTyreRr?.setOnLongClickListener(toggleXrayLong)
        hudChargeChip?.setOnClickListener {
            scheduleExteriorHide()
            runCatching { ChargePopupOverlay.toggle(ctx) }
        }
        hudChargeChip?.setOnLongClickListener(toggleXrayLong)
    }

    private fun switchAngle(angle: ExteriorAngle) {
        if (currentAngle == angle) return
        currentAngle = angle
        renderAngleButtons()
        applyStageVisual()
        applyGearContext()
    }

    private fun renderLens() {
        styleLensPill(pillExterior, currentLens == TwinLens.EXTERIOR)
        styleLensPill(pillCabin, currentLens == TwinLens.CABIN)
        styleLensPill(pillWheel, currentLens == TwinLens.WHEEL)
        val keeperActive = currentLens == TwinLens.KEEPER
        pillKeeper?.setBackgroundResource(if (keeperActive) R.drawable.bg_spatial_pill_active else 0)
        pillKeeperLabel?.apply {
            setTextColor(if (keeperActive) colorAccent else colorSecondary)
            compoundDrawableTintList = ColorStateList.valueOf(if (keeperActive) colorAccent else colorSecondary)
        }

        // Contextual top-start zone & Paint Color dot visibility (shown on Exterior & Keeper)
        angleGroup?.visibility = View.GONE
        cabinBadge?.visibility = if (currentLens == TwinLens.CABIN) View.VISIBLE else View.GONE
        wheelShortcutsBtn?.visibility = if (currentLens == TwinLens.WHEEL) View.VISIBLE else View.GONE
        keeperDefaultsBtn?.visibility = if (currentLens == TwinLens.KEEPER) View.VISIBLE else View.GONE
        btnColorDot?.visibility = if (currentLens == TwinLens.EXTERIOR || currentLens == TwinLens.KEEPER) View.VISIBLE else View.GONE

        cabinOverlay?.visibility = if (currentLens == TwinLens.CABIN) View.VISIBLE else View.GONE
        cabinHint?.visibility = View.GONE
        wheelOverlay?.visibility = if (currentLens == TwinLens.WHEEL) View.VISIBLE else View.GONE
        wheelGaugeBar?.visibility = if (currentLens == TwinLens.WHEEL) View.VISIBLE else View.GONE
        wheelClusterGroup?.visibility = if (ClusterModuleSettings.isSupported()) View.VISIBLE else View.GONE
        if (currentLens != TwinLens.KEEPER) keeperOverlay?.visibility = View.GONE
        if (currentLens != TwinLens.EXTERIOR) tapHud?.visibility = View.GONE
        if (currentLens != TwinLens.CABIN) cabinHud?.visibility = View.GONE

        if (currentLens == TwinLens.WHEEL) {
            refreshWheelSummaries()
            refreshWheelGaugeBar()
        }
        if (currentLens == TwinLens.KEEPER) {
            refreshKeeperDock()
        }
        renderAngleButtons()
        applyStageVisual()
        applyGearContext()
    }

    private fun styleLensPill(tv: TextView?, active: Boolean) {
        tv ?: return
        val tint = if (active) colorAccent else colorSecondary
        tv.setBackgroundResource(if (active) R.drawable.bg_spatial_pill_active else 0)
        tv.setTextColor(tint)
        tv.compoundDrawableTintList = ColorStateList.valueOf(tint)
    }

    private fun renderAngleButtons() {
        styleLensPill(angleFront, currentAngle == ExteriorAngle.FRONT)
        styleLensPill(angleSide, currentAngle == ExteriorAngle.SIDE)
        styleLensPill(angleRear, currentAngle == ExteriorAngle.REAR)
    }

    private fun effectiveLightMode(): Boolean = simOverride?.lightModeOverride ?: isLightMode()

    private fun effectiveIsRhd(): Boolean = simOverride?.isRhdOverride ?: NavSide.right(ctx)

    private fun applyStageVisual() {
        paintTintOverlay?.visibility = View.GONE
        val light = effectiveLightMode()
        if (currentLens == TwinLens.WHEEL) {
            v3Stage?.visibility = View.GONE
            stageImage?.apply {
                visibility = View.VISIBLE
                scaleX = 1f
                colorFilter = null
                scaleType = ImageView.ScaleType.FIT_CENTER
                setImageResource(Mg4SpatialPaint.wheelDrawable(light))
            }
        } else {
            stageImage?.visibility = View.GONE
            stageImage?.setImageDrawable(null)
            v3Stage?.visibility = View.VISIBLE
            syncV3Stage(animateDolly = false)
        }
    }

    private fun syncV3Stage(animateDolly: Boolean) {
        val stage = v3Stage ?: return
        val sim = simOverride
        val light = effectiveLightMode()
        val rhd = effectiveIsRhd()
        val gear = sim?.gearRaw ?: lastGearRaw ?: VehicleContextBus.gearRaw
        val speed = sim?.speedKmh ?: lastSpeedKmh
        val activeLights = sim?.lights ?: lastLights
        val activeClosures = sim?.closures ?: lastClosures
        val activeXray = sim?.xray ?: xrayEnabled
        val reversePaused = occluded || VehicleContextBus.inReverseYield || VehicleContextBus.isReverseGear(gear)

        val autoZoomActive = if (sim != null) {
            false
        } else {
            autoCruiseZoomTracker.update(
                nowMs = SystemClock.uptimeMillis(),
                speedKmh = speed,
                braking = activeLights.brake,
                enabled = V3StageSettings.isAutoCruiseZoomEnabled(ctx),
                inDriveGear = VehicleContextBus.isDriveGear(gear),
            )
        }

        val resolvedMode = V3DrivingState.resolveExteriorMode(
            gearRaw = gear,
            manualCruiseZoom = sim?.cruiseZoom ?: manualCruiseZoom,
            autoCruiseZoomActive = autoZoomActive,
        )

        stage.lens = currentLens
        stage.carColor = selectedColor
        stage.lightMode = light
        stage.isRhd = rhd
        stage.speedKmh = speed
        stage.closures = activeClosures
        stage.lights = activeLights
        stage.xrayEnabled = activeXray
        stage.pausedForReverse = reversePaused
        stage.setExteriorMode(resolvedMode, animateDolly = animateDolly)
        val wantCruiseCard = currentLens == TwinLens.EXTERIOR && resolvedMode == ExteriorMode.CRUISING_WHEEL && !reversePaused
        if (wantCruiseCard != musicExpandedForCruise) {
            musicExpandedForCruise = wantCruiseCard
            refreshMusicMiniPill()
        }

        cabinOverlay?.isRhd = rhd
        cabinOverlay?.pausedForReverse = reversePaused

        // Contextual Exterior top-left pills: Wheel-Zoom while Driving/Cruising, X-Ray while Parked
        val inExterior = currentLens == TwinLens.EXTERIOR
        val showWheelZoom = inExterior && (resolvedMode == ExteriorMode.DRIVING || resolvedMode == ExteriorMode.CRUISING_WHEEL)
        val showXray = inExterior && resolvedMode == ExteriorMode.PARKED
        btnWheelZoom?.apply {
            visibility = if (showWheelZoom) View.VISIBLE else View.GONE
            val active = resolvedMode == ExteriorMode.CRUISING_WHEEL
            setBackgroundResource(if (active) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
            setTextColor(if (active) colorAccent else colorPrimary)
        }
        btnXray?.apply {
            visibility = if (showXray) View.VISIBLE else View.GONE
            setBackgroundResource(if (activeXray) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
            setTextColor(if (activeXray) colorAccent else colorPrimary)
        }
    }

    // ── Stage tap & auto-fading docks ────────────────────────────────────────

    private fun bindStageInteractions() {
        stageHitTarget?.setOnClickListener {
            when (currentLens) {
                TwinLens.EXTERIOR -> {
                    if (autoCruiseZoomTracker.active && !manualCruiseZoom) {
                        autoCruiseZoomTracker.dismissByTap()
                        syncV3Stage(animateDolly = true)
                    } else {
                        toggleExteriorReveal()
                    }
                }
                TwinLens.CABIN -> toggleCabinDock()
                TwinLens.WHEEL -> Unit
                TwinLens.KEEPER -> toggleKeeperDock()
            }
        }
        stageHitTarget?.setOnLongClickListener {
            if (currentLens == TwinLens.CABIN) {
                openCabinHvacPopup()
                true
            } else {
                false
            }
        }
    }

    private fun openCabinHvacPopup() {
        if (MG4Hardware.hasClimateControl()) {
            runCatching { HvacPopupOverlay.toggle(ctx) }
                .onFailure { openClimateMenuModal() }
        } else {
            openClimateMenuModal()
        }
    }

    private fun toggleExteriorReveal() {
        val hud = tapHud
        val dock = bottomDock
        if (hud == null && dock == null) return
        handler.removeCallbacks(hideExteriorRunnable)
        val visibleNow = hud?.visibility == View.VISIBLE || dock?.visibility == View.VISIBLE
        if (visibleNow) {
            hideExteriorReveal()
        } else {
            fadeViewIn(hud)
            fadeViewIn(dock)
            scheduleExteriorHide()
        }
    }

    private fun scheduleExteriorHide() {
        handler.removeCallbacks(hideExteriorRunnable)
        if (activeModal == null) {
            handler.postDelayed(hideExteriorRunnable, HudFadeSetting.millis(ctx))
        }
    }

    private fun hideExteriorReveal(immediate: Boolean = false) {
        handler.removeCallbacks(hideExteriorRunnable)
        fadeViewOut(tapHud, immediate)
        fadeViewOut(bottomDock, immediate)
    }

    private fun toggleCabinDock() {
        val dock = cabinDock ?: return
        handler.removeCallbacks(hideCabinRunnable)
        if (dock.visibility == View.VISIBLE) {
            hideCabinDock()
        } else {
            fadeViewIn(cabinHud)
            fadeViewIn(dock)
            scheduleCabinHide()
        }
    }

    private fun scheduleCabinHide() {
        handler.removeCallbacks(hideCabinRunnable)
        if (activeModal == null) {
            handler.postDelayed(hideCabinRunnable, HudFadeSetting.millis(ctx))
        }
    }

    private fun hideCabinDock(immediate: Boolean = false) {
        handler.removeCallbacks(hideCabinRunnable)
        fadeViewOut(cabinHud, immediate)
        fadeViewOut(cabinDock, immediate)
    }

    private fun toggleKeeperDock() {
        val dock = keeperOverlay ?: return
        handler.removeCallbacks(hideKeeperRunnable)
        refreshKeeperDock()
        if (dock.visibility == View.VISIBLE) {
            hideKeeperDock()
        } else {
            fadeViewIn(dock)
            scheduleKeeperHide()
        }
    }

    private fun scheduleKeeperHide() {
        handler.removeCallbacks(hideKeeperRunnable)
        if (activeModal == null) {
            handler.postDelayed(hideKeeperRunnable, HudFadeSetting.millis(ctx))
        }
    }

    private fun hideKeeperDock(immediate: Boolean = false) {
        handler.removeCallbacks(hideKeeperRunnable)
        fadeViewOut(keeperOverlay, immediate)
    }

    private fun refreshKeeperDock() {
        val clim = lastSnapshot?.climate
        val cal = Calendar.getInstance()
        val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60.0 + cal.get(Calendar.MINUTE)
        val base = PreClimateSettings.lastRequest(ctx, nowMin, clim?.tempC, clim?.fanLevel)
        val camp = PreClimateSettings.camping(ctx)
        val minSoc = PreClimateSettings.minSoc(ctx)
        val det = DashcamApp.detecter(ctx)

        keeperPrecondSub?.text = "${base.tempC}°C · Fan ${base.fan} · ${base.maxMin} min"
        keeperDogSub?.text = "${base.tempC}°C · ≥$minSoc%"
        keeperCampingSub?.text = "∞ · ${camp.tempC}°C · ≥${camp.minSoc}%"
        keeperSurvSub?.text = if (det.pilotable) "Dashcam OK · ≥$minSoc%" else ctx.getString(R.string.spatial_keeper_hint)

        val etat = PreClimate.etat
        val running = etat != null
        val isCamp = etat?.req?.camping != null
        val isDog = etat?.req?.dog == true
        val isSurv = etat?.req?.surveillance == true
        val isPre = running && !isCamp && !isDog && !isSurv

        keeperPrecond?.setBackgroundResource(if (isPre) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
        keeperDog?.setBackgroundResource(if (isDog) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
        keeperCamping?.setBackgroundResource(if (isCamp) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
        keeperSurv?.setBackgroundResource(if (isSurv) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)

        keeperTurnOff?.text = ctx.getString(
            if (running) R.string.spatial_keeper_stop else R.string.spatial_keeper_turn_off
        )
    }

    private fun fadeViewIn(view: View?) {
        view ?: return
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) {
            view.alpha = 0f
            view.visibility = View.VISIBLE
        }
        view.animate().alpha(1f).setDuration(160L).start()
    }

    private fun fadeViewOut(view: View?, immediate: Boolean) {
        view ?: return
        view.animate().cancel()
        if (view.visibility != View.VISIBLE) return
        if (immediate) {
            view.visibility = View.GONE
            view.alpha = 1f
            return
        }
        view.animate().alpha(0f).setDuration(180L).withEndAction {
            view.visibility = View.GONE
            view.alpha = 1f
        }.start()
    }

    // ── Cabin Tap-to-Reveal Dock Actions ─────────────────────────────────────

    private fun bindCabinDock() {
        cabinHud?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> layoutCabinHotspots() }
        cabinHsDefrost?.setOnClickListener {
            if (!MG4Hardware.hasClimateControl()) return@setOnClickListener
            scheduleCabinHide()
            val target = !(lastSnapshot?.climate?.defrostFront == true)
            CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.setClimateDefrostFront(target) } }
        }
        cabinHsScreen?.setOnClickListener {
            hideCabinDock(immediate = true)
            openCabinHvacPopup()
        }
        cabinHsWheel?.setOnClickListener { scheduleCabinHide(); toggleSteeringHeat() }
        cabinHsSeatLeft?.setOnClickListener { scheduleCabinHide(); cycleSeatHeat(driver = !NavSide.right(ctx)) }
        cabinHsSeatRight?.setOnClickListener { scheduleCabinHide(); cycleSeatHeat(driver = NavSide.right(ctx)) }
        cabinTempDown?.setOnClickListener { scheduleCabinHide(); stepClimateTemp(-1) }
        cabinTempUp?.setOnClickListener { scheduleCabinHide(); stepClimateTemp(+1) }
        cabinSeatDrv?.setOnClickListener { scheduleCabinHide(); cycleSeatHeat(driver = true) }
        cabinSeatPas?.setOnClickListener { scheduleCabinHide(); cycleSeatHeat(driver = false) }
        cabinWheel?.setOnClickListener { scheduleCabinHide(); toggleSteeringHeat() }
        cabinVent?.setOnClickListener { scheduleCabinHide(); toggleVent() }
        cabinVent?.setOnLongClickListener {
            hideCabinDock(immediate = true)
            openWindowsModal()
            true
        }
        cabinClim?.setOnClickListener { scheduleCabinHide(); toggleClimatePower() }
        cabinMenu?.setOnClickListener {
            hideCabinDock(immediate = true)
            openClimateMenuModal()
        }
    }

    private fun layoutCabinHotspots() {
        val hud = cabinHud ?: return
        val w = hud.width.toFloat()
        val h = hud.height.toFloat()
        if (w <= 0f || h <= 0f) return
        val rhd = effectiveIsRhd()
        val stage = v3Stage
        val manifest = stage?.currentManifest()
        val mirror = manifest?.cabin?.nativeDrive?.equals("rhd", ignoreCase = true) == true && !rhd

        fun placePx(v: View?, px: Float, py: Float) {
            v ?: return
            if (v.width <= 0 || v.height <= 0) return
            v.translationX = (px - v.width * 0.5f).coerceIn(dp(8).toFloat(), (w - v.width - dp(8)).coerceAtLeast(0f))
            v.translationY = (py - v.height * 0.5f).coerceIn(dp(64).toFloat(), (h - v.height - dp(86)).coerceAtLeast(0f))
        }

        fun placeAnchor(v: View?, key: String, fallbackNx: Float, fallbackNy: Float, spreadX: Float = 0f) {
            val anchor = manifest?.cabin?.anchors?.get(key)
            if (stage != null && anchor != null && stage.width > 0 && stage.height > 0) {
                val (vx, vy) = stage.mapManifestPointToView(anchor.first, anchor.second, mirrorX = mirror)
                placePx(v, vx + spreadX, vy)
            } else {
                placePx(v, w * fallbackNx + spreadX, h * fallbackNy)
            }
        }

        placeAnchor(cabinHsDefrost, "defrost_front", 0.50f, 0.12f)
        placeAnchor(cabinHsScreen, "screen", 0.50f, 0.24f)
        placeAnchor(cabinHsWheel, "wheel", if (rhd) 0.56f else 0.44f, 0.28f, spreadX = dp(if (rhd) 92 else -92).toFloat())
        val leftKey = if (rhd) "seat_pas" else "seat_drv"
        val rightKey = if (rhd) "seat_drv" else "seat_pas"
        placeAnchor(cabinHsSeatLeft, leftKey, 0.45f, 0.51f, spreadX = -dp(110).toFloat())
        placeAnchor(cabinHsSeatRight, rightKey, 0.55f, 0.51f, spreadX = dp(110).toFloat())
    }

    private fun openClimateMenuModal() {
        val section = pageComfort ?: run {
            openCabinHvacPopup()
            return
        }
        activeModal?.dismiss()
        val originalParent = section.parent as? ViewGroup ?: return
        val originalIndex = originalParent.indexOfChild(section)
        val originalVisibility = section.visibility
        originalParent.removeView(section)
        section.visibility = View.VISIBLE

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        card.addView(buildModalHeader(ctx.getString(R.string.spatial_cabin_dock_menu)) { activeModal?.dismiss() })

        val topBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_spatial_pill)
            setPadding(dp(14), dp(10), dp(14), dp(10))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        if (MG4Hardware.hasClimateControl()) {
            topBar.addView(TextView(ctx).apply {
                text = ctx.getString(R.string.settings_keep_ac)
                setTextColor(colorPrimary)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            topBar.addView(Switch(ctx).apply {
                isChecked = AcKeepOff.isOn(ctx)
                setOnCheckedChangeListener { _, checked -> AcKeepOff.setOn(ctx, checked) }
            })
            topBar.addView(buildActionButton(ctx.getString(R.string.shortcuts_action_hvac_popup), accent = true) {
                activeModal?.dismiss()
                runCatching { HvacPopupOverlay.toggle(ctx) }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginStart = dp(10) }
            })
            card.addView(topBar)
        }

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(480)).apply { topMargin = dp(10) }
            addView(section, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        card.addView(scroll)

        val dialog = AppDialog.afficher(ctx, card, 1080f, annulable = true)
        dialog.setOnDismissListener {
            (section.parent as? ViewGroup)?.removeView(section)
            section.visibility = originalVisibility
            if (section.parent == null) {
                originalParent.addView(section, originalIndex.coerceIn(0, originalParent.childCount))
            }
            if (activeModal === dialog) activeModal = null
        }
        activeModal = dialog
    }

    private fun stepClimateTemp(delta: Int) {
        if (!MG4Hardware.hasClimateControl()) return
        val clim = lastSnapshot?.climate
        val minT = clim?.tempMin ?: 17
        val maxT = clim?.tempMax ?: 32
        val target = ((clim?.tempC ?: 21) + delta).coerceIn(minT, maxT)
        cabinTempVal?.text = "$target°"
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                MG4Hardware.setClimatePower(true)
                MG4Hardware.setClimateTemp(target)
            }
        }
    }

    private fun cycleSeatHeat(driver: Boolean) {
        val rhd = NavSide.right(ctx)
        val useRightSeat = (driver && rhd) || (!driver && !rhd)
        val snap = lastSnapshot
        val cur = (if (useRightSeat) snap?.seatRight else snap?.seatLeft) ?: 0
        val next = (cur + 1) % 4
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                if (useRightSeat) MG4Hardware.setSeatHeatRight(next) else MG4Hardware.setSeatHeatLeft(next)
            }
        }
    }

    private fun toggleSteeringHeat() {
        val next = !(lastSnapshot?.steeringHeat ?: false)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { MG4Hardware.setSteeringHeat(next) }
        }
    }

    private fun toggleClimatePower() {
        if (!MG4Hardware.hasClimateControl()) return
        val next = !(lastSnapshot?.climate?.powerOn ?: false)
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { MG4Hardware.setClimatePower(next) }
        }
    }

    // ── Wheel interactions & live summaries ──────────────────────────────────

    private fun bindWheelInteractions() {
        wheelOverlay?.onLeftClusterTapped = null
        wheelOverlay?.onRightClusterTapped = null
        wheelOverlay?.onKeyTapped = null
        wheelGaugeToggle?.setOnClickListener {
            val next = !ClusterModuleSettings.isEnabled(ctx)
            ClusterProfiles.update(ctx, emptyList()) { it.copy(enabled = next) }
            ClusterModuleOverlay.refresh(ctx, "wheel_bar")
            refreshWheelGaugeBar()
        }
        wheelGaugeNext?.setOnClickListener {
            ClusterModuleOverlay.nextModule(ctx)
            refreshWheelGaugeBar()
        }
        wheelGaugeConfig?.setOnClickListener {
            activeModal?.dismiss()
            activeModal = ClusterSettingsDialog.showStandalone(ctx) {
                refreshWheelGaugeBar()
                activeModal = null
            }
        }
    }

    private fun updateWheelPowerGauge(powerKw: Float?, loc: Locale) {
        val kw = powerKw?.takeIf { it.isFinite() } ?: 0f
        val sign = if (kw >= 0.05f) "+" else ""
        wheelPowerVal?.text = String.format(loc, "%s%.1f kW", sign, kw)
        wheelPowerVal?.setTextColor(
            when {
                kw < -0.05f -> colorEco
                kw > 0.05f -> colorAccent
                else -> colorPrimary
            }
        )
        val regenFrac = if (kw < -0.05f) (kotlin.math.abs(kw) / 60f).coerceIn(0f, 1f) else 0f
        val driveFrac = if (kw > 0.05f) (kw / 150f).coerceIn(0f, 1f) else 0f
        val halfW = ((wheelPowerBar?.width ?: dp(116)) - dp(2)).coerceAtLeast(1) / 2f
        wheelPowerRegen?.let { v ->
            val lp = v.layoutParams
            lp.width = (halfW * regenFrac).roundToInt()
            v.layoutParams = lp
        }
        wheelPowerDrive?.let { v ->
            val lp = v.layoutParams
            lp.width = (halfW * driveFrac).roundToInt()
            v.layoutParams = lp
        }
    }

    private fun openWheelMappingMenu() {
        activeModal?.dismiss()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        card.addView(buildModalHeader(ctx.getString(R.string.spatial_wheel_map_menu_title)) { activeModal?.dismiss() })
        card.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.spatial_wheel_map_menu_desc)
            setTextColor(colorSecondary)
            textSize = 14f
            setPadding(0, dp(8), 0, dp(14))
        })

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(buildActionButton(ctx.getString(R.string.spatial_wheel_left_cluster), accent = true) {
            activeModal?.dismiss()
            openWheelClusterModal(isRight = false, initialKeyCode = 17)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply { marginEnd = dp(8) }
        })
        row.addView(buildActionButton(ctx.getString(R.string.spatial_wheel_right_cluster), accent = true) {
            activeModal?.dismiss()
            openWheelClusterModal(isRight = true, initialKeyCode = 286)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f).apply { marginEnd = dp(8) }
        })
        row.addView(buildActionButton(ctx.getString(R.string.spatial_wheel_cycles_bubbles), accent = false) {
            activeModal?.dismiss()
            SettingsFragment.initialCategory = "wheel"
            onNavigateToDestination(R.id.settingsFragment)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(64), 1f)
        })
        card.addView(row)
        activeModal = AppDialog.afficher(ctx, card, 860f, annulable = true)
    }

    private fun refreshWheelGaugeBar() {
        val on = ClusterModuleSettings.isEnabled(ctx)
        wheelGaugeToggle?.apply {
            text = "${ctx.getString(R.string.spatial_wheel_gauge_label)} · ${if (on) "ON" else "OFF"}"
            setTextColor(if (on) colorEco else colorSecondary)
        }
        val activeMod = runCatching {
            val cfg = ClusterProfiles.effective(ctx)
            val bib = ClusterModuleSettings.library(ctx)
            val ids = ClusterModuleDefs.ids(cfg, com.mg4.control.model.ClusterTab.NAVIGATION) +
                ClusterModuleDefs.ids(cfg, com.mg4.control.model.ClusterTab.MEDIA)
            ids.firstNotNullOfOrNull { id -> bib.firstOrNull { it.id == id }?.name }
                ?: bib.firstOrNull()?.name
        }.getOrNull() ?: "—"
        wheelGaugeMod?.text = activeMod
        wheelGaugeNext?.alpha = if (on) 1f else 0.4f
        wheelGaugeNext?.isEnabled = on
    }

    private fun refreshWheelSummaries() {
        val sld = { kc: Int ->
            listOf(
                "S: ${labelForAction(mappedAction(kc, PressType.SINGLE, null))}",
                "L: ${labelForAction(mappedAction(kc, PressType.LONG, null))}",
                "D: ${labelForAction(mappedAction(kc, PressType.DOUBLE, null))}",
            )
        }
        val joySpecs = listOf(297 to "↑", 298 to "↓", 299 to "←", 300 to "→", 301 to "OK")
        wheelOverlay?.apply {
            leftStarLines = sld(17)
            rightStarLines = sld(286)
            rightJoyRows = joySpecs.map { (kc, sym) ->
                val sAct = mappedAction(kc, PressType.SINGLE, null)
                val lAct = mappedAction(kc, PressType.LONG, null)
                val dAct = mappedAction(kc, PressType.DOUBLE, null)
                val best = when {
                    sAct != ShortcutAction.NONE -> labelForAction(sAct)
                    lAct != ShortcutAction.NONE -> "L: ${labelForAction(lAct)}"
                    dAct != ShortcutAction.NONE -> "D: ${labelForAction(dAct)}"
                    else -> ctx.getString(R.string.shortcuts_action_none)
                }
                Mg4WheelOverlayView.KeyMappingRow(
                    keyCode = kc,
                    badge = sym,
                    summary = best,
                    sSet = sAct != ShortcutAction.NONE,
                    lSet = lAct != ShortcutAction.NONE,
                    dSet = dAct != ShortcutAction.NONE,
                )
            }
        }
    }

    private fun mappedAction(keyCode: Int, press: PressType, profileId: String?): ShortcutAction {
        val capture = AdvancedShortcuts.isEnabled(ctx) && KeyCaptureService.isEnabled(ctx)
        if (!capture && AdvancedShortcuts.isStar(keyCode) && press != PressType.DOUBLE && profileId == null) {
            val slot = AdvancedShortcuts.classicSlot(keyCode, press) ?: return ShortcutAction.NONE
            return ShortcutAction.fromId(classicPrefs.getInt("shortcut_$slot", 0))
        }
        if (profileId == null) {
            return AdvancedShortcuts.resolve(ctx, keyCode, press)?.action ?: ShortcutAction.NONE
        }
        return AdvancedShortcuts.actionFor(ctx, keyCode, press, profileId) ?: ShortcutAction.NONE
    }

    private fun labelForAction(action: ShortcutAction): String {
        if (action == ShortcutAction.NONE) return ctx.getString(R.string.shortcuts_action_none)
        return ShortcutCatalog.items(ctx).firstOrNull { it.action == action }?.label ?: action.name
    }

    private fun labelForSlot(slot: String, action: ShortcutAction): String {
        val base = labelForAction(action)
        return when (action) {
            ShortcutAction.OPEN_CUSTOM_APP -> classicPrefs.getString("shortcut_${slot}_custom_app", null)
                ?.let { pkg ->
                    runCatching {
                        val pm = ctx.packageManager
                        val nm = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0)).toString()
                        ctx.getString(R.string.shortcuts_open_custom_prefix) + " " + nm
                    }.getOrNull()
                } ?: base
            ShortcutAction.APPLY_PROFILE -> classicPrefs.getString("shortcut_${slot}_profile_id", null)
                ?.let { id -> ProfileManager(ctx).getById(id)?.name }
                ?.let { ctx.getString(R.string.shortcuts_profile_prefix) + " " + it } ?: base
            ShortcutAction.CUSTOM -> CustomShortcutSettings.get(ctx, classicPrefs.getString("shortcut_${slot}_custom_id", null))
                ?.let { ctx.getString(R.string.shortcuts_custom_prefix) + " " + it.name } ?: base
            ShortcutAction.RUN_RULE -> RuleChooser.nom(ctx, classicPrefs.getString("shortcut_${slot}_rule_id", null))
                ?.let { "$base : $it" } ?: base
            else -> base
        }
    }

    // ── Keeper 4 mode cards (Tap = instant start, Hold = edit settings) ──────

    private fun bindKeeperCards() {
        bindKeeperCard(keeperPrecond, dog = false, surv = false, camping = false)
        bindKeeperCard(keeperDog, dog = true, surv = false, camping = false)
        bindKeeperCard(keeperCamping, dog = false, surv = false, camping = true)
        bindKeeperCard(keeperSurv, dog = false, surv = true, camping = false)
        keeperSchedule?.setOnClickListener {
            hideKeeperDock(immediate = true)
            openPowerManagementModal()
        }
        keeperTurnOff?.setOnClickListener {
            if (PreClimate.etat != null) {
                PreClimate.arreter()
                refreshKeeperDock()
                scheduleKeeperHide()
            } else {
                hideKeeperDock(immediate = true)
                confirmAndPowerOffVehicle()
            }
        }
    }

    private fun bindKeeperCard(view: View?, dog: Boolean, surv: Boolean, camping: Boolean) {
        view ?: return
        view.setOnClickListener {
            startKeeperImmediately(dog = dog, surv = surv, camping = camping)
        }
        view.setOnLongClickListener {
            runCatching { PreClimatePopupOverlay.toggle(ctx) }
            true
        }
    }

    private fun startKeeperImmediately(dog: Boolean, surv: Boolean, camping: Boolean) {
        CoroutineScope(Dispatchers.IO).launch {
            val inPark = runCatching { MG4Hardware.isVehicleInPark() }.getOrNull()
            val speedKmh = runCatching { MG4Hardware.getVehicleSpeedKmh() }.getOrNull()
            val soc = runCatching { EnergyReader.soc() }.getOrNull()
            withContext(Dispatchers.Main) {
                if (!isHostAlive()) return@withContext
                val cal = Calendar.getInstance()
                val nowMin = cal.get(Calendar.HOUR_OF_DAY) * 60.0 + cal.get(Calendar.MINUTE)
                val clim = lastSnapshot?.climate
                val base = PreClimateSettings.lastRequest(ctx, nowMin, clim?.tempC, clim?.fanLevel)
                val req = when {
                    camping -> base.copy(
                        mode = PreClimateMode.NOW,
                        dog = false,
                        surveillance = false,
                        camping = PreClimateSettings.camping(ctx),
                    )
                    dog -> base.copy(
                        mode = PreClimateMode.NOW,
                        maxMin = PreClimatePlan.DOG_MAX_MIN,
                        dog = true,
                        surveillance = false,
                        camping = null,
                    )
                    surv -> base.copy(
                        mode = PreClimateMode.NOW,
                        dog = false,
                        surveillance = true,
                        camping = null,
                    )
                    else -> base.copy(
                        mode = PreClimateMode.NOW,
                        dog = false,
                        surveillance = false,
                        camping = null,
                    )
                }
                val minSocPct = req.camping?.minSoc ?: PreClimateSettings.minSoc(ctx)
                val verdict = PreClimateSafetyGate.checkPreStart(
                    inPark = inPark,
                    speedKmh = speedKmh,
                    socPct = soc,
                    minSocPct = minSocPct,
                )
                if (verdict != PreClimateSafetyGate.PreStartDecision.ALLOWED) {
                    val msgRes = if (verdict == PreClimateSafetyGate.PreStartDecision.LOW_BATTERY) {
                        R.string.preclim_low_battery_refused
                    } else {
                        R.string.spatial_keeper_park_req
                    }
                    Toast.makeText(ctx, msgRes, Toast.LENGTH_LONG).show()
                    return@withContext
                }
                PreClimate.demarrer(
                    context = ctx,
                    req = req,
                    surRefus = { msgRes ->
                        if (isHostAlive()) Toast.makeText(ctx, msgRes, Toast.LENGTH_LONG).show()
                    },
                    surDepart = {
                        AppLogger.i("MG4_SPATIAL", "Keeper started immediately (dog=$dog, surv=$surv, camping=$camping)")
                        refreshKeeperDock()
                    },
                )
            }
        }
    }

    // ── Bottom 4-Pill Tap / Hold Dock (Driving · Safety · Vents · Battery) ───

    private fun bindBottomDock() {
        dockDriving?.setOnClickListener {
            scheduleExteriorHide()
            onCycleDriveMode()
        }
        dockDriving?.setOnLongClickListener {
            openSectionModal(ctx.getString(R.string.profile_cat_drive), pageDrive, saveKind = "drive")
            true
        }

        dockSafety?.setOnClickListener {
            scheduleExteriorHide()
            onToggleElk()
        }
        dockSafety?.setOnLongClickListener {
            openSectionModal(ctx.getString(R.string.profile_cat_safety), pageSafety, saveKind = "safety")
            true
        }

        dockVents?.setOnClickListener {
            scheduleExteriorHide()
            toggleVent()
        }
        dockVents?.setOnLongClickListener {
            openWindowsModal()
            true
        }

        dockBattery?.setOnClickListener { openBatteryStatsModal() }
        dockBattery?.setOnLongClickListener {
            openBatteryStatsModal()
            true
        }
    }

    private fun refreshDrivingPill() {
        val modeLabel = when (lastDriveMode) {
            DriveMode.ECO -> ctx.getString(R.string.drive_eco)
            DriveMode.NORMAL -> ctx.getString(R.string.drive_normal)
            DriveMode.SPORT -> ctx.getString(R.string.drive_sport)
            DriveMode.SNOW -> ctx.getString(R.string.drive_snow)
            DriveMode.CUSTOM -> ctx.getString(R.string.drive_custom)
        }
        val regenLabel = when (lastRegen) {
            RegenLevel.OFF -> ctx.getString(R.string.regen_off)
            RegenLevel.LOW -> ctx.getString(R.string.regen_low)
            RegenLevel.MEDIUM -> ctx.getString(R.string.regen_medium)
            RegenLevel.HIGH -> ctx.getString(R.string.regen_high)
            RegenLevel.ADAPTIVE -> ctx.getString(R.string.regen_adaptive_short)
            RegenLevel.ONE_PEDAL -> ctx.getString(R.string.regen_one_pedal)
        }
        dockDrivingState?.text = "$modeLabel · $regenLabel"
        dockDrivingState?.setTextColor(
            when (lastDriveMode) {
                DriveMode.ECO -> colorEco
                DriveMode.SPORT -> colorWarn
                else -> colorAccent
            }
        )
    }

    private fun toggleVent() {
        ventActive = !ventActive
        updateVentPill()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { PowerWindows.prepare() }
            if (ventActive) {
                val pulseMs = runCatching { PowerWindows.pulseMs(ctx) }.getOrDefault(800L)
                runCatching { PowerWindows.pulseAll(WindowCommand.Direction.DOWN, pulseMs) }
                if (MG4Hardware.hasClimateControl()) {
                    runCatching {
                        MG4Hardware.setClimatePower(true)
                        MG4Hardware.setClimateLoopMode(1)
                        MG4Hardware.setClimateFan(4)
                    }
                }
            } else {
                runCatching { PowerWindows.autoAll(WindowCommand.Direction.UP) }
                if (MG4Hardware.hasClimateControl()) {
                    runCatching { MG4Hardware.setClimatePower(false) }
                }
            }
        }
    }

    private fun updateVentPill() {
        val label = ctx.getString(if (ventActive) R.string.spatial_vents_open else R.string.spatial_vents_closed)
        val col = if (ventActive) colorAccent else colorSecondary
        dockVentsState?.apply {
            text = label
            setTextColor(col)
        }
        cabinVentState?.apply {
            text = if (ventActive) "ON" else "OFF"
            setTextColor(col)
        }
    }

    // ── Centered Pop-Up Modals ───────────────────────────────────────────────

    private fun openSectionModal(title: String, section: ViewGroup?, saveKind: String? = null) {
        section ?: return
        activeModal?.dismiss()

        val originalParent = section.parent as? ViewGroup ?: return
        val originalIndex = originalParent.indexOfChild(section)
        val originalVisibility = section.visibility
        originalParent.removeView(section)
        section.visibility = View.VISIBLE

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        card.addView(buildModalHeader(title) { activeModal?.dismiss() })

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(460),
            ).apply { topMargin = dp(10) }
            addView(
                section,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ),
            )
        }
        card.addView(scroll)

        val activeProfile = if (saveKind != null) {
            ActiveProfile.id(ctx)?.let { ProfileManager(ctx).getById(it) }
        } else null
        if (activeProfile != null) {
            card.addView(buildActionButton(ctx.getString(R.string.spatial_save_to_profile_fmt, activeProfile.name), accent = true) {
                CoroutineScope(Dispatchers.IO).launch {
                    val updated = if (saveKind == "drive") {
                        val dm = runCatching { MG4Hardware.getDriveMode() }.getOrNull() ?: lastDriveMode
                        val rg = runCatching { MG4Hardware.getRegenLevel() }.getOrNull() ?: lastRegen
                        val es = runCatching { MG4Hardware.isEnergySavingOn() }.getOrDefault(activeProfile.energySaving)
                        activeProfile.copy(
                            driveEnabled = true,
                            regenEnabled = true,
                            driveMode = dm,
                            regenLevel = rg,
                            energySaving = es,
                        )
                    } else {
                        val elkM = runCatching { MG4Hardware.getElkMode() }.getOrDefault(activeProfile.elkMode).let { if (it > 0) it else activeProfile.elkMode }
                        val elkS = runCatching { MG4Hardware.getElkSensitivity() }.getOrDefault(activeProfile.elkSensitivity).let { if (it > 0) it else activeProfile.elkSensitivity }
                        val aebOn = runCatching { MG4Hardware.isAebEnabled() }.getOrDefault(activeProfile.aebEnabled)
                        val aebM = runCatching { MG4Hardware.getAebMode() }.getOrDefault(activeProfile.aebMode).let { if (it > 0) it else activeProfile.aebMode }
                        val aebS = runCatching { MG4Hardware.getAebSensitivity() }.getOrDefault(activeProfile.aebSensitivity).let { if (it > 0) it else activeProfile.aebSensitivity }
                        val tsr = runCatching { MG4Hardware.isTsrOn() }.getOrDefault(activeProfile.tsrEnabled)
                        val esc = runCatching { MG4Hardware.isEscOn() }.getOrNull() ?: activeProfile.escEnabled
                        val dms = runCatching { MG4Hardware.isDrowsinessOn() }.getOrNull() ?: activeProfile.drowsinessEnabled
                        activeProfile.copy(
                            safetyEnabled = true,
                            elkMode = elkM,
                            elkSensitivity = elkS,
                            aebEnabled = aebOn,
                            aebMode = aebM,
                            aebSensitivity = aebS,
                            tsrEnabled = tsr,
                            escEnabled = esc,
                            drowsinessEnabled = dms,
                        )
                    }
                    ProfileManager(ctx).save(updated)
                    withContext(Dispatchers.Main) {
                        if (isHostAlive()) {
                            refreshActiveProfilePill()
                            Toast.makeText(ctx, ctx.getString(R.string.spatial_save_to_profile_fmt, updated.name), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)).apply { topMargin = dp(10) }
            })
        }

        val dialog = AppDialog.afficher(ctx, card, 1080f, annulable = true)
        dialog.setOnDismissListener {
            (section.parent as? ViewGroup)?.removeView(section)
            section.visibility = originalVisibility
            if (section.parent == null) {
                originalParent.addView(section, originalIndex.coerceIn(0, originalParent.childCount))
            }
            if (activeModal === dialog) activeModal = null
        }
        activeModal = dialog
    }

    private fun openWindowsModal() {
        activeModal?.dismiss()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        card.addView(buildModalHeader(ctx.getString(R.string.spatial_popup_windows_title)) { activeModal?.dismiss() })

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(500)).apply { topMargin = dp(10) }
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }

        // Quick 4-button action bar (Close All, Vent 20%, Open All, Lock Doors)
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        row.addView(buildActionButton(ctx.getString(R.string.spatial_win_closed), accent = !ventActive) {
            ventActive = false; updateVentPill()
            CoroutineScope(Dispatchers.IO).launch { runCatching { PowerWindows.prepare(); PowerWindows.autoAll(WindowCommand.Direction.UP) } }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(6) } })

        row.addView(buildActionButton(ctx.getString(R.string.spatial_win_vent), accent = ventActive) {
            ventActive = true; updateVentPill()
            CoroutineScope(Dispatchers.IO).launch {
                val ms = runCatching { PowerWindows.pulseMs(ctx) }.getOrDefault(800L)
                runCatching { PowerWindows.prepare(); PowerWindows.pulseAll(WindowCommand.Direction.DOWN, ms) }
            }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(6) } })

        row.addView(buildActionButton(ctx.getString(R.string.spatial_win_open), accent = false) {
            ventActive = true; updateVentPill()
            CoroutineScope(Dispatchers.IO).launch { runCatching { PowerWindows.prepare(); PowerWindows.autoAll(WindowCommand.Direction.DOWN) } }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f).apply { marginEnd = dp(6) } })

        row.addView(buildActionButton(ctx.getString(R.string.preclim_lock_ok), accent = false) {
            CoroutineScope(Dispatchers.IO).launch {
                val ok = runCatching { MG4Hardware.lockDoors(repli = false) }.getOrDefault(false)
                withContext(Dispatchers.Main) {
                    if (isHostAlive()) Toast.makeText(ctx, if (ok) R.string.preclim_lock_ok else R.string.preclim_lock_failed, Toast.LENGTH_SHORT).show()
                }
            }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(54), 1f) })
        body.addView(row)

        // 2x2 Individual PowerWindow controls (Up / Down)
        val winSpecs = listOf(
            PowerWindow.FRONT_LEFT to R.string.win_front_left,
            PowerWindow.FRONT_RIGHT to R.string.win_front_right,
            PowerWindow.REAR_LEFT to R.string.win_rear_left,
            PowerWindow.REAR_RIGHT to R.string.win_rear_right,
        )
        listOf(winSpecs.subList(0, 2), winSpecs.subList(2, 4)).forEach { pair ->
            val r = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
            }
            pair.forEachIndexed { idx, (win, labelRes) ->
                val cell = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_spatial_pill)
                    setPadding(dp(12), dp(8), dp(10), dp(8))
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        if (idx == 0) marginEnd = dp(8)
                    }
                }
                val titleCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                titleCol.addView(TextView(ctx).apply {
                    text = ctx.getString(labelRes)
                    setTextColor(colorPrimary)
                    textSize = 15f
                    setTypeface(null, Typeface.BOLD)
                })
                if (win.hasPositionSensor) {
                    titleCol.addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.win_cal_sensor)
                        setTextColor(colorEco)
                        textSize = 11f
                    })
                }
                cell.addView(titleCol)
                cell.addView(buildActionButton(ctx.getString(R.string.win_pulse_open), accent = false) {
                    CoroutineScope(Dispatchers.IO).launch { runCatching { PowerWindows.prepare(); PowerWindows.shortPress(win, WindowCommand.Direction.DOWN) } }
                }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)).apply { marginEnd = dp(6) } })
                cell.addView(buildActionButton(ctx.getString(R.string.win_pulse_close), accent = true) {
                    CoroutineScope(Dispatchers.IO).launch { runCatching { PowerWindows.prepare(); PowerWindows.shortPress(win, WindowCommand.Direction.UP) } }
                }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(42)) })
                r.addView(cell)
            }
            body.addView(r)
        }

        body.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.spatial_win_sensor_note)
            setTextColor(colorSecondary)
            textSize = 13f
            setPadding(0, dp(10), 0, dp(10))
        })

        // Embedded Window Auto-Close Panel
        val autoCard = runCatching {
            val v = LayoutInflater.from(ctx).inflate(R.layout.automation_card_windows, body, false)
            WindowAutoClosePanel().bind(v)
            v
        }.getOrNull()
        if (autoCard != null) {
            body.addView(autoCard)
        } else {
            body.addView(buildActionButton(ctx.getString(R.string.spatial_popup_open_auto), accent = false) {
                activeModal?.dismiss()
                SettingsFragment.initialCategory = "automation"
                onNavigateToDestination(R.id.settingsFragment)
            }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(52)) })
        }

        scroll.addView(body)
        card.addView(scroll)
        activeModal = AppDialog.afficher(ctx, card, 960f, annulable = true)
    }

    private fun openPowerManagementModal() {
        activeModal?.dismiss()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(16), dp(14), dp(16), dp(14))
        }
        val (chargeCard, cleanup) = ChargePopupOverlay.createInAppView(ctx) {
            activeModal?.dismiss()
        }
        val maxCardH = minOf(dp(380), (ctx.resources.displayMetrics.heightPixels * 0.68f).roundToInt().coerceAtLeast(dp(260)))
        chargeCard.layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            maxCardH,
        )
        card.addView(chargeCard)

        val footer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(10)
            }
        }
        if (MG4Hardware.hasBatteryHeating()) {
            var bhOn = runCatching { MG4Hardware.isBatteryHeatingOn() == true }.getOrDefault(false)
            lateinit var bhBtn: MaterialButton
            fun paintBh() {
                bhBtn.text = "${ctx.getString(R.string.shortcuts_action_battery_heat)} : ${if (bhOn) "ON" else "OFF"}"
                bhBtn.backgroundTintList = ColorStateList.valueOf(ctx.getColor(if (bhOn) R.color.dash_accent_dim else R.color.dash_btn))
                bhBtn.setTextColor(if (bhOn) colorAccent else colorPrimary)
                bhBtn.strokeColor = ColorStateList.valueOf(ctx.getColor(if (bhOn) R.color.dash_accent else R.color.dash_border))
            }
            bhBtn = buildActionButton("", accent = bhOn) {
                val target = !bhOn
                bhOn = target
                paintBh()
                CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.setBatteryHeating(target) } }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
            }
            paintBh()
            footer.addView(bhBtn)
        }
        footer.addView(buildActionButton(ctx.getString(R.string.spatial_power_mgmt_preclim), accent = true) {
            activeModal?.dismiss()
            runCatching { PreClimatePopupOverlay.openScheduled(ctx) }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
        })
        footer.addView(buildActionButton(ctx.getString(R.string.spatial_popup_open_stats), accent = false) {
            activeModal?.dismiss()
            SettingsFragment.initialCategory = "stats"
            onNavigateToDestination(R.id.settingsFragment)
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        })
        card.addView(footer)

        val scroll = ScrollView(ctx).apply {
            isFillViewport = true
            addView(card)
        }
        val screenWdp = ctx.resources.displayMetrics.widthPixels / ctx.resources.displayMetrics.density
        val dlgWidthDp = minOf(1140f, (screenWdp - 32f).coerceAtLeast(640f))
        val dlg = AppDialog.afficher(ctx, scroll, dlgWidthDp, annulable = true)
        dlg.setOnDismissListener {
            cleanup()
            if (activeModal === dlg) activeModal = null
        }
        activeModal = dlg
    }

    private fun openBatteryStatsModal() {
        activeModal?.dismiss()
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        card.addView(buildModalHeader(ctx.getString(R.string.spatial_popup_battery_title)) { activeModal?.dismiss() })

        val snap = lastSnapshot
        val energy = snap?.energy
        val cState = ChargeMonitor.etat
        val hist = runCatching { StatsStore(ctx).history() }.getOrNull()

        val socText = energy?.socPercent?.let { "${it.roundToInt().coerceIn(0, 100)} %" } ?: "— %"
        val rangeText = energy?.rangeKm?.let {
            val v = snap.distanceUnit.fromKm(it.toFloat()).roundToInt()
            "$v ${snap.distanceUnit.short}"
        } ?: "—"
        val powerText = energy?.powerKw?.takeIf { it.isFinite() }?.let {
            String.format(locale(), "%.1f kW", it)
        } ?: "0.0 kW"

        card.addView(TextView(ctx).apply {
            text = "$socText   ·   $rangeText   ·   $powerText"
            setTextColor(colorEco)
            textSize = 23f
            setTypeface(null, Typeface.BOLD)
            setPadding(0, dp(10), 0, dp(4))
        })
        if (hist != null) {
            card.addView(TextView(ctx).apply {
                text = "${ctx.getString(R.string.stats_cat_trips)}: ${hist.trips.size}   ·   ${ctx.getString(R.string.stats_cat_charges)}: ${hist.charges.size}"
                setTextColor(colorSecondary)
                textSize = 14f
                setPadding(0, 0, 0, dp(12))
            })
        }

        // Charge Target Limit chips (40..100%)
        card.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.spatial_hud_limit)
            setTextColor(colorSecondary)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        var chosenLim = cState?.limitePct ?: 80
        val limRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(10)
            }
        }
        val limBtns = mutableMapOf<Int, MaterialButton>()
        fun paintLim() {
            limBtns.forEach { (pct, b) ->
                val on = pct == chosenLim
                b.backgroundTintList = ColorStateList.valueOf(ctx.getColor(if (on) R.color.dash_accent_dim else R.color.dash_btn))
                b.setTextColor(if (on) colorAccent else colorPrimary)
                b.strokeColor = ColorStateList.valueOf(ctx.getColor(if (on) R.color.dash_accent else R.color.dash_border))
            }
        }
        listOf(40, 50, 60, 70, 80, 90, 100).forEachIndexed { idx, pct ->
            val btn = buildActionButton("$pct%", accent = pct == chosenLim) {
                chosenLim = pct
                paintLim()
                ChargeMonitor.demanderLimite(pct)
            }.apply {
                textSize = 13f
                insetTop = 0; insetBottom = 0
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (idx < 6) marginEnd = dp(4) }
            }
            limBtns[pct] = btn
            limRow.addView(btn)
        }
        card.addView(limRow)

        // AC Charge Current chips (6A / 8A / 16A / Max)
        card.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.charge_popup_current)
            setTextColor(colorSecondary)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        var chosenCur = cState?.courantCode ?: ChargeCurrent.CODE_MAX
        val curRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6)
                bottomMargin = dp(12)
            }
        }
        val curBtns = mutableMapOf<Int, MaterialButton>()
        fun paintCur() {
            curBtns.forEach { (code, b) ->
                val on = code == chosenCur
                b.backgroundTintList = ColorStateList.valueOf(ctx.getColor(if (on) R.color.dash_accent_dim else R.color.dash_btn))
                b.setTextColor(if (on) colorAccent else colorPrimary)
                b.strokeColor = ColorStateList.valueOf(ctx.getColor(if (on) R.color.dash_accent else R.color.dash_border))
            }
        }
        for (code in 1..ChargeCurrent.CODE_MAX) {
            val amps = ChargeCurrent.amperes(code)
            val lbl = amps?.let { "$it A" } ?: ctx.getString(R.string.charge_current_max)
            val btn = buildActionButton(lbl, accent = code == chosenCur) {
                chosenCur = code
                paintCur()
                ChargeMonitor.demanderCourant(code)
            }.apply {
                textSize = 13f
                insetTop = 0; insetBottom = 0
                layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply { if (code < ChargeCurrent.CODE_MAX) marginEnd = dp(6) }
            }
            curBtns[code] = btn
            curRow.addView(btn)
        }
        card.addView(curRow)

        if (MG4Hardware.hasBatteryHeating()) {
            var bhOn = runCatching { MG4Hardware.isBatteryHeatingOn() == true }.getOrDefault(false)
            lateinit var bhBtn: MaterialButton
            fun paintBh() {
                bhBtn.text = "${ctx.getString(R.string.shortcuts_action_battery_heat)} : ${if (bhOn) "ON" else "OFF"}"
                bhBtn.backgroundTintList = ColorStateList.valueOf(ctx.getColor(if (bhOn) R.color.dash_accent_dim else R.color.dash_btn))
                bhBtn.setTextColor(if (bhOn) colorAccent else colorPrimary)
                bhBtn.strokeColor = ColorStateList.valueOf(ctx.getColor(if (bhOn) R.color.dash_accent else R.color.dash_border))
            }
            bhBtn = buildActionButton("", accent = bhOn) {
                val target = !bhOn
                bhOn = target
                paintBh()
                CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.setBatteryHeating(target) } }
            }.apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(46)).apply { bottomMargin = dp(10) }
            }
            paintBh()
            card.addView(bhBtn)
        }

        val actionsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val lockProposal = cState?.verrou?.let { ChargePortLock.propose(it, false) }
        if (lockProposal != null) {
            val lockLbl = ctx.getString(if (lockProposal == ChargePortLock.UNLOCK) R.string.charge_port_unlock else R.string.charge_port_lock)
            actionsRow.addView(buildActionButton(lockLbl, accent = false) {
                ChargeMonitor.demanderVerrou(lockProposal)
                Toast.makeText(ctx, R.string.charge_port_sending, Toast.LENGTH_SHORT).show()
            }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) } })
        }
        actionsRow.addView(buildActionButton(ctx.getString(R.string.spatial_popup_open_charge), accent = true) {
            activeModal?.dismiss()
            runCatching { ChargePopupOverlay.toggle(ctx) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f).apply { marginEnd = dp(6) } })

        actionsRow.addView(buildActionButton(ctx.getString(R.string.settings_cluster_tyres), accent = false) {
            activeModal?.dismiss()
            runCatching { TyrePopupOverlay.toggle(ctx) }
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(52), 0.85f).apply { marginEnd = dp(6) } })

        actionsRow.addView(buildActionButton(ctx.getString(R.string.spatial_popup_open_stats), accent = false) {
            activeModal?.dismiss()
            SettingsFragment.initialCategory = "stats"
            onNavigateToDestination(R.id.settingsFragment)
        }.apply { layoutParams = LinearLayout.LayoutParams(0, dp(52), 1f) })
        card.addView(actionsRow)

        if (MG4Hardware.hasVehiclePowerOff()) {
            card.addView(MaterialButton(ctx).apply {
                text = ctx.getString(R.string.vehicle_power_dialog_title)
                setTextColor(colorDanger)
                textSize = 16f
                backgroundTintList = ColorStateList.valueOf(ctx.getColor(R.color.dash_danger_dim))
                strokeColor = ColorStateList.valueOf(colorDanger)
                strokeWidth = dp(1)
                cornerRadius = dp(14)
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(12) }
                setOnClickListener {
                    activeModal?.dismiss()
                    confirmAndPowerOffVehicle()
                }
            })
        }

        activeModal = AppDialog.afficher(ctx, card, 920f, annulable = true)
    }

    private fun confirmAndPowerOffVehicle() {
        CoroutineScope(Dispatchers.IO).launch {
            val inPark = runCatching { MG4Hardware.isVehicleInPark() }.getOrNull()
            withContext(Dispatchers.Main) {
                if (!isHostAlive()) return@withContext
                if (inPark == true) {
                    AppDialog.confirmer(
                        ctx,
                        titre = ctx.getString(R.string.vehicle_power_dialog_title),
                        message = ctx.getString(R.string.vehicle_power_dialog_msg),
                        ton = AppDialog.Ton.DANGER,
                        icone = R.drawable.ic_overlay_power,
                        oui = ctx.getString(R.string.vehicle_power_dialog_confirm),
                        non = ctx.getString(R.string.vehicle_power_dialog_cancel),
                        onOui = {
                            CoroutineScope(Dispatchers.IO).launch {
                                val ok = MG4Hardware.vehiclePowerOff()
                                AppLogger.i("MG4_SPATIAL", "Vehicle power off -> $ok")
                            }
                        },
                    )
                } else {
                    Toast.makeText(ctx, R.string.vehicle_power_need_park, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    // ── Interactive Zoomed Left & Right Steering-Wheel Cluster Mapper Pop-Ups ─

    private data class ClusterHotspot(
        val keyCode: Int,
        val nx: Float,
        val ny: Float,
        val shortLabel: String,
    )

    private fun openWheelClusterModal(isRight: Boolean, initialKeyCode: Int) {
        activeModal?.dismiss()
        var selectedKey = initialKeyCode
        var scopeProfileId: String? = null
        var learnRunnable: Runnable? = null

        val hotspots = if (isRight) {
            listOf(
                ClusterHotspot(286, 0.330f, 0.582f, "★ 286"),
                ClusterHotspot(301, 0.592f, 0.495f, "OK"),
                ClusterHotspot(297, 0.588f, 0.400f, "↑"),
                ClusterHotspot(298, 0.594f, 0.582f, "↓"),
                ClusterHotspot(299, 0.488f, 0.492f, "←"),
                ClusterHotspot(300, 0.695f, 0.492f, "→"),
            )
        } else {
            listOf(
                ClusterHotspot(17, 0.670f, 0.582f, "★ 17"),
            )
        }

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }
        val titleRes = if (isRight) R.string.spatial_wheel_right_cluster else R.string.spatial_wheel_left_cluster
        card.addView(buildModalHeader(ctx.getString(titleRes)) { activeModal?.dismiss() })

        val split = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(12)
            }
        }

        // Left column: Macro crop image + crisp hotspot canvas + key chips + OEM info pills
        val leftCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(dp(300), ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(18) }
        }
        val photoWrap = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(dp(300), dp(270))
            background = GradientDrawable().apply {
                setColor(ctx.getColor(R.color.stage_dark_bg))
                cornerRadius = dp(18).toFloat()
                setStroke(dp(1), ctx.getColor(R.color.dash_border))
            }
            clipToOutline = true
        }
        photoWrap.addView(ImageView(ctx).apply {
            layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            scaleType = ImageView.ScaleType.CENTER_CROP
            setImageResource(Mg4SpatialPaint.wheelClusterDrawable(isRight, isLightMode()))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        })

        // Right column: Interactive Capture bar + Profile Scope + Short/Long/Double editor + Test S/L/D
        val rightCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val keyTitleView = TextView(ctx).apply {
            setTextColor(colorPrimary)
            textSize = 20f
            setTypeface(null, Typeface.BOLD)
        }
        val keySubView = TextView(ctx).apply {
            setTextColor(colorSecondary)
            textSize = 13f
            setPadding(0, dp(2), 0, dp(8))
        }
        val captureRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_spatial_pill)
            setPadding(dp(12), dp(8), dp(10), dp(8))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        val statusTextView = TextView(ctx).apply {
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val captureActionBtn = buildActionButton("", accent = true) {}
        captureRow.addView(statusTextView)
        captureRow.addView(captureActionBtn)

        val scopeRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = dp(8)
            }
        }
        val scopeScroller = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val scopeChips = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        scopeScroller.addView(scopeChips)
        scopeRow.addView(TextView(ctx).apply {
            text = ctx.getString(R.string.wheel_scope_label) + " "
            setTextColor(colorSecondary)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
        })
        scopeRow.addView(scopeScroller, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        val rowsBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val doubleWarnView = TextView(ctx).apply {
            text = ctx.getString(R.string.spatial_wheel_double_warn)
            setTextColor(colorWarn)
            textSize = 12f
            setPadding(0, dp(2), 0, dp(8))
            visibility = View.GONE
        }

        val chipRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        val chipViews = mutableMapOf<Int, TextView>()
        lateinit var overlayView: View
        lateinit var refreshClusterDetail: () -> Unit

        fun pickTargetForSlot(slot: String, action: ShortcutAction, onDone: () -> Unit) {
            when (action) {
                ShortcutAction.OPEN_CUSTOM_APP -> {
                    val pm = ctx.packageManager
                    val apps = pm.queryIntentActivities(
                        Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0
                    ).map { it to it.loadLabel(pm).toString() }.sortedBy { it.second.lowercase() }
                    val curPkg = classicPrefs.getString("shortcut_${slot}_custom_app", null)
                    AppDialog.choisir(
                        ctx,
                        titre = ctx.getString(R.string.shortcuts_pick_app_title),
                        sousTitre = ctx.getString(R.string.choice_count_apps, apps.size),
                        choix = apps.map { (info, nm) -> AppDialog.Choix(nm, icone = runCatching { info.loadIcon(pm) }.getOrNull()) },
                        annuler = ctx.getString(R.string.profile_cancel),
                        choisi = apps.indexOfFirst { it.first.activityInfo.packageName == curPkg },
                    ) { idx ->
                        classicPrefs.edit().putString("shortcut_${slot}_custom_app", apps[idx].first.activityInfo.packageName).apply()
                        onDone()
                    }
                }
                ShortcutAction.APPLY_PROFILE -> {
                    val profs = ProfileManager(ctx).getAll()
                    if (profs.isEmpty()) {
                        Toast.makeText(ctx, R.string.shortcuts_no_profiles, Toast.LENGTH_SHORT).show()
                        return
                    }
                    val curId = classicPrefs.getString("shortcut_${slot}_profile_id", null)
                    AppDialog.choisir(
                        ctx,
                        titre = ctx.getString(R.string.shortcuts_pick_profile_title),
                        sousTitre = ctx.getString(R.string.choice_count_profiles, profs.size),
                        choix = profs.map { p ->
                            if (!p.appliesDrive) AppDialog.Choix(p.name, pastille = "") else {
                                val (bg, fg) = OverlayKit.pastilleMode(ctx, p.driveMode)
                                AppDialog.Choix(p.name, pastille = p.driveMode.label, fondPastille = bg, textePastille = fg)
                            }
                        },
                        annuler = ctx.getString(R.string.profile_cancel),
                        choisi = profs.indexOfFirst { it.id == curId },
                    ) { idx ->
                        classicPrefs.edit().putString("shortcut_${slot}_profile_id", profs[idx].id).apply()
                        onDone()
                    }
                }
                ShortcutAction.RUN_RULE -> {
                    val key = "shortcut_${slot}_rule_id"
                    RuleChooser.choisir(ctx, classicPrefs.getString(key, null)) { r ->
                        classicPrefs.edit().putString(key, r.id).apply()
                        onDone()
                    }
                }
                ShortcutAction.CUSTOM -> {
                    val key = "shortcut_${slot}_custom_id"
                    CustomShortcutDialog.choisir(ctx, classicPrefs.getString(key, null)) { c ->
                        classicPrefs.edit().putString(key, c.id).apply()
                        onDone()
                    }
                }
                else -> onDone()
            }
        }

        fun assignPress(keyCode: Int, press: PressType, action: ShortcutAction) {
            val capture = AdvancedShortcuts.isEnabled(ctx) && KeyCaptureService.isEnabled(ctx)
            if (!capture && AdvancedShortcuts.isStar(keyCode) && press != PressType.DOUBLE && scopeProfileId == null) {
                val slot = AdvancedShortcuts.classicSlot(keyCode, press) ?: return
                val saveClassic = {
                    classicPrefs.edit().putInt("shortcut_$slot", action.id).apply()
                    refreshClusterDetail()
                    refreshWheelSummaries()
                }
                if (action == ShortcutAction.NONE) saveClassic() else pickTargetForSlot(slot, action, saveClassic)
                return
            }
            val mirror = {
                if (AdvancedShortcuts.isStar(keyCode) && scopeProfileId == null) {
                    AdvancedShortcuts.mirrorStarToClassic(ctx, keyCode, press)
                }
            }
            if (action == ShortcutAction.NONE) {
                AdvancedShortcuts.remove(ctx, keyCode, press, scopeProfileId)
                mirror()
                refreshClusterDetail()
                refreshWheelSummaries()
                return
            }
            val slot = AdvancedShortcuts.slotKey(keyCode, press, scopeProfileId)
            pickTargetForSlot(slot, action) {
                AdvancedShortcuts.set(ctx, keyCode, press, action, scopeProfileId)
                mirror()
                refreshClusterDetail()
                refreshWheelSummaries()
            }
        }

        fun openPressActionPicker(keyCode: Int, press: PressType, currentAct: ShortcutAction) {
            val allItems = ShortcutCatalog.items(ctx)
            val actions = allItems.filter { it.action != ShortcutAction.NONE }
            AppDialog.choisir(
                ctx,
                titre = ctx.getString(R.string.wheel_pick_action),
                sousTitre = WheelKeys.nom(ctx, keyCode),
                choix = actions.map { AppDialog.Choix(it.label, icone = ctx.getDrawable(ShortcutIcons.of(it.action)), teinte = true) },
                annuler = ctx.getString(R.string.profile_cancel),
                choisi = actions.indexOfFirst { it.action == currentAct },
                compact = true,
                aucun = ctx.getString(R.string.pick_action_none),
                onAucun = { assignPress(keyCode, press, ShortcutAction.NONE) },
            ) { idx -> assignPress(keyCode, press, actions[idx].action) }
        }

        fun rebuildScopeChips() {
            scopeChips.removeAllViews()
            val profs = listOf<DrivingProfile?>(null) + ProfileManager(ctx).getAll()
            profs.forEach { p ->
                val isSel = scopeProfileId == p?.id
                scopeChips.addView(TextView(ctx).apply {
                    text = p?.name ?: ctx.getString(R.string.adv_sc_all_profiles)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(if (isSel) colorAccent else colorSecondary)
                    setBackgroundResource(if (isSel) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
                    setPadding(dp(10), dp(4), dp(10), dp(4))
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        scopeProfileId = p?.id
                        refreshClusterDetail()
                    }
                })
            }
        }

        refreshClusterDetail = {
            overlayView.invalidate()
            val serviceOn = KeyCaptureService.isEnabled(ctx)
            val advOn = AdvancedShortcuts.isEnabled(ctx)
            val capture = serviceOn && advOn

            chipViews.forEach { (kc, tv) ->
                val active = kc == selectedKey
                tv.setTextColor(if (active) colorAccent else colorPrimary)
                tv.setBackgroundResource(if (active) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
            }
            rebuildScopeChips()
            keyTitleView.text = WheelKeys.nom(ctx, selectedKey)
            keySubView.text = ctx.getString(R.string.spatial_wheel_oem_default, selectedKey)

            statusTextView.text = ctx.getString(
                when {
                    !serviceOn -> R.string.wheel_status_service_off
                    advOn -> R.string.wheel_status_on
                    else -> R.string.wheel_status_off
                }
            )
            statusTextView.setTextColor(if (capture) colorEco else colorWarn)
            captureActionBtn.text = ctx.getString(
                when {
                    !serviceOn -> R.string.wheel_open_settings
                    advOn -> R.string.wheel_disable
                    else -> R.string.wheel_enable
                }
            )
            captureActionBtn.layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38)).apply { marginStart = dp(8) }
            captureActionBtn.setOnClickListener {
                when {
                    !serviceOn -> {
                        val opened = runCatching {
                            ctx.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                            true
                        }.getOrDefault(false)
                        if (!opened) Toast.makeText(ctx, R.string.wheel_status_service_off, Toast.LENGTH_LONG).show()
                    }
                    advOn -> {
                        AdvancedShortcuts.setEnabled(ctx, false)
                        refreshClusterDetail()
                        refreshWheelSummaries()
                    }
                    else -> {
                        AppDialog.confirmer(
                            ctx,
                            titre = ctx.getString(R.string.adv_sc_enable_warn_title),
                            message = ctx.getString(R.string.adv_sc_enable_warn_msg),
                            ton = AppDialog.Ton.ALERTE,
                            oui = ctx.getString(R.string.wheel_enable),
                            non = ctx.getString(R.string.profile_cancel),
                            onOui = {
                                AdvancedShortcuts.setEnabled(ctx, true)
                                AdvancedShortcuts.migrateStars(ctx)
                                refreshClusterDetail()
                                refreshWheelSummaries()
                            },
                        )
                    }
                }
            }

            rowsBox.removeAllViews()
            var hasDouble = false
            listOf(
                PressType.SINGLE to R.string.shortcuts_press_single,
                PressType.LONG to R.string.shortcuts_press_long,
                PressType.DOUBLE to R.string.wheel_press_double,
            ).forEach { (press, pressRes) ->
                val locked = !capture && (!AdvancedShortcuts.isStar(selectedKey) || press == PressType.DOUBLE)
                val directAct = if (scopeProfileId != null || capture) {
                    AdvancedShortcuts.actionFor(ctx, selectedKey, press, scopeProfileId)
                } else null
                val globalAct = AdvancedShortcuts.actionFor(ctx, selectedKey, press, null) ?: ShortcutAction.NONE
                val act = when {
                    scopeProfileId != null -> directAct ?: ShortcutAction.NONE
                    else -> mappedAction(selectedKey, press, null)
                }
                if (!locked && press == PressType.DOUBLE && act != ShortcutAction.NONE) hasDouble = true
                val inherited = directAct == null && scopeProfileId != null && globalAct != ShortcutAction.NONE
                val slot = AdvancedShortcuts.slotKey(selectedKey, press, scopeProfileId)
                val actText = when {
                    locked -> "🔒 ${ctx.getString(R.string.wheel_locked)}"
                    inherited -> ctx.getString(R.string.wheel_inherited_fmt, labelForSlot(AdvancedShortcuts.slotKey(selectedKey, press, null), globalAct))
                    else -> labelForSlot(slot, act)
                }
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(R.drawable.bg_spatial_pill)
                    setPadding(dp(14), dp(10), dp(14), dp(10))
                    isClickable = true
                    isFocusable = true
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
                    setOnClickListener {
                        if (locked) {
                            Toast.makeText(ctx, R.string.wheel_locked_hint, Toast.LENGTH_LONG).show()
                        } else {
                            openPressActionPicker(selectedKey, press, act)
                        }
                    }
                }
                row.addView(TextView(ctx).apply {
                    text = ctx.getString(pressRes)
                    setTextColor(colorSecondary)
                    textSize = 14f
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(dp(84), ViewGroup.LayoutParams.WRAP_CONTENT)
                })
                row.addView(TextView(ctx).apply {
                    text = actText
                    val hasAct = !locked && act != ShortcutAction.NONE && !inherited
                    setTextColor(if (hasAct) colorAccent else colorPrimary)
                    textSize = 15f
                    setTypeface(null, if (hasAct) Typeface.BOLD else Typeface.NORMAL)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                row.addView(TextView(ctx).apply {
                    text = if (locked) "" else "›"
                    setTextColor(colorSecondary)
                    textSize = 18f
                    setPadding(dp(8), 0, 0, 0)
                })
                rowsBox.addView(row)
            }
            doubleWarnView.visibility = if (hasDouble) View.VISIBLE else View.GONE
        }

        val mutedOemCircles: List<Triple<Float, Float, Int>> = if (isRight) {
            listOf(
                Triple(0.328f, 0.345f, R.string.spatial_wheel_oem_phone),
                Triple(0.330f, 0.466f, R.string.spatial_wheel_oem_media),
            )
        } else {
            listOf(
                Triple(0.672f, 0.345f, R.string.spatial_wheel_oem_voice),
                Triple(0.670f, 0.466f, R.string.spatial_wheel_adas_note),
            )
        }

        overlayView = object : View(ctx) {
            private val d = resources.displayMetrics.density
            private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
            private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
            private val mutedBoxPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2f * d
                color = 0xAA64748B.toInt()
                pathEffect = DashPathEffect(floatArrayOf(6f * d, 5f * d), 0f)
            }
            private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                textAlign = Paint.Align.CENTER
                textSize = 12f * d
                typeface = Typeface.create(Typeface.DEFAULT, Typeface.BOLD)
            }

            override fun onDraw(canvas: Canvas) {
                super.onDraw(canvas)
                val w = width.toFloat(); val h = height.toFloat()
                if (w <= 0f || h <= 0f) return
                if (!isRight) {
                    canvas.drawRoundRect(w * 0.21f, h * 0.34f, w * 0.585f, h * 0.635f, 16f * d, 16f * d, mutedBoxPaint)
                }
                mutedOemCircles.forEach { (mx, my, _) ->
                    canvas.drawCircle(w * mx, h * my, 13.5f * d, mutedBoxPaint)
                }
                hotspots.forEach { hs ->
                    val cx = w * hs.nx; val cy = h * hs.ny
                    val active = hs.keyCode == selectedKey
                    val anyMapped = PressType.entries.any { mappedAction(hs.keyCode, it, scopeProfileId) != ShortcutAction.NONE }
                    val col = if (active) 0xFF00E5FF.toInt() else if (anyMapped) 0xFF00E676.toInt() else 0xFFCBD5E1.toInt()
                    ringPaint.color = col; ringPaint.strokeWidth = (if (active) 3.2f else 1.8f) * d; dotPaint.color = col
                    val r = (if (active) 19f else 15f) * d
                    canvas.drawCircle(cx, cy, r, ringPaint)
                    canvas.drawCircle(cx, cy, 3.5f * d, dotPaint)
                    lblPaint.color = col
                    canvas.drawText(hs.shortLabel, cx, cy + r + 14f * d, lblPaint)
                }
            }

            override fun onTouchEvent(event: MotionEvent): Boolean {
                if (event.action == MotionEvent.ACTION_UP && width > 0 && height > 0) {
                    val nx = event.x / width.toFloat(); val ny = event.y / height.toFloat()
                    val hit = hotspots.minByOrNull { hypot((it.nx - nx).toDouble(), (it.ny - ny).toDouble()) }
                    if (hit != null && hypot((hit.nx - nx).toDouble(), (hit.ny - ny).toDouble()) < 0.12) {
                        selectedKey = hit.keyCode
                        refreshClusterDetail()
                        performClick()
                        return true
                    }
                    val oemHit = mutedOemCircles.minByOrNull { hypot((it.first - nx).toDouble(), (it.second - ny).toDouble()) }
                    if (oemHit != null && hypot((oemHit.first - nx).toDouble(), (oemHit.second - ny).toDouble()) < 0.11) {
                        Toast.makeText(ctx, oemHit.third, Toast.LENGTH_LONG).show()
                        performClick()
                        return true
                    }
                    if (!isRight && nx in 0.21f..0.585f && ny in 0.34f..0.635f) {
                        Toast.makeText(ctx, R.string.spatial_wheel_adas_note, Toast.LENGTH_LONG).show()
                        performClick()
                        return true
                    }
                }
                return super.onTouchEvent(event)
            }

            override fun performClick(): Boolean = super.performClick()
        }
        photoWrap.addView(overlayView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        leftCol.addView(photoWrap)

        // OEM info pills matching web cluster mapper
        val oemRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(8) }
        }
        val oemItems = if (isRight) {
            listOf("Voice" to R.string.spatial_wheel_oem_voice, "Media" to R.string.spatial_wheel_oem_media, "Phone" to R.string.spatial_wheel_oem_phone)
        } else {
            listOf("ADAS 5-way" to R.string.spatial_wheel_adas_note)
        }
        oemItems.forEachIndexed { idx, (lbl, msgRes) ->
            oemRow.addView(TextView(ctx).apply {
                text = lbl
                gravity = Gravity.CENTER
                textSize = 11f
                setTextColor(colorSecondary)
                setBackgroundResource(R.drawable.bg_spatial_pill)
                setPadding(dp(8), dp(4), dp(8), dp(4))
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < oemItems.lastIndex) marginEnd = dp(4)
                }
                setOnClickListener { Toast.makeText(ctx, msgRes, Toast.LENGTH_LONG).show() }
            })
        }
        leftCol.addView(oemRow)

        val standardCodes = setOf(17, 18, 286, 297, 298, 299, 300, 301)
        val extraLearned = AdvancedShortcuts.all(ctx).map { it.keyCode }.distinct().filter { it !in standardCodes }
        val allSelectable = hotspots.map { it.keyCode to it.shortLabel } + extraLearned.map { it to "#$it" }
        val chipScroller = HorizontalScrollView(ctx).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = dp(10) }
        }
        chipRow.layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        allSelectable.forEach { (kc, lbl) ->
            val chip = TextView(ctx).apply {
                text = lbl
                gravity = Gravity.CENTER
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setPadding(dp(8), dp(5), dp(8), dp(5))
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(4) }
                setOnClickListener { selectedKey = kc; refreshClusterDetail() }
            }
            chipRow.addView(chip)
            chipViews[kc] = chip
        }
        chipScroller.addView(chipRow)
        leftCol.addView(chipScroller)
        leftCol.addView(buildActionButton(ctx.getString(if (isRight) R.string.spatial_wheel_switch_left else R.string.spatial_wheel_switch_right), accent = false) {
            openWheelClusterModal(isRight = !isRight, initialKeyCode = if (isRight) 17 else 286)
        }.apply { layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(44)).apply { topMargin = dp(8) } })

        // Right Column assembly
        rightCol.addView(keyTitleView)
        rightCol.addView(keySubView)
        rightCol.addView(captureRow)
        rightCol.addView(scopeRow)
        rightCol.addView(rowsBox)
        rightCol.addView(doubleWarnView)

        // Test Short / Long / Double simulation buttons
        val testRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(8) }
        }
        listOf(
            PressType.SINGLE to R.string.spatial_wheel_test_short,
            PressType.LONG to R.string.spatial_wheel_test_long,
            PressType.DOUBLE to R.string.spatial_wheel_test_double,
        ).forEachIndexed { idx, (press, lblRes) ->
            testRow.addView(buildActionButton(ctx.getString(lblRes), accent = false) {
                val act = mappedAction(selectedKey, press, scopeProfileId)
                if (act == ShortcutAction.NONE) {
                    Toast.makeText(ctx, R.string.shortcuts_action_none, Toast.LENGTH_SHORT).show()
                } else {
                    val slot = AdvancedShortcuts.slotKey(selectedKey, press, scopeProfileId)
                    runCatching {
                        ctx.startService(Intent(ctx, MG4ControlService::class.java).apply {
                            action = MG4ControlService.ACTION_ADV_SHORTCUT
                            putExtra(MG4ControlService.EXTRA_ADV_ACTION, act.name)
                            putExtra(MG4ControlService.EXTRA_ADV_SLOT, slot)
                            if (act == ShortcutAction.CUSTOM) {
                                putExtra(MG4ControlService.EXTRA_ADV_CUSTOM, classicPrefs.getString("shortcut_${slot}_custom_id", null))
                            }
                        })
                    }
                }
            }.apply {
                textSize = 13f
                insetTop = 0; insetBottom = 0
                layoutParams = LinearLayout.LayoutParams(0, dp(42), 1f).apply { if (idx < 2) marginEnd = dp(6) }
            })
        }
        rightCol.addView(testRow)

        // + Learn Firmware Key + Cycles & Bubbles link
        val footerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        footerRow.addView(buildActionButton(ctx.getString(R.string.spatial_wheel_learn_key), accent = false) {
            val waitDlg = AppDialog.confirmer(
                ctx,
                titre = ctx.getString(R.string.wheel_capture_title),
                message = ctx.getString(R.string.wheel_capture_msg),
                oui = ctx.getString(R.string.profile_cancel),
                non = null,
                onOui = {
                    learnRunnable?.let { handler.removeCallbacks(it) }
                    KeyCaptureService.listener = null
                },
            )
            val stopLearn = Runnable { KeyCaptureService.listener = null; runCatching { waitDlg.dismiss() } }
            learnRunnable = stopLearn
            handler.postDelayed(stopLearn, 15_000L)
            KeyCaptureService.listener = { code ->
                handler.post {
                    handler.removeCallbacks(stopLearn)
                    KeyCaptureService.listener = null
                    runCatching { waitDlg.dismiss() }
                    if (!chipViews.containsKey(code)) {
                        val chip = TextView(ctx).apply {
                            text = "#$code"
                            gravity = Gravity.CENTER
                            textSize = 12f
                            setTypeface(null, Typeface.BOLD)
                            setPadding(dp(8), dp(5), dp(8), dp(5))
                            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34)).apply { marginEnd = dp(4) }
                            setOnClickListener { selectedKey = code; refreshClusterDetail() }
                        }
                        chipRow.addView(chip)
                        chipViews[code] = chip
                    }
                    selectedKey = code
                    Toast.makeText(ctx, ctx.getString(R.string.wheel_capture_added, WheelKeys.nom(ctx, code)), Toast.LENGTH_SHORT).show()
                    refreshClusterDetail()
                }
            }
        }.apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f).apply { marginEnd = dp(8) }
        })
        footerRow.addView(buildActionButton(ctx.getString(R.string.spatial_wheel_open_full), accent = true) {
            activeModal?.dismiss()
            SettingsFragment.initialCategory = "wheel"
            onNavigateToDestination(R.id.settingsFragment)
        }.apply {
            textSize = 14f
            layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
        })
        rightCol.addView(footerRow)

        split.addView(leftCol)
        split.addView(rightCol)
        card.addView(split)

        refreshClusterDetail()
        val dlg = AppDialog.afficher(ctx, card, 980f, annulable = true)
        dlg.setOnDismissListener {
            learnRunnable?.let { handler.removeCallbacks(it) }
            KeyCaptureService.listener = null
            if (activeModal === dlg) activeModal = null
        }
        activeModal = dlg
    }

    // ── WS 7 & WS 8: Persistent Charging ETA Pill, Battery Pre-Heat, Music Mini-Player, Gear Context ──

    private fun attachHudOverlayPills() {
        val host = spatialRoot ?: return
        val controlRight = NavSide.isControlSideRight(ctx)

        // 1. Charging ETA + Drive-Accessible Battery Pre-Heat Pill
        val etaText = TextView(ctx).apply {
            textColorPrimaryBold(14f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(dp(12), dp(8), dp(10), dp(8))
            minHeight = dp(48)
            gravity = Gravity.CENTER_VERTICAL
            setOnClickListener { openPowerManagementModal() }
        }
        val preHeatBtn = TextView(ctx).apply {
            text = "${ctx.getString(R.string.spatial_hud_preheat_short)} OFF"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorSecondary)
            setBackgroundResource(R.drawable.bg_spatial_pill)
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(12), dp(6), dp(12), dp(6))
            visibility = if (MG4Hardware.hasBatteryHeating()) View.VISIBLE else View.GONE
            setOnClickListener { toggleBatteryHeatingDriveSafe() }
        }
        val etaPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_spatial_hud_panel)
            setPadding(dp(6), dp(4), dp(6), dp(4))
            visibility = View.GONE
            addView(etaText)
            addView(preHeatBtn)
        }
        host.addView(
            etaPill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or if (controlRight) Gravity.START else Gravity.END,
            ).apply {
                bottomMargin = dp(104)
                marginStart = dp(16)
                marginEnd = dp(16)
            },
        )
        chargingEtaPill = etaPill
        chargingEtaText = etaText
        chargingPreHeatBtn = preHeatBtn

        // 2. Driver-Side Music Mini-Player Pill / Expanded Cruising Music Card (WS 2 / WS 7)
        fun makeTransportBtn(symbol: String, onClick: () -> Unit): TextView = TextView(ctx).apply {
            text = symbol
            textSize = 16f
            setTypeface(null, Typeface.BOLD)
            setTextColor(colorPrimary)
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            setBackgroundResource(R.drawable.bg_spatial_pill)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
        val artView = ImageView(ctx).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            background = GradientDrawable().apply {
                setColor(ctx.getColor(R.color.dash_btn))
                cornerRadius = dp(12).toFloat()
            }
            clipToOutline = true
            visibility = View.GONE
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val trackTv = TextView(ctx).apply {
            text = ctx.getString(R.string.spatial_hud_media_idle)
            setTextColor(colorPrimary)
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(220)
        }
        val artistTv = TextView(ctx).apply {
            setTextColor(colorSecondary)
            textSize = 12f
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = dp(220)
            visibility = View.GONE
        }
        val progFill = View(ctx).apply {
            setBackgroundColor(colorAccent)
            layoutParams = FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val progTrack = FrameLayout(ctx).apply {
            setBackgroundColor(ctx.getColor(R.color.dash_border))
            visibility = View.GONE
            addView(progFill)
        }
        val prevBtn = makeTransportBtn("⏮") {
            MediaMiniPlayerController.previous()
            handler.postDelayed({ if (isHostAlive()) refreshMusicMiniPill() }, 350L)
        }
        val playBtn = makeTransportBtn("⏯") {
            MediaMiniPlayerController.playPause()
            handler.postDelayed({ if (isHostAlive()) refreshMusicMiniPill() }, 350L)
        }
        val nextBtn = makeTransportBtn("⏭") {
            MediaMiniPlayerController.next()
            handler.postDelayed({ if (isHostAlive()) refreshMusicMiniPill() }, 350L)
        }
        val transportRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(prevBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) })
            addView(playBtn, LinearLayout.LayoutParams(dp(48), dp(48)).apply { marginEnd = dp(4) })
            addView(nextBtn, LinearLayout.LayoutParams(dp(48), dp(48)))
        }
        val textCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(10), dp(2), dp(8), dp(2))
            addView(trackTv)
            addView(artistTv)
            addView(
                progTrack,
                LinearLayout.LayoutParams(dp(190), dp(3)).apply { topMargin = dp(6) },
            )
            addView(
                transportRow,
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = dp(4)
                },
            )
        }
        val mediaPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundResource(R.drawable.bg_spatial_hud_panel)
            setPadding(dp(8), dp(6), dp(8), dp(6))
            visibility = View.GONE
            addView(artView, LinearLayout.LayoutParams(dp(88), dp(88)).apply { marginEnd = dp(8) })
            addView(textCol)
        }
        host.addView(
            mediaPill,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM or if (controlRight) Gravity.END else Gravity.START,
            ).apply {
                bottomMargin = dp(104)
                marginStart = dp(16)
                marginEnd = dp(16)
            },
        )
        musicMiniPill = mediaPill
        musicArtView = artView
        musicTrackText = trackTv
        musicArtistText = artistTv
        musicProgressTrack = progTrack
        musicProgressFill = progFill
        musicPlayPauseBtn = playBtn

        // 3. Drive-accessible Battery Pre-Heat pill in Cabin Dock (when supported by BMS)
        val cDock = cabinDock as? LinearLayout
        if (cDock != null && MG4Hardware.hasBatteryHeating()) {
            val stateTv = TextView(ctx).apply {
                text = "OFF"
                setTextColor(colorSecondary)
                textSize = 15f
                setTypeface(null, Typeface.BOLD)
            }
            val pill = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_spatial_pill)
                setPadding(dp(12), 0, dp(12), 0)
                isClickable = true
                isFocusable = true
                setOnClickListener {
                    scheduleCabinHide()
                    toggleBatteryHeatingDriveSafe()
                }
                addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.spatial_hud_preheat_short)
                    setTextColor(colorSecondary)
                    textSize = 12f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(stateTv)
            }
            val insertAt = (cDock.childCount - 1).coerceAtLeast(0)
            cDock.addView(
                pill,
                insertAt,
                LinearLayout.LayoutParams(0, dp(74), 0.9f).apply { marginEnd = dp(8) },
            )
            cabinPreHeatState = stateTv
        }
    }

    private fun TextView.textColorPrimaryBold(sizeSp: Float) {
        setTextColor(colorPrimary)
        textSize = sizeSp
        setTypeface(null, Typeface.BOLD)
    }

    private fun toggleBatteryHeatingDriveSafe() {
        if (!GearContextPolicy.allowBatteryPreHeat(MG4Hardware.hasBatteryHeating())) return
        val target = !batteryHeatingOn
        batteryHeatingOn = target
        refreshBatteryPreHeatUi()
        CoroutineScope(Dispatchers.IO).launch {
            runCatching { MG4Hardware.setBatteryHeating(target) }
        }
    }

    private fun refreshBatteryPreHeatUi() {
        val shortLabel = ctx.getString(R.string.spatial_hud_preheat_short)
        val stateStr = if (batteryHeatingOn) "ON" else "OFF"
        chargingPreHeatBtn?.apply {
            visibility = if (MG4Hardware.hasBatteryHeating()) View.VISIBLE else View.GONE
            text = "$shortLabel $stateStr"
            setTextColor(if (batteryHeatingOn) colorWarn else colorSecondary)
            setBackgroundResource(if (batteryHeatingOn) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
        }
        cabinPreHeatState?.apply {
            text = stateStr
            setTextColor(if (batteryHeatingOn) colorWarn else colorSecondary)
        }
    }

    private fun refreshChargingEtaPill() {
        val energy = lastSnapshot?.energy
        val cState = ChargeMonitor.etat
        val charging = energy?.charging == true || cState?.enCharge == true
        val soc = energy?.socPercent ?: cState?.soc
        val socStr = soc?.let { "${it.roundToInt().coerceIn(0, 100)}%" } ?: "—%"
        val kw = energy?.powerKw ?: cState?.kw
        val kwStr = kw?.takeIf { it.isFinite() }?.let { String.format(locale(), "%.1f kW", kotlin.math.abs(it)) }
        val etaMin = cState?.restantMin?.takeIf { it in 1..1440 }
        val parts = mutableListOf<String>()
        if (charging) parts += "⚡ $socStr" else parts += socStr
        if (charging && kwStr != null) parts += kwStr
        if (charging && etaMin != null) parts += ctx.getString(R.string.spatial_hud_eta_min_fmt, etaMin)
        chargingEtaText?.text = parts.joinToString(" · ")
        chargingEtaText?.setTextColor(if (charging) colorAccent else colorPrimary)
        refreshBatteryPreHeatUi()
    }

    private fun refreshMusicMiniPill() {
        val expanded = musicExpandedForCruise
        val info = MediaMiniPlayerController.readActiveTrack(ctx, includeArtwork = expanded)
        if (expanded && info.hasSession) {
            musicTrackText?.text = info.title.ifEmpty { ctx.getString(R.string.spatial_hud_media_idle) }
            musicTrackText?.textSize = 15f
            musicArtistText?.apply {
                text = info.artist
                visibility = if (info.artist.isNotEmpty()) View.VISIBLE else View.GONE
            }
            musicArtView?.apply {
                if (info.artwork != null) {
                    setImageBitmap(info.artwork)
                    visibility = View.VISIBLE
                } else {
                    setImageDrawable(null)
                    visibility = View.GONE
                }
            }
            val showProg = info.durationMs > 0L
            musicProgressTrack?.visibility = if (showProg) View.VISIBLE else View.GONE
            if (showProg) {
                val trackW = dp(190)
                musicProgressFill?.layoutParams = FrameLayout.LayoutParams(
                    (trackW * info.progressFraction).roundToInt().coerceIn(0, trackW),
                    ViewGroup.LayoutParams.MATCH_PARENT,
                )
            }
        } else {
            musicTrackText?.text = MediaMiniPlayerController.formatLine(info, ctx.getString(R.string.spatial_hud_media_idle))
            musicTrackText?.textSize = 13f
            musicArtistText?.visibility = View.GONE
            musicArtView?.visibility = View.GONE
            musicProgressTrack?.visibility = View.GONE
        }
        musicPlayPauseBtn?.text = if (info.playing) "⏸" else "▶"
    }

    private fun applyGearContext() {
        val gear = lastGearRaw ?: VehicleContextBus.gearRaw
        val autoOn = GearContextSetting.isEnabled(ctx)
        val reverseYield = VehicleContextBus.inReverseYield
        val mode = GearContextPolicy.resolve(gear, autoOn, reverseYield)
        lastContextMode = mode

        if (mode == GearContextPolicy.ContextMode.REVERSE) {
            cabinOverlay?.pausedForReverse = true
            chargingEtaPill?.visibility = View.GONE
            musicMiniPill?.visibility = View.GONE
            return
        }
        cabinOverlay?.pausedForReverse = false

        val isExterior = currentLens == TwinLens.EXTERIOR
        val charging = lastSnapshot?.energy?.charging == true || ChargeMonitor.etat?.enCharge == true
        val hasBh = MG4Hardware.hasBatteryHeating()

        val showChargePill = isExterior && (
            GearContextPolicy.showChargingEtaPill(charging, gear) ||
                (GearContextPolicy.allowBatteryPreHeat(hasBh) && (mode == GearContextPolicy.ContextMode.DRIVING || batteryHeatingOn))
            )
        chargingEtaPill?.visibility = if (showChargePill) View.VISIBLE else View.GONE

        val mediaInfo = MediaMiniPlayerController.readActiveTrack(ctx)
        val showMediaPill = isExterior && (
            mode == GearContextPolicy.ContextMode.DRIVING || mediaInfo.hasSession
            )
        musicMiniPill?.visibility = if (showMediaPill) View.VISIBLE else View.GONE
        if (showMediaPill) {
            musicTrackText?.text = MediaMiniPlayerController.formatLine(mediaInfo, ctx.getString(R.string.spatial_hud_media_idle))
            musicPlayPauseBtn?.text = if (mediaInfo.playing) "⏸" else "▶"
        }

        // Gear-aware visual emphasis on Bottom Dock pills (Driving vs Park)
        when (mode) {
            GearContextPolicy.ContextMode.DRIVING -> {
                dockDriving?.alpha = 1f
                dockSafety?.alpha = 1f
                dockVents?.alpha = 0.55f
                dockBattery?.alpha = 0.9f
            }
            GearContextPolicy.ContextMode.PARK, GearContextPolicy.ContextMode.DEFAULT -> {
                dockDriving?.alpha = 1f
                dockSafety?.alpha = 1f
                dockVents?.alpha = 1f
                dockBattery?.alpha = 1f
            }
            GearContextPolicy.ContextMode.REVERSE -> Unit
        }
    }

    private fun buildModalHeader(title: String, onClose: () -> Unit): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(ctx).apply {
                text = title
                setTextColor(colorPrimary)
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(buildActionButton(ctx.getString(R.string.spatial_popup_close), accent = false, onClick = onClose).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(46))
            })
        }
    }

    private fun buildActionButton(label: String, accent: Boolean, onClick: () -> Unit): MaterialButton {
        return MaterialButton(ctx).apply {
            text = label
            isAllCaps = false
            textSize = 15f
            setTextColor(if (accent) colorAccent else colorPrimary)
            backgroundTintList = ColorStateList.valueOf(ctx.getColor(if (accent) R.color.dash_accent_dim else R.color.dash_btn))
            strokeColor = ColorStateList.valueOf(ctx.getColor(if (accent) R.color.dash_accent else R.color.dash_border))
            strokeWidth = dp(1)
            cornerRadius = dp(14)
            setOnClickListener { onClick() }
        }
    }

    private fun locale(): Locale = ctx.resources.configuration.locales[0] ?: Locale.getDefault()

    private fun dp(v: Int): Int = (v * ctx.resources.displayMetrics.density).roundToInt()

    companion object {
        const val ACTION_DEBUG_RELOAD_ASSETS = "com.mg4.control.DEBUG_RELOAD_ASSETS"
    }
}
