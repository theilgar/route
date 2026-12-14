package com.marsrut.studio

import android.content.Context
import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.*
import kotlin.concurrent.thread

/** Actions emitted from the 2-tab workspace screens back to [MainActivity]. */
interface WorkspaceCallbacks {
    fun onOpenProfileManager()
    fun onOpenMapForRoute(routeId: String)
    fun onCreateNewRouteChoice()
    fun onOpenAiPlanner()
    fun onOpenMergeRoutes()
    fun onSetActiveRoute(routeId: String)
    fun onUndoRouteFromCard(routeId: String)
    fun onRenameRoute(routeId: String)
    fun onDuplicateRoute(routeId: String)
    fun onDeleteRoute(routeId: String)
    fun onDeleteAllRoutes()
    fun onTransferBatch(selectedIds: List<String>)
    fun onDeleteBatch(selectedIds: List<String>)

    fun onOpenBakFile()
    fun onOverwriteBakFile()
    fun onSaveAsBakFile()
    fun onExportGpx()
    fun onExportGeoJson()
    fun onSelectRouteEngine(engine: String)
    fun onGoogleRoutesKeyChanged(key: String)
    fun onGeminiKeyChanged(key: String)
    fun onVerifyGeminiKey(key: String, callback: (GeminiVerifyResult) -> Unit)
    fun onSelectGeminiModel(model: String)
    fun onToggleTheme(themeName: String)
    fun onSelectMapProvider(provider: String)
    fun onSelectMapLayer(layerMode: String)
}

/**
 * Native controller managing the two main workspace screens:
 * 1) Marşrutlar (profile banner, quick create/AI/merge actions, search, batch transfer, route cards)
 * 2) Fayl & Ayarlar (.bak/GPX/GeoJSON file actions, Routing Engines, Gemini AI key, Theme & Basemap)
 */
class WorkspaceScreens(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks
) {
    val rootView = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private val contentHost = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }
    private val routesScroll = ScrollView(ctx).apply { isFillViewport = true }
    private val routesBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val settingsScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val settingsBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val bottomBar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }

    private var currentTab = 0 // 0 = Routes, 1 = Files & Settings
    private var batchMode = false
    private val selectedBatchIds = mutableSetOf<String>()
    private var routeSearchQuery = ""
    private var discoveredGeminiModels: List<String> = emptyList()
    private var lastKeyVerifyMessage: String = ""
    private var lastKeyVerifyOk: Boolean = true
    private var showGeminiKeyPlain = false
    private var showGoogleKeyPlain = false
    private var lastUndoCounts: Map<String, Int> = emptyMap()

    init {
        routesScroll.addView(routesBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        settingsScroll.addView(settingsBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentHost.addView(routesScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(settingsScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        rootView.addView(contentHost)
        rootView.addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 60f)))
    }

    fun switchTab(tabIndex: Int, state: AppState, undoCounts: Map<String, Int>, animate: Boolean = true) {
        if (currentTab == tabIndex && animate) return
        currentTab = tabIndex
        val incoming = if (tabIndex == 0) routesScroll else settingsScroll
        val outgoing = if (tabIndex == 0) settingsScroll else routesScroll

        if (animate) {
            outgoing.visibility = View.GONE
            incoming.alpha = 0f
            incoming.translationY = UiKit.dpF(ctx, 10f)
            incoming.visibility = View.VISIBLE
            incoming.animate().alpha(1f).translationY(0f).setDuration(190).setInterpolator(DecelerateInterpolator()).start()
        } else {
            outgoing.visibility = View.GONE
            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            incoming.translationY = 0f
        }
        render(state, undoCounts)
    }

    fun render(state: AppState, undoCounts: Map<String, Int>) {
        lastUndoCounts = undoCounts
        val palette = ThemePalette.of(state.ui.theme)
        rootView.setBackgroundColor(palette.bg)

        renderRoutesTab(state, palette, undoCounts)
        renderSettingsTab(state, palette)
        renderBottomNav(palette)
    }

    private fun renderBottomNav(palette: ThemePalette) {
        bottomBar.removeAllViews()
        bottomBar.setBackgroundColor(palette.surface)
        bottomBar.elevation = UiKit.dpF(ctx, 8f)
        bottomBar.setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 6f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 6f))

        fun makeTab(idx: Int, label: String, icon: AppIcon): LinearLayout {
            val active = currentTab == idx
            val color = if (active) palette.accent else palette.textMuted
            val bg = if (active) palette.accentSoft else android.graphics.Color.TRANSPARENT
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                background = UiKit.rippleBox(ctx, bg, palette.ripple, 14f, if (active) palette.accent else 0, 1f)
                isClickable = true
                isFocusable = true
                val iv = ImageView(ctx).apply { setImageDrawable(VectorIconDrawable(icon, color, 2.1f)) }
                addView(iv, LinearLayout.LayoutParams(UiKit.dp(ctx, 19f), UiKit.dp(ctx, 19f)).apply { marginEnd = UiKit.dp(ctx, 7f) })
                addView(TextView(ctx).apply {
                    text = label
                    setTextColor(color)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
                })
                setOnClickListener {
                    // Handled via tag update; caller calls render via MainActivity
                    if (currentTab != idx) onInternalTabTap?.invoke(idx)
                }
            }
        }

        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
        val lp2 = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f).apply { marginStart = UiKit.dp(ctx, 6f) }
        bottomBar.addView(makeTab(0, "Marşrutlar", AppIcon.ROUTES), lp)
        bottomBar.addView(makeTab(1, "Fayl & Ayarlar", AppIcon.FOLDER), lp2)
    }

    var onInternalTabTap: ((Int) -> Unit)? = null

    private fun renderRoutesTab(state: AppState, palette: ThemePalette, undoCounts: Map<String, Int>) {
        routesBody.removeAllViews()
        routesBody.setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 24f))

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
        selectedBatchIds.retainAll(prof.routes.map { it.id }.toSet())

        // 1. Header bar: Title + Profile Switcher Pill + Batch Toggle
        val headerRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(ctx).apply {
                text = "Marşrut Studiyası"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            addView(TextView(ctx).apply {
                text = "${prof.routes.size} marşrut · ${prof.lastBakName}"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            })
        }
        headerRow.addView(titleCol)

        val btnProfile = UiKit.makeChipButton(
            ctx, palette, prof.name, AppIcon.USER,
            fillColor = palette.card, textColor = palette.text, strokeColor = palette.accent,
            padHDp = 11f, padVDp = 7f, textSp = 12.5f
        ) { cb.onOpenProfileManager() }
        headerRow.addView(btnProfile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(ctx, 6f)
        })

        val btnBatch = UiKit.makeChipButton(
            ctx, palette, if (batchMode) "Bağla" else "Seç", AppIcon.LIST_CHECK,
            fillColor = if (batchMode) palette.accent else palette.card,
            textColor = if (batchMode) 0xFFFFFFFF.toInt() else palette.textMuted,
            strokeColor = if (batchMode) 0 else palette.border,
            padHDp = 10f, padVDp = 7f, textSp = 12.5f
        ) {
            batchMode = !batchMode
            if (!batchMode) selectedBatchIds.clear()
            render(state, undoCounts)
        }
        headerRow.addView(btnBatch)
        routesBody.addView(headerRow)

        // 2. Primary Action Strip inside Marşrutlar (Draw/Create, AI Planner, File Open, Merge)
        val actionScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val actionStrip = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val chipLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(ctx, 8f)
        }
        actionStrip.addView(
            UiKit.makeChipButton(ctx, palette, "Çək / Yeni", AppIcon.PLUS, palette.accent, 0xFFFFFFFF.toInt(), 0, 12f, 13f, 9f, 13f) {
                cb.onCreateNewRouteChoice()
            },
            chipLp
        )
        actionStrip.addView(
            UiKit.makeChipButton(ctx, palette, "AI Plan", AppIcon.SPARKLES, palette.purpleSoft, palette.purple, palette.purple, 12f, 12f, 9f, 13f) {
                cb.onOpenAiPlanner()
            },
            chipLp
        )
        actionStrip.addView(
            UiKit.makeChipButton(ctx, palette, "Fayl Aç", AppIcon.OPEN_FILE, palette.card, palette.text, palette.border, 12f, 12f, 9f, 13f) {
                cb.onOpenBakFile()
            },
            chipLp
        )
        if (prof.routes.size >= 2) {
            actionStrip.addView(
                UiKit.makeChipButton(ctx, palette, "Birləşdir", AppIcon.BRANCH, palette.card, palette.text, palette.border, 12f, 12f, 9f, 13f) {
                    cb.onOpenMergeRoutes()
                },
                chipLp
            )
        }
        if (prof.routes.isNotEmpty()) {
            actionStrip.addView(
                UiKit.makeChipButton(ctx, palette, "Hamısını Sil", AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger, 12f, 11f, 9f, 12.5f) {
                    cb.onDeleteAllRoutes()
                }
            )
        }
        actionScroll.addView(actionStrip)
        routesBody.addView(actionScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 12f)
        })

        // 3. Batch Selection Action Bar
        if (batchMode) {
            val batchBar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundBox(ctx, palette.infoSoft, 12f, palette.info, 1f)
                setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f))
            }
            batchBar.addView(TextView(ctx).apply {
                text = "${selectedBatchIds.size} seçilib"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            val btnAll = UiKit.makeChipButton(ctx, palette, "Hamısı", null, palette.surface, palette.text, palette.border, 9f, 9f, 5f, 12f) {
                if (selectedBatchIds.size == prof.routes.size) selectedBatchIds.clear()
                else selectedBatchIds.addAll(prof.routes.map { it.id })
                render(state, undoCounts)
            }
            batchBar.addView(btnAll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) })

            if (selectedBatchIds.isNotEmpty()) {
                val btnMove = UiKit.makeChipButton(ctx, palette, "Profilə...", AppIcon.USER, palette.accent, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 12f) {
                    cb.onTransferBatch(selectedBatchIds.toList())
                }
                batchBar.addView(btnMove, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) })

                val btnDelB = UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 12f) {
                    cb.onDeleteBatch(selectedBatchIds.toList())
                }
                batchBar.addView(btnDelB)
            }
            routesBody.addView(batchBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        }

        // 4. Filter bar when profile has >= 5 routes
        if (prof.routes.size >= 5) {
            val etFilter = UiKit.makeEditText(ctx, palette, "Marşrut adına görə süz...", routeSearchQuery).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f))
            }
            etFilter.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString() ?: ""
                    if (v != routeSearchQuery) {
                        routeSearchQuery = v
                        rebuildRouteCardsContainer(state, palette, prof, undoCounts)
                    }
                }
            })
            routesBody.addView(etFilter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        } else {
            routeSearchQuery = ""
        }

        cardsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        routesBody.addView(cardsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 10f)
        })
        rebuildRouteCardsContainer(state, palette, prof, undoCounts)
    }

    private var cardsContainer: LinearLayout? = null

    private fun rebuildRouteCardsContainer(
        state: AppState,
        palette: ThemePalette,
        prof: ProfileWorkspace,
        undoCounts: Map<String, Int>
    ) {
        val host = cardsContainer ?: return
        host.removeAllViews()

        val q = routeSearchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) prof.routes else prof.routes.filter { it.name.lowercase().contains(q) }

        if (filtered.isEmpty()) {
            val emptyBox = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = UiKit.roundBox(ctx, palette.card, 16f, palette.border, 1f)
                setPadding(UiKit.dp(ctx, 20f), UiKit.dp(ctx, 28f), UiKit.dp(ctx, 20f), UiKit.dp(ctx, 28f))
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(AppIcon.ROUTES, palette.accent, 1.8f))
                }, LinearLayout.LayoutParams(UiKit.dp(ctx, 42f), UiKit.dp(ctx, 42f)))
                addView(TextView(ctx).apply {
                    text = if (q.isNotEmpty()) "Axtarışa uyğun marşrut yoxdur" else "Hələ marşrut əlavə edilməyib"
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 4f))
                })
                addView(TextView(ctx).apply {
                    text = "Yuxarıdakı 'Çək / Yeni', 'AI Plan' və ya 'Fayl Aç' düymələrindən başlayın."
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    gravity = Gravity.CENTER
                })
            }
            host.addView(emptyBox)
            return
        }

        for (route in filtered) {
            val isActive = route.id == prof.activeRouteId
            val isSelected = route.id == prof.selectedRouteId
            val undoCount = undoCounts[route.id] ?: 0
            val distM = BakCodec.routeDistanceMeters(route)
            val estDurSec = distM / (prof.settings.workingSpeed / 3.6).coerceAtLeast(3.0)

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                background = UiKit.rippleBox(
                    ctx,
                    if (isSelected) palette.cardElevated else palette.card,
                    palette.ripple,
                    15f,
                    if (isActive) palette.accent else palette.border,
                    if (isActive) 1.6f else 1f
                )
                setPadding(UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f), UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f))
                isClickable = true
                setOnClickListener {
                    if (batchMode) {
                        if (selectedBatchIds.contains(route.id)) selectedBatchIds.remove(route.id)
                        else selectedBatchIds.add(route.id)
                        render(state, undoCounts)
                    } else {
                        cb.onOpenMapForRoute(route.id)
                    }
                }
            }

            // Card Top Row
            val topRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }

            if (batchMode) {
                val chk = CheckBox(ctx).apply {
                    isChecked = selectedBatchIds.contains(route.id)
                    buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                    setOnClickListener {
                        if (isChecked) selectedBatchIds.add(route.id) else selectedBatchIds.remove(route.id)
                        render(state, undoCounts)
                    }
                }
                topRow.addView(chk)
            }

            val metaCol = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(ctx).apply {
                    text = route.name
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(ctx).apply {
                    text = "${BakCodec.formatDistance(distM)} · ~${BakCodec.formatDuration(estDurSec)} · ${route.points.size} nöqtə"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                })
            }
            topRow.addView(metaCol)

            if (isActive) {
                topRow.addView(UiKit.makeBadge(ctx, "Aktiv", palette.accent, 0xFFFFFFFF.toInt()))
            } else {
                val btnAct = UiKit.makeChipButton(
                    ctx, palette, "Aktiv et", null, palette.cardElevated, palette.accent, palette.border, 9f, 9f, 4f, 11.5f
                ) { cb.onSetActiveRoute(route.id) }
                topRow.addView(btnAct)
            }
            card.addView(topRow)

            // Card Action Row (Xəritə, Geri al if undoCount>0, Ad, Kopya, Sil)
            val actScroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
            val actRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 9f), 0, 0)
            }
            val actLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiKit.dp(ctx, 6f)
            }

            actRow.addView(
                UiKit.makeChipButton(ctx, palette, "Xəritə", AppIcon.ROUTES, palette.accentSoft, palette.accent, palette.accent, 9f, 10f, 5f, 12f) {
                    cb.onOpenMapForRoute(route.id)
                },
                actLp
            )
            if (undoCount > 0) {
                actRow.addView(
                    UiKit.makeChipButton(ctx, palette, "Geri al ($undoCount)", AppIcon.UNDO, palette.warningSoft, palette.warning, palette.warning, 9f, 10f, 5f, 12f) {
                        cb.onUndoRouteFromCard(route.id)
                    },
                    actLp
                )
            }
            actRow.addView(
                UiKit.makeChipButton(ctx, palette, "Ad", AppIcon.EDIT, palette.surface, palette.text, palette.border, 9f, 9f, 5f, 12f) {
                    cb.onRenameRoute(route.id)
                },
                actLp
            )
            actRow.addView(
                UiKit.makeChipButton(ctx, palette, "Kopya", AppIcon.COPY, palette.surface, palette.text, palette.border, 9f, 9f, 5f, 12f) {
                    cb.onDuplicateRoute(route.id)
                },
                actLp
            )
            actRow.addView(
                UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger, 9f, 9f, 5f, 12f) {
                    cb.onDeleteRoute(route.id)
                }
            )
            actScroll.addView(actRow)
            card.addView(actScroll)

            host.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 9f)
            })
        }
    }

    // ---------------------------------------------------------------------
    // Tab 2: Fayl & Ayarlar
    // ---------------------------------------------------------------------

    private fun renderSettingsTab(state: AppState, palette: ThemePalette) {
        settingsBody.removeAllViews()
        settingsBody.setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 28f))

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()

        settingsBody.addView(TextView(ctx).apply {
            text = "Fayl və Ayarlar"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, 0, 0, UiKit.dp(ctx, 12f))
        })

        // Section 1: Fayl Əməliyyatları (.bak, GPX, GeoJSON)
        settingsBody.addView(makeSectionCard(palette, "Fayl Əməliyyatları (${prof.name})") { card ->
            card.addView(TextView(ctx).apply {
                text = "Aktiv fayl: ${prof.lastBakName} (${prof.routes.size} marşrut)"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, 0, 0, UiKit.dp(ctx, 10f))
            })

            val row1 = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val lp = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 42f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
            val lpEnd = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 42f), 1f)
            row1.addView(UiKit.makeChipButton(ctx, palette, "Fayl Aç", AppIcon.OPEN_FILE, palette.cardElevated, palette.text, palette.border) { cb.onOpenBakFile() }, lp)
            row1.addView(UiKit.makeChipButton(ctx, palette, "Fərqli Saxla", AppIcon.SAVE, palette.accent, 0xFFFFFFFF.toInt(), 0) { cb.onSaveAsBakFile() }, lpEnd)
            card.addView(row1)

            if (prof.lastBakUri.isNotBlank()) {
                val btnOver = UiKit.makeChipButton(ctx, palette, "Mövcud faylın üstünə yaz (.bak)", AppIcon.CHECK, palette.accentSoft, palette.accent, palette.accent, 11f, 12f, 9f, 13f) {
                    cb.onOverwriteBakFile()
                }
                card.addView(btnOver, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(ctx, 8f) })
            }

            val row2 = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
            }
            row2.addView(UiKit.makeChipButton(ctx, palette, "GPX İxrac", AppIcon.SAVE, palette.surface, palette.text, palette.border) { cb.onExportGpx() }, lp)
            row2.addView(UiKit.makeChipButton(ctx, palette, "GeoJSON İxrac", AppIcon.SAVE, palette.surface, palette.text, palette.border) { cb.onExportGeoJson() }, lpEnd)
            card.addView(row2)
        })

        // Section 2: Görünüş və Xəritə Qatları
        settingsBody.addView(makeSectionCard(palette, "Görünüş və Xəritə") { card ->
            card.addView(makeSubLabel(palette, "Mövzu"))
            val themeRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            val lp = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 40f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
            val lp2 = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 40f), 1f)
            val isDark = state.ui.theme == "dark"
            themeRow.addView(UiKit.makeChipButton(
                ctx, palette, "Qaranlıq", AppIcon.MOON,
                if (isDark) palette.accent else palette.cardElevated, if (isDark) 0xFFFFFFFF.toInt() else palette.text, if (isDark) 0 else palette.border
            ) { cb.onToggleTheme("dark") }, lp)
            themeRow.addView(UiKit.makeChipButton(
                ctx, palette, "Açıq", AppIcon.SUN,
                if (!isDark) palette.accent else palette.cardElevated, if (!isDark) 0xFFFFFFFF.toInt() else palette.text, if (!isDark) 0 else palette.border
            ) { cb.onToggleTheme("light") }, lp2)
            card.addView(themeRow)

            card.addView(makeSubLabel(palette, "Xəritə Təchizatçısı"))
            card.addView(makeOptionChipRow(palette, listOf(
                "google" to "Google Maps",
                "carto" to "CARTO HD",
                "osm" to "OSM"
            ), state.ui.provider) { cb.onSelectMapProvider(it) })

            card.addView(makeSubLabel(palette, "Xəritə Qatı"))
            card.addView(makeOptionChipRow(palette, listOf(
                "street" to "Küçə",
                "sat" to "Peyk",
                "dark" to "Qaranlıq"
            ), state.ui.layer) { cb.onSelectMapLayer(it) })
        })

        // Section 3: Marşrut Mühərriki & Google Routes
        settingsBody.addView(makeSectionCard(palette, "Marşrut Mühərriki & Google Routes") { card ->
            card.addView(makeSubLabel(palette, "Üstünlük verilən mühərrik"))
            card.addView(makeOptionChipRow(palette, listOf(
                "auto" to "Auto",
                "osrm" to "OSRM",
                "valhalla" to "Valhalla",
                "google" to "Google"
            ), state.ui.routeEngine) { cb.onSelectRouteEngine(it) })

            card.addView(makeSubLabel(palette, "Google Routes API Açarı (ixtiyari)"))
            val gRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val etGoogle = UiKit.makeEditText(ctx, palette, "AIza...", state.ui.googleRoutesKey).apply {
                if (!showGoogleKeyPlain) {
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
            }
            gRow.addView(etGoogle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) })
            gRow.addView(UiKit.makeChipButton(ctx, palette, if (showGoogleKeyPlain) "Gizlət" else "Göstər", null, palette.cardElevated, palette.textMuted, palette.border, 10f, 10f, 10f, 12f) {
                showGoogleKeyPlain = !showGoogleKeyPlain
                render(state, lastUndoCounts)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) })
            gRow.addView(UiKit.makeChipButton(ctx, palette, "Saxla", AppIcon.CHECK, palette.accent, 0xFFFFFFFF.toInt(), 0, 10f, 10f, 10f, 12f) {
                cb.onGoogleRoutesKeyChanged(etGoogle.text.toString())
            })
            card.addView(gRow)
        })

        // Section 4: Gemini AI Planlayıcı Ayarları
        settingsBody.addView(makeSectionCard(palette, "Gemini AI Açarı & Modeli") { card ->
            val keyRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val etGem = UiKit.makeEditText(ctx, palette, "AIza... Gemini API Key", state.ui.geminiKey).apply {
                if (!showGeminiKeyPlain) {
                    inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
                }
            }
            keyRow.addView(etGem, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) })
            keyRow.addView(UiKit.makeChipButton(ctx, palette, if (showGeminiKeyPlain) "Gizlət" else "Göstər", null, palette.cardElevated, palette.textMuted, palette.border, 10f, 10f, 10f, 12f) {
                showGeminiKeyPlain = !showGeminiKeyPlain
                render(state, lastUndoCounts)
            })
            card.addView(keyRow)

            val btnRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
            }
            val tvVerify = TextView(ctx).apply {
                text = lastKeyVerifyMessage
                setTextColor(if (lastKeyVerifyOk) palette.accent else palette.danger)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                visibility = if (lastKeyVerifyMessage.isBlank()) View.GONE else View.VISIBLE
                setPadding(0, UiKit.dp(ctx, 6f), 0, 0)
            }
            val lp = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 40f), 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
            val lpEnd = LinearLayout.LayoutParams(0, UiKit.dp(ctx, 40f), 1.2f)
            btnRow.addView(UiKit.makeChipButton(ctx, palette, "Açarı Saxla", AppIcon.CHECK, palette.cardElevated, palette.text, palette.border) {
                cb.onGeminiKeyChanged(etGem.text.toString())
            }, lp)
            btnRow.addView(UiKit.makeChipButton(ctx, palette, "Açarı Yoxla", AppIcon.SPARKLES, palette.purple, 0xFFFFFFFF.toInt(), 0) {
                val raw = etGem.text.toString()
                cb.onGeminiKeyChanged(raw)
                tvVerify.text = "Yoxlanılır..."
                tvVerify.setTextColor(palette.info)
                tvVerify.visibility = View.VISIBLE
                cb.onVerifyGeminiKey(raw) { res ->
                    lastKeyVerifyOk = res.ok
                    lastKeyVerifyMessage = res.messageAz
                    if (res.models.isNotEmpty()) discoveredGeminiModels = res.models
                    render(state, lastUndoCounts)
                }
            }, lpEnd)
            card.addView(btnRow)
            card.addView(tvVerify)

            card.addView(makeSubLabel(palette, "Gemini Modeli"))
            val modelChoices = mutableListOf("auto" to "Avtomatik (Ən yaxşısı)")
            for (m in discoveredGeminiModels.take(4)) modelChoices.add(m to m)
            if (state.ui.geminiModel != "auto" && modelChoices.none { it.first == state.ui.geminiModel }) {
                modelChoices.add(state.ui.geminiModel to state.ui.geminiModel)
            }
            card.addView(makeOptionChipRow(palette, modelChoices, state.ui.geminiModel) { cb.onSelectGeminiModel(it) })
        })

        // Version Footer
        settingsBody.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası v2.0.0 · 100% Pure Kotlin Native"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, UiKit.dp(ctx, 10f), 0, 0)
        })
    }

    private fun makeSectionCard(palette: ThemePalette, title: String, fill: (LinearLayout) -> Unit): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.card, 16f, palette.border, 1f)
            setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f))
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 12f)
            }
            addView(TextView(ctx).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(0, 0, 0, UiKit.dp(ctx, 8f))
            })
            fill(this)
        }
    }

    private fun makeSubLabel(palette: ThemePalette, label: String): TextView {
        return TextView(ctx).apply {
            text = label
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 6f))
        }
    }

    private fun makeOptionChipRow(
        palette: ThemePalette,
        options: List<Pair<String, String>>,
        selectedId: String,
        onSelect: (String) -> Unit
    ): HorizontalScrollView {
        val scroll = HorizontalScrollView(ctx).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(ctx, 7f)
        }
        for ((id, label) in options) {
            val sel = id == selectedId
            row.addView(
                UiKit.makeChipButton(
                    ctx, palette, label, null,
                    if (sel) palette.accent else palette.cardElevated,
                    if (sel) 0xFFFFFFFF.toInt() else palette.text,
                    if (sel) 0 else palette.border,
                    10f, 12f, 7f, 12.5f
                ) { onSelect(id) },
                lp
            )
        }
        scroll.addView(row)
        return scroll
    }
}
