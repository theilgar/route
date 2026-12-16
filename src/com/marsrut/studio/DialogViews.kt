package com.marsrut.studio

import android.app.Dialog
import android.content.Context
import android.graphics.Typeface
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import kotlin.concurrent.thread

/** Action targets returned by [DialogViews.showRouteToolsDialog]. */
enum class RouteToolAction {
    REVERSE,
    DENSIFY,
    SIMPLIFY,
    JITTER,
    NORMALIZE_WAYPOINTS,
    OPEN_GOOGLE_MAPS,
    OPEN_WAZE,
    RENAME
}

/** Import merge modes for 3-way `.bak`/GPX/GeoJSON loading. */
enum class ImportMode {
    NEW_PROFILE,
    APPEND_CURRENT,
    REPLACE_CURRENT
}

/** Overflow menu actions shown on a Route Card's '...' bottom sheet. */
enum class RouteCardMenuAction {
    TOGGLE_SIM,
    OPEN_MAP,
    SET_ACTIVE,
    OPEN_SHORTCUT,
    UNDO,
    RENAME,
    DUPLICATE,
    DELETE
}

/**
 * Clean native bottom-sheet modals for profiles, imports, merging, tools, vertices, and Gemini AI planner.
 */
object DialogViews {

    private fun makeHeader(ctx: Context, palette: ThemePalette, title: String, subtitle: String? = null): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(TextView(ctx).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            if (!subtitle.isNullOrBlank()) {
                addView(TextView(ctx).apply {
                    text = subtitle
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                    setPadding(0, UiKit.dp(ctx, 3f), 0, 0)
                })
            }
        }
    }

    private fun makeOptionRow(
        ctx: Context,
        palette: ThemePalette,
        icon: AppIcon,
        title: String,
        subtitle: String,
        accentColor: Int = palette.accent,
        onClick: () -> Unit
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.cardElevated, palette.ripple, 13f, palette.border, 1f)
            setPadding(UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f), UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f))
            isClickable = true
            isFocusable = true

            val iconBox = FrameLayout(ctx).apply {
                background = UiKit.roundBox(ctx, (accentColor and 0x00FFFFFF) or 0x22000000, 10f)
                val s = UiKit.dp(ctx, 36f)
                layoutParams = LinearLayout.LayoutParams(s, s).apply { marginEnd = UiKit.dp(ctx, 12f) }
                val iv = ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, accentColor, 2.0f))
                }
                addView(iv, FrameLayout.LayoutParams(UiKit.dp(ctx, 19f), UiKit.dp(ctx, 19f), Gravity.CENTER))
            }
            addView(iconBox)

            val textCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = title
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                })
                if (subtitle.isNotBlank()) {
                    addView(TextView(ctx).apply {
                        text = subtitle
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                }
            }
            addView(textCol)
            setOnClickListener { onClick() }
        }
    }

    fun showDrawChoiceDialog(
        ctx: Context,
        palette: ThemePalette,
        onInteractiveDraw: () -> Unit,
        onEmptyRoute: () -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Yeni Marşrut Yarat", "Xəritədə interaktiv çəkin və ya boş şablon açın"))
        lateinit var dlg: Dialog

        val opt1 = makeOptionRow(
            ctx, palette, AppIcon.ROUTES,
            "Xəritədə Yol Çək",
            "Nöqtələr qoyaraq Avto/Piyada/Velosiped və ya Düz marşrut çəkin",
            palette.accent
        ) { dlg.dismiss(); onInteractiveDraw() }
        val opt2 = makeOptionRow(
            ctx, palette, AppIcon.POINTS,
            "Mövcud Mərkəzdə Başlanğıc Yarat",
            "Xəritənin mərkəzində 2 nöqtəli şablon açın",
            palette.info
        ) { dlg.dismiss(); onEmptyRoute() }

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
        }
        box.addView(opt1, lp)
        box.addView(opt2, lp)
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showImportChoiceDialog(
        ctx: Context,
        palette: ThemePalette,
        bundle: ImportedBundle,
        activeProfileName: String,
        onChoice: (ImportMode) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(
            makeHeader(
                ctx, palette,
                "Fayl İdxalı: ${bundle.fileName}",
                "${bundle.routes.size} marşrut tapıldı. Necə əlavə olunsun?"
            )
        )
        lateinit var dlg: Dialog

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
        }
        box.addView(makeOptionRow(
            ctx, palette, AppIcon.USER,
            "Yeni Profil kimi aç",
            "\"${bundle.fileName.substringBeforeLast('.')}\" adlı yeni profil yaradır",
            palette.accent
        ) { dlg.dismiss(); onChoice(ImportMode.NEW_PROFILE) }, lp)

        box.addView(makeOptionRow(
            ctx, palette, AppIcon.PLUS,
            "Cari profilə əlavə et ($activeProfileName)",
            "Mövcud marşrutları saxlayır, yenilərini üzərinə artırır",
            palette.info
        ) { dlg.dismiss(); onChoice(ImportMode.APPEND_CURRENT) }, lp)

        box.addView(makeOptionRow(
            ctx, palette, AppIcon.OPEN_FILE,
            "Cari profili əvəz et ($activeProfileName)",
            "Bu profildəki köhnə marşrutları fayldakılarla əvəzləyir",
            palette.warning
        ) { dlg.dismiss(); onChoice(ImportMode.REPLACE_CURRENT) }, lp)

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showProfileManagerDialog(
        ctx: Context,
        palette: ThemePalette,
        state: AppState,
        onSelectProfile: (String) -> Unit,
        onCreateProfile: (String) -> Unit,
        onRenameProfile: (String, String) -> Unit,
        onDuplicateProfile: (String) -> Unit,
        onDeleteProfile: (String) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Profillər", "Hər profilin öz .bak faylı və marşrut siyahısı var"))
        lateinit var dlg: Dialog

        for (prof in state.profiles) {
            val isActive = prof.id == state.activeProfileId
            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiKit.roundBox(
                    ctx,
                    if (isActive) palette.accentSoft else palette.cardElevated,
                    14f,
                    if (isActive) palette.accent else palette.border,
                    if (isActive) 1.5f else 1f
                )
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f))
            }

            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                isClickable = true
                setOnClickListener { dlg.dismiss(); onSelectProfile(prof.id) }

                val infoCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(ctx).apply {
                        text = prof.name
                        setTextColor(palette.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    })
                    addView(TextView(ctx).apply {
                        text = "${prof.routes.size} marşrut · ${prof.lastBakName}"
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    })
                }
                addView(infoCol)
                if (isActive) {
                    addView(UiKit.makeBadge(ctx, "Aktiv", palette.accent, 0xFFFFFFFF.toInt()))
                }
            }
            card.addView(topRow)

            val actRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
            }
            val btnSwitch = UiKit.makeChipButton(
                ctx, palette, if (isActive) "Seçilib" else "Keç", AppIcon.CHECK,
                fillColor = if (isActive) palette.accent else palette.surface,
                textColor = if (isActive) 0xFFFFFFFF.toInt() else palette.text,
                padHDp = 10f, padVDp = 6f, textSp = 12f
            ) { dlg.dismiss(); onSelectProfile(prof.id) }

            val btnRen = UiKit.makeChipButton(
                ctx, palette, "Ad", AppIcon.EDIT,
                fillColor = palette.surface, textColor = palette.text,
                padHDp = 9f, padVDp = 6f, textSp = 12f
            ) {
                dlg.dismiss()
                UiKit.showPromptDialog(ctx, palette, "Profil Adını Dəyiş", "Yeni ad", prof.name) { newName ->
                    if (newName.isNotBlank()) onRenameProfile(prof.id, newName)
                }
            }

            val btnDup = UiKit.makeChipButton(
                ctx, palette, "Kopya", AppIcon.COPY,
                fillColor = palette.surface, textColor = palette.text,
                padHDp = 9f, padVDp = 6f, textSp = 12f
            ) { dlg.dismiss(); onDuplicateProfile(prof.id) }

            actRow.addView(btnSwitch, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) })
            actRow.addView(btnRen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) })
            actRow.addView(btnDup, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) })

            if (state.profiles.size > 1) {
                val btnDel = UiKit.makeChipButton(
                    ctx, palette, "Sil", AppIcon.TRASH,
                    fillColor = palette.dangerSoft, textColor = palette.danger, strokeColor = palette.danger,
                    padHDp = 9f, padVDp = 6f, textSp = 12f
                ) {
                    dlg.dismiss()
                    UiKit.showConfirmDialog(ctx, palette, "Profili sil?", "\"${prof.name}\" və içindəki ${prof.routes.size} marşrut silinəcək.", "Sil", true) {
                        onDeleteProfile(prof.id)
                    }
                }
                actRow.addView(btnDel)
            }
            card.addView(actRow)

            box.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        }

        val btnNew = UiKit.makeChipButton(
            ctx, palette, "Yeni Profil Yarat", AppIcon.PLUS,
            fillColor = palette.accent, textColor = 0xFFFFFFFF.toInt(), strokeColor = 0,
            padVDp = 11f
        ) {
            dlg.dismiss()
            UiKit.showPromptDialog(ctx, palette, "Yeni Profil", "Profil adı (məs. Şəhər içi)", "") { name ->
                if (name.isNotBlank()) onCreateProfile(name)
            }
        }
        box.addView(btnNew, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 14f)
        })

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showCrossProfileTransferDialog(
        ctx: Context,
        palette: ThemePalette,
        state: AppState,
        selectedCount: Int,
        onTransfer: (targetProfileId: String?, newProfileName: String?, moveInsteadOfCopy: Boolean) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Marşrutları Profilə Köçür", "$selectedCount marşrut seçilib"))
        lateinit var dlg: Dialog

        var moveMode = false
        val segRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 8f))
        }
        lateinit var btnCopyMode: LinearLayout
        lateinit var btnMoveMode: LinearLayout

        fun refreshSeg() {
            btnCopyMode.background = UiKit.rippleBox(
                ctx, if (!moveMode) palette.accent else palette.cardElevated, palette.ripple, 10f,
                if (!moveMode) 0 else palette.border
            )
            (btnCopyMode.getChildAt(0) as? TextView)?.setTextColor(if (!moveMode) 0xFFFFFFFF.toInt() else palette.text)
            btnMoveMode.background = UiKit.rippleBox(
                ctx, if (moveMode) palette.accent else palette.cardElevated, palette.ripple, 10f,
                if (moveMode) 0 else palette.border
            )
            (btnMoveMode.getChildAt(0) as? TextView)?.setTextColor(if (moveMode) 0xFFFFFFFF.toInt() else palette.text)
        }

        btnCopyMode = UiKit.makeChipButton(ctx, palette, "Kopyala") { moveMode = false; refreshSeg() }
        btnMoveMode = UiKit.makeChipButton(ctx, palette, "Köçür (Buradan sil)") { moveMode = true; refreshSeg() }
        segRow.addView(btnCopyMode, LinearLayout.LayoutParams(0, UiKit.dp(ctx, 40f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) })
        segRow.addView(btnMoveMode, LinearLayout.LayoutParams(0, UiKit.dp(ctx, 40f), 1.3f))
        box.addView(segRow)
        refreshSeg()

        val otherProfiles = state.profiles.filter { it.id != state.activeProfileId }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        }
        for (p in otherProfiles) {
            box.addView(makeOptionRow(ctx, palette, AppIcon.USER, p.name, "${p.routes.size} marşrut", palette.info) {
                dlg.dismiss()
                onTransfer(p.id, null, moveMode)
            }, lp)
        }

        box.addView(makeOptionRow(ctx, palette, AppIcon.PLUS, "Yeni Profilə Göndər...", "Yeni profil yaradıb ora köçürür", palette.accent) {
            dlg.dismiss()
            UiKit.showPromptDialog(ctx, palette, "Yeni Hədəf Profil", "Profil adı", "") { name ->
                if (name.isNotBlank()) onTransfer(null, name, moveMode)
            }
        }, lp)

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showRouteToolsDialog(
        ctx: Context,
        palette: ThemePalette,
        route: RouteModel,
        onAction: (RouteToolAction) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Marşrut Alətləri", "${route.name} · ${route.points.size} nöqtə · ${BakCodec.formatDistance(BakCodec.routeDistanceMeters(route))}"))
        lateinit var dlg: Dialog

        val items = listOf(
            Triple(RouteToolAction.REVERSE, AppIcon.REVERSE, "Əks istiqamətə çevir (B -> A)" to "Başlanğıc və sonu yerini dəyişir"),
            Triple(RouteToolAction.DENSIFY, AppIcon.POINTS, "Nöqtələri sıxlaşdır (~30 m)" to "GPS axıcılığı üçün ara nöqtələr artırır"),
            Triple(RouteToolAction.SIMPLIFY, AppIcon.TOOLS, "Sadələşdir (~20 m)" to "Artıq yaxın nöqtələri təmizləyir"),
            Triple(RouteToolAction.JITTER, AppIcon.BOLT, "Təbii GPS titrəyişi əlavə et" to "Təxmini ±2.5 m təbii sapma əlavə edir"),
            Triple(RouteToolAction.NORMALIZE_WAYPOINTS, AppIcon.CHECK, "Dayancaqları yenidən çıxar" to "Yoldakı dönüş nöqtələrindən dayancaqlar yaradır"),
            Triple(RouteToolAction.RENAME, AppIcon.EDIT, "Marşrut adını dəyiş" to "Siyahıdakı başlığı yeniləyir"),
            Triple(RouteToolAction.OPEN_GOOGLE_MAPS, AppIcon.EXTERNAL, "Google Maps-də aç" to "Xarici naviqasiyada yoxlayın"),
            Triple(RouteToolAction.OPEN_WAZE, AppIcon.EXTERNAL, "Waze-də aç" to "Son nöqtəyə Waze naviqasiyası")
        )

        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        }
        for ((act, ic, pair) in items) {
            box.addView(makeOptionRow(ctx, palette, ic, pair.first, pair.second, palette.accent) {
                dlg.dismiss()
                onAction(act)
            }, lp)
        }

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showMergeRoutesDialog(
        ctx: Context,
        palette: ThemePalette,
        routes: List<RouteModel>,
        onMerge: (selectedRoutes: List<RouteModel>, mergedName: String) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Marşrutları Birləşdir", "Ardıcıl birləşdiriləcək ən az 2 marşrut seçin"))
        lateinit var dlg: Dialog

        val checks = mutableListOf<Pair<CheckBox, RouteModel>>()
        for (r in routes) {
            val cb = CheckBox(ctx).apply {
                text = "${r.name} (${BakCodec.formatDistance(BakCodec.routeDistanceMeters(r))})"
                setTextColor(palette.text)
                buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                setPadding(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f))
            }
            checks.add(cb to r)
            box.addView(cb)
        }

        val etName = UiKit.makeEditText(ctx, palette, "Birləşmiş marşrut adı", "Birləşmiş Marşrut")
        box.addView(etName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
            bottomMargin = UiKit.dp(ctx, 12f)
        })

        val btnMerge = UiKit.makeChipButton(
            ctx, palette, "Seçilmişləri Birləşdir", AppIcon.CHECK,
            fillColor = palette.accent, textColor = 0xFFFFFFFF.toInt(), strokeColor = 0, padVDp = 11f
        ) {
            val picked = checks.filter { it.first.isChecked }.map { it.second }
            if (picked.size < 2) {
                Toast.makeText(ctx, "Ən az 2 marşrut seçin", Toast.LENGTH_SHORT).show()
                return@makeChipButton
            }
            val title = etName.text.toString().trim().ifBlank { "${picked.first().name} +" }
            dlg.dismiss()
            onMerge(picked, title)
        }
        box.addView(btnMerge, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showVertexInspectorDialog(
        ctx: Context,
        palette: ThemePalette,
        index: Int,
        totalCount: Int,
        point: RoutePoint,
        onSave: (lat: Double, lon: Double, stickTime: Int, name: String) -> Unit,
        onDelete: () -> Unit,
        onTruncateAfter: () -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Nöqtə #${index + 1} / $totalCount", "Koordinat, gözləmə müddəti və əməliyyatlar"))
        lateinit var dlg: Dialog

        val etName = UiKit.makeEditText(ctx, palette, "Nöqtə adı (isteğe bağlı)", point.name)
        val etLat = UiKit.makeEditText(ctx, palette, "Enlik (Lat)", point.latitude.toString(), true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
        val etLon = UiKit.makeEditText(ctx, palette, "Uzunluq (Lon)", point.longitude.toString(), true, InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED)
        val etStick = UiKit.makeEditText(ctx, palette, "Dayanma vaxtı (saniyə)", point.stickTime.toString(), true, InputType.TYPE_CLASS_NUMBER)

        val fieldLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        }
        box.addView(etName, fieldLp)
        box.addView(etLat, fieldLp)
        box.addView(etLon, fieldLp)
        box.addView(etStick, fieldLp)

        val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnSave = UiKit.makeChipButton(ctx, palette, "Yadda saxla", AppIcon.CHECK, palette.accent, 0xFFFFFFFF.toInt(), 0) {
            val nLat = etLat.text.toString().trim().toDoubleOrNull() ?: point.latitude
            val nLon = etLon.text.toString().trim().toDoubleOrNull() ?: point.longitude
            val nStick = etStick.text.toString().trim().toIntOrNull()?.coerceAtLeast(0) ?: 0
            val nName = etName.text.toString().trim()
            dlg.dismiss()
            onSave(nLat, nLon, nStick, nName)
        }
        row1.addView(btnSave, LinearLayout.LayoutParams(0, UiKit.dp(ctx, 44f), 1f))
        box.addView(row1, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 12f) })

        val row2 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val btnCut = UiKit.makeChipButton(ctx, palette, "Sonrasını kəs", AppIcon.TOOLS, palette.warningSoft, palette.warning, palette.warning) {
            dlg.dismiss()
            onTruncateAfter()
        }
        val btnDel = UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger) {
            dlg.dismiss()
            onDelete()
        }
        row2.addView(btnCut, LinearLayout.LayoutParams(0, UiKit.dp(ctx, 42f), 1.2f).apply { marginEnd = UiKit.dp(ctx, 8f) })
        row2.addView(btnDel, LinearLayout.LayoutParams(0, UiKit.dp(ctx, 42f), 1f))
        box.addView(row2, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 8f) })

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showGeminiPlannerDialog(
        ctx: Context,
        palette: ThemePalette,
        currentGeminiKey: String,
        preferredModel: String,
        baseLat: Double,
        baseLon: Double,
        onSaveApiKey: (String) -> Unit,
        onRoutesReady: (AiPlanResult, replaceExisting: Boolean) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "AI Marşrut Planlayıcısı", "Gemini AI ilə A->B və çoxlu ssenarili marşrutlar yaradın"))
        lateinit var dlg: Dialog

        var activeKey = BakCodec.sanitizeApiKey(currentGeminiKey)
        val keyContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = if (activeKey.isBlank()) View.VISIBLE else View.GONE
        }
        val etKey = UiKit.makeEditText(ctx, palette, "Gemini API Açarı (AIza...)", activeKey)
        keyContainer.addView(etKey, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 8f) })
        box.addView(keyContainer)

        val btnToggleKey = UiKit.makeChipButton(
            ctx, palette,
            if (activeKey.isBlank()) "Açar bölməsini gizlət" else "Gemini açarını dəyiş (${activeKey.take(6)}...)",
            AppIcon.EDIT,
            fillColor = palette.cardElevated, textColor = palette.textMuted,
            padHDp = 10f, padVDp = 6f, textSp = 12f
        ) {
            keyContainer.visibility = if (keyContainer.visibility == View.VISIBLE) View.GONE else View.VISIBLE
        }
        box.addView(btnToggleKey, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 8f) })

        val etPrompt = UiKit.makeEditText(
            ctx, palette,
            "Məs: 28 Maydan Başlayıb 1-ci marşrutda Gənclikə, 2-ci marşrutda Yasamala gedən marşrutlar çək",
            "",
            singleLine = false
        ).apply {
            minLines = 3
            gravity = Gravity.TOP or Gravity.START
        }
        box.addView(etPrompt, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 10f) })

        var routeCount = 2
        val countRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 10f), 0, 0)
            addView(TextView(ctx).apply {
                text = "Marşrut sayı:"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
        }
        val countBtns = mutableMapOf<Int, LinearLayout>()
        for (n in 1..4) {
            val b = UiKit.makeChipButton(ctx, palette, "$n", null, padHDp = 14f, padVDp = 6f) {
                routeCount = n
                countBtns.forEach { (k, view) ->
                    val sel = k == routeCount
                    view.background = UiKit.rippleBox(ctx, if (sel) palette.accent else palette.cardElevated, palette.ripple, 10f, if (sel) 0 else palette.border)
                    (view.getChildAt(0) as? TextView)?.setTextColor(if (sel) 0xFFFFFFFF.toInt() else palette.text)
                }
            }
            countBtns[n] = b
            countRow.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = UiKit.dp(ctx, 6f) })
        }
        countBtns[routeCount]?.let { v ->
            v.background = UiKit.rippleBox(ctx, palette.accent, palette.ripple, 10f, 0)
            (v.getChildAt(0) as? TextView)?.setTextColor(0xFFFFFFFF.toInt())
        }
        box.addView(countRow)

        val cbReplace = CheckBox(ctx).apply {
            text = "Mövcud marşrutları silib əvəz et"
            setTextColor(palette.text)
            buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        }
        box.addView(cbReplace, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 6f) })

        val tvStatus = TextView(ctx).apply {
            setTextColor(palette.info)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
            setPadding(0, UiKit.dp(ctx, 6f), 0, 0)
        }
        box.addView(tvStatus)

        val btnGen = UiKit.makeChipButton(
            ctx, palette, "AI ilə Marşrutları Yarat", AppIcon.SPARKLES,
            fillColor = palette.purple, textColor = 0xFFFFFFFF.toInt(), strokeColor = 0, padVDp = 12f
        ) {
            val enteredKey = if (keyContainer.visibility == View.VISIBLE) etKey.text.toString() else activeKey
            val cleanKey = BakCodec.sanitizeApiKey(enteredKey)
            if (cleanKey.isBlank()) {
                keyContainer.visibility = View.VISIBLE
                tvStatus.text = "Zəhmət olmasa Gemini API açarını daxil edin."
                tvStatus.setTextColor(palette.danger)
                tvStatus.visibility = View.VISIBLE
                return@makeChipButton
            }
            if (cleanKey != activeKey) {
                activeKey = cleanKey
                onSaveApiKey(cleanKey)
            }
            val promptText = etPrompt.text.toString().trim()
            if (promptText.isBlank()) {
                tvStatus.text = "Zəhmət olmasa marşrut təsvirini yazın."
                tvStatus.setTextColor(palette.danger)
                tvStatus.visibility = View.VISIBLE
                return@makeChipButton
            }

            tvStatus.text = "Gemini sorğu işləyir və yolları xəritəyə bağlayır..."
            tvStatus.setTextColor(palette.info)
            tvStatus.visibility = View.VISIBLE

            val replaceMode = cbReplace.isChecked
            val targetCount = routeCount
            thread {
                try {
                    val result = GeminiClient.planRoutesWithGemini(cleanKey, preferredModel, promptText, targetCount, baseLat, baseLon)
                    (ctx as? android.app.Activity)?.runOnUiThread {
                        if (dlg.isShowing) dlg.dismiss()
                        onRoutesReady(result, replaceMode)
                    }
                } catch (e: Exception) {
                    (ctx as? android.app.Activity)?.runOnUiThread {
                        tvStatus.text = e.message ?: "AI xətası baş verdi"
                        tvStatus.setTextColor(palette.danger)
                        tvStatus.visibility = View.VISIBLE
                    }
                }
            }
        }
        box.addView(btnGen, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 12f) })

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showCreateHubSheet(
        ctx: Context,
        palette: ThemePalette,
        routeCount: Int,
        onInteractiveDraw: () -> Unit,
        onEmptyRoute: () -> Unit,
        onAiPlan: () -> Unit,
        onOpenFile: () -> Unit,
        onMergeRoutes: () -> Unit,
        onDeleteAll: () -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, "Marşrut Əməliyyatları", "Yeni marşrut yaradın və ya fayldan əlavə edin"))
        lateinit var dlg: Dialog
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        }
        box.addView(makeOptionRow(ctx, palette, AppIcon.ROUTES, "Xəritədə Yol Çək", "Nöqtələr qoyaraq avtomatik yol çək", palette.accent) { dlg.dismiss(); onInteractiveDraw() }, lp)
        box.addView(makeOptionRow(ctx, palette, AppIcon.SPARKLES, "AI Marşrut Planlayıcısı", "Gemini AI ilə mətn əsasında marşrutlar yarat", palette.purple) { dlg.dismiss(); onAiPlan() }, lp)
        box.addView(makeOptionRow(ctx, palette, AppIcon.POINTS, "Mərkəzdə Şablon Yarat", "Xəritə mərkəzində 2 nöqtəli marşrut aç", palette.info) { dlg.dismiss(); onEmptyRoute() }, lp)
        box.addView(makeOptionRow(ctx, palette, AppIcon.OPEN_FILE, "Fayl Aç (.bak / GPX / GeoJSON)", "Cihazdan marşrut faylı idxal et", palette.warning) { dlg.dismiss(); onOpenFile() }, lp)
        if (routeCount >= 2) {
            box.addView(makeOptionRow(ctx, palette, AppIcon.BRANCH, "Marşrutları Birləşdir", "2 və ya daha çox marşrutu ardıcıl birləşdir", palette.info) { dlg.dismiss(); onMergeRoutes() }, lp)
        }
        if (routeCount > 0) {
            box.addView(makeOptionRow(ctx, palette, AppIcon.TRASH, "Hamısını Sil ($routeCount)", "Aktiv profildəki bütün marşrutları təmizlə", palette.danger) { dlg.dismiss(); onDeleteAll() }, lp)
        }
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showRouteCardOverflowSheet(
        ctx: Context,
        palette: ThemePalette,
        route: RouteModel,
        isActive: Boolean,
        undoCount: Int,
        isSimPlayingThis: Boolean = false,
        onAction: (RouteCardMenuAction) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        val distStr = BakCodec.formatDistance(BakCodec.routeDistanceMeters(route))
        box.addView(makeHeader(ctx, palette, route.name, "$distStr · ${route.points.size} nöqtə"))
        box.addView(UiKit.makeDivider(ctx, palette, 8f))
        lateinit var dlg: Dialog

        box.addView(UiKit.makeSettingsRow(
            ctx, palette,
            if (isSimPlayingThis) AppIcon.STOP else AppIcon.PLAY,
            if (isSimPlayingThis) "Canlı Konumu Dayandır" else "Konumu Başlat (Root / LSPosed)",
            if (isSimPlayingThis) "Hal-hazırda simulyasiya olunur" else "Real GPS kimi marşrut üzrə başlat",
            if (isSimPlayingThis) "Canlı" else "",
            if (isSimPlayingThis) palette.danger else palette.purple
        ) {
            dlg.dismiss(); onAction(RouteCardMenuAction.TOGGLE_SIM)
        })
        box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.ROUTES, "Xəritədə Aç", "Yolu göstər və redaktə et", "", palette.accent) {
            dlg.dismiss(); onAction(RouteCardMenuAction.OPEN_MAP)
        })
        if (!isActive) {
            box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.CHECK, "Aktiv Marşrut Et", "Əsas aktiv marşrut kimi təyin et", "", palette.accent) {
                dlg.dismiss(); onAction(RouteCardMenuAction.SET_ACTIVE)
            })
        }
        box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.BRANCH, "Qısalt / Alternativ Tap", "Seçilən hissəni qısalt və ya əl ilə dəyiş", "", palette.warning) {
            dlg.dismiss(); onAction(RouteCardMenuAction.OPEN_SHORTCUT)
        })
        if (undoCount > 0) {
            box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.UNDO, "Son Dəyişikliyi Geri Al ($undoCount)", "Əvvəlki vəziyyətə qaytar", "", palette.warning) {
                dlg.dismiss(); onAction(RouteCardMenuAction.UNDO)
            })
        }
        box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.EDIT, "Adını Dəyiş", "", "", palette.info) {
            dlg.dismiss(); onAction(RouteCardMenuAction.RENAME)
        })
        box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.COPY, "Dublikat Yarat", "", "", palette.textMuted) {
            dlg.dismiss(); onAction(RouteCardMenuAction.DUPLICATE)
        })
        box.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.TRASH, "Marşrutu Sil", "", "", palette.danger, false) {
            dlg.dismiss(); onAction(RouteCardMenuAction.DELETE)
        })

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showSingleChoiceSheet(
        ctx: Context,
        palette: ThemePalette,
        title: String,
        subtitle: String = "",
        options: List<Triple<String, String, String>>,
        selectedId: String,
        onSelect: (String) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, title, subtitle.ifBlank { null }))
        box.addView(UiKit.makeDivider(ctx, palette, 8f))
        lateinit var dlg: Dialog
        for ((id, lbl, sub) in options) {
            val sel = id == selectedId
            box.addView(UiKit.makeSettingsRow(
                ctx, palette,
                if (sel) AppIcon.CHECK else AppIcon.ROUTES,
                lbl,
                sub,
                if (sel) "Seçilib" else "",
                if (sel) palette.accent else palette.textMuted,
                false
            ) {
                dlg.dismiss()
                onSelect(id)
            })
        }
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    fun showApiKeyModal(
        ctx: Context,
        palette: ThemePalette,
        title: String,
        subtitle: String,
        initialKey: String,
        withVerifyButton: Boolean,
        onVerify: ((String, (GeminiVerifyResult) -> Unit) -> Unit)? = null,
        onSave: (String) -> Unit
    ) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(makeHeader(ctx, palette, title, subtitle))
        lateinit var dlg: Dialog

        var plain = false
        val et = UiKit.makeEditText(ctx, palette, "AIza...", initialKey).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        box.addView(et, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 12f)
        })

        val tvStatus = TextView(ctx).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            visibility = View.GONE
            setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
        }
        box.addView(tvStatus)

        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(ctx, 12f), 0, 0)
        }
        val lp = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 42f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
        val lpEnd = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 42f), 1.2f)

        row.addView(UiKit.makeChipButton(ctx, palette, "Göstər / Gizlət", null, palette.cardElevated, palette.textMuted, palette.border) {
            plain = !plain
            et.inputType = if (plain) InputType.TYPE_CLASS_TEXT else (InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            et.setSelection(et.text.length)
        }, lp)

        if (withVerifyButton && onVerify != null) {
            row.addView(UiKit.makeChipButton(ctx, palette, "Yoxla", AppIcon.SPARKLES, palette.purple, 0xFFFFFFFF.toInt(), 0) {
                val raw = et.text.toString()
                tvStatus.text = "Açar yoxlanılır..."
                tvStatus.setTextColor(palette.info)
                tvStatus.visibility = View.VISIBLE
                onVerify(raw) { res ->
                    tvStatus.text = res.messageAz
                    tvStatus.setTextColor(if (res.ok) palette.accent else palette.danger)
                    tvStatus.visibility = View.VISIBLE
                }
            }, lp)
        }

        row.addView(UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, 0xFFFFFFFF.toInt(), 0) {
            val clean = BakCodec.sanitizeApiKey(et.text.toString())
            dlg.dismiss()
            onSave(clean)
        }, lpEnd)
        box.addView(row)

        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }
}
