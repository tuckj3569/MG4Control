package com.mg4.control.ui.twin

import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.button.MaterialButton
import com.google.android.material.slider.Slider
import com.mg4.control.R
import com.mg4.control.hardware.MG4Hardware
import com.mg4.control.model.DriveMode
import com.mg4.control.model.DrivingProfile
import com.mg4.control.model.ProfileSections
import com.mg4.control.model.RegenLevel
import com.mg4.control.profile.ActiveProfile
import com.mg4.control.profile.ProfileApplier
import com.mg4.control.profile.ProfileManager
import com.mg4.control.ui.AppDialog
import com.mg4.control.ui.ProfileEditFragment
import com.mg4.control.ui.RuleValueDialogs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * Self-contained Profile & Brightness pop-up modal replacing the standalone Profiles tab.
 * Matches `spModal: profiles` from the web simulator:
 * - Screen brightness slider + 20% / 50% / 80% / 100% preset chips (hardware-gated via MG4Hardware)
 * - Profile list cards (1-tap Apply, ACTIVE / DEFAULT badges, ★ Set Default, Edit, ⋮ Duplicate/Rename/Delete)
 * - + New Profile button launching ProfileEditFragment (Driving / Safety / Comfort 3-tab editor) and returning here
 */
object Mg4ProfileModal {

    fun show(
        ctx: Context,
        isHostAlive: () -> Boolean,
        onOpenProfileEditor: () -> Unit,
        onChanged: () -> Unit,
    ): AlertDialog {
        val manager = ProfileManager(ctx)
        val handler = Handler(Looper.getMainLooper())
        val dp = { v: Int -> (v * ctx.resources.displayMetrics.density).roundToInt() }

        val cPrimary = ctx.getColor(R.color.text_primary)
        val cSecondary = ctx.getColor(R.color.text_secondary)
        val cAccent = ctx.getColor(R.color.dash_accent)
        val cAccentDim = ctx.getColor(R.color.dash_accent_dim)
        val cEco = ctx.getColor(R.color.dash_eco)
        val cEcoDim = ctx.getColor(R.color.dash_eco_dim)
        val cBorder = ctx.getColor(R.color.dash_border)
        val cBtn = ctx.getColor(R.color.dash_btn)

        var dialogRef: AlertDialog? = null

        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_card_rounded)
            setPadding(dp(20), dp(18), dp(20), dp(18))
        }

        // Header
        val header = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(TextView(ctx).apply {
                text = ctx.getString(R.string.spatial_profile_modal_title)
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
        }
        root.addView(header)

        val scroll = ScrollView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                dp(460),
            ).apply { topMargin = dp(10) }
        }
        val body = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
        }

        // Screen Brightness card (visible when supported by firmware)
        if (MG4Hardware.hasBrightnessControl()) {
            val briCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                setBackgroundResource(R.drawable.bg_spatial_pill)
                setPadding(dp(14), dp(12), dp(14), dp(12))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(12) }
            }
            val briValView = TextView(ctx).apply {
                text = "—"
                setTextColor(cAccent)
                textSize = 16f
                setTypeface(null, Typeface.BOLD)
            }
            briCard.addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(ctx).apply {
                    text = ctx.getString(R.string.spatial_profile_brightness)
                    setTextColor(cPrimary)
                    textSize = 16f
                    setTypeface(null, Typeface.BOLD)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                addView(briValView)
            })

            val briMin = MG4Hardware.brightnessMinPercent().toFloat().coerceIn(0f, 95f)
            val briSlider = Slider(ctx).apply {
                valueFrom = briMin
                valueTo = 100f
                stepSize = 1f
                value = briMin.coerceAtLeast(50f)
            }
            val presetChips = mutableMapOf<Int, MaterialButton>()
            fun paintPresets(pct: Int) {
                presetChips.forEach { (v, btn) ->
                    val on = kotlin.math.abs(pct - v) <= 3
                    btn.backgroundTintList = ColorStateList.valueOf(if (on) cAccentDim else cBtn)
                    btn.setTextColor(if (on) cAccent else cPrimary)
                    btn.strokeColor = ColorStateList.valueOf(if (on) cAccent else cBorder)
                }
            }
            val applyBri = Runnable {
                val pct = briSlider.value.roundToInt()
                CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.setScreenBrightnessPercent(pct) } }
            }
            briSlider.addOnChangeListener { _, v, fromUser ->
                val pct = v.roundToInt()
                briValView.text = "$pct%"
                paintPresets(pct)
                if (fromUser) {
                    handler.removeCallbacks(applyBri)
                    handler.postDelayed(applyBri, 60L)
                }
            }
            briSlider.addOnSliderTouchListener(object : Slider.OnSliderTouchListener {
                override fun onStartTrackingTouch(s: Slider) {}
                override fun onStopTrackingTouch(s: Slider) {
                    handler.removeCallbacks(applyBri)
                    val pct = s.value.roundToInt()
                    CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.setScreenBrightnessPercent(pct) } }
                }
            })
            briCard.addView(briSlider)

            val chipsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            listOf(20, 50, 80, 100).forEachIndexed { idx, pct ->
                val btn = MaterialButton(ctx).apply {
                    text = "$pct%"
                    isAllCaps = false
                    textSize = 14f
                    setTextColor(cPrimary)
                    backgroundTintList = ColorStateList.valueOf(cBtn)
                    strokeColor = ColorStateList.valueOf(cBorder)
                    strokeWidth = dp(1)
                    cornerRadius = dp(12)
                    layoutParams = LinearLayout.LayoutParams(0, dp(44), 1f).apply {
                        if (idx < 3) marginEnd = dp(6)
                    }
                    setOnClickListener {
                        briSlider.value = pct.toFloat().coerceIn(briSlider.valueFrom, briSlider.valueTo)
                        briValView.text = "$pct%"
                        paintPresets(pct)
                        CoroutineScope(Dispatchers.IO).launch { runCatching { MG4Hardware.setScreenBrightnessPercent(pct) } }
                    }
                }
                presetChips[pct] = btn
                chipsRow.addView(btn)
            }
            briCard.addView(chipsRow)
            body.addView(briCard)

            CoroutineScope(Dispatchers.IO).launch {
                val cur = runCatching { MG4Hardware.getScreenBrightnessPercent() }.getOrNull()
                withContext(Dispatchers.Main) {
                    if (isHostAlive() && cur != null && cur >= 0) {
                        val clamped = cur.toFloat().coerceIn(briSlider.valueFrom, briSlider.valueTo)
                        briSlider.value = clamped
                        briValView.text = "${clamped.roundToInt()}%"
                        paintPresets(clamped.roundToInt())
                    }
                }
            }
        }

        // Dynamic list container
        val listBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        lateinit var rebuildList: () -> Unit

        fun openEditorFor(existing: DrivingProfile?, data: DrivingProfile) {
            dialogRef?.dismiss()
            ProfileEditFragment.pendingExisting = existing
            ProfileEditFragment.pendingData = data
            ProfileEditFragment.reopenProfileModal = true
            onOpenProfileEditor()
        }

        fun openProfileMenu(profile: DrivingProfile) {
            val actions = listOf<Pair<String, () -> Unit>>(
                ctx.getString(R.string.profile_duplicate) to {
                    val copy = manager.duplicate(profile.id, ctx.getString(R.string.profile_copy_word))
                    if (copy == null) {
                        Toast.makeText(ctx, ctx.getString(R.string.profile_max_reached, ProfileManager.MAX_PROFILES), Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, ctx.getString(R.string.profile_duplicated_fmt, copy.name), Toast.LENGTH_SHORT).show()
                        rebuildList()
                        onChanged()
                    }
                },
                ctx.getString(R.string.profile_rename) to {
                    RuleValueDialogs.texte(ctx, ctx.getString(R.string.profile_rename_title), profile.name) { nom ->
                        if (manager.rename(profile.id, nom)) {
                            rebuildList()
                            onChanged()
                        }
                    }
                },
                ctx.getString(R.string.profile_delete) to {
                    AppDialog.confirmer(
                        ctx,
                        titre = ctx.getString(R.string.profile_delete_title, profile.name),
                        ton = AppDialog.Ton.DANGER,
                        icone = R.drawable.ic_dialog_trash,
                        oui = ctx.getString(R.string.profile_delete),
                        non = ctx.getString(R.string.profile_cancel),
                        onOui = {
                            manager.delete(profile.id)
                            rebuildList()
                            onChanged()
                        },
                    )
                },
            )
            AppDialog.choisir(
                ctx,
                titre = profile.name,
                icone = R.drawable.ic_dialog_edit,
                choix = actions.map { AppDialog.Choix(it.first) },
                annuler = ctx.getString(R.string.profile_cancel),
            ) { idx -> actions[idx].second() }
        }

        rebuildList = {
            listBox.removeAllViews()
            val profiles = manager.getAll()
            val activeId = ActiveProfile.id(ctx)
            val defaultId = manager.getDefaultId()
            val driveLbl = ctx.getString(R.string.profile_cat_drive)
            val safetyLbl = ctx.getString(R.string.profile_cat_safety)
            val comfortLbl = ctx.getString(R.string.profile_cat_comfort)
            val regenUnch = ctx.getString(R.string.regen_unchanged_short)

            profiles.forEach { profile ->
                val isAct = profile.id == activeId
                val isDef = profile.id == defaultId
                val rowCard = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setBackgroundResource(if (isAct) R.drawable.bg_spatial_pill_active else R.drawable.bg_spatial_pill)
                    setPadding(dp(14), dp(10), dp(10), dp(10))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                    ).apply { bottomMargin = dp(8) }
                }

                // Left clickable apply area
                val leftArea = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        ProfileApplier.apply(profile) { ok ->
                            handler.post {
                                if (!isHostAlive()) return@post
                                val msg = if (ok) ctx.getString(R.string.profile_applied, profile.name)
                                else ctx.getString(R.string.profile_applied_check_logs)
                                Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show()
                                onChanged()
                            }
                        }
                        dialogRef?.dismiss()
                    }
                }
                val titleLine = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                titleLine.addView(TextView(ctx).apply {
                    text = profile.name
                    setTextColor(if (isAct) cAccent else cPrimary)
                    textSize = 17f
                    setTypeface(null, Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (isAct) {
                    titleLine.addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.spatial_profile_active_badge)
                        setTextColor(cEco)
                        textSize = 11f
                        setTypeface(null, Typeface.BOLD)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                        setBackgroundResource(R.drawable.bg_spatial_badge_ready)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = dp(8)
                        }
                    })
                }
                if (isDef) {
                    titleLine.addView(TextView(ctx).apply {
                        text = ctx.getString(R.string.spatial_profile_default_badge)
                        setTextColor(cAccent)
                        textSize = 11f
                        setTypeface(null, Typeface.BOLD)
                        setPadding(dp(8), dp(2), dp(8), dp(2))
                        setBackgroundResource(R.drawable.bg_spatial_badge_off)
                        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            marginStart = dp(6)
                        }
                    })
                }
                leftArea.addView(titleLine)
                leftArea.addView(TextView(ctx).apply {
                    text = ProfileSections.summary(profile, "", driveLbl, safetyLbl, comfortLbl, regenUnch)
                    setTextColor(cSecondary)
                    textSize = 13f
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                rowCard.addView(leftArea)

                // Right actions: ★ Default, Edit, ⋮
                rowCard.addView(MaterialButton(ctx).apply {
                    text = "★"
                    textSize = 16f
                    setTextColor(if (isDef) cAccent else cSecondary)
                    backgroundTintList = ColorStateList.valueOf(if (isDef) cAccentDim else cBtn)
                    strokeColor = ColorStateList.valueOf(if (isDef) cAccent else cBorder)
                    strokeWidth = dp(1)
                    cornerRadius = dp(12)
                    minWidth = dp(44)
                    insetTop = 0; insetBottom = 0
                    layoutParams = LinearLayout.LayoutParams(dp(48), dp(44)).apply { marginEnd = dp(6) }
                    setOnClickListener {
                        manager.setDefault(profile.id)
                        Toast.makeText(ctx, ctx.getString(R.string.profile_default_set, profile.name), Toast.LENGTH_SHORT).show()
                        rebuildList()
                        onChanged()
                    }
                })
                rowCard.addView(MaterialButton(ctx).apply {
                    text = ctx.getString(R.string.profile_edit)
                    isAllCaps = false
                    textSize = 14f
                    setTextColor(cPrimary)
                    backgroundTintList = ColorStateList.valueOf(cBtn)
                    strokeColor = ColorStateList.valueOf(cBorder)
                    strokeWidth = dp(1)
                    cornerRadius = dp(12)
                    insetTop = 0; insetBottom = 0
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)).apply { marginEnd = dp(6) }
                    setOnClickListener { openEditorFor(profile, profile) }
                })
                rowCard.addView(MaterialButton(ctx).apply {
                    text = "⋮"
                    textSize = 18f
                    setTextColor(cSecondary)
                    backgroundTintList = ColorStateList.valueOf(cBtn)
                    strokeColor = ColorStateList.valueOf(cBorder)
                    strokeWidth = dp(1)
                    cornerRadius = dp(12)
                    minWidth = dp(40)
                    insetTop = 0; insetBottom = 0
                    layoutParams = LinearLayout.LayoutParams(dp(42), dp(44))
                    setOnClickListener { openProfileMenu(profile) }
                })
                listBox.addView(rowCard)
            }
        }
        rebuildList()
        body.addView(listBox)

        // + New Profile CTA
        body.addView(MaterialButton(ctx).apply {
            text = ctx.getString(R.string.spatial_profile_new)
            isAllCaps = false
            textSize = 16f
            setTextColor(cEco)
            backgroundTintList = ColorStateList.valueOf(cEcoDim)
            strokeColor = ColorStateList.valueOf(cEco)
            strokeWidth = dp(1)
            cornerRadius = dp(14)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54)).apply { topMargin = dp(6) }
            setOnClickListener {
                if (manager.getAll().size >= ProfileManager.MAX_PROFILES) {
                    Toast.makeText(ctx, ctx.getString(R.string.profile_max_reached, ProfileManager.MAX_PROFILES), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
                CoroutineScope(Dispatchers.IO).launch {
                    val mode = runCatching { MG4Hardware.getDriveMode() }.getOrNull() ?: DriveMode.NORMAL
                    val regen = runCatching { MG4Hardware.getRegenLevel() }.getOrNull() ?: RegenLevel.MEDIUM
                    val energy = runCatching { MG4Hardware.isEnergySavingOn() }.getOrDefault(false)
                    val prefill = DrivingProfile(
                        name = "",
                        driveMode = mode,
                        regenLevel = regen,
                        energySaving = energy,
                    )
                    withContext(Dispatchers.Main) {
                        if (isHostAlive()) openEditorFor(null, prefill)
                    }
                }
            }
        })

        scroll.addView(body)
        root.addView(scroll)

        dialogRef = AppDialog.afficher(ctx, root, 920f, annulable = true)
        return dialogRef!!
    }
}
