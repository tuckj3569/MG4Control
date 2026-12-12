package com.mg4.control.service

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.mg4.control.R
import com.mg4.control.debug.AppLogger
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.model.HvacPopup
import com.mg4.control.model.ProjectionKind
import com.mg4.control.util.FloatingButtonSettings
import com.mg4.control.util.GarageMode
import com.mg4.control.util.NavSide
import com.mg4.control.util.ThemeHelper
import java.util.concurrent.Executors
import kotlin.math.roundToInt

/**
 * Zone clim pendant Android Auto / CarPlay (2026-10-24) : une fenêtre invisible posée sur le haut
 * de l'écran, au centre, qui ouvre NOTRE pop-up HVAC ([HvacPopupOverlay]) — seulement tant que la
 * projection est au premier plan.
 *
 * Pourquoi : pendant la projection, SystemUI refuse lui-même d'ouvrir la clim depuis la barre du
 * haut. SWI133 / 68 / 165 : la languette grise du panneau clim (« dragHVACPage suppressed ») ;
 * A9 : le bloc clim centré de la barre système (`StatusBarView.isForbidClickHvac`, qui teste
 * `com.allgo.app.androidauto` et `com.allgo.carplay.service`).
 *
 * Cette barre est une fenêtre de la barre système, au-dessus des fenêtres d'appli : la zone doit
 * passer au-dessus d'elle, d'où un type de fenêtre système ([TYPE_ZONE], permis à l'uid système),
 * avec un second type en repli. Appui ou glissé : le pop-up s'ouvre, ou se referme.
 *
 * Projection devant : tâche du haut relue toutes les [SONDE_MS] (comme [ProjectionShortcut]).
 * Interrupteur dans Raccourcis › Boutons flottants, activé par défaut, indépendant des bulles.
 * Couverture de la barre vérifiée en voiture le 2026-10-24 (l'option qui colorait la zone pour ce
 * contrôle a été retirée ensuite). Journal : [TAG].
 */
object ProjectionHvacZone {

    private const val TAG = "MG4_ZONE"
    private const val SONDE_MS = 1_000L

    /** `TYPE_STATUS_BAR_SUB_PANEL` (caché du SDK) : juste au-dessus de la barre système. */
    private const val TYPE_ZONE = 2017
    /** Repli : `TYPE_SYSTEM_ERROR`, plus haut encore, si le premier est refusé. */
    private const val TYPE_ZONE_REPLI = 2010

    /** Largeur de la zone : la languette SWI133 fait 220 px, le bloc clim A9 un peu plus. */
    private const val LARGEUR_DP = com.mg4.control.model.FloatingButtons.TOP_HVAC_DP
    // Hauteur : la barre système seule. Le débord de 16 dp sous la barre (pour une languette qui en
    // dépasse) a été retiré (issue #274) : il couvrait le haut de l'image d'Android Auto / CarPlay,
    // et un appui sur la recherche de Waze ouvrait la clim.

    /** Spécification pure du bandeau clim fin sur Android Auto / CarPlay (WS 1). */
    object SlimBarSpec {
        const val HEIGHT_DP = 72
        const val MIN_TARGET_DP = 48
        const val BOTTOM_MARGIN_DP = 8
        const val AUTO_HIDE_MS = 4_000L
        /** Ancrage bas : ne recouvre jamais la barre de recherche Waze en haut (issue #274). */
        const val GRAVITY = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL

        enum class Group { TEMP, FAN, TOGGLES, ACTIONS }

        /**
         * Ordre des groupes selon RHD/LHD : côté conducteur en priorité (température près du
         * conducteur), sans JAMAIS inverser le sens `−` / `+` ni le texte LTR.
         */
        fun groupOrder(rhd: Boolean): List<Group> = if (rhd) {
            listOf(Group.ACTIONS, Group.TOGGLES, Group.FAN, Group.TEMP)
        } else {
            listOf(Group.TEMP, Group.FAN, Group.TOGGLES, Group.ACTIONS)
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private val lecteur: Handler by lazy { Handler(HandlerThread("mg4-zone").also { it.start() }.looper) }
    private val hvacIo = Executors.newSingleThreadExecutor { r -> Thread(r, "mg4-proj-hvac") }

    @Volatile private var app: Context? = null
    /** Tour de surveillance en cours ; 0 = aucune. Un nouveau tour fait taire l'ancien. */
    @Volatile private var tour = 0
    private var vue: View? = null
    private var slimBarView: View? = null
    private var slimBarHideRunnable: Runnable? = null
    private var fenetres: WindowManager? = null
    @Volatile private var enProjection = false
    @Volatile private var reverseYield = false

    /** Hard-Yield marche arrière / caméra 360° OEM : masque immédiatement la zone et le bandeau tant que R est engagé. */
    fun setReverseYield(yielding: Boolean) {
        main.post {
            if (reverseYield == yielding) return@post
            reverseYield = yielding
            if (yielding) {
                retirerSlimBar()
                retirer()
            } else {
                val ctx = app
                if (ctx != null && tour > 0 && enProjection) poser(ctx)
            }
        }
    }

    /** Au démarrage du service et à chaque changement de réglage. */
    fun refresh(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        main.post {
            retirer()
            if (!FloatingButtonSettings.isHvacZoneEnabled(ctx) || GarageMode.isOn(ctx)) {
                tour = 0
                return@post
            }
            val t = tour + 1
            tour = t
            enProjection = false
            lecteur.post { sonder(ctx, t) }
        }
    }

    /** Fil mg4-zone : la projection est-elle devant ? La zone suit, sur le fil principal. */
    private fun sonder(ctx: Context, t: Int) {
        if (tour != t) return
        val devant = premierPlan(ctx)
        val projection = ProjectionKind.isProjection(devant)
        if (projection != enProjection) {
            enProjection = projection
            AppLogger.i(TAG, if (projection) "projection au premier plan ($devant) : zone clim posée"
                else "projection quittée : zone clim retirée")
            main.post { if (tour == t) { if (projection) poser(ctx) else retirer() } }
        }
        lecteur.postDelayed({ sonder(ctx, t) }, SONDE_MS)
    }

    @Suppress("DEPRECATION")
    private fun premierPlan(ctx: Context): String? = runCatching {
        (ctx.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager)
            .getRunningTasks(1).firstOrNull()?.topActivity?.packageName
    }.getOrNull()

    @SuppressLint("ClickableViewAccessibility")
    private fun poser(ctx: Context) {
        if (vue != null || reverseYield) return
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val d = ctx.resources.displayMetrics.density
        val barre = barreSysteme(ctx)
        val v = View(ctx).apply {
            setBackgroundColor(Color.TRANSPARENT)
            setOnTouchListener { _, ev ->
                // L'appui ou le glissé vers le bas de l'original : au relâchement, ouvre le bandeau clim fin 72 dp.
                if (ev.actionMasked == MotionEvent.ACTION_UP) {
                    AppLogger.i(TAG, "zone clim touchée : bandeau clim projection")
                    toggleSlimBar(ctx)
                }
                true
            }
        }
        for (type in intArrayOf(TYPE_ZONE, TYPE_ZONE_REPLI)) {
            val params = WindowManager.LayoutParams(
                (LARGEUR_DP * d).roundToInt(),
                barre,
                type,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT,
            ).apply {
                gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
                x = 0
                y = 0
                title = "MG4Control zone clim"
            }
            val ok = runCatching { wm.addView(v, params) }
                .onFailure { AppLogger.w(TAG, "zone clim refusée en type $type : ${it.javaClass.simpleName} ${it.message}") }
                .isSuccess
            if (ok) {
                vue = v
                fenetres = wm
                AppLogger.i(TAG, "zone clim posée (type $type, ${params.width} × ${params.height} px)")
                return
            }
        }
    }

    private fun retirer() {
        retirerSlimBar()
        val v = vue ?: return
        runCatching { fenetres?.removeViewImmediate(v) }
        vue = null
    }

    /** Affiche ou masque le bandeau clim fin (72 dp, opaque zéro-blur, ancré en bas, auto-masquage 4 s). */
    fun toggleSlimBar(context: Context) {
        val ctx = context.applicationContext
        main.post {
            if (slimBarView != null) {
                retirerSlimBar()
                return@post
            }
            if (reverseYield || VehicleContextBus.inReverseYield) {
                AppLogger.i(TAG, "bandeau clim ignoré : marche arrière / caméra 360° active")
                return@post
            }
            hvacIo.execute {
                val state = runCatching { MG4Hardware.getClimateState() }.getOrNull()
                main.post {
                    if (reverseYield || VehicleContextBus.inReverseYield) return@post
                    if (state == null) {
                        // Repli sur le pop-up complet si l'état est indisponible
                        HvacPopupOverlay.toggle(ctx)
                    } else {
                        afficherSlimBar(ctx, state)
                    }
                }
            }
        }
    }

    private fun afficherSlimBar(ctx: Context, initial: MG4Hardware.ClimateState) {
        retirerSlimBar()
        val wm = ctx.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val themed = ThemeHelper.withAppTheme(ctx)
        val d = themed.resources.displayMetrics.density
        val dark = (themed.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) !=
            android.content.res.Configuration.UI_MODE_NIGHT_NO
        val rhd = NavSide.isControlSideRight(ctx)

        fun dp(v: Int): Int = (v * d).roundToInt()

        var curTemp = initial.tempC
        var curFan = initial.fanLevel
        var curAc = initial.acOn == true
        var curAuto = initial.autoOn == true || initial.fanLevel == 15
        var curPower = initial.powerOn ?: (initial.fanLevel != 0)
        val tMin = initial.tempMin
        val tMax = initial.tempMax
        val fMin = initial.fanMin
        val fMax = initial.fanMax

        val bgFill = if (dark) 0xEE111827.toInt() else 0xEEF1F5F9.toInt()
        val borderColor = if (dark) 0xFF334155.toInt() else 0xFFCBD5E1.toInt()
        val chipBg = if (dark) 0xFF1E293B.toInt() else 0xFFE2E8F0.toInt()
        val activeBg = themed.getColor(R.color.dash_accent)
        val textColor = if (dark) Color.WHITE else 0xFF0F172A.toInt()
        val onActiveText = themed.getColor(R.color.hvac_on_accent)

        val bar = LinearLayout(themed).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(8), dp(12), dp(8))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = dp(16).toFloat()
                setColor(bgFill)
                setStroke(dp(1), borderColor)
            }
        }

        fun scheduleAutoHide() {
            slimBarHideRunnable?.let { main.removeCallbacks(it) }
            val r = Runnable { retirerSlimBar() }
            slimBarHideRunnable = r
            main.postDelayed(r, SlimBarSpec.AUTO_HIDE_MS)
        }

        fun makeBtn(label: String, minW: Int = SlimBarSpec.MIN_TARGET_DP, onClick: () -> Unit): TextView =
            TextView(themed).apply {
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                setTextColor(textColor)
                gravity = Gravity.CENTER
                minWidth = dp(minW)
                minHeight = dp(SlimBarSpec.MIN_TARGET_DP)
                setPadding(dp(10), dp(4), dp(10), dp(4))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = dp(12).toFloat()
                    setColor(chipBg)
                }
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    dp(SlimBarSpec.MIN_TARGET_DP),
                ).apply {
                    marginStart = dp(4)
                    marginEnd = dp(4)
                }
                setOnClickListener {
                    scheduleAutoHide()
                    onClick()
                }
            }

        fun paintToggle(tv: TextView, active: Boolean) {
            (tv.background as? GradientDrawable)?.setColor(if (active) activeBg else chipBg)
            tv.setTextColor(if (active) onActiveText else textColor)
        }

        val tvTemp = TextView(themed).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            minWidth = dp(64)
            text = curTemp?.let { "$it°C" } ?: "—°C"
        }
        val tvFan = TextView(themed).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            minWidth = dp(52)
            text = when {
                !curPower -> "OFF"
                curAuto -> "AUTO"
                curFan != null -> "F$curFan"
                else -> "—"
            }
        }

        val btnTempDown = makeBtn("−") {
            val t = ((curTemp ?: 21) - 1).coerceIn(tMin, tMax)
            curTemp = t
            tvTemp.text = "$t°C"
            hvacIo.execute { runCatching { MG4Hardware.setClimateTemp(t) } }
        }
        val btnTempUp = makeBtn("+") {
            val t = ((curTemp ?: 21) + 1).coerceIn(tMin, tMax)
            curTemp = t
            tvTemp.text = "$t°C"
            hvacIo.execute { runCatching { MG4Hardware.setClimateTemp(t) } }
        }
        val btnFanDown = makeBtn("−") {
            val next = ((curFan?.takeIf { it in fMin..fMax } ?: 4) - 1).coerceIn(fMin, fMax)
            curFan = next
            curAuto = false
            curPower = true
            tvFan.text = "F$next"
            hvacIo.execute { runCatching { MG4Hardware.setClimateFan(next) } }
        }
        val btnFanUp = makeBtn("+") {
            val next = ((curFan?.takeIf { it in fMin..fMax } ?: 3) + 1).coerceIn(fMin, fMax)
            curFan = next
            curAuto = false
            curPower = true
            tvFan.text = "F$next"
            hvacIo.execute { runCatching { MG4Hardware.setClimateFan(next) } }
        }

        lateinit var btnAc: TextView
        btnAc = makeBtn("A/C", minW = 56) {
            curAc = !curAc
            paintToggle(btnAc, curAc)
            val target = curAc
            hvacIo.execute { runCatching { MG4Hardware.setClimateAc(target) } }
        }
        paintToggle(btnAc, curAc)

        lateinit var btnAuto: TextView
        btnAuto = makeBtn("AUTO", minW = 64) {
            curAuto = !curAuto
            paintToggle(btnAuto, curAuto)
            tvFan.text = if (curAuto) "AUTO" else curFan?.takeIf { it in fMin..fMax }?.let { "F$it" } ?: "—"
            val targetAuto = curAuto
            hvacIo.execute {
                runCatching {
                    if (targetAuto) MG4Hardware.setClimateAuto(true)
                    else MG4Hardware.setClimateFan(curFan?.takeIf { it in fMin..fMax } ?: 4)
                }
            }
        }
        paintToggle(btnAuto, curAuto)

        lateinit var btnPower: TextView
        btnPower = makeBtn("⏻", minW = 48) {
            curPower = !curPower
            paintToggle(btnPower, curPower)
            tvFan.text = if (!curPower) "OFF" else if (curAuto) "AUTO" else curFan?.let { "F$it" } ?: "—"
            val target = curPower
            hvacIo.execute { runCatching { MG4Hardware.setClimatePower(target) } }
        }
        paintToggle(btnPower, curPower)

        val btnExpand = makeBtn("⤢", minW = 48) {
            retirerSlimBar()
            HvacPopupOverlay.toggle(ctx)
        }
        val btnClose = makeBtn("✕", minW = 48) {
            retirerSlimBar()
        }

        fun groupView(vararg children: View): LinearLayout = LinearLayout(themed).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply {
                marginStart = dp(6)
                marginEnd = dp(6)
            }
            children.forEach { addView(it) }
        }

        val groups = mapOf(
            SlimBarSpec.Group.TEMP to groupView(btnTempDown, tvTemp, btnTempUp),
            SlimBarSpec.Group.FAN to groupView(btnFanDown, tvFan, btnFanUp),
            SlimBarSpec.Group.TOGGLES to groupView(btnAc, btnAuto),
            SlimBarSpec.Group.ACTIONS to groupView(btnPower, btnExpand, btnClose),
        )
        SlimBarSpec.groupOrder(rhd).forEach { g -> groups[g]?.let { bar.addView(it) } }

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            dp(SlimBarSpec.HEIGHT_DP),
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = SlimBarSpec.GRAVITY
            y = dp(SlimBarSpec.BOTTOM_MARGIN_DP)
            title = "MG4Control slim hvac bar"
        }

        val added = runCatching { wm.addView(bar, params) }
            .onFailure { AppLogger.w(TAG, "bandeau clim refusé : ${it.javaClass.simpleName} ${it.message}") }
            .isSuccess
        if (added) {
            slimBarView = bar
            fenetres = wm
            scheduleAutoHide()
            AppLogger.i(TAG, "bandeau clim fin affiché (72 dp, bas, rhd=$rhd, auto-hide=${SlimBarSpec.AUTO_HIDE_MS} ms)")
        }
    }

    private fun retirerSlimBar() {
        slimBarHideRunnable?.let { main.removeCallbacks(it) }
        slimBarHideRunnable = null
        val v = slimBarView ?: return
        runCatching { fenetres?.removeViewImmediate(v) }
        slimBarView = null
    }

    /** Hauteur de la barre système, en px (la valeur d'Android, comme SystemUI la lit). */
    internal fun barreSysteme(ctx: Context): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else (40 * ctx.resources.displayMetrics.density).roundToInt()
    }
}
