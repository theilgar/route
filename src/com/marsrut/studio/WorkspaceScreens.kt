package com.marsrut.studio

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.graphics.drawable.GradientDrawable
import android.widget.*

/**
 * Unified Material workspace controller:
 * - Single Top Bar across all 4 sections (`☰` Drawer button + Section Title + Contextual actions).
 * - Slide-in Left Navigation Drawer (`Konum`, `Marşrutlar`, `Fayl (.bak)`, `Ayarlar` + Profile + Theme).
 * - Unified Emerald Accent visual system and single Live Status Card component.
 */
class WorkspaceScreens(
    private val ctx: Context,
    private val cb: WorkspaceCallbacks
) {
    private var currentTab = 0 // 0 = Konum, 1 = Marşrutlar, 2 = Fayl (.bak), 3 = Ayarlar, 4 = Monitor

    private fun dp(v: Float): Int = UiKit.dp(ctx, v)
    private fun dpF(v: Float): Float = UiKit.dpF(ctx, v)

    /** Height of every control in the top bar (menu, chips, selection toggle). */
    private val TOP_CTRL = 40f

    private val TEXT_SCALES = listOf(0.9f to "Kiçik", 1.0f to "Normal", 1.15f to "Böyük", 1.3f to "Çox böyük")
    private var discoveredGeminiModels: List<String> = emptyList()
    private var lastUndoCounts: Map<String, Int> = emptyMap()
    private var lastSimStatus: SimUiStatus = SimUiStatus()
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var lastRenderStructureKey = ""
    private val tabHost = object : WorkspaceTabHost {
        override val bottomInsetPx get() = this@WorkspaceScreens.bottomInsetPx
        override val lastUndoCounts get() = this@WorkspaceScreens.lastUndoCounts
        override val lastSimStatus get() = this@WorkspaceScreens.lastSimStatus
        override fun rerender(state: AppState) = render(state, this@WorkspaceScreens.lastUndoCounts)
        override fun openRouteCreateHub(palette: ThemePalette, prof: ProfileWorkspace) =
            this@WorkspaceScreens.openRouteCreateHub(palette, prof)
    }
    private val kit = WorkspaceKit(ctx, cb)
    private val settingsExtras = SettingsExtras(ctx, cb, kit)
    private val liveCard = LiveControlCard(ctx, cb) { currentTab }
    private val locationsTab = LocationsTab(ctx, cb, kit, liveCard, tabHost)
    private val routesTab = RoutesTab(ctx, cb, kit, liveCard, tabHost)
    private val fileTab = FileTab(ctx, cb, kit, tabHost)
    private val monitorTab = MonitorTab(ctx, cb)
    private var drawerOpen = false

    private inner class DrawerHostFrame(context: Context) : FrameLayout(context) {
        private var trackingEdge = false
        private var trackingClose = false
        private var dragging = false
        private var downX = 0f
        private var downY = 0f
        private var startTx = 0f
        private val touchSlop = UiKit.dpF(context, 10f)
        private val edgeZone = UiKit.dpF(context, 26f)

        override fun onInterceptTouchEvent(ev: android.view.MotionEvent): Boolean {
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    dragging = false
                    downX = ev.x
                    downY = ev.y
                    val w = drawerWidthPx().toFloat()
                    if (drawerOpen) {
                        trackingClose = true
                        trackingEdge = false
                        startTx = drawerPanel.translationX
                    } else {
                        trackingEdge = ev.x <= edgeZone
                        trackingClose = false
                        startTx = -w
                    }
                }
                android.view.MotionEvent.ACTION_MOVE -> {
                    if (!trackingEdge && !trackingClose) return false
                    val dx = ev.x - downX
                    val dy = ev.y - downY
                    if (kotlin.math.abs(dx) > touchSlop && kotlin.math.abs(dx) > kotlin.math.abs(dy) * 1.35f) {
                        if ((trackingEdge && dx > 0f) || (trackingClose && dx < 0f)) {
                            dragging = true
                            prepareDrawerForDrag()
                            return true
                        } else {
                            trackingEdge = false
                        }
                    } else if (kotlin.math.abs(dy) > touchSlop * 1.5f) {
                        trackingEdge = false
                    }
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    trackingEdge = false
                    trackingClose = false
                    dragging = false
                }
            }
            return false
        }

        override fun onTouchEvent(ev: android.view.MotionEvent): Boolean {
            if (!dragging) return super.onTouchEvent(ev)
            val w = drawerWidthPx().toFloat().coerceAtLeast(1f)
            when (ev.actionMasked) {
                android.view.MotionEvent.ACTION_MOVE -> {
                    val tx = (startTx + (ev.x - downX)).coerceIn(-w, 0f)
                    drawerPanel.translationX = tx
                    drawerScrim.alpha = ((tx + w) / w).coerceIn(0f, 1f)
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    val visibleFrac = (drawerPanel.translationX + w) / w
                    dragging = false
                    trackingEdge = false
                    trackingClose = false
                    if (visibleFrac >= 0.42f) openDrawer() else closeDrawer()
                }
            }
            return true
        }
    }

    val rootView: FrameLayout = DrawerHostFrame(ctx).apply {
        layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private val mainCol = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
    }

    private val unifiedTopBar = LinearLayout(ctx).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
    }
    private val topBarDivider = View(ctx)

    private val contentHost = FrameLayout(ctx).apply {
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
    }
    private val locScroll = ScrollView(ctx).apply { isFillViewport = true }
    private val routesScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val fileScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val settingsScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val settingsBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val monitorScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }

    private val drawerScrim = View(ctx).apply {
        visibility = View.GONE
        alpha = 0f
        isClickable = true
        isFocusable = true
    }
    private val drawerPanel = LinearLayout(ctx).apply {
        orientation = LinearLayout.VERTICAL
        visibility = View.GONE
        isClickable = true
        isFocusable = true
        elevation = dpF(18f)
    }

    private lateinit var fabCreate: FrameLayout

    private fun drawerWidthPx(): Int {
        val screenW = ctx.resources.displayMetrics.widthPixels
        return minOf(dp(296f), (screenW * 0.80f).toInt())
    }

    private fun prepareDrawerForDrag() {
        drawerPanel.animate().cancel()
        drawerScrim.animate().cancel()
        val lp = drawerPanel.layoutParams
        lp.width = drawerWidthPx()
        drawerPanel.layoutParams = lp
        if (drawerScrim.visibility != View.VISIBLE) drawerScrim.visibility = View.VISIBLE
        if (drawerPanel.visibility != View.VISIBLE) drawerPanel.visibility = View.VISIBLE
    }

    fun isDrawerOpen(): Boolean = drawerOpen

    fun openDrawer() {
        drawerOpen = true
        prepareDrawerForDrag()
        drawerScrim.animate().alpha(1f).setDuration(220L).start()
        drawerPanel.animate().translationX(0f).setDuration(240L).setInterpolator(DecelerateInterpolator(1.5f)).start()
    }

    fun closeDrawer(immediate: Boolean = false) {
        drawerOpen = false
        val w = drawerWidthPx().toFloat()
        if (immediate) {
            drawerScrim.alpha = 0f
            drawerScrim.visibility = View.GONE
            drawerPanel.translationX = -w
            drawerPanel.visibility = View.GONE
            return
        }
        drawerScrim.animate().alpha(0f).setDuration(190L).withEndAction {
            if (!drawerOpen) drawerScrim.visibility = View.GONE
        }.start()
        drawerPanel.animate().translationX(-w).setDuration(210L).setInterpolator(DecelerateInterpolator()).withEndAction {
            if (!drawerOpen) drawerPanel.visibility = View.GONE
        }.start()
    }

    fun currentTabIndex(): Int = currentTab

    private fun locKey(lat: Double, lon: Double): String = "%.5f,%.5f".format(java.util.Locale.US, lat, lon)

    fun exitLocationBatchModeIfActive(state: AppState): Boolean = exitSelection(locationsTab.selection, state)

    fun exitBatchModeIfActive(state: AppState): Boolean = exitSelection(routesTab.selection, state)

    /** Leaves select mode and re-renders; false when it was not on. */
    private fun exitSelection(sel: ListSelection, state: AppState): Boolean {
        if (!sel.active) return false
        sel.exit()
        lastRenderStructureKey = ""
        render(state, lastUndoCounts, lastSimStatus)
        return true
    }

    var onInternalTabTap: ((Int) -> Unit)? = null

    init {
        locScroll.addView(locationsTab.body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        routesScroll.addView(routesTab.body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fileScroll.addView(fileTab.body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        settingsScroll.addView(settingsBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        monitorScroll.addView(monitorTab.body, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentHost.addView(locScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(routesScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(fileScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(settingsScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(monitorScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        mainCol.addView(unifiedTopBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainCol.addView(topBarDivider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        mainCol.addView(contentHost)
        rootView.addView(mainCol)

        fabCreate = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
            elevation = dpF(8f)
        }
        UiKit.attachPressSpring(fabCreate, 0.91f)
        val fabSz = dp(56f)
        rootView.addView(fabCreate, FrameLayout.LayoutParams(fabSz, fabSz, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = dp(18f)
            bottomMargin = dp(20f)
        })

        drawerScrim.setOnClickListener { closeDrawer() }
        rootView.addView(drawerScrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        drawerPanel.translationX = -drawerWidthPx().toFloat()
        rootView.addView(drawerPanel, FrameLayout.LayoutParams(drawerWidthPx(), ViewGroup.LayoutParams.MATCH_PARENT, Gravity.START))
    }

    fun applySystemInsets(topPx: Int, bottomPx: Int) {
        if (topInsetPx != topPx || bottomInsetPx != bottomPx) {
            topInsetPx = topPx
            bottomInsetPx = bottomPx
            lastRenderStructureKey = ""
            val lp = fabCreate.layoutParams as FrameLayout.LayoutParams
            lp.bottomMargin = dp(20f) + bottomPx
            fabCreate.layoutParams = lp
        }
    }

    fun switchTab(
        tabIndex: Int,
        state: AppState,
        undoCounts: Map<String, Int>,
        animate: Boolean = true,
        simStatus: SimUiStatus = lastSimStatus
    ) {
        lastSimStatus = simStatus
        if (currentTab == tabIndex && animate) return
        val fromTab = currentTab
        currentTab = tabIndex
        val tabs = listOf(locScroll, routesScroll, fileScroll, settingsScroll, monitorScroll)
        val incoming = tabs.getOrNull(tabIndex) ?: locScroll
        for (v in tabs) {
            if (v !== incoming) v.visibility = View.GONE
        }

        if (animate) {
            // Slide in from the side of travel: tabs to the right enter from the right.
            val dir = if (tabIndex >= fromTab) 1f else -1f
            incoming.alpha = 0f
            incoming.translationY = 0f
            incoming.translationX = dir * dpF(28f)
            incoming.visibility = View.VISIBLE
            incoming.animate().alpha(1f).translationX(0f).setDuration(220).setInterpolator(DecelerateInterpolator(1.6f)).start()
        } else {
            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            incoming.translationY = 0f
            incoming.translationX = 0f
        }
        render(state, undoCounts, simStatus)
    }

    fun render(
        state: AppState,
        undoCounts: Map<String, Int>,
        simStatus: SimUiStatus = lastSimStatus
    ) {
        lastUndoCounts = undoCounts
        lastSimStatus = simStatus
        val palette = ThemePalette.of(state.ui.theme)
        rootView.setBackgroundColor(palette.bg)

        val favLocations = simStatus.savedLocations
        val prof = WorkspaceOps.activeProfile(state)
        val structKey = buildString {
            if (currentTab == 2 || currentTab == 3) {
                // Fayl / Ayarlar show many more fields; key on all of them except the values that
                // change on every tick (position, speed, progress, steps), which they don't show.
                append(simStatus.copy(lat = 0.0, lon = 0.0, speedMs = 0f, routeDoneM = 0.0, routeTotalM = 0.0,
                    stepTotal = 0L, savedLocations = emptyList()).hashCode()).append('|')
                append(state.ui.hashCode()).append('|').append(prof.settings.hashCode()).append('|')
                append(prof.lastBakName).append('|').append(prof.lastBakUri).append('|')
                append(cb.currentTextScale()).append('|').append(discoveredGeminiModels.hashCode()).append('|')
            }
            append(currentTab).append('|').append(topInsetPx).append('|').append(bottomInsetPx).append('|')
            append(state.ui.theme).append('|').append(prof.id).append('|')
            // UI prefs that change list/settings rendering without changing the theme name.
            append(state.ui.followSystem).append('|').append(state.ui.dynamicColor).append('|').append(state.ui.amoled).append('|')
            append(state.ui.tipsSeen.size).append('|')
            append(ThemePalette.of(state.ui.theme).accent).append('|').append(state.ui.routeSort).append('|')
            append(prof.routes.sumOf { it.color * 31 + it.id.hashCode() }).append('|').append(prof.routes.size >= 3).append('|')
            append(prof.name).append('|').append(prof.routes.size).append('|')
            append(prof.activeRouteId).append('|').append(prof.lastBakUri).append('|')
            append(prof.settings.speedProfile).append('|').append(prof.settings.cornerSlowdown).append('|')
            append(prof.settings.cornerSlowdownPct).append('|').append(prof.settings.straightBoost).append('|')
            append(prof.settings.straightBoostPct).append('|').append(prof.settings.naturalWavePct).append('|')
            append(prof.settings.launchRamp).append('|')
            append(prof.settings.mockRepeatCount).append('|')
            append(prof.routes.sumOf { it.name.hashCode() + it.points.size }).append('|')
            append(undoCounts.entries.sumOf { it.key.hashCode() * 31 + it.value }).append('|')
            append(routesTab.selection.active).append('|').append(routesTab.selection.keys.size).append('|')
            append(locationsTab.selection.active).append('|').append(locationsTab.selection.keys.size).append('|')
            append(locationsTab.selection.keys.sumOf { it.hashCode() }).append('|')
            append(prof.routes.size >= 5).append('|').append(favLocations.size >= 5).append('|')
            append(favLocations.size).append('|')
            append(favLocations.sumOf { it.name.hashCode() * 31 + (it.lat * 1e5).toInt() + (it.lon * 1e5).toInt() }).append('|')
            append(simStatus.hasFixedA).append('|').append(simStatus.fixedALabel).append('|')
            append((simStatus.fixedALat * 1e5).toInt()).append('|').append((simStatus.fixedALon * 1e5).toInt()).append('|')
            append(simStatus.active).append('|').append(simStatus.routePlaying).append('|')
            append(simStatus.routePaused).append('|').append(simStatus.activeRouteId).append('|')
            append(simStatus.joystickVisible).append('|').append(simStatus.hookMode).append('|')
            append(simStatus.hookActive).append('|').append(simStatus.rootUidGranted).append('|')
            append(simStatus.mockDenied).append('|')
            append(simStatus.injectError).append('|').append(simStatus.selinuxLabel).append('|')
            append(simStatus.runMode).append('|').append(simStatus.globalMode).append('|')
            append(simStatus.targetCount).append('|').append(simStatus.wifiEnabled).append('|')
            append(simStatus.cellEnabled).append('|').append(simStatus.mockSimEnabled).append('|')
            append(simStatus.stepEnabled).append('|').append(simStatus.externalApiEnabled).append('|')
            append(simStatus.updateIntervalMs).append('|').append(simStatus.jitterEnabled).append('|')
            append(simStatus.routeCompleteAlert).append('|').append(simStatus.routeCompleteSoundUri).append('|')
            append(simStatus.routeCompleteSoundTitle).append('|').append(simStatus.routeCompleteVolumePct).append('|')
            append(simStatus.routeCompleteVibrate).append('|')
            append(simStatus.batteryOptIgnored).append('|')
            append(simStatus.bgLocationGranted).append('|')
            append(simStatus.notifGranted).append('|')
            append(simStatus.overlayGranted)
        }

        // Nothing on screen changed (status broadcasts arrive many times a second while the
        // engine runs): only refresh the live numbers. Rebuilding here made Ayarlar/Fayl flicker
        // and jump, because those tabs used to be torn down and rebuilt on every broadcast.
        if (structKey == lastRenderStructureKey) {
            if (currentTab <= 1) updateLiveCommandCenterTelemetry(state, palette, prof, simStatus)
            return
        }
        lastRenderStructureKey = structKey

        renderUnifiedTopBar(state, prof, palette, simStatus)
        renderDrawer(state, prof, palette, simStatus)
        when (currentTab) {
            0 -> locationsTab.render(state, palette, prof, simStatus, favLocations)
            1 -> routesTab.render(state, palette, undoCounts, simStatus)
            2 -> fileTab.render(palette, prof)
            3 -> renderSettingsTab(state, palette, simStatus)
            else -> {
                monitorTab.setVisible(true)
                monitorTab.render(palette)
            }
        }
        if (currentTab != 4) monitorTab.setVisible(false)
        renderFab(state, palette)
    }

    private fun speedProfileShortName(profCode: String): String = LiveControlCard.speedProfileShortName(profCode)

    private fun updateLiveCommandCenterTelemetry(state: AppState, palette: ThemePalette, prof: ProfileWorkspace, simStatus: SimUiStatus) {
        liveCard.updateTelemetry(prof, simStatus)
        if (currentTab == 1 && !liveCard.isDraggingSpeed) routesTab.refreshIfSpeedChanged(state, palette, prof)
    }

    private fun renderFab(state: AppState, palette: ThemePalette) {
        if (currentTab >= 2) {
            if (fabCreate.visibility == View.VISIBLE) {
                fabCreate.animate().scaleX(0.6f).scaleY(0.6f).alpha(0f).setDuration(140L).withEndAction {
                    fabCreate.visibility = View.GONE
                }.start()
            }
            return
        }
        val wasHidden = fabCreate.visibility != View.VISIBLE
        fabCreate.visibility = View.VISIBLE
        fabCreate.removeAllViews()
        // Same filled look as primary buttons: gradient, darkened enough for a white icon, tinted shadow.
        val fabFill = UiKit.readableUnderWhite(palette.accent)
        fabCreate.background = android.graphics.drawable.RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33FFFFFF), UiKit.gradientBox(ctx, fabFill, 18f), null)
        UiKit.applyShadow(fabCreate, fabFill, 6f)
        fabCreate.contentDescription = if (currentTab == 0) "Yeni konum əlavə et" else "Yeni marşrut yarat"
        fabCreate.addView(ImageView(ctx).apply {
            setImageDrawable(VectorIconDrawable(AppIcon.PLUS, UiKit.WHITE, 2.4f))
        }, FrameLayout.LayoutParams(dp(26f), dp(26f), Gravity.CENTER))
        if (wasHidden) {
            fabCreate.scaleX = 0.7f
            fabCreate.scaleY = 0.7f
            fabCreate.alpha = 0f
            fabCreate.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(200L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.4f)).start()
        }
        fabCreate.setOnClickListener {
            if (currentTab == 0) {
                cb.onOpenAddPointA()
                return@setOnClickListener
            }
            val prof = WorkspaceOps.activeProfile(state)
            openRouteCreateHub(palette, prof)
        }
    }

    private fun openRouteCreateHub(palette: ThemePalette, prof: ProfileWorkspace) {
        DialogViews.showCreateHubSheet(
            ctx, palette, prof.routes.size,
            onInteractiveDraw = { cb.onStartInteractiveNewRoute() },
            onEmptyRoute = { cb.onCreateTemplateRoute() },
            onAiPlan = { cb.onOpenAiPlanner() },
            onOpenFile = { cb.onOpenBakFile() },
            onDeleteAll = { cb.onDeleteAllRoutes() }
        )
    }

    private fun addTopBarMapAndBatchControls(
        palette: ThemePalette,
        state: AppState,
        isSelectionMode: Boolean,
        onOpenMap: () -> Unit,
        onToggleSelection: () -> Unit
    ) {
        unifiedTopBar.addView(
            UiKit.makeChipButton(ctx, palette, "Xəritə", AppIcon.GPS, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                onOpenMap()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOP_CTRL)).apply { marginEnd = dp(8f) }
        )
        unifiedTopBar.addView(
            UiKit.makeCircleIconButton(
                ctx, palette, if (isSelectionMode) AppIcon.CLOSE else AppIcon.LIST_CHECK, TOP_CTRL,
                if (isSelectionMode) palette.accent else palette.cardElevated,
                if (isSelectionMode) UiKit.WHITE else palette.textMuted,
                if (isSelectionMode) 0 else palette.border
            ) {
                onToggleSelection()
                render(state, lastUndoCounts)
            }.apply { contentDescription = if (isSelectionMode) "Seçimi bitir" else "Çoxlu seçim" },
            LinearLayout.LayoutParams(dp(TOP_CTRL), dp(TOP_CTRL))
        )
    }

    private fun renderUnifiedTopBar(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        unifiedTopBar.removeAllViews()
        unifiedTopBar.setBackgroundColor(palette.surface)
        unifiedTopBar.elevation = dpF(3f)
        unifiedTopBar.setPadding(
            dp(12f),
            topInsetPx + dp(8f),
            dp(14f),
            dp(9f)
        )
        topBarDivider.setBackgroundColor(palette.border)

        unifiedTopBar.addView(
            UiKit.makeCircleIconButton(ctx, palette, AppIcon.MENU, TOP_CTRL, palette.cardElevated, palette.text, palette.border) {
                openDrawer()
            },
            LinearLayout.LayoutParams(dp(TOP_CTRL), dp(TOP_CTRL)).apply { marginEnd = dp(12f) }
        )

        val (secTitle, secSub) = when (currentTab) {
            0 -> "Konum" to "Sabit A nöqtəsi və Ünvana Get"
            1 -> "Marşrutlar" to "${prof.name} · ${prof.routes.size} marşrut"
            2 -> "Fayl (.bak)" to "${prof.name} · ${prof.lastBakName}"
            3 -> "Ayarlar" to "Mühərrik, GPS, səs və xəritə"
            else -> "Monitor" to "Logcat, hook status və xətalar"
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
        }
        titleCol.addView(UiKit.makeText(ctx, secTitle, TextSize.HEADLINE, palette.text, bold = true, maxLines = 1))
        titleCol.addView(UiKit.makeText(ctx, secSub, TextSize.CAPTION, palette.textMuted, maxLines = 1))
        unifiedTopBar.addView(titleCol)

        when (currentTab) {
            0 -> {
                val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
                val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
                val curLabel = simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
                addTopBarMapAndBatchControls(
                    palette = palette,
                    state = state,
                    isSelectionMode = locationsTab.selection.active,
                    onOpenMap = { cb.onPickSavedPointAOnMap(curLat, curLon, curLabel) },
                    onToggleSelection = { locationsTab.selection.toggleMode() }
                )
            }
            1 -> {
                addTopBarMapAndBatchControls(
                    palette = palette,
                    state = state,
                    isSelectionMode = routesTab.selection.active,
                    onOpenMap = { cb.onOpenRoutesMap() },
                    onToggleSelection = { routesTab.selection.toggleMode() }
                )
            }
            2 -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Fayl Aç", AppIcon.OPEN_FILE, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onOpenBakFile()
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOP_CTRL))
                )
            }
            else -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Yoxla", AppIcon.SHIELD, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onRefreshEngineStatus()
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(TOP_CTRL))
                )
            }
        }
    }

    private fun renderDrawer(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        drawerScrim.setBackgroundColor(palette.overlayScrim)
        drawerPanel.removeAllViews()
        drawerPanel.setBackgroundColor(palette.surface)
        drawerPanel.setPadding(
            dp(14f),
            topInsetPx + dp(14f),
            dp(14f),
            bottomInsetPx + dp(12f)
        )

        val engineSummary = when {
            simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active -> "İnjeksiya xətası"
            simStatus.hookMode == 2 && simStatus.selinuxLabel.isNotBlank() -> "Native Root · ${simStatus.selinuxLabel}"
            simStatus.hookMode == 2 -> "Native Root ptrace"
            simStatus.hookActive -> "LSPosed qoşulub"
            simStatus.rootUidGranted -> "Root UID 0 hazırdır"
            else -> "Mühərrik gözləyir"
        }

        val headerCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.cardElevated, UiKit.RADIUS_MD + 4f, palette.border, 1f)
            setPadding(dp(14f), dp(14f), dp(14f), dp(14f))
        }
        val brandRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        brandRow.addView(UiKit.makeIconTile(ctx, palette, AppIcon.ROUTES, palette.accent, 20f, 12f, UiKit.TileStyle.SOLID).apply {
            UiKit.applyShadow(this, palette.accent, 3f)
        }, LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginEnd = dp(11f) })
        brandRow.addView(UiKit.makeText(ctx, "Marşrut Studiyası", TextSize.TITLE, palette.text, bold = true).apply {
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (simStatus.active) {
            brandRow.addView(UiKit.makeBadge(ctx, if (simStatus.routePaused) "FASİLƏ" else "İŞLƏYİR", palette.accent, UiKit.WHITE, 99f))
        }
        headerCard.addView(brandRow)
        headerCard.addView(UiKit.makeText(ctx, engineSummary, TextSize.CAPTION, if (simStatus.hookActive || simStatus.active) palette.accent else palette.textMuted).apply {
            setPadding(dp(47f), 0, 0, dp(12f))
        })

        // Profile Switcher inside Drawer Header
        val profRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.card, palette.ripple, UiKit.RADIUS_MD, palette.border, 1f)
            setPadding(dp(10f), dp(9f), dp(12f), dp(9f))
            isClickable = true
            isFocusable = true
            // Round avatar with the profile's initials (first letters of up to two words).
            val initials = prof.name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                .take(2).joinToString("") { it.first().uppercase(java.util.Locale("az")) }.ifEmpty { "?" }
            addView(UiKit.makeText(ctx, initials, TextSize.SMALL, palette.accent, bold = true).apply {
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(UiKit.withAlpha(palette.accent, 0x26))
                    setStroke(dp(1f), UiKit.withAlpha(palette.accent, 0x59))
                }
            }, LinearLayout.LayoutParams(dp(34f), dp(34f)).apply { marginEnd = dp(10f) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(UiKit.makeText(ctx, prof.name, TextSize.BODY, palette.text, bold = true, maxLines = 1))
                addView(UiKit.makeText(ctx, "Profil · ${prof.routes.size} marşrut", TextSize.CAPTION, palette.textMuted).apply {
                    maxLines = 1
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_DOWN, palette.textMuted, 2.0f))
            }, LinearLayout.LayoutParams(dp(14f), dp(14f)))
            setOnClickListener {
                closeDrawer()
                cb.onOpenProfileManager()
            }
        }
        headerCard.addView(profRow)
        drawerPanel.addView(headerCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(14f)
        })

        // Navigation Items List
        val navList = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        fun makeDrawerItem(idx: Int, title: String, sub: String, icon: AppIcon): LinearLayout {
            val sel = currentTab == idx
            val tint = if (sel) palette.accent else palette.textMuted
            return LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.rippleBox(
                    ctx,
                    if (sel) UiKit.withAlpha(palette.accent, 0x1F) else Color.TRANSPARENT,
                    palette.ripple, UiKit.RADIUS_MD, 0
                )
                setPadding(0, dp(8f), dp(12f), dp(8f))
                isClickable = true
                isFocusable = true
                // Accent bar marks the current tab.
                addView(View(ctx).apply {
                    background = UiKit.roundBox(ctx, if (sel) palette.accent else Color.TRANSPARENT, UiKit.RADIUS_PILL)
                }, LinearLayout.LayoutParams(dp(4f), dp(24f)).apply { marginEnd = dp(8f) })
                addView(UiKit.makeIconTile(ctx, palette, icon, tint, 19f, 11f,
                    if (sel) UiKit.TileStyle.SOLID else UiKit.TileStyle.NEUTRAL),
                    LinearLayout.LayoutParams(dp(36f), dp(36f)).apply { marginEnd = dp(12f) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(UiKit.makeText(ctx, title, TextSize.LARGE, if (sel) palette.accent else palette.text).apply {
                        typeface = UiKit.font(if (sel) Typeface.BOLD else Typeface.NORMAL)
                    })
                    addView(UiKit.makeText(ctx, sub, TextSize.CAPTION, palette.textMuted, maxLines = 1))
                })
                setOnClickListener {
                    closeDrawer()
                    if (currentTab != idx) onInternalTabTap?.invoke(idx)
                }
            }
        }
        val itemLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = dp(4f)
        }
        navList.addView(makeDrawerItem(0, "Konum", "Sabit A nöqtəsi və B ünvanı", AppIcon.GPS), itemLp)
        navList.addView(makeDrawerItem(1, "Marşrutlar", "${prof.routes.size} marşrut · xəritə redaktoru", AppIcon.ROUTES), itemLp)
        navList.addView(makeDrawerItem(2, "Fayl (.bak)", "Ehtiyat faylı aç və saxla", AppIcon.FOLDER), itemLp)
        navList.addView(makeDrawerItem(3, "Ayarlar", "Root/LSPosed, sürət, səs, xəritə", AppIcon.TOOLS), itemLp)
        navList.addView(makeDrawerItem(4, "Monitor", "Logcat, hook status, xəta jurnalları", AppIcon.SHIELD), itemLp)

        val navScroll = ScrollView(ctx).apply {
            addView(navList)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        drawerPanel.addView(navScroll)

    }

    // ---------------------------------------------------------------------
    // Section 3: Ayarlar (Engine, GPS, Sensor, Theme & AI)
    // ---------------------------------------------------------------------

    private fun renderSettingsTab(state: AppState, palette: ThemePalette, simStatus: SimUiStatus) {
        settingsBody.removeAllViews()
        settingsBody.setPadding(
            dp(16f),
            dp(14f),
            dp(16f),
            dp(32f) + bottomInsetPx
        )

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
        buildSettingsSegment(state, prof, palette, simStatus)
        settingsExtras.render(settingsBody, palette, simStatus) {
            lastRenderStructureKey = ""
            render(state, lastUndoCounts, lastSimStatus)
        }

        val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { null }
        settingsBody.addView(UiKit.makeText(
            ctx,
            "Marşrut Studiyası" + (if (ver.isNullOrBlank()) "" else " v$ver") + " · Native ptrace & LSPosed Mühərriki",
            TextSize.CAPTION, palette.textMuted
        ).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10f), 0, 0)
        })
    }

    private fun buildSettingsSegment(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        val statusLabel = when {
            simStatus.hookMode == 2 -> "Native Root Qoşulub"
            simStatus.rootUidGranted && simStatus.hookActive -> "Root Hook Qoşulub"
            simStatus.hookActive -> "Native Hook Qoşulub"
            simStatus.mockDenied -> "İnjeksiya Xətası"
            simStatus.rootUidGranted -> "UID 0 Hazır"
            else -> "Yoxla"
        }
        val statusSub = when {
            simStatus.injectError.isNotBlank() && !simStatus.hookActive -> simStatus.injectError
            simStatus.hookMode == 2 -> {
                val se = if (simStatus.selinuxLabel.isNotBlank()) " · SELinux: ${simStatus.selinuxLabel}" else ""
                "inj64 + libmarsrut_art.so android & GMS-də qoşuludur$se"
            }
            simStatus.hookActive && simStatus.rootUidGranted -> "Native android/GMS hookları və Root (UID 0) hazırdır"
            simStatus.hookActive -> "android (system_server) & GMS hookları qoşuludur"
            simStatus.rootUidGranted -> "Root UID 0 hazırdır; startda inj64 qoşulacaq"
            else -> "Root icazəsi verin (inj64)"
        }
        val runModeLabel = when (simStatus.runMode) {
            "root" -> "Root Rejimi"
            else -> "Avtomatik"
        }

        settingsBody.addView(makeGroupBox(palette, "Konum Mühərriki (Root / LSPosed)") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.SHIELD,
                "Mühərrik Statusu",
                statusSub,
                statusLabel,
                if (simStatus.hookActive || simStatus.rootUidGranted) palette.accent else if (simStatus.mockDenied) palette.danger else palette.warning,
                false
            ) { cb.onRefreshEngineStatus() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.USER,
                "Root İcazəsi (KernelSU / Magisk)",
                if (simStatus.rootUidGranted) "Root (UID 0), Overlay və Lokasiya icazələri verildi"
                else "Toxunaraq su Root icazəsi istəyin və icazələri avtomatik açın",
                if (simStatus.rootUidGranted) "UID 0 Hazır" else "İcazə İstə",
                if (simStatus.rootUidGranted) palette.accent else palette.textMuted,
                false
            ) { cb.onRequestRootAccess() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            val bgOk = simStatus.batteryOptIgnored && simStatus.bgLocationGranted && simStatus.notifGranted
            val missingParts = listOfNotNull(
                if (!simStatus.batteryOptIgnored) "Batareya" else null,
                if (!simStatus.bgLocationGranted) "Arxa Fon Məkan" else null,
                if (!simStatus.notifGranted) "Bildiriş" else null
            )
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.SHIELD,
                "Arxa Fon Qorunması & İcazələr",
                if (bgOk) "Batareya istisnası, arxa fon məkanı və daimi xidmət aktivdir"
                else "Tətbiqin bağlanmaması üçün çatışmayan: ${missingParts.joinToString(", ")}",
                if (bgOk) "Qorunur" else "${missingParts.size} Lazım",
                if (bgOk) palette.accent else palette.warning
            ) { cb.onOpenBackgroundProtectionConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.BOLT,
                "İş Rejimi",
                "Native ptrace (inj64) mühərriki",
                runModeLabel, palette.accent
            ) {
                DialogViews.showSingleChoiceSheet(
                    ctx, palette, "Mühərrik İş Rejimi", "",
                    listOf(
                        Triple("auto", "Avtomatik (Tövsiyə)", "su + inj64 ilə system_server & GMS injeksiya"),
                        Triple("root", "Root Rejimi", "inj64 + system_server & GMS injeksiya (Stopda bərpa)")
                    ),
                    simStatus.runMode
                ) { cb.onSelectEngineRunMode(it) }
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.GPS,
                "Üzən Joystick (Rocker)",
                "Digər tətbiqlərin üstündə canlı istiqamət nəzarəti",
                if (simStatus.joystickVisible) "Açıq" else "Sönülü",
                if (simStatus.joystickVisible) palette.accent else palette.textMuted
            ) { cb.onToggleJoystick() })
        })

        val repeatStr = when {
            prof.settings.mockRepeatCount == 1 -> "Sönülü (1 dəfə)"
            prof.settings.mockRepeatCount < 0 -> "Sonsuz"
            else -> "${prof.settings.mockRepeatCount}x"
        }
        val rampStr = when (prof.settings.launchRamp) {
            "soft" -> "Start: Yumşaq"
            "sport" -> "Start: İdman"
            "off" -> "Start: Anında"
            else -> "Start: Normal"
        }
        val spdDynDesc = if (prof.settings.speedProfile == "fixed") {
            "Sabit · $rampStr"
        } else {
            val cStr = if (prof.settings.cornerSlowdown) "Döngə -${prof.settings.cornerSlowdownPct}%" else ""
            val bStr = if (prof.settings.straightBoost) "Düz +${prof.settings.straightBoostPct}%" else ""
            listOfNotNull(
                speedProfileShortName(prof.settings.speedProfile),
                rampStr,
                cStr.ifBlank { null },
                bStr.ifBlank { null }
            ).joinToString(" · ")
        }
        val wifiCellSummary = buildString {
            append(if (simStatus.wifiEnabled) "Wi-Fi: ${simStatus.wifiSsid}" else "Wi-Fi: Sönülü")
            append(" · ")
            if (simStatus.cellEnabled) {
                append("Cell: ${simStatus.cellMcc}/${simStatus.cellMnc}")
                if (simStatus.mockSimEnabled) append(" (+SIM)")
            } else {
                append("Cell: Sönülü")
            }
        }

        settingsBody.addView(makeGroupBox(palette, "Simulyasiya & Sensor Ayarları") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.CAR,
                "Sürət, Real Dalğalanma & Təkrar",
                "%.0f km/s · %s · Təkrar: %s".format(
                    java.util.Locale.US,
                    prof.settings.workingSpeed,
                    spdDynDesc,
                    repeatStr
                ),
                "Düzəlt", palette.accent
            ) { cb.onOpenSpeedRepeatConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.GPS,
                "Sabit Anti-Drift & Yeniləmə",
                "Jitter: %s (%.1fm) · İnterval: %d ms".format(
                    java.util.Locale.US,
                    if (simStatus.jitterEnabled) "Açıq" else "Sönülü",
                    simStatus.jitterRadiusM,
                    simStatus.updateIntervalMs
                ),
                "${simStatus.updateIntervalMs}ms", if (simStatus.jitterEnabled) palette.accent else palette.textMuted
            ) { cb.onOpenAntiDriftConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.FOOT,
                "Addım Sensoru (Step Counter)",
                "Hərəkət zamanı STEP_COUNTER & STEP_DETECTOR siqnalı",
                if (prof.settings.isMockStep || simStatus.stepEnabled) {
                    "%.1f Hz".format(java.util.Locale.US, prof.settings.mockStrideFrequency)
                } else "Sönülü",
                if (prof.settings.isMockStep || simStatus.stepEnabled) palette.accent else palette.textMuted
            ) { cb.onOpenStepSpoofConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.WIFI,
                "Wi-Fi & Mobil Qüllə (CellInfo)",
                wifiCellSummary,
                if (simStatus.wifiEnabled || simStatus.cellEnabled) "Açıq" else "Sönülü",
                if (simStatus.wifiEnabled || simStatus.cellEnabled) palette.accent else palette.textMuted
            ) { cb.onOpenWifiCellConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            val completeSummary = if (!simStatus.routeCompleteAlert) {
                "Sonlu marşrut bitəndə bildiriş və səs sönülüdür"
            } else if (simStatus.routeCompleteSoundUri == "silent") {
                if (simStatus.routeCompleteVibrate) "Səssiz bildiriş · Vibrasiya açıq" else "Səssiz bildiriş"
            } else {
                val sName = simStatus.routeCompleteSoundTitle.ifBlank { "Standart sistem səsi" }
                val vibTxt = if (simStatus.routeCompleteVibrate) " · Vibrasiya" else ""
                "$sName · ${simStatus.routeCompleteVolumePct}%$vibTxt"
            }
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.BELL,
                "Tamamlanma Bildirişi & Səsi",
                completeSummary,
                if (simStatus.routeCompleteAlert) "${simStatus.routeCompleteVolumePct}%" else "Sönülü",
                if (simStatus.routeCompleteAlert) palette.accent else palette.textMuted
            ) { cb.onOpenCompleteAlertConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.EXTERNAL,
                "Xarici API (ADB / Tasker)",
                "am broadcast ilə kənardan koordinat təyini və dayandırma",
                if (simStatus.externalApiEnabled) "Açıq" else "Sönülü",
                if (simStatus.externalApiEnabled) palette.accent else palette.textMuted
            ) { cb.onOpenExternalApiConfig() })
        })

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
            grp.addView(UiKit.makeToggleRow(
                ctx, palette, AppIcon.SPARKLES,
                "Sistem mövzusuna uyğun",
                "Telefonun qaranlıq/açıq rejimini izləyir",
                checked = state.ui.followSystem
            ) { on -> cb.onSetFollowSystemTheme(on) })
            if (!state.ui.followSystem) {
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
                grp.addView(UiKit.makeToggleRow(
                    ctx, palette, if (isDark) AppIcon.MOON else AppIcon.SUN,
                    "Qaranlıq Mövzu",
                    "Qaranlıq rejimdə xəritə qatı avtomatik uyğunlaşır",
                    checked = isDark
                ) { on ->
                    cb.onToggleTheme(if (on) "dark" else "light")
                })
            }
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            val scale = cb.currentTextScale()
            val scaleName = TEXT_SCALES.firstOrNull { kotlin.math.abs(it.first - scale) < 0.01f }?.second ?: "Normal"
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.EDIT, "Mətn ölçüsü", "Bütün tətbiqdə yazıların ölçüsü", scaleName, palette.accent) {
                UiKit.showActionSheet(ctx, palette, "Mətn ölçüsü", "Seçimdən sonra ekran yenidən yüklənir",
                    TEXT_SCALES.map { (v, label) ->
                        val sel = kotlin.math.abs(v - scale) < 0.01f
                        UiKit.SheetAction(if (sel) AppIcon.CHECK else AppIcon.EDIT, label, "${(v * 100).toInt()}%",
                            if (sel) palette.accent else palette.textMuted) { if (!sel) cb.onSetTextScale(v) }
                    }, icon = AppIcon.EDIT)
            })
            // Shown whenever the dark theme can be active (chosen, or coming from the system).
            if (isDark || state.ui.followSystem) {
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
                grp.addView(UiKit.makeToggleRow(
                    ctx, palette, AppIcon.MOON,
                    "Saf qara (AMOLED)",
                    "Qaranlıq mövzuda fon tam qara olur, enerjiyə qənaət edir",
                    checked = state.ui.amoled
                ) { on -> cb.onSetAmoled(on) })
            }
            if (android.os.Build.VERSION.SDK_INT >= 31) {
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
                grp.addView(UiKit.makeToggleRow(
                    ctx, palette, AppIcon.SUN,
                    "Divar kağızı rəngləri",
                    "Material You: aksent rəngi divar kağızından götürülür",
                    checked = state.ui.dynamicColor
                ) { on -> cb.onSetDynamicColor(on) })
            }
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.LAYERS,
                "Xəritə Təchizatçısı",
                "Küçə və ya peyk xəritə mənbəyi",
                provName, palette.textMuted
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
                layerName, palette.textMuted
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
                engName, palette.accent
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
                googleStatus, if (state.ui.googleRoutesKey.isNotBlank()) palette.accent else palette.textMuted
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
                geminiStatus, if (state.ui.geminiKey.isNotBlank()) palette.accent else palette.textMuted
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
                "Stabil və ən sürətli modeli avtomatik seçir",
                modelLabel, palette.textMuted
            ) {
                val opts = mutableListOf(Triple("auto", "Avtomatik (Ən yaxşısı)", "Ən sürətli stabil Flash modeli seçir"))
                val preset = if (discoveredGeminiModels.isNotEmpty()) discoveredGeminiModels.take(5)
                else listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")
                for (m in preset) opts.add(Triple(m, m, "Əl ilə sabit seçim"))
                DialogViews.showSingleChoiceSheet(ctx, palette, "Gemini Modeli", "", opts, state.ui.geminiModel) {
                    cb.onSelectGeminiModel(it)
                }
            })
        })
    }

    private fun makeGroupBox(palette: ThemePalette, header: String, fill: (LinearLayout) -> Unit): LinearLayout =
        kit.makeGroupBox(palette, header, fill)
}
