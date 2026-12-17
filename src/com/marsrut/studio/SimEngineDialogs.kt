package com.marsrut.studio

import android.app.Dialog
import android.app.NotificationManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.telephony.CellIdentityGsm
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellIdentityWcdma
import android.telephony.CellInfoGsm
import android.telephony.CellInfoLte
import android.telephony.CellInfoNr
import android.telephony.CellInfoWcdma
import android.telephony.TelephonyManager
import android.text.Editable
import android.text.InputType
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import com.marsrut.studio.ipc.PrefsStore
import com.marsrut.studio.model.SimState
import kotlin.concurrent.thread

/**
 * Native bottom-sheet dialogs for the Root/LSPosed simulation engine:
 * target app scope picker, speed/repeat sync, anti-drift jitter, step counter,
 * Wi-Fi/CellInfo spoofing, and map-point teleport confirmation.
 */
object SimEngineDialogs {

    private data class AppEntry(val label: String, val pkg: String, val isSystem: Boolean)

    @Suppress("DEPRECATION")
    fun showAppPickerSheet(
        ctx: Context,
        palette: ThemePalette,
        initialGlobal: Boolean,
        initialTargets: Set<String>,
        onSave: (globalMode: Boolean, targetPackages: Set<String>) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Hədəf Tətbiqlər (Scope)",
            "Qlobal rejimdə bütün tətbiqlər, seçmə rejimdə yalnız işarələnənlər saxta konum alır"
        ))

        var isGlobal = initialGlobal
        val selected = initialTargets.toMutableSet()

        val globalRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBox(ctx, palette.cardElevated, 14f, palette.border, 0.8f)
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f))
        }
        val globalTextCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply {
                text = "Qlobal Rejim (Bütün tətbiqlər)"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            })
            addView(TextView(ctx).apply {
                text = "Yalnız com.marsrut.studio real qalır"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
            })
        }
        val swGlobal = Switch(ctx).apply {
            isChecked = isGlobal
        }
        globalRow.addView(globalTextCol)
        globalRow.addView(swGlobal)
        box.addView(globalRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
        })

        val etSearch = UiKit.makeEditText(ctx, palette, "Tətbiq və ya paket axtar...")
        box.addView(etSearch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        })

        val listWrap = ScrollView(ctx).apply {
            overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
        }
        val listHost = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        listWrap.addView(listHost)
        box.addView(listWrap, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 270f)).apply {
            topMargin = UiKit.dp(ctx, 8f)
        })

        val allApps = mutableListOf<AppEntry>()
        var filterQuery = ""

        fun renderAppList() {
            listHost.removeAllViews()
            if (allApps.isEmpty()) {
                listHost.addView(TextView(ctx).apply {
                    text = "Tətbiqlər yüklənir..."
                    setTextColor(palette.textMuted)
                    setPadding(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 16f))
                })
                return
            }
            val q = filterQuery.trim().lowercase()
            val shown = allApps.filter {
                q.isEmpty() || it.label.lowercase().contains(q) || it.pkg.lowercase().contains(q)
            }.take(160)

            if (shown.isEmpty()) {
                listHost.addView(TextView(ctx).apply {
                    text = "Uyğun tətbiq tapılmadı"
                    setTextColor(palette.textMuted)
                    setPadding(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 14f))
                })
                return
            }

            for (entry in shown) {
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(UiKit.dp(ctx, 6f), UiKit.dp(ctx, 7f), UiKit.dp(ctx, 6f), UiKit.dp(ctx, 7f))
                }
                val cb = CheckBox(ctx).apply {
                    isChecked = selected.contains(entry.pkg)
                    buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                }
                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginStart = UiKit.dp(ctx, 8f)
                    }
                    addView(TextView(ctx).apply {
                        text = entry.label
                        setTextColor(palette.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                    addView(TextView(ctx).apply {
                        text = entry.pkg + if (entry.isSystem) " · Sistem" else ""
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.MICRO.sp)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                }
                val toggle = {
                    val next = !selected.contains(entry.pkg)
                    if (next) selected.add(entry.pkg) else selected.remove(entry.pkg)
                    cb.isChecked = next
                }
                cb.setOnClickListener {
                    if (cb.isChecked) selected.add(entry.pkg) else selected.remove(entry.pkg)
                }
                row.setOnClickListener { toggle() }
                row.addView(cb)
                row.addView(col)
                listHost.addView(row)
                listHost.addView(UiKit.makeDivider(ctx, palette, 1f))
            }
        }

        renderAppList()

        swGlobal.setOnCheckedChangeListener { _, checked ->
            isGlobal = checked
        }
        etSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, st: Int, c: Int, a: Int) {}
            override fun onTextChanged(s: CharSequence?, st: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filterQuery = s?.toString() ?: ""
                renderAppList()
            }
        })

        val uiHandler = Handler(Looper.getMainLooper())
        thread {
            val pm = ctx.packageManager
            val rawList = try {
                pm.getInstalledApplications(PackageManager.GET_META_DATA)
            } catch (_: Throwable) {
                emptyList<ApplicationInfo>()
            }
            val parsed = rawList.mapNotNull { ai ->
                if (ai.packageName == "com.marsrut.studio" || ai.packageName == "android") return@mapNotNull null
                val lbl = try {
                    ai.loadLabel(pm).toString().ifBlank { ai.packageName }
                } catch (_: Throwable) {
                    ai.packageName
                }
                val isSys = (ai.flags and ApplicationInfo.FLAG_SYSTEM) != 0
                AppEntry(lbl, ai.packageName, isSys)
            }.sortedWith(compareBy<AppEntry>(
                { !selected.contains(it.pkg) },
                { it.isSystem },
                { it.label.lowercase() }
            ))
            uiHandler.post {
                allApps.clear()
                allApps.addAll(parsed)
                renderAppList()
            }
        }

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 12f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Ləğv et", null, palette.cardElevated, palette.textMuted) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                dlg.dismiss()
                onSave(isGlobal, selected.toSet())
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.3f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showSpeedRepeatSheet(
        ctx: Context,
        palette: ThemePalette,
        settings: SimProfileSettings,
        onInstantApply: (updated: SimProfileSettings, commitToDisk: Boolean) -> Unit
    ) {
        val draft = settings.copy()
        var suppress = false
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Sürət, Real Dalğalanma & Təkrar",
            "Dəyişikliklər slider hərəkət edən kimi anında tətbiq olunur"
        ))

        fun emit(commit: Boolean) {
            if (!suppress) {
                draft.mockFloatingSpeed = draft.speedProfile != "fixed" &&
                    (draft.cornerSlowdown || draft.straightBoost || draft.naturalWavePct > 0)
                onInstantApply(draft.copy(), commit)
            }
        }

        // 1. Speed Slider (1..160 km/h, zero Apply button)
        val spdHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 4f))
        }
        spdHdr.addView(TextView(ctx).apply {
            text = "Hərəkət sürəti"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val tvSpdVal = UiKit.makeBadge(ctx, "${draft.workingSpeed.toInt()} km/s", palette.accentSoft, palette.accent, 99f)
        spdHdr.addView(tvSpdVal)
        box.addView(spdHdr)

        lateinit var sbSpeed: SeekBar
        sbSpeed = UiKit.makeStyledSlider(
            ctx, palette, 1, 160, draft.workingSpeed.toInt().coerceIn(1, 160), palette.accent,
            onChanged = { v ->
                draft.workingSpeed = v.toDouble()
                tvSpdVal.text = "$v km/s"
                emit(false)
            },
            onStopTracking = { v ->
                draft.workingSpeed = v.toDouble()
                tvSpdVal.text = "$v km/s"
                emit(true)
            }
        )
        box.addView(sbSpeed)

        val presetRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 6f), 0, UiKit.dp(ctx, 6f))
        }
        listOf(5, 18, 35, 60, 90, 120).forEachIndexed { idx, v ->
            presetRow.addView(
                UiKit.makeChipButton(ctx, palette, "$v", null, palette.cardElevated, palette.text, palette.border, 10f, 6f, 5f, 11.5f) {
                    draft.workingSpeed = v.toDouble()
                    tvSpdVal.text = "$v km/s"
                    suppress = true
                    sbSpeed.progress = (v - 1).coerceIn(0, 159)
                    suppress = false
                    emit(true)
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = UiKit.dp(ctx, 5f)
                }
            )
        }
        box.addView(presetRow)

        // 2. Speed Dynamics Profile Selector
        box.addView(UiKit.makeFieldLabel(ctx, palette, "Real Sürət Dinamikası Profili"))
        val profChipsHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 2f), 0, UiKit.dp(ctx, 6f))
        }
        val profileItems = listOf(
            "city" to "Şəhər",
            "dynamic" to "Dinamik",
            "walk" to "Piyada",
            "fixed" to "Sabit"
        )
        val profChipViews = mutableListOf<Pair<String, LinearLayout>>()

        lateinit var swCorner: Switch
        lateinit var tvCornerPct: TextView
        lateinit var sbCorner: SeekBar
        lateinit var swBoost: Switch
        lateinit var tvBoostPct: TextView
        lateinit var sbBoost: SeekBar
        lateinit var tvWavePct: TextView
        lateinit var sbWave: SeekBar

        fun syncDynamicsUiFromDraft() {
            suppress = true
            for ((code, chip) in profChipViews) {
                val sel = draft.speedProfile == code
                chip.background = UiKit.rippleBox(
                    ctx,
                    if (sel) palette.accent else palette.cardElevated,
                    palette.ripple,
                    10f,
                    if (sel) 0 else palette.border,
                    1f
                )
                (chip.getChildAt(0) as? TextView)?.setTextColor(if (sel) UiKit.WHITE else palette.text)
            }
            val notFixed = draft.speedProfile != "fixed"
            swCorner.isEnabled = notFixed
            swCorner.isChecked = notFixed && draft.cornerSlowdown
            sbCorner.isEnabled = notFixed && draft.cornerSlowdown
            sbCorner.progress = (draft.cornerSlowdownPct - 15).coerceIn(0, 60)
            tvCornerPct.text = if (swCorner.isChecked) "-${draft.cornerSlowdownPct}%" else "Sönülü"

            swBoost.isEnabled = notFixed
            swBoost.isChecked = notFixed && draft.straightBoost
            sbBoost.isEnabled = notFixed && draft.straightBoost
            sbBoost.progress = (draft.straightBoostPct - 5).coerceIn(0, 30)
            tvBoostPct.text = if (swBoost.isChecked) "+${draft.straightBoostPct}%" else "Sönülü"

            sbWave.isEnabled = notFixed
            sbWave.progress = draft.naturalWavePct.coerceIn(0, 25)
            tvWavePct.text = if (notFixed && draft.naturalWavePct > 0) "±${draft.naturalWavePct}%" else "0%"
            suppress = false
        }

        profileItems.forEachIndexed { idx, (code, label) ->
            val chip = UiKit.makeChipButton(ctx, palette, label, null, palette.cardElevated, palette.text, palette.border, 10f, 6f, 7f, 12f) {
                draft.speedProfile = code
                when (code) {
                    "city" -> {
                        draft.cornerSlowdown = true; draft.cornerSlowdownPct = 55
                        draft.straightBoost = true; draft.straightBoostPct = 15
                        draft.naturalWavePct = 10
                    }
                    "dynamic" -> {
                        draft.cornerSlowdown = true; draft.cornerSlowdownPct = 65
                        draft.straightBoost = true; draft.straightBoostPct = 25
                        draft.naturalWavePct = 14
                    }
                    "walk" -> {
                        draft.cornerSlowdown = true; draft.cornerSlowdownPct = 30
                        draft.straightBoost = true; draft.straightBoostPct = 8
                        draft.naturalWavePct = 12
                    }
                    "fixed" -> {
                        draft.cornerSlowdown = false; draft.straightBoost = false; draft.naturalWavePct = 0
                    }
                }
                syncDynamicsUiFromDraft()
                emit(true)
            }
            profChipViews.add(code to chip)
            profChipsHost.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = UiKit.dp(ctx, 5f)
            })
        }
        box.addView(profChipsHost)

        // 2b. Stepped Launch Acceleration Ramp (applies across ALL profiles including Sabit)
        box.addView(UiKit.makeFieldLabel(ctx, palette, "Başlanğıc Sürətlənmə (0-dan Pilləli Start)"))
        val rampChipsHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 2f), 0, UiKit.dp(ctx, 8f))
        }
        val rampItems = listOf(
            "soft" to "Yumşaq",
            "normal" to "Normal",
            "sport" to "İdman",
            "off" to "Anında"
        )
        val rampChipViews = mutableListOf<Pair<String, LinearLayout>>()
        fun syncRampChips() {
            for ((code, chip) in rampChipViews) {
                val sel = draft.launchRamp == code
                chip.background = UiKit.rippleBox(
                    ctx,
                    if (sel) palette.accent else palette.cardElevated,
                    palette.ripple,
                    10f,
                    if (sel) 0 else palette.border,
                    1f
                )
                (chip.getChildAt(0) as? TextView)?.setTextColor(if (sel) UiKit.WHITE else palette.text)
            }
        }
        rampItems.forEachIndexed { idx, (code, label) ->
            val chip = UiKit.makeChipButton(ctx, palette, label, null, palette.cardElevated, palette.text, palette.border, 10f, 6f, 6.5f, 11.8f) {
                draft.launchRamp = code
                syncRampChips()
                emit(true)
            }
            rampChipViews.add(code to chip)
            rampChipsHost.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = UiKit.dp(ctx, 5f)
            })
        }
        syncRampChips()
        box.addView(rampChipsHost)

        // 3. Individual Realistic Speed Sliders & Switches
        val dynCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.cardElevated, 14f, palette.border, 0.7f)
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f))
        }

        val cRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        swCorner = Switch(ctx).apply {
            text = "Döngələrdə yavaşla"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnCheckedChangeListener { _, chk ->
                if (suppress) return@setOnCheckedChangeListener
                if (chk && draft.speedProfile == "fixed") draft.speedProfile = "city"
                draft.cornerSlowdown = chk
                syncDynamicsUiFromDraft()
                emit(true)
            }
        }
        tvCornerPct = UiKit.makeBadge(ctx, "-${draft.cornerSlowdownPct}%", palette.warningSoft, palette.warning, 99f)
        cRow.addView(swCorner); cRow.addView(tvCornerPct)
        dynCard.addView(cRow)
        sbCorner = UiKit.makeStyledSlider(
            ctx, palette, 15, 75, draft.cornerSlowdownPct.coerceIn(15, 75), palette.warning,
            onChanged = { v ->
                if (draft.speedProfile == "fixed") draft.speedProfile = "city"
                draft.cornerSlowdown = true
                draft.cornerSlowdownPct = v
                tvCornerPct.text = "-$v%"
                emit(false)
            },
            onStopTracking = {
                syncDynamicsUiFromDraft()
                emit(true)
            }
        )
        dynCard.addView(sbCorner)

        val bRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 6f), 0, 0)
        }
        swBoost = Switch(ctx).apply {
            text = "Düz yolda sürətlən"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnCheckedChangeListener { _, chk ->
                if (suppress) return@setOnCheckedChangeListener
                if (chk && draft.speedProfile == "fixed") draft.speedProfile = "city"
                draft.straightBoost = chk
                syncDynamicsUiFromDraft()
                emit(true)
            }
        }
        tvBoostPct = UiKit.makeBadge(ctx, "+${draft.straightBoostPct}%", palette.accentSoft, palette.accent, 99f)
        bRow.addView(swBoost); bRow.addView(tvBoostPct)
        dynCard.addView(bRow)
        sbBoost = UiKit.makeStyledSlider(
            ctx, palette, 5, 35, draft.straightBoostPct.coerceIn(5, 35), palette.accent,
            onChanged = { v ->
                if (draft.speedProfile == "fixed") draft.speedProfile = "city"
                draft.straightBoost = true
                draft.straightBoostPct = v
                tvBoostPct.text = "+$v%"
                emit(false)
            },
            onStopTracking = {
                syncDynamicsUiFromDraft()
                emit(true)
            }
        )
        dynCard.addView(sbBoost)

        val wRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 8f), 0, 2)
        }
        wRow.addView(TextView(ctx).apply {
            text = "Təbii sürət dalğalanması"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        tvWavePct = UiKit.makeBadge(ctx, "±${draft.naturalWavePct}%", palette.accentSoft, palette.accent, 99f)
        wRow.addView(tvWavePct)
        dynCard.addView(wRow)
        sbWave = UiKit.makeStyledSlider(
            ctx, palette, 0, 25, draft.naturalWavePct.coerceIn(0, 25), palette.accent,
            onChanged = { v ->
                if (v > 0 && draft.speedProfile == "fixed") draft.speedProfile = "city"
                draft.naturalWavePct = v
                tvWavePct.text = if (v > 0) "±$v%" else "0%"
                emit(false)
            },
            onStopTracking = {
                syncDynamicsUiFromDraft()
                emit(true)
            }
        )
        dynCard.addView(sbWave)
        box.addView(dynCard)
        syncDynamicsUiFromDraft()

        // 4. Repeat Toggle Switch + Count & Interval (auto-apply)
        var lastActiveRepeatCount = if (draft.mockRepeatCount == 1) -1 else draft.mockRepeatCount
        val repHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 4f))
        }
        lateinit var swRepeatLoop: Switch
        val repeatDetails = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        swRepeatLoop = Switch(ctx).apply {
            text = "Marşrutu təkrarla (Dövr)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            isChecked = draft.mockRepeatCount != 1
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            setOnCheckedChangeListener { _, chk ->
                if (suppress) return@setOnCheckedChangeListener
                if (chk) {
                    draft.mockRepeatCount = if (lastActiveRepeatCount == 1) -1 else lastActiveRepeatCount
                    repeatDetails.visibility = View.VISIBLE
                } else {
                    if (draft.mockRepeatCount != 1) lastActiveRepeatCount = draft.mockRepeatCount
                    draft.mockRepeatCount = 1
                    repeatDetails.visibility = View.GONE
                }
                emit(true)
            }
        }
        val tvRepStatus = UiKit.makeBadge(
            ctx,
            if (draft.mockRepeatCount == 1) "Sönülü" else if (draft.mockRepeatCount < 0) "Sonsuz" else "${draft.mockRepeatCount}x",
            if (draft.mockRepeatCount == 1) palette.cardElevated else palette.accentSoft,
            if (draft.mockRepeatCount == 1) palette.textMuted else palette.accent,
            99f
        )
        repHdr.addView(swRepeatLoop)
        repHdr.addView(tvRepStatus)
        box.addView(repHdr)

        val repPresets = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 6f))
        }
        val repItems = listOf(-1 to "Sonsuz", 2 to "2 dəfə", 3 to "3 dəfə", 5 to "5 dəfə", 10 to "10 dəfə")
        val repChipViews = mutableListOf<Pair<Int, LinearLayout>>()
        fun refreshRepChips() {
            val isOff = draft.mockRepeatCount == 1
            repeatDetails.visibility = if (isOff) View.GONE else View.VISIBLE
            tvRepStatus.text = when {
                isOff -> "Sönülü"
                draft.mockRepeatCount < 0 -> "Sonsuz"
                else -> "${draft.mockRepeatCount}x"
            }
            tvRepStatus.setTextColor(if (isOff) palette.textMuted else palette.accent)
            tvRepStatus.background = UiKit.roundBox(ctx, if (isOff) palette.cardElevated else palette.accentSoft, 99f)
            for ((cnt, chip) in repChipViews) {
                val sel = draft.mockRepeatCount == cnt
                chip.background = UiKit.rippleBox(ctx, if (sel) palette.accent else palette.cardElevated, palette.ripple, 10f, if (sel) 0 else palette.border, 1f)
                (chip.getChildAt(0) as? TextView)?.setTextColor(if (sel) UiKit.WHITE else palette.text)
            }
        }
        swRepeatLoop.setOnCheckedChangeListener { _, chk ->
            if (suppress) return@setOnCheckedChangeListener
            if (chk) {
                draft.mockRepeatCount = if (lastActiveRepeatCount == 1) -1 else lastActiveRepeatCount
            } else {
                if (draft.mockRepeatCount != 1) lastActiveRepeatCount = draft.mockRepeatCount
                draft.mockRepeatCount = 1
            }
            refreshRepChips()
            emit(true)
        }
        repItems.forEachIndexed { idx, (cnt, lbl) ->
            val chip = UiKit.makeChipButton(ctx, palette, lbl, null, palette.cardElevated, palette.text, palette.border, 10f, 5f, 6.5f, 11.5f) {
                draft.mockRepeatCount = cnt
                lastActiveRepeatCount = cnt
                refreshRepChips()
                emit(true)
            }
            repChipViews.add(cnt to chip)
            repPresets.addView(chip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                if (idx > 0) marginStart = UiKit.dp(ctx, 5f)
            })
        }
        repeatDetails.addView(repPresets)

        val ivRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 4f), 0, 0)
        }
        ivRow.addView(TextView(ctx).apply {
            text = "Dövrlər arası gözləmə"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val tvIvVal = UiKit.makeBadge(ctx, "${draft.mockRepeatInterval} san", palette.infoSoft, palette.info, 99f)
        ivRow.addView(tvIvVal)
        repeatDetails.addView(ivRow)
        val sbIv = UiKit.makeStyledSlider(
            ctx, palette, 0, 60, draft.mockRepeatInterval.coerceIn(0, 60), palette.info,
            onChanged = { v ->
                draft.mockRepeatInterval = v
                tvIvVal.text = "$v san"
                emit(false)
            },
            onStopTracking = { emit(true) }
        )
        repeatDetails.addView(sbIv)
        box.addView(repeatDetails)
        refreshRepChips()

        lateinit var dlg: Dialog
        box.addView(
            UiKit.makeChipButton(ctx, palette, "Hazır · Bağla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0, 12f, 14f, 10f, 13.5f) {
                dlg.dismiss()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 12f)
            }
        )
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.setOnDismissListener { emit(true) }
        dlg.show()
    }

    fun showAntiDriftSheet(
        ctx: Context,
        palette: ThemePalette,
        simState: SimState,
        currentIntervalMs: Long,
        onSave: (jitterEnabled: Boolean, jitterRadiusM: Float, accuracyM: Float, altM: Double, intervalMs: Long) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Anti-Drift & GPS Dəqiqliyi",
            "Sabit duruşda mikro-titrəyiş və siqnal yeniləmə tezliyi"
        ))

        val swJitter = Switch(ctx).apply {
            text = "Mikro-titrəyiş (Real GPS davranışlı Jitter)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = simState.jitterEnabled
            setPadding(0, UiKit.dp(ctx, 12f), 0, UiKit.dp(ctx, 8f))
        }
        box.addView(swJitter)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Titrəyiş radiusu (metr, 0 = tam sabit)"))
        val etRadius = UiKit.makeEditText(
            ctx, palette, "1.2",
            String.format(java.util.Locale.US, "%.1f", simState.jitterRadiusMeters),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        box.addView(etRadius)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "GPS Dəqiqliyi / Accuracy (metr)"))
        val etAcc = UiKit.makeEditText(
            ctx, palette, "4.5",
            String.format(java.util.Locale.US, "%.1f", simState.accuracy),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        box.addView(etAcc)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Hündürlük / Altitude (metr)"))
        val etAlt = UiKit.makeEditText(
            ctx, palette, "28.0",
            String.format(java.util.Locale.US, "%.1f", simState.alt),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        )
        box.addView(etAlt)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Yeniləmə intervalı (ms)"))
        val etIv = UiKit.makeEditText(
            ctx, palette, "250",
            currentIntervalMs.toString(),
            true, InputType.TYPE_CLASS_NUMBER
        )
        box.addView(etIv)

        val ivRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 4f))
        }
        listOf(100L, 250L, 500L, 1000L).forEachIndexed { idx, ms ->
            ivRow.addView(
                UiKit.makeChipButton(ctx, palette, "${ms}ms", null, palette.cardElevated, palette.text, palette.border, 10f, 8f, 6f, 11.5f) {
                    etIv.setText(ms.toString())
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = UiKit.dp(ctx, 5f)
                }
            )
        }
        box.addView(ivRow)

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Ləğv et", null, palette.cardElevated, palette.textMuted) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                val r = (etRadius.text.toString().toFloatOrNull() ?: simState.jitterRadiusMeters).coerceIn(0f, 50f)
                val acc = (etAcc.text.toString().toFloatOrNull() ?: simState.accuracy).coerceIn(1f, 200f)
                val alt = etAlt.text.toString().toDoubleOrNull() ?: simState.alt
                val iv = (etIv.text.toString().toLongOrNull() ?: currentIntervalMs).coerceIn(100L, 5000L)
                dlg.dismiss()
                onSave(swJitter.isChecked, r, acc, alt, iv)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.3f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showStepSpoofSheet(
        ctx: Context,
        palette: ThemePalette,
        settings: SimProfileSettings,
        simState: SimState,
        onSave: (enabled: Boolean, strideHz: Float, resetCounter: Boolean) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Addım Sensoru (Step Counter)",
            "Hərəkət zamanı STEP_COUNTER və STEP_DETECTOR sensorlarını simulyasiya edir"
        ))

        val swStep = Switch(ctx).apply {
            text = "Addım simulyasiyasını aktivləşdir (is_mock_step)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = settings.isMockStep || simState.stepEnabled
            setPadding(0, UiKit.dp(ctx, 12f), 0, UiKit.dp(ctx, 8f))
        }
        box.addView(swStep)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Addım tezliyi (Hz / saniyədə addım)"))
        val hzVal = if (settings.mockStrideFrequency > 0.1) settings.mockStrideFrequency.toFloat() else simState.stepStrideHz
        val etHz = UiKit.makeEditText(
            ctx, palette, "2.5",
            String.format(java.util.Locale.US, "%.1f", hzVal),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
        )
        box.addView(etHz)

        var resetCounter = false
        val infoRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 4f))
        }
        val tvCount = TextView(ctx).apply {
            text = "Sayılan addım: ${simState.stepTotal}"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        infoRow.addView(tvCount)
        infoRow.addView(UiKit.makeChipButton(ctx, palette, "Sıfırla", AppIcon.UNDO, palette.cardElevated, palette.warning, palette.warning) {
            resetCounter = true
            tvCount.text = "Sayılan addım: 0 (sıfırlanacaq)"
        })
        box.addView(infoRow)

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Ləğv et", null, palette.cardElevated, palette.textMuted) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                val hz = (etHz.text.toString().toFloatOrNull() ?: 2.5f).coerceIn(0.5f, 8.0f)
                dlg.dismiss()
                onSave(swStep.isChecked, hz, resetCounter)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.3f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    private data class ScannedWifiAp(
        val ssid: String,
        val bssid: String,
        val rssi: Int,
        val freq: Int
    )

    private data class ScannedCellTower(
        val rat: String,
        val mcc: Int,
        val mnc: Int,
        val lac: Int,
        val ci: Long,
        val pci: Int,
        val dbm: Int,
        val registered: Boolean
    )

    private fun showScannedPickerSheet(
        ctx: Context,
        palette: ThemePalette,
        title: String,
        subtitle: String,
        rows: List<Pair<String, () -> Unit>>
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(ctx, palette, title, subtitle))
        lateinit var dlg: Dialog
        rows.forEachIndexed { idx, (label, onPick) ->
            val tv = TextView(ctx).apply {
                text = label
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f))
                background = UiKit.roundBox(ctx, palette.cardElevated, 10f, palette.border, 1f)
                setOnClickListener {
                    dlg.dismiss()
                    onPick()
                }
            }
            box.addView(tv, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { if (idx > 0) topMargin = UiKit.dp(ctx, 6f) })
        }
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    @Suppress("DEPRECATION")
    fun showWifiCellSpoofSheet(
        ctx: Context,
        palette: ThemePalette,
        simState: SimState,
        onSave: (
            wifiOn: Boolean, ssid: String, bssid: String, rssi: Int, freq: Int,
            cellOn: Boolean, mcc: Int, mnc: Int, lac: Int, ci: Int, pci: Int, dbm: Int,
            mockSimOn: Boolean
        ) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Wi-Fi & Mobil Qüllə (CellInfo) Spoof",
            "Tətbiqlərə hədəf ərazinin Wi-Fi və mobil şəbəkə siqnalını göstərir"
        ))

        val swWifi = Switch(ctx).apply {
            text = "Wi-Fi Spoof Aktiv (SSID / BSSID / Scan)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = simState.wifiEnabled
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 6f))
        }
        box.addView(swWifi)

        val etSsid = UiKit.makeEditText(ctx, palette, "Wi-Fi SSID", simState.wifiSsid)
        val etBssid = UiKit.makeEditText(ctx, palette, "BSSID MAC (aa:bb:cc:dd:ee:ff)", simState.wifiBssid)
        val etRssi = UiKit.makeEditText(ctx, palette, "RSSI (-54)", simState.wifiRssi.toString(), true,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED)
        val etFreq = UiKit.makeEditText(ctx, palette, "Freq (5180)", simState.wifiFreq.toString(), true,
            InputType.TYPE_CLASS_NUMBER)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "SSID"))
        box.addView(etSsid)
        box.addView(UiKit.makeFieldLabel(ctx, palette, "BSSID (MAC)"))
        box.addView(etBssid)

        val wifiSub = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 6f), 0, 0)
        }
        wifiSub.addView(etRssi, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) })
        wifiSub.addView(etFreq, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(wifiSub)

        val wifiQuickRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 8f))
        }
        wifiQuickRow.addView(
            UiKit.makeChipButton(ctx, palette, "Hazırkı Wi-Fi-ı Götür", AppIcon.WIFI, palette.infoSoft, palette.info, palette.info, 10f, 10f, 6f, 12f) {
                try {
                    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    val info = wm?.connectionInfo
                    val curSsid = info?.ssid?.trim('"') ?: ""
                    val curBssid = info?.bssid ?: ""
                    if (curSsid.isNotBlank() && !curSsid.equals("<unknown ssid>", true)) {
                        etSsid.setText(curSsid)
                        if (curBssid.isNotBlank() && curBssid != "02:00:00:00:00:00") etBssid.setText(curBssid)
                        if (info != null) {
                            etRssi.setText(info.rssi.toString())
                            etFreq.setText(info.frequency.toString())
                        }
                    } else {
                        Toast.makeText(ctx, "Qoşulu Wi-Fi məlumatı alına bilmədi", Toast.LENGTH_SHORT).show()
                    }
                } catch (_: Throwable) {
                    Toast.makeText(ctx, "Wi-Fi məlumatı oxuna bilmədi", Toast.LENGTH_SHORT).show()
                }
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiKit.dp(ctx, 6f)
            }
        )
        wifiQuickRow.addView(
            UiKit.makeChipButton(ctx, palette, "Yaxın Wi-Fi Skan", AppIcon.WIFI, palette.accentSoft, palette.accent, palette.accent, 10f, 10f, 6f, 12f) {
                try {
                    val wm = ctx.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
                    runCatching { wm?.startScan() }
                    val raw = wm?.scanResults ?: emptyList()
                    val uniq = LinkedHashMap<String, ScannedWifiAp>()
                    for (sr in raw.sortedByDescending { it.level }) {
                        val sName = (if (Build.VERSION.SDK_INT >= 33) sr.wifiSsid?.toString()?.trim('"') else sr.SSID?.trim('"')) ?: sr.SSID?.trim('"') ?: ""
                        val bMac = sr.BSSID ?: ""
                        if (bMac.isBlank()) continue
                        val key = "${sName}|$bMac"
                        if (!uniq.containsKey(key)) {
                            uniq[key] = ScannedWifiAp(sName.ifBlank { "<gizli SSID>" }, bMac, sr.level, sr.frequency)
                        }
                        if (uniq.size >= 25) break
                    }
                    if (uniq.isEmpty()) {
                        Toast.makeText(ctx, "Yaxınlıqda Wi-Fi tapılmadı (GPS və Wi-Fi-ın açıq olduğuna əmin olun)", Toast.LENGTH_SHORT).show()
                    } else {
                        val items = uniq.values.map { ap ->
                            "${ap.ssid}  (${ap.rssi} dBm · ${ap.freq} MHz)\n${ap.bssid}" to {
                                if (ap.ssid != "<gizli SSID>") etSsid.setText(ap.ssid)
                                etBssid.setText(ap.bssid)
                                etRssi.setText(ap.rssi.toString())
                                etFreq.setText(ap.freq.toString())
                                swWifi.isChecked = true
                                Toast.makeText(ctx, "Wi-Fi seçildi: ${ap.ssid}", Toast.LENGTH_SHORT).show()
                            }
                        }
                        showScannedPickerSheet(ctx, palette, "Yaxın Wi-Fi Şəbəkələri", "Tətbiq etmək üçün bir giriş seçin", items)
                    }
                } catch (_: SecurityException) {
                    Toast.makeText(ctx, "Wi-Fi skan üçün Konum (Location) icazəsi lazımdır", Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {
                    Toast.makeText(ctx, "Wi-Fi skanı alına bilmədi", Toast.LENGTH_SHORT).show()
                }
            }
        )
        box.addView(wifiQuickRow)

        box.addView(UiKit.makeDivider(ctx, palette, 4f))

        val swCell = Switch(ctx).apply {
            text = "Mobil Qüllə Spoof (LTE CellInfo / GSM)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = simState.cellEnabled
            setPadding(0, UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 6f))
        }
        box.addView(swCell)

        val etMcc = UiKit.makeEditText(ctx, palette, "MCC (400)", simState.cellMcc.toString(), true, InputType.TYPE_CLASS_NUMBER)
        val etMnc = UiKit.makeEditText(ctx, palette, "MNC (1)", simState.cellMnc.toString(), true, InputType.TYPE_CLASS_NUMBER)
        val etLac = UiKit.makeEditText(ctx, palette, "LAC/TAC", simState.cellLac.toString(), true, InputType.TYPE_CLASS_NUMBER)
        val etCi = UiKit.makeEditText(ctx, palette, "Cell ID", simState.cellCi.toString(), true, InputType.TYPE_CLASS_NUMBER)
        val etPci = UiKit.makeEditText(ctx, palette, "PCI", simState.cellPci.toString(), true, InputType.TYPE_CLASS_NUMBER)
        val etDbm = UiKit.makeEditText(ctx, palette, "dBm (-87)", simState.cellDbm.toString(), true,
            InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_SIGNED)

        val opPresets = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 8f))
        }
        listOf(
            Triple("Azercell (400/1)", 1, 10421),
            Triple("Bakcell (400/2)", 2, 20512),
            Triple("Nar (400/4)", 4, 30814)
        ).forEachIndexed { idx, (lbl, mnc, lac) ->
            opPresets.addView(
                UiKit.makeChipButton(ctx, palette, lbl, null, palette.cardElevated, palette.text, palette.border, 10f, 8f, 6f, 11f) {
                    etMcc.setText("400")
                    etMnc.setText(mnc.toString())
                    etLac.setText(lac.toString())
                },
                LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx > 0) marginStart = UiKit.dp(ctx, 5f)
                }
            )
        }
        box.addView(opPresets)

        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        row1.addView(etMcc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 5f) })
        row1.addView(etMnc, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 5f) })
        row1.addView(etLac, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f))
        box.addView(row1)

        val row2 = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 6f), 0, 0)
        }
        row2.addView(etCi, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f).apply { marginEnd = UiKit.dp(ctx, 5f) })
        row2.addView(etPci, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f).apply { marginEnd = UiKit.dp(ctx, 5f) })
        row2.addView(etDbm, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f))
        box.addView(row2)

        val cellScanRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8f), 0, 4.let { UiKit.dp(ctx, it.toFloat()) })
        }
        cellScanRow.addView(
            UiKit.makeChipButton(ctx, palette, "Hazırkı Cell Skan", AppIcon.GPS, palette.infoSoft, palette.info, palette.info, 10f, 10f, 6f, 12f) {
                try {
                    val tm = ctx.applicationContext.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
                    val cells = tm?.allCellInfo ?: emptyList()
                    val parsed = ArrayList<ScannedCellTower>()
                    for (ciObj in cells) {
                        when (ciObj) {
                            is CellInfoLte -> {
                                val id: CellIdentityLte = ciObj.cellIdentity
                                val mcc = (if (Build.VERSION.SDK_INT >= 28) id.mccString?.toIntOrNull() else null) ?: id.mcc
                                val mnc = (if (Build.VERSION.SDK_INT >= 28) id.mncString?.toIntOrNull() else null) ?: id.mnc
                                if (mcc in 100..999 && id.ci in 1 until Int.MAX_VALUE) {
                                    parsed.add(ScannedCellTower("LTE", mcc, mnc.coerceIn(0, 999),
                                        id.tac.coerceAtLeast(1), id.ci.toLong(), id.pci.coerceIn(0, 503),
                                        ciObj.cellSignalStrength.dbm.coerceIn(-130, -40), ciObj.isRegistered))
                                }
                            }
                            is CellInfoGsm -> {
                                val id: CellIdentityGsm = ciObj.cellIdentity
                                val mcc = (if (Build.VERSION.SDK_INT >= 28) id.mccString?.toIntOrNull() else null) ?: id.mcc
                                val mnc = (if (Build.VERSION.SDK_INT >= 28) id.mncString?.toIntOrNull() else null) ?: id.mnc
                                if (mcc in 100..999 && id.cid in 1 until Int.MAX_VALUE) {
                                    parsed.add(ScannedCellTower("GSM", mcc, mnc.coerceIn(0, 999),
                                        id.lac.coerceAtLeast(1), id.cid.toLong(), id.bsic.coerceIn(0, 503),
                                        ciObj.cellSignalStrength.dbm.coerceIn(-130, -40), ciObj.isRegistered))
                                }
                            }
                            is CellInfoWcdma -> {
                                val id: CellIdentityWcdma = ciObj.cellIdentity
                                val mcc = (if (Build.VERSION.SDK_INT >= 28) id.mccString?.toIntOrNull() else null) ?: id.mcc
                                val mnc = (if (Build.VERSION.SDK_INT >= 28) id.mncString?.toIntOrNull() else null) ?: id.mnc
                                if (mcc in 100..999 && id.cid in 1 until Int.MAX_VALUE) {
                                    parsed.add(ScannedCellTower("WCDMA", mcc, mnc.coerceIn(0, 999),
                                        id.lac.coerceAtLeast(1), id.cid.toLong(), id.psc.coerceIn(0, 511),
                                        ciObj.cellSignalStrength.dbm.coerceIn(-130, -40), ciObj.isRegistered))
                                }
                            }
                            else -> {
                                if (Build.VERSION.SDK_INT >= 29 && ciObj is CellInfoNr) {
                                    val id = ciObj.cellIdentity as? CellIdentityNr
                                    if (id != null) {
                                        val mcc = id.mccString?.toIntOrNull() ?: 0
                                        val mnc = id.mncString?.toIntOrNull() ?: 0
                                        if (mcc in 100..999 && id.nci > 0L) {
                                            parsed.add(ScannedCellTower("5G-NR", mcc, mnc.coerceIn(0, 999),
                                                id.tac.coerceAtLeast(1), id.nci and 0x7FFFFFFFL, id.pci.coerceIn(0, 1007),
                                                ciObj.cellSignalStrength.dbm.coerceIn(-130, -40), ciObj.isRegistered))
                                        }
                                    }
                                }
                            }
                        }
                    }
                    if (parsed.isEmpty()) {
                        Toast.makeText(ctx, "Hazırkı baza stansiyası tapılmadı (Konum/SIM yoxlayın)", Toast.LENGTH_SHORT).show()
                    } else {
                        val sorted = parsed.sortedWith(compareByDescending<ScannedCellTower> { it.registered }.thenByDescending { it.dbm }).take(20)
                        val applyTower: (ScannedCellTower) -> Unit = { tw ->
                            etMcc.setText(tw.mcc.toString())
                            etMnc.setText(tw.mnc.toString())
                            etLac.setText(tw.lac.toString())
                            etCi.setText(tw.ci.toString())
                            etPci.setText(tw.pci.toString())
                            etDbm.setText(tw.dbm.toString())
                            swCell.isChecked = true
                        }
                        if (sorted.size == 1) {
                            applyTower(sorted[0])
                            Toast.makeText(ctx, "Cell götürüldü: ${sorted[0].rat} ${sorted[0].mcc}/${sorted[0].mnc}", Toast.LENGTH_SHORT).show()
                        } else {
                            val items = sorted.map { tw ->
                                val tag = if (tw.registered) " [Aktiv]" else ""
                                "${tw.rat}$tag · ${tw.mcc}/${tw.mnc} · TAC/LAC ${tw.lac}\nCI: ${tw.ci} · PCI: ${tw.pci} · ${tw.dbm} dBm" to {
                                    applyTower(tw)
                                    Toast.makeText(ctx, "Cell seçildi: ${tw.rat} CI=${tw.ci}", Toast.LENGTH_SHORT).show()
                                }
                            }
                            showScannedPickerSheet(ctx, palette, "Hazırkı Mobil Qüllələr", "Tətbiq etmək üçün qüllə seçin", items)
                        }
                    }
                } catch (_: SecurityException) {
                    Toast.makeText(ctx, "Cell skan üçün Konum və Telefon icazəsi lazımdır", Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {
                    Toast.makeText(ctx, "Cell məlumatı alına bilmədi", Toast.LENGTH_SHORT).show()
                }
            }
        )
        box.addView(cellScanRow)

        val swMockSim = Switch(ctx).apply {
            text = "Mock SIM (Operator & SIM State Spoof)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = simState.mockSimEnabled
            setPadding(0, UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 4f))
        }
        box.addView(swMockSim)
        box.addView(TextView(ctx).apply {
            text = "SIM kart olmasa belə com.android.phone üzərindən SIM_STATE_READY və seçilmiş MCC/MNC operatoru təqdim edər."
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
        })

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Ləğv et", null, palette.cardElevated, palette.textMuted) { dlg.dismiss() },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla & Tətbiq et", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                dlg.dismiss()
                onSave(
                    swWifi.isChecked,
                    etSsid.text.toString().ifBlank { "CityFree_WiFi" },
                    etBssid.text.toString().ifBlank { "a4:2b:8c:19:4e:10" },
                    (etRssi.text.toString().toIntOrNull() ?: -54).coerceIn(-99, -20),
                    (etFreq.text.toString().toIntOrNull() ?: 5180).coerceIn(2400, 6000),
                    swCell.isChecked,
                    (etMcc.text.toString().toIntOrNull() ?: 400).coerceIn(100, 999),
                    (etMnc.text.toString().toIntOrNull() ?: 1).coerceIn(0, 999),
                    (etLac.text.toString().toIntOrNull() ?: 10421).coerceAtLeast(1),
                    (etCi.text.toString().toIntOrNull() ?: 28491021).coerceAtLeast(1),
                    (etPci.text.toString().toIntOrNull() ?: 142).coerceIn(0, 503),
                    (etDbm.text.toString().toIntOrNull() ?: -87).coerceIn(-125, -45),
                    swMockSim.isChecked
                )
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.3f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showExternalApiSheet(
        ctx: Context,
        palette: ThemePalette,
        enabled: Boolean,
        onToggle: (Boolean) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Xarici API (ADB / Tasker)",
            "Komanda sətri və ya avtomatlaşdırma tətbiqləri ilə canlı koordinat idarəsi"
        ))

        val swApi = Switch(ctx).apply {
            text = "Xarici Intent API Aktiv (ExternalApiReceiver)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = enabled
            setPadding(0, UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 8f))
        }
        box.addView(swApi)

        val sampleSetCmd = "adb shell am broadcast -a com.marsrut.studio.API_SET_LOCATION " +
            "-n com.marsrut.studio/.ipc.ExternalApiReceiver " +
            "--es lat 40.409264 --es lon 49.867092 --es alt 28 --es speed 5.0"
        val sampleStopCmd = "adb shell am broadcast -a com.marsrut.studio.API_STOP " +
            "-n com.marsrut.studio/.ipc.ExternalApiReceiver"

        box.addView(TextView(ctx).apply {
            text = "Konum vermək üçün:\n$sampleSetCmd\n\nDayandırmaq üçün:\n$sampleStopCmd"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
            setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 10f))
            background = UiKit.roundBox(ctx, palette.cardElevated, 10f, palette.border, 1f)
        })

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Nümunəni Kopyala", AppIcon.COPY, palette.cardElevated, palette.text) {
                val cm = ctx.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
                cm?.setPrimaryClip(ClipData.newPlainText("MarsrutAPI", sampleSetCmd))
                Toast.makeText(ctx, "ADB əmri kopyalandı", Toast.LENGTH_SHORT).show()
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                dlg.dismiss()
                onToggle(swApi.isChecked)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showPointTeleportSheet(
        ctx: Context,
        palette: ThemePalette,
        initLat: Double,
        initLon: Double,
        labelHint: String,
        onTeleportStart: (lat: Double, lon: Double, label: String) -> Unit,
        onTeleportWithJoystick: (lat: Double, lon: Double, label: String) -> Unit,
        onSetAsFixedA: ((lat: Double, lon: Double, label: String) -> Unit)? = null,
        onGoToAsB: ((lat: Double, lon: Double, label: String) -> Unit)? = null,
        onClearPin: (() -> Unit)? = null
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Konum & A → B Nöqtə Seçimi",
            "Sabit teleport başlat və ya nöqtəni Başlanğıc (A) / Hədəf (B) olaraq təyin et"
        ))

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Məkan adı / qeyd (ixtiyari)"))
        val etLbl = UiKit.makeEditText(ctx, palette, "Məs: Bulvar, Ofis...", labelHint)
        box.addView(etLbl)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Koordinatlar (Enlik, Uzunluq)"))
        val coordRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val etLat = UiKit.makeEditText(
            ctx, palette, "40.4093",
            String.format(java.util.Locale.US, "%.6f", initLat),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        )
        val etLon = UiKit.makeEditText(
            ctx, palette, "49.8671",
            String.format(java.util.Locale.US, "%.6f", initLon),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        )
        coordRow.addView(etLat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) })
        coordRow.addView(etLon, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(coordRow)

        fun readCoords(): Triple<Double, Double, String> {
            val nLat = (etLat.text.toString().toDoubleOrNull() ?: initLat).coerceIn(-89.9, 89.9)
            val nLon = (etLon.text.toString().toDoubleOrNull() ?: initLon).coerceIn(-180.0, 180.0)
            val nLbl = etLbl.text.toString().trim().ifBlank { "Seçilmiş nöqtə" }
            return Triple(nLat, nLon, nLbl)
        }

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Joystick ilə Aç", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                val (nLat, nLon, nLbl) = readCoords()
                dlg.dismiss()
                onTeleportWithJoystick(nLat, nLon, nLbl)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Sabit Teleport", AppIcon.SHIELD, palette.accent, UiKit.WHITE, 0) {
                val (nLat, nLon, nLbl) = readCoords()
                dlg.dismiss()
                onTeleportStart(nLat, nLon, nLbl)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.15f)
        )
        box.addView(btnRow)

        if (onSetAsFixedA != null || onGoToAsB != null) {
            val navRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
            }
            if (onSetAsFixedA != null) {
                navRow.addView(
                    UiKit.makeChipButton(ctx, palette, "Sabit A Təyin Et", AppIcon.PLUS, palette.accentSoft, palette.accent, palette.accent) {
                        val (nLat, nLon, nLbl) = readCoords()
                        dlg.dismiss()
                        onSetAsFixedA(nLat, nLon, nLbl)
                    },
                    LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply {
                        if (onGoToAsB != null) marginEnd = UiKit.dp(ctx, 8f)
                    }
                )
            }
            if (onGoToAsB != null) {
                navRow.addView(
                    UiKit.makeChipButton(ctx, palette, "Buraya Get (B)", AppIcon.PLAY, palette.warningSoft, palette.warning, palette.warning) {
                        val (nLat, nLon, nLbl) = readCoords()
                        dlg.dismiss()
                        onGoToAsB(nLat, nLon, nLbl)
                    },
                    LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f)
                )
            }
            box.addView(navRow)
        }
        if (onClearPin != null) {
            box.addView(
                UiKit.makeChipButton(ctx, palette, "Pini Xəritədən Sil", AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger, 11f, 12f, 8.5f, 12.5f) {
                    dlg.dismiss()
                    onClearPin()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(ctx, 8f)
                }
            )
        }
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showNavEndpointActionDialog(
        ctx: Context,
        palette: ThemePalette,
        isEndpointB: Boolean,
        label: String,
        lat: Double,
        lon: Double,
        onRepositionOnMap: () -> Unit,
        onTeleportAsFixedA: () -> Unit,
        onDeletePoint: (() -> Unit)? = null
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            if (isEndpointB) "Hədəf B Nöqtəsi" else "Sabit A Nöqtəsi",
            "${label.ifBlank { "Seçilmiş nöqtə" }} · %.5f, %.5f".format(java.util.Locale.US, lat, lon)
        ))
        lateinit var dlg: Dialog
        fun addBtn(txt: String, ico: AppIcon, bg: Int, fg: Int, stroke: Int, act: () -> Unit) {
            box.addView(
                UiKit.makeChipButton(ctx, palette, txt, ico, bg, fg, stroke, 11f, 12f, 10f, 13.5f) {
                    dlg.dismiss()
                    act()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(ctx, 8f)
                }
            )
        }
        addBtn(
            if (isEndpointB) "B Yerini Xəritədən Dəyiş" else "A Yerini Xəritədən Dəyiş",
            AppIcon.GPS, palette.infoSoft, palette.info, palette.info, onRepositionOnMap
        )
        addBtn(
            "Sabit A kimi Burada Başlat",
            AppIcon.SHIELD, palette.accentSoft, palette.accent, palette.accent, onTeleportAsFixedA
        )
        if (onDeletePoint != null) {
            addBtn(
                if (isEndpointB) "B Nöqtəsini Sil" else "Sil",
                AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger, onDeletePoint
            )
        }
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showSavedPlacesSheet(
        ctx: Context,
        palette: ThemePalette,
        prefs: PrefsStore,
        title: String,
        onPick: (lat: Double, lon: Double, label: String) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(ctx, palette, title, "Son seçilmiş/saxlanmış məkanlardan birini seçin və ya koordinat daxil edin"))

        lateinit var dlg: Dialog
        val coordRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 8f))
        }
        val etCoord = UiKit.makeEditText(ctx, palette, "40.4093, 49.8671")
        coordRow.addView(etCoord, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = UiKit.dp(ctx, 8f)
        })
        coordRow.addView(
            UiKit.makeChipButton(ctx, palette, "Seç", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0, 10f, 12f, 9f, 12.5f) {
                val parsed = BakCodec.parseCoordInput(etCoord.text.toString())
                if (parsed == null) {
                    Toast.makeText(ctx, "Etibarlı koordinat yazın (məs: 40.4093, 49.8671)", Toast.LENGTH_SHORT).show()
                } else {
                    dlg.dismiss()
                    onPick(parsed.latitude, parsed.longitude, "Koordinat: %.5f, %.5f".format(java.util.Locale.US, parsed.latitude, parsed.longitude))
                }
            }
        )
        box.addView(coordRow)

        val favs = prefs.loadFavorites()
        if (favs.isEmpty()) {
            box.addView(TextView(ctx).apply {
                text = "Hələ saxlanmış/son seçilmiş məkan yoxdur"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
                setPadding(0, UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 10f))
            })
        } else {
            val listCol = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
            for (gp in favs.take(12)) {
                val name = gp.name.ifBlank { "%.5f, %.5f".format(java.util.Locale.US, gp.lat, gp.lon) }
                val sub = "%.5f, %.5f".format(java.util.Locale.US, gp.lat, gp.lon)
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 9f))
                    background = UiKit.rippleBox(ctx, palette.cardElevated, palette.ripple, 12f, palette.border, 1f)
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dlg.dismiss()
                        onPick(gp.lat, gp.lon, name)
                    }
                }
                row.addView(TextView(ctx).apply {
                    text = name
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
                    typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                row.addView(TextView(ctx).apply {
                    text = sub
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
                })
                listCol.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(ctx, 6f)
                })
            }
            val sc = ScrollView(ctx).apply { addView(listCol) }
            box.addView(sc, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 250f)))
        }

        box.addView(
            UiKit.makeChipButton(ctx, palette, "Bağla", null, palette.cardElevated, palette.textMuted, palette.border, 11f, 12f, 9f, 13f) {
                dlg.dismiss()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 8f)
            }
        )
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    private fun buildInlinePlaceSearchBlock(
        ctx: Context,
        palette: ThemePalette,
        hint: String,
        parentEditToClearOnSearch: EditText? = null,
        onSelected: (SearchResultItem) -> Unit
    ): Pair<LinearLayout, EditText> {
        val wrap = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val resultsHost = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            setPadding(0, UiKit.dp(ctx, 6f), 0, 0)
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val etQuery = UiKit.makeEditText(ctx, palette, hint)
        val mainH = Handler(Looper.getMainLooper())
        fun runSearch() {
            val imm = ctx.getSystemService(Context.INPUT_METHOD_SERVICE) as? android.view.inputmethod.InputMethodManager
            imm?.hideSoftInputFromWindow(etQuery.windowToken, 0)
            etQuery.clearFocus()
            val q = etQuery.text.toString().trim()
            if (q.isBlank()) {
                resultsHost.visibility = View.GONE
                return
            }
            resultsHost.removeAllViews()
            resultsHost.visibility = View.VISIBLE
            resultsHost.addView(TextView(ctx).apply {
                text = "Axtarılır..."
                setTextColor(palette.info)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
                setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 4f))
            })
            thread {
                val items = NetworkEngines.searchPlaces(q, limit = 5)
                mainH.post {
                    resultsHost.removeAllViews()
                    if (items.isEmpty()) {
                        resultsHost.addView(TextView(ctx).apply {
                            text = "Ünvan tapılmadı"
                            setTextColor(palette.danger)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
                            setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 4f))
                        })
                        return@post
                    }
                    for (sr in items) {
                        val itemRow = LinearLayout(ctx).apply {
                            orientation = LinearLayout.VERTICAL
                            setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 7f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 7f))
                            background = UiKit.rippleBox(ctx, palette.surface, palette.ripple, 10f, palette.border, 1f)
                            isClickable = true
                            isFocusable = true
                            setOnClickListener {
                                resultsHost.visibility = View.GONE
                                parentEditToClearOnSearch?.clearFocus()
                                onSelected(sr)
                            }
                        }
                        itemRow.addView(TextView(ctx).apply {
                            text = sr.shortName
                            setTextColor(palette.text)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
                            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        itemRow.addView(TextView(ctx).apply {
                            text = sr.title
                            setTextColor(palette.textMuted)
                            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.MICRO.sp)
                            maxLines = 1
                            ellipsize = TextUtils.TruncateAt.END
                        })
                        resultsHost.addView(itemRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                            bottomMargin = UiKit.dp(ctx, 5f)
                        })
                    }
                }
            }
        }
        etQuery.imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        etQuery.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) {
                runSearch()
                true
            } else false
        }
        row.addView(etQuery, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = UiKit.dp(ctx, 6f)
        })
        row.addView(UiKit.makeChipButton(ctx, palette, "Axtar", AppIcon.SEARCH, palette.accent, UiKit.WHITE, 0, 10f, 11f, 8.5f, 12f) {
            runSearch()
        })
        wrap.addView(row)
        wrap.addView(resultsHost)
        return wrap to etQuery
    }

    fun showAddPointADialog(
        ctx: Context,
        palette: ThemePalette,
        initLat: Double,
        initLon: Double,
        onSavePointA: (lat: Double, lon: Double, label: String, startNow: Boolean) -> Unit,
        onPickFromMap: (prefillLabel: String, startNow: Boolean) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Sabit A Nöqtəsi Təyin Et",
            "Ünvan axtarın, koordinat daxil edin və ya xəritədən seçin (Fake Location kimi)"
        ))

        lateinit var etName: EditText
        lateinit var etLat: EditText
        lateinit var etLon: EditText

        val (searchBlock, _) = buildInlinePlaceSearchBlock(ctx, palette, "Ünvan axtar (məs: 28 May, Ofis, 40.409, 49.867)") { item ->
            etName.setText(item.shortName)
            etLat.setText(String.format(java.util.Locale.US, "%.6f", item.latitude))
            etLon.setText(String.format(java.util.Locale.US, "%.6f", item.longitude))
        }
        box.addView(searchBlock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
        })

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Məkan adı"))
        etName = UiKit.makeEditText(ctx, palette, "Məs: Ev, İş, Metro", "")
        box.addView(etName)

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Koordinatlar (Enlik, Uzunluq)"))
        val coordRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        etLat = UiKit.makeEditText(
            ctx, palette, "40.409264",
            String.format(java.util.Locale.US, "%.6f", initLat),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        )
        etLon = UiKit.makeEditText(
            ctx, palette, "49.867092",
            String.format(java.util.Locale.US, "%.6f", initLon),
            true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        )
        coordRow.addView(etLat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) })
        coordRow.addView(etLon, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(coordRow)

        val swStartNow = Switch(ctx).apply {
            text = "Təyin edən kimi A nöqtəsində sabit başla"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = false
            setPadding(0, UiKit.dp(ctx, 12f), 0, UiKit.dp(ctx, 8f))
        }
        box.addView(swStartNow)

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Xəritədən Seç", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                val startNow = swStartNow.isChecked
                val prefillLabel = etName.text.toString().trim()
                dlg.dismiss()
                onPickFromMap(prefillLabel, startNow)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Sabit A Saxla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0) {
                val nLat = (etLat.text.toString().toDoubleOrNull() ?: initLat).coerceIn(-89.9, 89.9)
                val nLon = (etLon.text.toString().toDoubleOrNull() ?: initLon).coerceIn(-180.0, 180.0)
                val nLbl = etName.text.toString().trim().ifBlank { "%.5f, %.5f".format(java.util.Locale.US, nLat, nLon) }
                val startNow = swStartNow.isChecked
                dlg.dismiss()
                onSavePointA(nLat, nLon, nLbl, startNow)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.15f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showGoToDestinationBDialog(
        ctx: Context,
        palette: ThemePalette,
        prefs: PrefsStore,
        pointALat: Double,
        pointALon: Double,
        pointALabel: String,
        onStartMoveToB: (bLat: Double, bLon: Double, bLabel: String, profile: TransportProfile) -> Unit,
        onPickBFromMap: (profile: TransportProfile) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Ünvana Get (B Hədəfi)",
            "Cari sabit A nöqtəsindən seçilən B ünvanına hərəkət et və çatanda orada sabit qal"
        ))

        val aPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBox(ctx, palette.accentSoft, 12f, palette.accent, 0.8f)
            setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f))
        }
        aPill.addView(UiKit.makeBadge(ctx, "A", palette.accent, UiKit.WHITE, 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(ctx, 8f)
        })
        aPill.addView(TextView(ctx).apply {
            text = "${pointALabel.ifBlank { "Sabit A" }} · %.5f, %.5f".format(java.util.Locale.US, pointALat, pointALon)
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        box.addView(aPill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
        })

        var chosenB: Triple<Double, Double, String>? = null
        var chosenProfile = TransportProfile.CAR

        val bPreviewCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            background = UiKit.roundBox(ctx, palette.dangerSoft, 12f, palette.danger, 0.8f)
            setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f))
        }
        bPreviewCard.addView(UiKit.makeBadge(ctx, "B", palette.danger, UiKit.WHITE, 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(ctx, 8f)
        })
        val tvBPreview = TextView(ctx).apply {
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        bPreviewCard.addView(tvBPreview)
        bPreviewCard.addView(
            UiKit.makeCircleIconButton(ctx, palette, AppIcon.CLOSE, 30f, palette.surface, palette.danger, palette.danger) {
                chosenB = null
                tvBPreview.text = ""
                bPreviewCard.visibility = View.GONE
            }
        )

        fun applyPickedB(lat: Double, lon: Double, label: String) {
            chosenB = Triple(lat, lon, label)
            val distM = BakCodec.haversineMeters(pointALat, pointALon, lat, lon)
            tvBPreview.text = "$label · ${BakCodec.formatDistance(distM)}"
            bPreviewCard.visibility = View.VISIBLE
        }

        val (searchBlock, etSearch) = buildInlinePlaceSearchBlock(ctx, palette, "Gediləcək B ünvanı və ya koordinat...") { item ->
            applyPickedB(item.latitude, item.longitude, item.shortName)
        }
        box.addView(searchBlock, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        })
        box.addView(bPreviewCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 6f)
        })

        // Recent saved locations quick picks (excluding exact current A)
        val otherFavs = prefs.loadFavorites().filter {
            kotlin.math.abs(it.lat - pointALat) > 0.0001 || kotlin.math.abs(it.lon - pointALon) > 0.0001
        }
        if (otherFavs.isNotEmpty()) {
            box.addView(UiKit.makeFieldLabel(ctx, palette, "Saxlanmış nöqtələrdən tez seç"))
            val fScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val fRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            for (gp in otherFavs.take(8)) {
                val nm = gp.name.ifBlank { "%.4f, %.4f".format(java.util.Locale.US, gp.lat, gp.lon) }
                fRow.addView(
                    UiKit.makeChipButton(ctx, palette, nm, null, palette.cardElevated, palette.text, palette.border, 99f, 10f, 5f, 11.5f) {
                        applyPickedB(gp.lat, gp.lon, nm)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = UiKit.dp(ctx, 6f)
                    }
                )
            }
            fScroll.addView(fRow)
            box.addView(fScroll)
        }

        box.addView(UiKit.makeFieldLabel(ctx, palette, "Hərəkət üsulu"))
        val tScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val tRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val tViews = mutableListOf<Triple<TransportProfile, AppIcon, LinearLayout>>()
        val profiles = listOf(
            TransportProfile.CAR to AppIcon.CAR,
            TransportProfile.FOOT to AppIcon.FOOT,
            TransportProfile.BIKE to AppIcon.BIKE,
            TransportProfile.STRAIGHT to AppIcon.STRAIGHT
        )
        fun refreshProfiles() {
            for ((p, ico, v) in tViews) {
                val sel = p == chosenProfile
                val fg = if (sel) UiKit.WHITE else palette.text
                v.background = UiKit.rippleBox(ctx, if (sel) palette.accent else palette.cardElevated, palette.ripple, 10f, if (sel) 0 else palette.border, 1f)
                (v.getChildAt(0) as? ImageView)?.setImageDrawable(VectorIconDrawable(ico, fg, 2.0f))
                (v.getChildAt(1) as? TextView)?.setTextColor(fg)
            }
        }
        profiles.forEachIndexed { idx, (p, ico) ->
            val btn = UiKit.makeChipButton(ctx, palette, p.labelAz, ico, palette.cardElevated, palette.text, palette.border, 10f, 11f, 6.5f, 12f) {
                chosenProfile = p
                refreshProfiles()
            }
            tViews.add(Triple(p, ico, btn))
            tRow.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                if (idx > 0) marginStart = UiKit.dp(ctx, 6f)
            })
        }
        tScroll.addView(tRow)
        box.addView(tScroll)
        refreshProfiles()

        lateinit var dlg: Dialog
        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        }
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "Xəritədən Seç", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                val p = chosenProfile
                dlg.dismiss()
                onPickBFromMap(p)
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        btnRow.addView(
            UiKit.makeChipButton(ctx, palette, "B-yə Get", AppIcon.PLAY, palette.accent, UiKit.WHITE, 0) {
                val rawCoord = BakCodec.parseCoordInput(etSearch.text.toString())
                val finalB = chosenB ?: rawCoord?.let {
                    Triple(it.latitude, it.longitude, "Koordinat: %.5f, %.5f".format(java.util.Locale.US, it.latitude, it.longitude))
                }
                if (finalB == null) {
                    Toast.makeText(ctx, "Əvvəlcə B ünvanını axtarıb seçin və ya Xəritədən seçin", Toast.LENGTH_SHORT).show()
                } else {
                    dlg.dismiss()
                    onStartMoveToB(finalB.first, finalB.second, finalB.third, chosenProfile)
                }
            },
            LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1.2f)
        )
        box.addView(btnRow)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showCompleteSoundSheet(
        ctx: Context,
        palette: ThemePalette,
        prefs: PrefsStore,
        onPickSystemSound: (onPicked: (uriStr: String, title: String) -> Unit) -> Unit,
        onTestSound: (uriStr: String, volPct: Int, vibrateEnabled: Boolean) -> Unit,
        onOpenChannelSettings: () -> Unit,
        onRequestNotificationPermission: () -> Unit,
        onUpdated: () -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(UiKit.makeModalHeader(
            ctx, palette,
            "Tamamlanma Bildirişi & Səsi",
            "Sonlu marşrut B nöqtəsinə çatanda bildiriş, telefon səsi və vibrasiya"
        ))

        val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        val notificationsBlocked = (nm != null && !nm.areNotificationsEnabled()) ||
            (Build.VERSION.SDK_INT >= 33 && ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)

        if (notificationsBlocked) {
            val warnCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f))
                background = UiKit.roundBox(ctx, palette.dangerSoft, 12f, palette.danger, 1f)
            }
            warnCard.addView(TextView(ctx).apply {
                text = "Bildiriş icazəsi sönülüdür — bildiriş pəncərəsi görünməyə bilər"
                setTextColor(palette.danger)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiKit.dp(ctx, 8f)
                }
            })
            warnCard.addView(UiKit.makeChipButton(
                ctx, palette, "İcazə Ver", AppIcon.SHIELD,
                palette.danger, UiKit.WHITE, 0, 10f, 10f, 6f, 11.5f
            ) {
                onRequestNotificationPermission()
            })
            box.addView(warnCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        }

        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        if (am != null && am.ringerMode != AudioManager.RINGER_MODE_NORMAL) {
            val modeLbl = if (am.ringerMode == AudioManager.RINGER_MODE_SILENT) "Səssiz" else "Vibrasiya"
            val ringerHint = TextView(ctx).apply {
                text = "Telefon hazırda $modeLbl rejimindədir (bildiriş səsi yalnız Normal rejimdə çalar)."
                setTextColor(palette.warning)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f))
                background = UiKit.roundBox(ctx, palette.warningSoft, 10f)
            }
            box.addView(ringerHint, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 8f)
            })
        }

        val detailsBox = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (prefs.isRouteCompleteAlertEnabled()) View.VISIBLE else View.GONE
        }

        val swAlert = Switch(ctx).apply {
            text = "Tamamlanma bildirişini aktiv et"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            isChecked = prefs.isRouteCompleteAlertEnabled()
            setPadding(0, UiKit.dp(ctx, 12f), 0, UiKit.dp(ctx, 8f))
            setOnCheckedChangeListener { _, chk ->
                prefs.setRouteCompleteAlertEnabled(chk)
                detailsBox.visibility = if (chk) View.VISIBLE else View.GONE
                onUpdated()
            }
        }
        box.addView(swAlert)

        // Selected Sound Card
        val soundCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f))
            background = UiKit.roundBox(ctx, palette.cardElevated, 14f, palette.border, 1f)
        }
        val soundHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        soundHdr.addView(TextView(ctx).apply {
            text = "Seçilmiş Sistem Bildiriş Səsi"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val tvTypeBadge = UiKit.makeBadge(ctx, "Standart", palette.accentSoft, palette.accent, 99f)
        soundHdr.addView(tvTypeBadge)
        soundCard.addView(soundHdr)

        val tvSoundTitle = TextView(ctx).apply {
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.LARGE.sp)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
            setPadding(0, UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 10f))
        }
        soundCard.addView(tvSoundTitle)

        fun refreshSoundCard(uriStr: String, savedTitle: String) {
            when (uriStr) {
                "silent" -> {
                    tvSoundTitle.text = "Səssiz (Yalnız bildiriş banneri)"
                    tvTypeBadge.text = "Səssiz"
                    tvTypeBadge.setTextColor(palette.textMuted)
                    tvTypeBadge.background = UiKit.roundBox(ctx, palette.card, 99f)
                }
                "" -> {
                    tvSoundTitle.text = "Standart sistem bildiriş səsi"
                    tvTypeBadge.text = "Standart"
                    tvTypeBadge.setTextColor(palette.accent)
                    tvTypeBadge.background = UiKit.roundBox(ctx, palette.accentSoft, 99f)
                }
                else -> {
                    tvSoundTitle.text = savedTitle.ifBlank { "Seçilmiş Sistem Səsi" }
                    tvTypeBadge.text = "Sistem Səsi"
                    tvTypeBadge.setTextColor(palette.info)
                    tvTypeBadge.background = UiKit.roundBox(ctx, palette.infoSoft, 99f)
                }
            }
        }
        refreshSoundCard(prefs.getRouteCompleteSoundUri(), prefs.getRouteCompleteSoundTitle())

        // Volume row declarations so "Standarta Qaytar" can reset slider too
        val volHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 12f), 0, UiKit.dp(ctx, 2f))
        }
        volHdr.addView(TextView(ctx).apply {
            text = "Bildiriş Səs Səviyyəsi"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val tvVolVal = UiKit.makeBadge(ctx, "${prefs.getRouteCompleteVolumePct()}%", palette.accentSoft, palette.accent, 99f)
        volHdr.addView(tvVolVal)

        val sbVol = UiKit.makeStyledSlider(
            ctx, palette, 10, 100, prefs.getRouteCompleteVolumePct(), palette.accent,
            onChanged = { v ->
                prefs.setRouteCompleteVolumePct(v)
                tvVolVal.text = "$v%"
            },
            onStopTracking = { v ->
                prefs.setRouteCompleteVolumePct(v)
                onUpdated()
            }
        )

        val soundBtns = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        soundBtns.addView(
            UiKit.makeChipButton(
                ctx, palette, "Sistem Səsi Seç", AppIcon.BELL,
                palette.accent, UiKit.WHITE, 0, 11f, 10f, 9f, 12.5f
            ) {
                onPickSystemSound { newUri, newTitle ->
                    refreshSoundCard(newUri, newTitle)
                    onUpdated()
                }
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.35f).apply {
                marginEnd = UiKit.dp(ctx, 8f)
            }
        )
        soundBtns.addView(
            UiKit.makeChipButton(
                ctx, palette, "Standarta Qaytar", null,
                palette.card, palette.textMuted, palette.border, 11f, 10f, 9f, 12f
            ) {
                prefs.setRouteCompleteSoundUri("")
                prefs.setRouteCompleteSoundTitle("")
                prefs.setRouteCompleteVolumePct(100)
                sbVol.progress = 90
                tvVolVal.text = "100%"
                refreshSoundCard("", "")
                onUpdated()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        soundCard.addView(soundBtns)
        detailsBox.addView(soundCard)

        detailsBox.addView(volHdr)
        detailsBox.addView(sbVol)

        val swVibrate = Switch(ctx).apply {
            text = "Tamamlananda Vibrasiya et"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
            isChecked = prefs.isRouteCompleteVibrateEnabled()
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 6f))
            setOnCheckedChangeListener { _, chk ->
                prefs.setRouteCompleteVibrateEnabled(chk)
                onUpdated()
            }
        }
        detailsBox.addView(swVibrate)

        val testRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
        }
        testRow.addView(
            UiKit.makeChipButton(
                ctx, palette, "Səsi Test Et", AppIcon.PLAY,
                palette.infoSoft, palette.info, palette.info, 11f, 10f, 9f, 12.5f
            ) {
                onTestSound(
                    prefs.getRouteCompleteSoundUri(),
                    prefs.getRouteCompleteVolumePct(),
                    prefs.isRouteCompleteVibrateEnabled()
                )
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(ctx, 8f)
            }
        )
        testRow.addView(
            UiKit.makeChipButton(
                ctx, palette, "Android Kanalı", AppIcon.TOOLS,
                palette.cardElevated, palette.text, palette.border, 11f, 10f, 9f, 12f
            ) {
                onOpenChannelSettings()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        detailsBox.addView(testRow)
        box.addView(detailsBox)

        lateinit var dlg: Dialog
        box.addView(
            UiKit.makeChipButton(ctx, palette, "Hazır · Bağla", AppIcon.CHECK, palette.accent, UiKit.WHITE, 0, 12f, 14f, 10f, 13.5f) {
                dlg.dismiss()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 14f)
            }
        )
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.setOnDismissListener { onUpdated() }
        dlg.show()
    }

    /**
     * Interactive sheet displaying and granting background-survival permissions:
     * battery optimization exemption, Always background location, notifications, overlay, and Root whitelist.
     */
    fun showBackgroundProtectionSheet(
        ctx: Context,
        palette: ThemePalette,
        status: SimUiStatus,
        onRequestBatteryExempt: () -> Unit,
        onOpenAppBatterySettings: () -> Unit,
        onRequestBgLocation: () -> Unit,
        onRequestNotif: () -> Unit,
        onRequestOverlay: () -> Unit,
        onGrantAllViaRoot: () -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(
            UiKit.makeModalHeader(
                ctx, palette,
                "Arxa Fon Qorunması & İcazələr",
                "Telefon ekranı sönəndə və ya digər tətbiqlərə keçəndə simulyasiyanın kəsilməməsi üçün bütün icazələri aktiv saxlayın"
            )
        )
        box.addView(UiKit.makeDivider(ctx, palette, 8f))

        lateinit var dlg: Dialog
        fun addPermCard(title: String, desc: String, granted: Boolean, btnText: String, onAct: () -> Unit) {
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundBox(
                    ctx,
                    if (granted) palette.cardElevated else palette.warningSoft,
                    14f,
                    if (granted) palette.border else palette.warning,
                    0.9f
                )
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 10f))
            }
            val col = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiKit.dp(ctx, 8f)
                }
            }
            val hdr = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            hdr.addView(TextView(ctx).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.BODY.sp)
                typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            hdr.addView(
                UiKit.makeBadge(
                    ctx,
                    if (granted) "AKTİV" else "LAZIMDIR",
                    if (granted) palette.accentSoft else palette.dangerSoft,
                    if (granted) palette.accent else palette.danger,
                    99f
                )
            )
            col.addView(hdr)
            col.addView(TextView(ctx).apply {
                text = desc
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
                setPadding(0, UiKit.dp(ctx, 3f), 0, 0)
            })
            row.addView(col)
            if (!granted) {
                row.addView(
                    UiKit.makeChipButton(ctx, palette, btnText, AppIcon.CHECK, palette.accent, UiKit.WHITE, 0, 10f, 10f, 6f, 11.8f) {
                        dlg.dismiss()
                        onAct()
                    }
                )
            }
            box.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 8f)
            })
        }

        addPermCard(
            "Batareya İstisnası (Doze)",
            "Sistem tətbiqi yuxu rejiminə salmasın və arxa fonda bağlamasın",
            status.batteryOptIgnored,
            "İstisna Ver",
            onRequestBatteryExempt
        )
        addPermCard(
            "Həmişə Lokasiya (Arxa Fon)",
            "Ekran qapalı olanda da GPS və Foreground Xidmət icazəsi",
            status.bgLocationGranted,
            "İcazə Ver",
            onRequestBgLocation
        )
        addPermCard(
            "Arxa Fon Bildirişi",
            "Bildiriş panelində daimi xidmət statusu (Android öldürmə qorunması)",
            status.notifGranted,
            "Aktiv Et",
            onRequestNotif
        )
        addPermCard(
            "Üst Pəncərə (Üzən Joystick)",
            "Xəritə / taksi / kuryer tətbiqlərinin üstündə daimi joystick",
            status.overlayGranted,
            "İcazə Ver",
            onRequestOverlay
        )

        val actRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 4f), 0, 0)
        }
        actRow.addView(
            UiKit.makeChipButton(ctx, palette, "Root ilə Hamısını Aç", AppIcon.SHIELD, palette.accent, UiKit.WHITE, 0, 11f, 10f, 9f, 12.2f) {
                dlg.dismiss()
                onGrantAllViaRoot()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        actRow.addView(
            UiKit.makeChipButton(ctx, palette, "Batareya Ayarı", AppIcon.TOOLS, palette.cardElevated, palette.text, palette.border, 11f, 10f, 9f, 12f) {
                dlg.dismiss()
                onOpenAppBatterySettings()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        box.addView(actRow)

        box.addView(
            UiKit.makeChipButton(ctx, palette, "Bağla", null, palette.cardElevated, palette.textMuted, palette.border, 12f, 12f, 9f, 13f) {
                dlg.dismiss()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            }
        )
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }
}
