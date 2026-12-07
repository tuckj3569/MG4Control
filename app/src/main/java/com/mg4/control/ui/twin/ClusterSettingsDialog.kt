package com.mg4.control.ui.twin

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.mg4.control.R
import com.mg4.control.debug.AppLogger
import com.mg4.control.model.BrakeGlow
import com.mg4.control.model.ClusterConfig
import com.mg4.control.model.ClusterConfigs
import com.mg4.control.model.ClusterGaugeStyle
import com.mg4.control.model.ClusterModule
import com.mg4.control.model.ClusterModuleDef
import com.mg4.control.model.ClusterModuleDefs
import com.mg4.control.model.ClusterTab
import com.mg4.control.model.DrivingProfile
import com.mg4.control.profile.ProfileManager
import com.mg4.control.service.ClusterModuleOverlay
import com.mg4.control.ui.AppDialog
import com.mg4.control.ui.ClusterLayoutEditor
import com.mg4.control.ui.FlowRow
import com.mg4.control.ui.ProfileChips
import com.mg4.control.util.ClusterModuleSettings
import com.mg4.control.util.ClusterProfiles
import kotlin.math.roundToInt

/**
 * Centered Driver Display (7" Gauge) Configurator Pop-Up matching `spModal: wheelGauge`.
 * Can host SettingsFragment's live bound `card_cluster_module` OR inflate/bind a fresh copy
 * standalone right over the Wheel tab without leaving Home.
 */
object ClusterSettingsDialog {

    /** Opens the existing bound `card_cluster_module` (from Settings › Interface › Configure ›). */
    fun showBoundCard(
        ctx: Context,
        cardClusterModule: View,
        onDismissed: () -> Unit = {},
    ): AlertDialog? {
        val originalParent = cardClusterModule.parent as? ViewGroup ?: return null
        val originalIdx = originalParent.indexOfChild(cardClusterModule)
        val originalVis = cardClusterModule.visibility
        originalParent.removeView(cardClusterModule)
        cardClusterModule.visibility = View.VISIBLE

        return presentInDialog(ctx, cardClusterModule) {
            (cardClusterModule.parent as? ViewGroup)?.removeView(cardClusterModule)
            cardClusterModule.visibility = originalVis
            if (cardClusterModule.parent == null) {
                originalParent.addView(cardClusterModule, originalIdx.coerceIn(0, originalParent.childCount))
            }
            onDismissed()
        }
    }

    /** Inflates & binds `card_cluster_module` standalone right over the Wheel tab (`spatial_wheel_gauge_config`). */
    fun showStandalone(
        ctx: Context,
        onDismissed: () -> Unit = {},
    ): AlertDialog? {
        val dummyParent = FrameLayout(ctx)
        val inflated = LayoutInflater.from(ctx).inflate(R.layout.fragment_settings, dummyParent, false)
        val card = inflated.findViewById<View>(R.id.card_cluster_module) ?: return null
        (card.parent as? ViewGroup)?.removeView(card)
        card.visibility = View.VISIBLE
        bindStandaloneClusterCard(ctx, card)
        return presentInDialog(ctx, card, onDismissed)
    }

    private fun presentInDialog(
        ctx: Context,
        cardContent: View,
        onDismissed: () -> Unit,
    ): AlertDialog {
        val dp = { v: Int -> (v * ctx.resources.displayMetrics.density).roundToInt() }
        val cPrimary = ctx.getColor(R.color.text_primary)
        val cBorder = ctx.getColor(R.color.dash_border)
        val cBtn = ctx.getColor(R.color.dash_btn)

        var dialogRef: AlertDialog? = null
        val container = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(18), dp(16), dp(18), dp(16))
        }
        container.addView(LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.settings_cluster)
                setTextColor(cPrimary)
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(MaterialButton(ctx).apply {
                text = ctx.getString(R.string.spatial_popup_close)
                isAllCaps = false
                textSize = 15f
                setTextColor(cPrimary)
                backgroundTintList = ColorStateList.valueOf(cBtn)
                strokeColor = ColorStateList.valueOf(cBorder)
                strokeWidth = dp(1)
                cornerRadius = dp(14)
                setOnClickListener { dialogRef?.dismiss() }
            })
        })
        container.addView(ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(520)).apply {
                topMargin = dp(10)
            }
            addView(cardContent, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        val dlg = AppDialog.afficher(ctx, container, 1140f, annulable = true)
        dialogRef = dlg
        dlg.setOnDismissListener { onDismissed() }
        return dlg
    }

    private fun bindStandaloneClusterCard(ctx: Context, view: View) {
        val dp = { v: Int -> (v * ctx.resources.displayMetrics.density).roundToInt() }
        val accentColor = ctx.getColor(R.color.dash_accent)
        val accentDim = ctx.getColor(R.color.dash_accent_dim)
        val inactiveColor = ctx.getColor(R.color.dash_btn)
        val textActive = ctx.getColor(R.color.dash_accent)
        val textInactive = ctx.getColor(R.color.text_secondary)
        val borderColor = ctx.getColor(R.color.dash_border)
        val mixte = ctx.getString(R.string.settings_cluster_mixed)
        val couleurMixte = ctx.getColor(R.color.dash_warn)
        val langue = ctx.resources.configuration.locales[0]
        fun texteActualisation(ms: Int) = String.format(langue, "%.1f s", ms / 1000f)

        val switchCluster = view.findViewById<Switch>(R.id.switch_cluster_module)
        val rowClusterChoice = view.findViewById<View>(R.id.row_cluster_choice)
        val rowClusterRefresh = view.findViewById<View>(R.id.row_cluster_refresh)
        val tvAvance = view.findViewById<TextView>(R.id.tv_cluster_advanced)
        val tvChevron = view.findViewById<TextView>(R.id.tv_cluster_advanced_chevron)
        val tvClusterRefresh = view.findViewById<TextView>(R.id.tv_cluster_refresh)
        val tvClusterAnimation = view.findViewById<TextView>(R.id.tv_cluster_animation)
        val sliderRefresh = view.findViewById<Slider>(R.id.slider_cluster_refresh).apply {
            valueFrom = ClusterModuleSettings.refreshToSlider(ClusterModuleSettings.MIN_REFRESH_MS)
            valueTo = ClusterModuleSettings.refreshToSlider(ClusterModuleSettings.MAX_REFRESH_MS)
        }
        val sliderAnimation = view.findViewById<Slider>(R.id.slider_cluster_animation).apply {
            valueFrom = ClusterModuleSettings.animationToSlider(ClusterModuleSettings.MIN_ANIMATION_MS)
            valueTo = ClusterModuleSettings.animationToSlider(ClusterModuleSettings.MAX_ANIMATION_MS)
        }
        val rowProfils = view.findViewById<View>(R.id.row_cluster_profiles)
        val grilleProfils = view.findViewById<LinearLayout>(R.id.grid_cluster_profiles)
        val tvProfilsInfo = view.findViewById<TextView>(R.id.tv_cluster_profiles_info)
        val tvModuleMixte = view.findViewById<TextView>(R.id.tv_cluster_module_mixed)
        val conteneurOnglets = view.findViewById<LinearLayout>(R.id.cluster_tabs)
        val conteneurBiblio = view.findViewById<LinearLayout>(R.id.cluster_library)
        val tvOngletsTitre = view.findViewById<TextView>(R.id.tv_cluster_tabs_title)
        val powerBtns: List<Pair<Int?, MaterialButton>> = listOf(
            null to view.findViewById(R.id.btn_cluster_power_auto),
            125 to view.findViewById(R.id.btn_cluster_power_125),
            150 to view.findViewById(R.id.btn_cluster_power_150),
            180 to view.findViewById(R.id.btn_cluster_power_180),
            320 to view.findViewById(R.id.btn_cluster_power_320),
        )
        val tvPowerDesc = view.findViewById<TextView>(R.id.tv_cluster_power_desc)
        val switchFrein = view.findViewById<Switch>(R.id.switch_cluster_brake_glow)
        val rowIntensite = view.findViewById<View>(R.id.row_cluster_brake_intensity)
        val intensiteBtns: List<Pair<BrakeGlow.Intensity, MaterialButton>> = listOf(
            BrakeGlow.Intensity.SOFT to view.findViewById(R.id.btn_cluster_brake_soft),
            BrakeGlow.Intensity.MEDIUM to view.findViewById(R.id.btn_cluster_brake_medium),
            BrakeGlow.Intensity.STRONG to view.findViewById(R.id.btn_cluster_brake_strong),
        )

        var avanceOuvert = false
        var majInterrupteur = false
        var majFrein = false
        var selectionCombine = emptySet<String>()
        var profils: List<DrivingProfile> = ProfileManager(ctx).getAll()
        var puces: List<Pair<String, MaterialButton>> = emptyList()

        fun peindre(btn: MaterialButton, active: Boolean) {
            btn.backgroundTintList = ColorStateList.valueOf(if (active) accentDim else inactiveColor)
            btn.setTextColor(if (active) textActive else textInactive)
            btn.strokeColor = ColorStateList.valueOf(if (active) accentColor else borderColor)
        }
        fun reglagesChoisis(): List<ClusterConfig> = ClusterProfiles.configs(ctx, selectionCombine)
        fun modifier(quoi: String, transform: (ClusterConfig) -> ClusterConfig) {
            if (ClusterProfiles.update(ctx, selectionCombine, transform)) {
                AppLogger.i(ClusterModuleOverlay.TAG, quoi)
            }
        }
        fun commun(): ClusterConfig = ClusterConfig(
            refreshMs = ClusterModuleSettings.refreshMs(ctx),
            animationMs = ClusterModuleSettings.animationMs(ctx),
            powerMax = ClusterModuleSettings.powerMaxChoice(ctx),
        )
        fun nomType(m: ClusterModule): String = ctx.getString(when (m) {
            ClusterModule.CONSUMPTION -> R.string.settings_cluster_consumption
            ClusterModule.POWER -> R.string.settings_cluster_power
            ClusterModule.TYRES -> R.string.settings_cluster_tyres
            ClusterModule.GRAPH -> R.string.settings_cluster_graph
        })
        fun nomOnglet(t: ClusterTab) = ctx.getString(
            if (t == ClusterTab.MEDIA) R.string.settings_cluster_row_media else R.string.settings_cluster_row_nav
        )
        fun utilisations(id: String): List<String> {
            val sources: List<Pair<String?, ClusterConfig>> = if (profils.isEmpty()) {
                listOf(null to ClusterModuleSettings.legacy(ctx))
            } else profils.map { it.name to ClusterConfigs.of(it) }
            return sources.flatMap { (nom, c) ->
                listOf(ClusterTab.NAVIGATION, ClusterTab.MEDIA).mapNotNull { t ->
                    val i = ClusterModuleDefs.ids(c, t).indexOf(id)
                    if (i < 0) null else listOfNotNull(nom, "${nomOnglet(t)} ${i + 1}").joinToString(" · ")
                }
            }
        }

        lateinit var updateClusterCard: () -> Unit

        fun ouvrirModule(def: ClusterModuleDef, nouveau: Boolean) {
            ClusterLayoutEditor(
                ctx, def, nouveau, utilisations(def.id).joinToString(" · "), null, commun(),
                surEnregistre = { fini ->
                    val biblio = ClusterModuleSettings.library(ctx)
                    ClusterModuleSettings.saveLibrary(ctx,
                        if (biblio.any { it.id == fini.id }) biblio.map { if (it.id == fini.id) fini else it } else biblio + fini)
                    ClusterModuleOverlay.relire()
                    updateClusterCard()
                },
                surDupliquer = { source ->
                    val copie = source.copy(id = java.util.UUID.randomUUID().toString().take(12),
                        name = ctx.getString(R.string.cluster_module_copy, source.name).take(28))
                    val biblio = ClusterModuleSettings.library(ctx)
                    val i = biblio.indexOfFirst { it.id == source.id }
                    ClusterModuleSettings.saveLibrary(ctx, biblio.toMutableList().apply { add(if (i < 0) size else i + 1, copie) })
                    updateClusterCard()
                    ouvrirModule(copie, false)
                },
                surSupprimer = {
                    ClusterModuleSettings.saveLibrary(ctx, ClusterModuleSettings.library(ctx).filter { it.id != def.id })
                    ClusterProfiles.update(ctx, profils.map { it.id }) { ClusterModuleDefs.without(it, def.id) }
                    ClusterModuleOverlay.relire()
                    updateClusterCard()
                },
            ).ouvrir()
        }

        fun construireOnglets(choisis: List<ClusterConfig>) {
            conteneurOnglets.removeAllViews()
            val biblio = ClusterModuleSettings.library(ctx)
            listOf(ClusterTab.NAVIGATION, ClusterTab.MEDIA).forEachIndexed { rang, t ->
                val listes = choisis.map { ClusterModuleDefs.ids(it, t) }
                val ids = listes.first().filter { id -> biblio.any { it.id == id } }
                val colonne = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_dialog_tile)
                    setPadding(dp(14), dp(10), dp(14), dp(12))
                }
                colonne.addView(TextView(ctx).apply {
                    text = if (listes.distinct().size > 1) SpannableString("${nomOnglet(t)} — $mixte").apply {
                        setSpan(ForegroundColorSpan(couleurMixte), nomOnglet(t).length, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                    } else nomOnglet(t)
                    setTextColor(ctx.getColor(R.color.text_primary))
                    textSize = 20f
                    setTypeface(typeface, Typeface.BOLD)
                })
                val rangee = FlowRow(ctx)
                fun ecrire(nouvelle: List<String>, quoi: String) {
                    modifier("Écran conducteur, onglet ${t.name} : $quoi") { ClusterModuleDefs.withIds(it, t, nouvelle) }
                    ClusterModuleOverlay.relire()
                    updateClusterCard()
                }
                ids.forEachIndexed { i, id ->
                    val m = biblio.first { it.id == id }
                    val puce = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setBackgroundResource(R.drawable.bg_dialog_tile)
                        setPadding(dp(6), dp(4), dp(2), dp(4))
                    }
                    puce.addView(TextView(ctx).apply {
                        text = "${i + 1}"
                        gravity = Gravity.CENTER
                        setTextColor(ctx.getColor(R.color.dash_on_accent))
                        textSize = 15f
                        setTypeface(typeface, Typeface.BOLD)
                        background = android.graphics.drawable.GradientDrawable().apply {
                            shape = android.graphics.drawable.GradientDrawable.OVAL
                            setColor(accentColor)
                        }
                    }, LinearLayout.LayoutParams(dp(30), dp(30)))
                    puce.addView(TextView(ctx).apply {
                        text = m.name
                        setTextColor(ctx.getColor(R.color.text_primary))
                        textSize = 18f
                        setPadding(dp(10), 0, dp(4), 0)
                    })
                    fun petit(texte: String, desc: Int, action: () -> Unit) = TextView(ctx).apply {
                        text = texte
                        contentDescription = ctx.getString(desc)
                        gravity = Gravity.CENTER
                        setTextColor(ctx.getColor(R.color.text_secondary))
                        textSize = 20f
                        minWidth = dp(44); minHeight = dp(44)
                        isClickable = true
                        setOnClickListener { action() }
                    }
                    if (i > 0) puce.addView(petit("‹", R.string.cluster_tab_move_up) { ecrire(ClusterModuleDefs.move(ids, i, -1), "up") })
                    if (i < ids.size - 1) puce.addView(petit("›", R.string.cluster_tab_move_down) { ecrire(ClusterModuleDefs.move(ids, i, 1), "down") })
                    puce.addView(petit("✕", R.string.cluster_tab_remove) { ecrire(ids.filterIndexed { j, _ -> j != i }, "remove") })
                    rangee.addView(puce)
                }
                rangee.addView(MaterialButton(ctx).apply {
                    text = ctx.getString(R.string.cluster_tab_add)
                    isAllCaps = false
                    textSize = 18f
                    setTextColor(accentColor)
                    backgroundTintList = ColorStateList.valueOf(inactiveColor)
                    strokeColor = ColorStateList.valueOf(borderColor)
                    strokeWidth = dp(1)
                    cornerRadius = dp(14)
                    insetTop = 0; insetBottom = 0
                    setOnClickListener {
                        val dispo = biblio.filter { it.id !in ids }
                        if (dispo.isEmpty()) {
                            Toast.makeText(ctx, R.string.cluster_tab_pick_empty, Toast.LENGTH_LONG).show()
                            return@setOnClickListener
                        }
                        AppDialog.choisir(ctx, titre = ctx.getString(R.string.cluster_tab_pick_title),
                            choix = dispo.map { AppDialog.Choix("${it.name} · ${nomType(ClusterModuleDefs.module(it))}") },
                            annuler = ctx.getString(R.string.profile_cancel), choisi = -1) { r ->
                            dispo.getOrNull(r)?.let { ecrire(ids + it.id, "add ${it.name}") }
                        }
                    }
                })
                colonne.addView(rangee, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).also { it.topMargin = dp(8) })
                conteneurOnglets.addView(colonne, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).also { if (rang > 0) it.marginStart = dp(12) })
            }
        }

        fun construireBiblio() {
            conteneurBiblio.removeAllViews()
            val rangee = FlowRow(ctx, 12f)
            ClusterModuleSettings.library(ctx).forEach { m ->
                val type = ClusterModuleDefs.module(m)
                val carte = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setBackgroundResource(R.drawable.bg_dialog_tile)
                    setPadding(dp(14), dp(10), dp(14), dp(12))
                    minimumWidth = dp(260)
                    isClickable = true
                    setOnClickListener { ouvrirModule(m, false) }
                }
                carte.addView(TextView(ctx).apply {
                    text = m.name
                    setTextColor(ctx.getColor(R.color.text_primary))
                    textSize = 19f
                    setTypeface(typeface, Typeface.BOLD)
                })
                val cases = ClusterModuleDefs.layout(m).slots.orEmpty().count { it != null }
                carte.addView(TextView(ctx).apply {
                    text = listOfNotNull(nomType(type),
                        ctx.getString(if (ClusterGaugeStyle.fromKey(m.style) == ClusterGaugeStyle.DISCREET) R.string.settings_cluster_style_discreet else R.string.settings_cluster_style_dynamic)
                            .takeIf { type != ClusterModule.TYRES },
                        ctx.getString(R.string.cluster_library_slots, cases)).joinToString(" · ")
                    setTextColor(ctx.getColor(R.color.text_secondary))
                    textSize = 16f
                })
                rangee.addView(carte)
            }
            rangee.addView(MaterialButton(ctx).apply {
                text = ctx.getString(R.string.cluster_library_new)
                isAllCaps = false
                textSize = 18f
                setTextColor(accentColor)
                backgroundTintList = ColorStateList.valueOf(inactiveColor)
                strokeColor = ColorStateList.valueOf(borderColor)
                strokeWidth = dp(1)
                cornerRadius = dp(16)
                minHeight = dp(88)
                setOnClickListener {
                    val n = ClusterModuleSettings.library(ctx).size + 1
                    ouvrirModule(ClusterModuleDef(java.util.UUID.randomUUID().toString().take(12), ctx.getString(R.string.cluster_new_module_name, n)), true)
                }
            })
            conteneurBiblio.addView(rangee, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }

        val montre = ClusterProfiles.shownProfileId(ctx)
        selectionCombine = ClusterConfigs.keepSelection(selectionCombine, profils.map { it.id }, montre)
        rowProfils.visibility = if (profils.isEmpty()) View.GONE else View.VISIBLE
        val enCours = ctx.getString(R.string.settings_cluster_profile_current)
        puces = ProfileChips.construire(grilleProfils, profils, texte = { p -> ProfileChips.texte(p.name, enCours.takeIf { p.id == montre }) }) { id ->
            selectionCombine = when {
                id !in selectionCombine -> selectionCombine + id
                selectionCombine.size > 1 -> selectionCombine - id
                else -> selectionCombine
            }
            updateClusterCard()
        }

        updateClusterCard = {
            ClusterModuleOverlay.relire()
            val choisis = reglagesChoisis()
            val etats = choisis.map { ClusterModuleSettings.isEnabled(it) }.distinct()
            val actif = true in etats
            majInterrupteur = true
            switchCluster.isChecked = etats == listOf(true)
            majInterrupteur = false
            tvModuleMixte.visibility = if (etats.size > 1) View.VISIBLE else View.GONE
            rowClusterChoice.visibility = if (actif) View.VISIBLE else View.GONE
            rowClusterRefresh.visibility = if (avanceOuvert) View.VISIBLE else View.GONE
            puces.forEach { (id, btn) -> ProfileChips.peindre(btn, id in selectionCombine) }
            val noms = profils.filter { it.id in selectionCombine }
            tvProfilsInfo.text = if (noms.size == 1) ctx.getString(R.string.settings_cluster_profiles_one, noms[0].name)
            else ctx.getString(R.string.settings_cluster_profiles_many, noms.size)
            tvOngletsTitre.text = ctx.getString(R.string.cluster_tabs_title)
            if (actif) construireOnglets(choisis)
            construireBiblio()

            val refresh = ClusterModuleSettings.refreshMs(ctx)
            val animation = ClusterModuleSettings.animationMs(ctx)
            val puissance = ClusterModuleSettings.powerMaxChoice(ctx)
            tvAvance.text = ctx.getString(R.string.cluster_common_summary, texteActualisation(refresh), texteActualisation(animation))
            tvChevron.text = if (avanceOuvert) "▴" else "▾"
            sliderRefresh.value = ClusterModuleSettings.refreshToSlider(refresh)
            tvClusterRefresh.text = texteActualisation(refresh)
            sliderAnimation.value = ClusterModuleSettings.animationToSlider(animation)
            tvClusterAnimation.text = texteActualisation(animation)
            powerBtns.forEach { (kw, btn) -> peindre(btn, kw == puissance) }
            tvPowerDesc.text = ctx.getString(R.string.settings_cluster_power_desc, ClusterModuleSettings.learnedPowerKw(ctx))
            val frein = ClusterModuleSettings.brakeGlowOn(ctx)
            majFrein = true; switchFrein.isChecked = frein; majFrein = false
            val intensite = ClusterModuleSettings.brakeIntensity(ctx)
            intensiteBtns.forEach { (i, btn) -> peindre(btn, i == intensite); btn.isEnabled = frein }
            rowIntensite.alpha = if (frein) 1f else 0.45f
        }
        updateClusterCard()

        view.findViewById<View>(R.id.btn_cluster_profiles_all).setOnClickListener {
            selectionCombine = profils.map { it.id }.toSet()
            updateClusterCard()
        }
        view.findViewById<View>(R.id.btn_cluster_profiles_current).setOnClickListener {
            selectionCombine = setOfNotNull(ClusterProfiles.shownProfileId(ctx) ?: profils.firstOrNull()?.id)
            updateClusterCard()
        }
        view.findViewById<View>(R.id.row_cluster_advanced_toggle).setOnClickListener {
            avanceOuvert = !avanceOuvert
            updateClusterCard()
        }
        switchCluster.setOnCheckedChangeListener { _, checked ->
            if (majInterrupteur) return@setOnCheckedChangeListener
            modifier("Driver Display ${if (checked) "enabled" else "disabled"}") { it.copy(enabled = checked) }
            ClusterModuleOverlay.refresh(ctx)
            updateClusterCard()
        }
        powerBtns.forEach { (kw, btn) ->
            btn.setOnClickListener {
                ClusterModuleSettings.setPowerMax(ctx, kw)
                updateClusterCard()
            }
        }
        switchFrein.setOnCheckedChangeListener { _, checked ->
            if (majFrein) return@setOnCheckedChangeListener
            if (!checked) {
                ClusterModuleSettings.setBrakeGlowOn(ctx, false)
                updateClusterCard()
                return@setOnCheckedChangeListener
            }
            AppDialog.confirmer(
                ctx,
                titre = ctx.getString(R.string.settings_cluster_brake_glow),
                message = ctx.getString(R.string.settings_cluster_brake_warn_msg),
                ton = AppDialog.Ton.ALERTE,
                oui = ctx.getString(R.string.settings_cluster_brake_warn_ok),
                non = ctx.getString(R.string.profile_cancel),
                onOui = { ClusterModuleSettings.setBrakeGlowOn(ctx, true); updateClusterCard() },
                onNon = { majFrein = true; switchFrein.isChecked = false; majFrein = false },
            )
        }
        intensiteBtns.forEach { (i, btn) ->
            btn.setOnClickListener {
                ClusterModuleSettings.setBrakeIntensity(ctx, i)
                updateClusterCard()
            }
        }
        sliderRefresh.addOnChangeListener { _, v, fromUser ->
            if (fromUser) tvClusterRefresh.text = texteActualisation(ClusterModuleSettings.refreshFromSlider(v))
        }
        sliderRefresh.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: Slider) {}
            override fun onStopTrackingTouch(s: Slider) {
                ClusterModuleSettings.setRefreshMs(ctx, ClusterModuleSettings.refreshFromSlider(s.value))
                updateClusterCard()
            }
        })
        sliderAnimation.addOnChangeListener { _, v, fromUser ->
            if (fromUser) tvClusterAnimation.text = texteActualisation(ClusterModuleSettings.animationFromSlider(v))
        }
        sliderAnimation.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: Slider) {}
            override fun onStopTrackingTouch(s: Slider) {
                ClusterModuleSettings.setAnimationMs(ctx, ClusterModuleSettings.animationFromSlider(s.value))
                updateClusterCard()
            }
        })
    }
}
