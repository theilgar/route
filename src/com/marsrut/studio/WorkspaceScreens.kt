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

/** Actions emitted from the modern 2-tab workspace screens back to [MainActivity]. */
interface WorkspaceCallbacks {
    fun onOpenProfileManager()
    fun onOpenMapForRoute(routeId: String)
    fun onOpenMapForShortcut(routeId: String)
    fun onStartInteractiveNewRoute()
    fun onCreateTemplateRoute()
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
 * Sleek Material 3 workspace controller:
 * - Tab 0 (`Marşrutlar`): minimal top header, crisp title+stat cards with '...' overflow sheet, floating '+' FAB.
 * - Tab 1 (`Fayl & Ayarlar`): segmented `Fayl | Ayarlar` switcher with clean list rows & bottom-sheet modals.
 */
class WorkspaceScreens(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks
) {
    val rootView = FrameLayout(ctx).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private val mainCol = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private val contentHost = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }
    private val routesScroll = ScrollView(ctx).apply { isFillViewport = true }
    private val routesBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val settingsScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val settingsBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val bottomBar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private lateinit var fabCreate: FrameLayout

    private var currentTab = 0 // 0 = Marşrutlar, 1 = Fayl & Ayarlar
    private var settingsSegment = 0 // 0 = Fayl, 1 = Ayarlar
    private var batchMode = false
    private val selectedBatchIds = mutableSetOf<String>()
    private var routeSearchQuery = ""
    private var discoveredGeminiModels: List<String> = emptyList()
    private var lastUndoCounts: Map<String, Int> = emptyMap()
    private var topInsetPx = 0
    private var bottomInsetPx = 0

    var onInternalTabTap: ((Int) -> Unit)? = null

    init {
        routesScroll.addView(routesBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        settingsScroll.addView(settingsBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentHost.addView(routesScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(settingsScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        mainCol.addView(contentHost)
        mainCol.addView(bottomBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rootView.addView(mainCol)

        fabCreate = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
            elevation = UiKit.dpF(ctx, 8f)
        }
        val fabSz = UiKit.dp(ctx, 56f)
        rootView.addView(fabCreate, FrameLayout.LayoutParams(fabSz, fabSz, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = UiKit.dp(ctx, 18f)
            bottomMargin = UiKit.dp(ctx, 80f)
        })
    }

    fun applySystemInsets(topPx: Int, bottomPx: Int) {
        if (topInsetPx != topPx || bottomInsetPx != bottomPx) {
            topInsetPx = topPx
            bottomInsetPx = bottomPx
            val lp = fabCreate.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin = UiKit.dp(ctx, 80f) + bottomPx
            fabCreate.layoutParams = lp
        }
    }

    fun switchTab(tabIndex: Int, state: AppState, undoCounts: Map<String, Int>, animate: Boolean = true) {
        if (currentTab == tabIndex && animate) return
        currentTab = tabIndex
        val incoming = if (tabIndex == 0) routesScroll else settingsScroll
        val outgoing = if (tabIndex == 0) settingsScroll else routesScroll

        if (animate) {
            outgoing.visibility = View.GONE
            incoming.alpha = 0f
            incoming.translationY = UiKit.dpF(ctx, 8f)
            incoming.visibility = View.VISIBLE
            incoming.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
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
        renderFab(state, palette)
    }

    private fun renderFab(state: AppState, palette: ThemePalette) {
        if (currentTab != 0) {
            fabCreate.visibility = View.GONE
            return
        }
        fabCreate.visibility = View.VISIBLE
        fabCreate.removeAllViews()
        fabCreate.background = UiKit.rippleBox(ctx, palette.accent, palette.ripple, 18f, 0, 0f)
        fabCreate.addView(ImageView(ctx).apply {
            setImageDrawable(VectorIconDrawable(AppIcon.PLUS, 0xFFFFFFFF.toInt(), 2.4f))
        }, FrameLayout.LayoutParams(UiKit.dp(ctx, 26f), UiKit.dp(ctx, 26f), Gravity.CENTER))
        fabCreate.setOnClickListener {
            val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
            DialogViews.showCreateHubSheet(
                ctx, palette, prof.routes.size,
                onInteractiveDraw = { cb.onStartInteractiveNewRoute() },
                onEmptyRoute = { cb.onCreateTemplateRoute() },
                onAiPlan = { cb.onOpenAiPlanner() },
                onOpenFile = { cb.onOpenBakFile() },
                onMergeRoutes = { cb.onOpenMergeRoutes() },
                onDeleteAll = { cb.onDeleteAllRoutes() }
            )
        }
    }

    private fun renderBottomNav(palette: ThemePalette) {
        bottomBar.removeAllViews()
        bottomBar.setBackgroundColor(palette.surface)
        bottomBar.elevation = UiKit.dpF(ctx, 10f)
        bottomBar.setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 6f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f) + bottomInsetPx)

        fun makeNavItem(idx: Int, label: String, icon: AppIcon): LinearLayout {
            val active = currentTab == idx
            val tint = if (active) palette.accent else palette.textMuted
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                isClickable = true
                isFocusable = true
                setPadding(0, UiKit.dp(ctx, 2f), 0, UiKit.dp(ctx, 2f))

                val pill = FrameLayout(ctx).apply {
                    background = if (active) UiKit.roundBox(ctx, palette.accentSoft, 99f) else null
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, tint, 2.1f))
                    }, FrameLayout.LayoutParams(UiKit.dp(ctx, 20f), UiKit.dp(ctx, 20f), Gravity.CENTER))
                }
                addView(pill, LinearLayout.LayoutParams(UiKit.dp(ctx, 56f), UiKit.dp(ctx, 28f)))
                addView(TextView(ctx).apply {
                    text = label
                    setTextColor(tint)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                    typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
                    setPadding(0, UiKit.dp(ctx, 2f), 0, 0)
                })
                setOnClickListener {
                    if (currentTab != idx) onInternalTabTap?.invoke(idx)
                }
            }
        }

        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        bottomBar.addView(makeNavItem(0, "Marşrutlar", AppIcon.ROUTES), lp)
        bottomBar.addView(makeNavItem(1, "Fayl & Ayarlar", AppIcon.FOLDER), lp)
    }

    // ---------------------------------------------------------------------
    // Tab 1: Ultra-Clean Marşrutlar List + '...' Menu + Floating '+' FAB
    // ---------------------------------------------------------------------

    private fun renderRoutesTab(state: AppState, palette: ThemePalette, undoCounts: Map<String, Int>) {
        routesBody.removeAllViews()
        routesBody.setPadding(
            UiKit.dp(ctx, 16f),
            topInsetPx + UiKit.dp(ctx, 12f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 96f)
        )

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
        selectedBatchIds.retainAll(prof.routes.map { it.id }.toSet())

        // 1. Sleek single-row header: Profile Pill on Left, Compact AI + Batch toggles on Right
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        val profPill = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.card, palette.ripple, 99f, palette.border, 0.8f)
            setPadding(UiKit.dp(ctx, 11f), UiKit.dp(ctx, 7f), UiKit.dp(ctx, 11f), UiKit.dp(ctx, 7f))
            isClickable = true
            isFocusable = true
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.USER, palette.accent, 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 16f), UiKit.dp(ctx, 16f)).apply { marginEnd = UiKit.dp(ctx, 7f) })
            addView(TextView(ctx).apply {
                text = prof.name
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiKit.dp(ctx, 4f)
                }
            })
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_DOWN, palette.textMuted, 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f)))
            setOnClickListener { cb.onOpenProfileManager() }
        }
        val profWrap = FrameLayout(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
            addView(profPill, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        topRow.addView(profWrap)

        topRow.addView(
            UiKit.makeChipButton(ctx, palette, "AI", AppIcon.SPARKLES, palette.purpleSoft, palette.purple, 0, 99f, 11f, 7f, 12.5f) {
                cb.onOpenAiPlanner()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
        )

        topRow.addView(
            UiKit.makeCircleIconButton(
                ctx, palette, if (batchMode) AppIcon.CLOSE else AppIcon.LIST_CHECK, 38f,
                if (batchMode) palette.accent else palette.card,
                if (batchMode) 0xFFFFFFFF.toInt() else palette.textMuted,
                if (batchMode) 0 else palette.border
            ) {
                batchMode = !batchMode
                if (!batchMode) selectedBatchIds.clear()
                render(state, lastUndoCounts)
            }
        )
        routesBody.addView(topRow)

        // Subtle stats subtitle line
        routesBody.addView(TextView(ctx).apply {
            text = "${prof.routes.size} marşrut · ${prof.lastBakName}"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 8f), 0, UiKit.dp(ctx, 2f))
        })

        // 2. Batch Bar (shown only when batchMode enabled)
        if (batchMode) {
            val batchBar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundBox(ctx, palette.infoSoft, 14f, palette.info, 0.8f)
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f))
            }
            batchBar.addView(TextView(ctx).apply {
                text = "${selectedBatchIds.size} seçilib"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            batchBar.addView(
                UiKit.makeChipButton(ctx, palette, "Hamısı", null, palette.surface, palette.text, 0, 9f, 9f, 5f, 12f) {
                    if (selectedBatchIds.size == prof.routes.size) selectedBatchIds.clear()
                    else selectedBatchIds.addAll(prof.routes.map { it.id })
                    render(state, lastUndoCounts)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
            )
            if (selectedBatchIds.isNotEmpty()) {
                batchBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Köçür", AppIcon.USER, palette.accent, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 12f) {
                        cb.onTransferBatch(selectedBatchIds.toList())
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
                )
                batchBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 12f) {
                        cb.onDeleteBatch(selectedBatchIds.toList())
                    }
                )
            }
            routesBody.addView(batchBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 8f)
            })
        }

        // 3. Inline Search Filter when >= 5 routes
        if (prof.routes.size >= 5) {
            val etFilter = UiKit.makeEditText(ctx, palette, "Marşrut axtar...", routeSearchQuery).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                background = UiKit.roundBox(ctx, palette.card, 14f, palette.border, 0.8f)
                setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 9f))
            }
            etFilter.addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString() ?: ""
                    if (v != routeSearchQuery) {
                        routeSearchQuery = v
                        rebuildRouteCardsContainer(state, palette, prof, lastUndoCounts)
                    }
                }
            })
            routesBody.addView(etFilter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 8f)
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
                background = UiKit.roundBox(ctx, palette.card, 18f, palette.border, 0.8f)
                setPadding(UiKit.dp(ctx, 22f), UiKit.dp(ctx, 32f), UiKit.dp(ctx, 22f), UiKit.dp(ctx, 32f))
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(AppIcon.ROUTES, palette.accent, 1.9f))
                }, LinearLayout.LayoutParams(UiKit.dp(ctx, 44f), UiKit.dp(ctx, 44f)))
                addView(TextView(ctx).apply {
                    text = if (q.isNotEmpty()) "Axtarışa uyğun marşrut tapılmadı" else "Marşrut siyahısı boşdur"
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    setPadding(0, UiKit.dp(ctx, 10f), 0, UiKit.dp(ctx, 4f))
                })
                addView(TextView(ctx).apply {
                    text = "Aşağı sağdakı '+' düyməsi ilə yeni yol çəkin, AI ilə yaradın və ya .bak faylı açın."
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
            val undoCount = undoCounts[route.id] ?: 0
            val distM = BakCodec.routeDistanceMeters(route)
            val estDurSec = distM / (prof.settings.workingSpeed / 3.6).coerceAtLeast(3.0)

            val card = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.rippleBox(
                    ctx,
                    palette.card,
                    palette.ripple,
                    16f,
                    if (isActive) palette.accent else palette.border,
                    if (isActive) 1.3f else 0.7f
                )
                setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f))
                isClickable = true
                setOnClickListener {
                    if (batchMode) {
                        if (selectedBatchIds.contains(route.id)) selectedBatchIds.remove(route.id)
                        else selectedBatchIds.add(route.id)
                        render(state, lastUndoCounts)
                    } else {
                        cb.onOpenMapForRoute(route.id)
                    }
                }
            }

            if (batchMode) {
                card.addView(CheckBox(ctx).apply {
                    isChecked = selectedBatchIds.contains(route.id)
                    buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                    setOnClickListener {
                        if (isChecked) selectedBatchIds.add(route.id) else selectedBatchIds.remove(route.id)
                        render(state, lastUndoCounts)
                    }
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiKit.dp(ctx, 6f)
                })
            } else {
                // Clean status dot / active route badge icon
                val indicator = FrameLayout(ctx).apply {
                    background = UiKit.roundBox(ctx, if (isActive) palette.accentSoft else palette.cardElevated, 12f)
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(AppIcon.ROUTES, if (isActive) palette.accent else palette.textMuted, 2.0f))
                    }, FrameLayout.LayoutParams(UiKit.dp(ctx, 18f), UiKit.dp(ctx, 18f), Gravity.CENTER))
                }
                card.addView(indicator, LinearLayout.LayoutParams(UiKit.dp(ctx, 40f), UiKit.dp(ctx, 40f)).apply {
                    marginEnd = UiKit.dp(ctx, 12f)
                })
            }

            // Title + Compact Meta Line
            val col = LinearLayout(ctx).apply {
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
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            card.addView(col)

            if (isActive) {
                card.addView(
                    UiKit.makeBadge(ctx, "Aktiv", palette.accentSoft, palette.accent, 99f),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    }
                )
            } else if (undoCount > 0) {
                card.addView(
                    UiKit.makeBadge(ctx, "Geri ($undoCount)", palette.warningSoft, palette.warning, 99f),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    }
                )
            }

            if (!batchMode) {
                card.addView(
                    UiKit.makeCircleIconButton(ctx, palette, AppIcon.MORE, 36f, android.graphics.Color.TRANSPARENT, palette.textMuted, 0) {
                        DialogViews.showRouteCardOverflowSheet(ctx, palette, route, isActive, undoCount) { action ->
                            when (action) {
                                RouteCardMenuAction.OPEN_MAP -> cb.onOpenMapForRoute(route.id)
                                RouteCardMenuAction.SET_ACTIVE -> cb.onSetActiveRoute(route.id)
                                RouteCardMenuAction.OPEN_SHORTCUT -> cb.onOpenMapForShortcut(route.id)
                                RouteCardMenuAction.UNDO -> cb.onUndoRouteFromCard(route.id)
                                RouteCardMenuAction.RENAME -> cb.onRenameRoute(route.id)
                                RouteCardMenuAction.DUPLICATE -> cb.onDuplicateRoute(route.id)
                                RouteCardMenuAction.DELETE -> cb.onDeleteRoute(route.id)
                            }
                        }
                    },
                    LinearLayout.LayoutParams(UiKit.dp(ctx, 36f), UiKit.dp(ctx, 36f)).apply { marginStart = UiKit.dp(ctx, 4f) }
                )
            }

            host.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 8f)
            })
        }
    }

    // ---------------------------------------------------------------------
    // Tab 2: Clean Segmented "Fayl | Ayarlar" with Modern Settings Rows
    // ---------------------------------------------------------------------

    private fun renderSettingsTab(state: AppState, palette: ThemePalette) {
        settingsBody.removeAllViews()
        settingsBody.setPadding(
            UiKit.dp(ctx, 16f),
            topInsetPx + UiKit.dp(ctx, 12f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 32f)
        )

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()

        settingsBody.addView(TextView(ctx).apply {
            text = "Fayl və Ayarlar"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })

        // Segmented Pill Switcher: [ Fayl | Ayarlar ]
        val segContainer = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            background = UiKit.roundBox(ctx, palette.card, 14f, palette.border, 0.8f)
            setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f))
        }
        fun makeSeg(idx: Int, title: String, ic: AppIcon): LinearLayout {
            val sel = settingsSegment == idx
            return UiKit.makeChipButton(
                ctx, palette, title, ic,
                if (sel) palette.accent else android.graphics.Color.TRANSPARENT,
                if (sel) 0xFFFFFFFF.toInt() else palette.textMuted,
                0, 11f, 10f, 8f, 13.5f
            ) {
                settingsSegment = idx
                render(state, lastUndoCounts)
            }
        }
        segContainer.addView(makeSeg(0, "Fayl İdarəsi", AppIcon.FOLDER), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        segContainer.addView(makeSeg(1, "Ayarlar & API", AppIcon.TOOLS), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        settingsBody.addView(segContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 12f)
            bottomMargin = UiKit.dp(ctx, 14f)
        })

        if (settingsSegment == 0) {
            buildFileSegment(palette, prof)
        } else {
            buildSettingsSegment(state, palette)
        }

        settingsBody.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası v2.1.0 · Pure Kotlin Native"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            gravity = Gravity.CENTER
            setPadding(0, UiKit.dp(ctx, 14f), 0, 0)
        })
    }

    private fun buildFileSegment(palette: ThemePalette, prof: ProfileWorkspace) {
        // Active Profile Banner Card
        settingsBody.addView(makeGroupBox(palette, "Aktiv İş Sahəsi") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.USER, prof.name,
                "${prof.lastBakName} · ${prof.routes.size} marşrut",
                "Dəyiş", palette.accent
            ) { cb.onOpenProfileManager() })
        })

        settingsBody.addView(makeGroupBox(palette, "Fayl Əməliyyatları (.bak / GPX / GeoJSON)") { grp ->
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.OPEN_FILE, "Fayl Aç", ".bak, GPX və ya GeoJSON faylı idxal et", "", palette.info) {
                cb.onOpenBakFile()
            })
            if (prof.lastBakUri.isNotBlank()) {
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
                grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.CHECK, "Mövcud Faylın Üstünə Yaz", prof.lastBakName, "Saxla", palette.accent) {
                    cb.onOverwriteBakFile()
                })
            }
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "Fərqli .bak Kimi Saxla", "Yeni Fake Location ehtiyat faylı yarat", "", palette.accent) {
                cb.onSaveAsBakFile()
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "GPX İxrac", "Standart GPS track formatı (.gpx)", "", palette.textMuted) {
                cb.onExportGpx()
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "GeoJSON İxrac", "Qat və xəritə proqramları üçün (.geojson)", "", palette.textMuted) {
                cb.onExportGeoJson()
            })
        })
    }

    private fun buildSettingsSegment(state: AppState, palette: ThemePalette) {
        val provName = when (state.ui.provider) {
            "carto" -> "CARTO HD"
            "osm" -> "OpenStreetMap"
            else -> "Google Maps"
        }
        val layerName = when (state.ui.layer) {
            "dark" -> "Qaranlıq"
            "sat" -> "Peyk"
            else -> "Küçə"
        }

        settingsBody.addView(makeGroupBox(palette, "Görünüş və Xəritə") { grp ->
            val isDark = state.ui.theme == "dark"
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, if (isDark) AppIcon.MOON else AppIcon.SUN,
                "Görünüş Mövzusu",
                "Qaranlıq rejimdə xəritə qatı avtomatik uyğunlaşır",
                if (isDark) "Qaranlıq" else "Açıq",
                palette.accent, false
            ) {
                cb.onToggleTheme(if (isDark) "light" else "dark")
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.LAYERS,
                "Xəritə Təchizatçısı",
                "Küçə və ya peyk xəritə mənbəyi",
                provName, palette.info
            ) {
                DialogViews.showSingleChoiceSheet(
                    ctx, palette, "Xəritə Təchizatçısı", "",
                    listOf(
                        Triple("google", "Google Maps HD", "Küçə və peyk hibrid təsviri"),
                        Triple("carto", "CARTO Voyager HD", "Təmiz vektor-stil @2x tile"),
                        Triple("osm", "OpenStreetMap + Esri", "Açıq xəritə və Esri peyk")
                    ),
                    state.ui.provider
                ) { cb.onSelectMapProvider(it) }
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.LAYERS,
                "Xəritə Qatı",
                "Defolt görüntüləmə rejimi",
                layerName, palette.info
            ) {
                DialogViews.showSingleChoiceSheet(
                    ctx, palette, "Xəritə Qatı", "",
                    listOf(
                        Triple("street", "Küçə", "Gündüz küçə və yol adları"),
                        Triple("sat", "Peyk", "Yüksək keyfiyyətli peyk təsviri"),
                        Triple("dark", "Qaranlıq", "Gecə üçün tünd CARTO xəritəsi")
                    ),
                    state.ui.layer
                ) { cb.onSelectMapLayer(it) }
            })
        })

        val engName = when (state.ui.routeEngine) {
            "osrm" -> "OSRM"
            "valhalla" -> "Valhalla"
            "google" -> "Google Routes"
            else -> "Avtomatik"
        }
        val googleStatus = if (state.ui.googleRoutesKey.isNotBlank()) "Qoşulub" else "Boş"
        val geminiStatus = if (state.ui.geminiKey.isNotBlank()) "Qoşulub" else "Boş"
        val modelLabel = if (state.ui.geminiModel == "auto") "Avtomatik" else state.ui.geminiModel

        settingsBody.addView(makeGroupBox(palette, "Marşrut Mühərriki & AI Açarları") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.BOLT,
                "Marşrut Mühərriki",
                "Yol çəkmə və alternativ hesablayıcısı",
                engName, palette.warning
            ) {
                DialogViews.showSingleChoiceSheet(
                    ctx, palette, "Marşrut Mühərriki", "",
                    listOf(
                        Triple("auto", "Avtomatik", "OSRM + Valhalla paralel (Google əlavədirsə birlikdə)"),
                        Triple("osrm", "OSRM", "Yüngül və sürətli küçə marşrutlaması"),
                        Triple("valhalla", "Valhalla", "Ən qısa, magistralsız və alternativ dəstəyi"),
                        Triple("google", "Google Routes v2", "Google açarı tələb olunur")
                    ),
                    state.ui.routeEngine
                ) { cb.onSelectRouteEngine(it) }
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.ROUTES,
                "Google Routes API Açarı",
                "Google Directions v2 üçün ixtiyari açar",
                googleStatus, palette.info
            ) {
                DialogViews.showApiKeyModal(
                    ctx, palette, "Google Routes API Açarı",
                    "Google Cloud Routes v2 aktiv açarını daxil edin",
                    state.ui.googleRoutesKey, withVerifyButton = false
                ) { cb.onGoogleRoutesKeyChanged(it) }
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.SPARKLES,
                "Gemini AI API Açarı",
                "AI marşrut planlayıcısı üçün Google AI Studio açarı",
                geminiStatus, palette.purple
            ) {
                DialogViews.showApiKeyModal(
                    ctx, palette, "Gemini AI API Açarı",
                    "Açarı daxil edin və ya 'Yoxla' ilə canlı yoxlayın",
                    state.ui.geminiKey, withVerifyButton = true,
                    onVerify = { raw, done ->
                        cb.onVerifyGeminiKey(raw) { res ->
                            if (res.models.isNotEmpty()) discoveredGeminiModels = res.models
                            done(res)
                        }
                    }
                ) { cb.onGeminiKeyChanged(it) }
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.SPARKLES,
                "Gemini Modeli",
                "Avtomatik stabil ən sürətli modeli seçir",
                modelLabel, palette.purple
            ) {
                val opts = mutableListOf(Triple("auto", "Avtomatik (Ən yaxşısı)", "Aktiv ən sürətli stabil Flash modeli seçir"))
                val preset = if (discoveredGeminiModels.isNotEmpty()) discoveredGeminiModels.take(5)
                else listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")
                for (m in preset) opts.add(Triple(m, m, "Əl ilə sabit seçim"))
                DialogViews.showSingleChoiceSheet(ctx, palette, "Gemini Modeli", "", opts, state.ui.geminiModel) {
                    cb.onSelectGeminiModel(it)
                }
            })
        })
    }

    private fun makeGroupBox(palette: ThemePalette, header: String, fill: (LinearLayout) -> Unit): LinearLayout {
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 14f)
            }
        }
        outer.addView(TextView(ctx).apply {
            text = header
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(UiKit.dp(ctx, 6f), 0, 0, UiKit.dp(ctx, 6f))
        })
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.card, 18f, palette.border, 0.7f)
            setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 4f))
        }
        fill(card)
        outer.addView(card)
        return outer
    }
}
