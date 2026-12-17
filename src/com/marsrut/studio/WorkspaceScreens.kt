package com.marsrut.studio

import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.graphics.drawable.GradientDrawable
import android.widget.*

/** Actions emitted from the modern 2-tab workspace screens back to [MainActivity]. */
interface WorkspaceCallbacks {
    fun onOpenProfileManager()
    fun onOpenRoutesMap()
    fun onOpenMapForRoute(routeId: String)
    fun onOpenMapForShortcut(routeId: String)
    fun onStartInteractiveNewRoute()
    fun onCreateTemplateRoute()
    fun onOpenAiPlanner()
    fun onSetActiveRoute(routeId: String)
    fun onUndoRouteFromCard(routeId: String)
    fun onRenameRoute(routeId: String)
    fun onDuplicateRoute(routeId: String)
    fun onPickRouteColor(routeId: String)
    fun onDeleteRoute(routeId: String)
    fun onDeleteAllRoutes()
    fun onDeleteBatch(selectedIds: List<String>)

    fun onOpenBakFile()
    fun onOverwriteBakFile()
    fun onSaveAsBakFile()
    fun onSelectRouteEngine(engine: String)
    fun onGoogleRoutesKeyChanged(key: String)
    fun onGeminiKeyChanged(key: String)
    fun onVerifyGeminiKey(key: String, callback: (GeminiVerifyResult) -> Unit)
    fun onSelectGeminiModel(model: String)
    fun onToggleTheme(themeName: String)
    fun onSetFollowSystemTheme(enabled: Boolean)
    fun onSetDynamicColor(enabled: Boolean)
    fun onSetAmoled(enabled: Boolean)
    fun onSetRouteSort(mode: String)
    fun onDismissTip(id: String)
    fun onSetTextScale(scale: Float)
    fun currentTextScale(): Float
    fun onSelectMapProvider(provider: String)
    fun onSelectMapLayer(layerMode: String)

    // Simulation Engine Controls
    fun onStartRouteSimulation(routeId: String)
    fun onStartDefaultSimulation()
    fun onOpenNavPlanner()
    fun onOpenAddPointA()
    fun onSelectSavedPointA(lat: Double, lon: Double, label: String)
    fun onStartPointA(lat: Double, lon: Double, label: String)
    fun onOpenGoToBFromPointA(aLat: Double, aLon: Double, aLabel: String)
    fun onRenameSavedPointA(lat: Double, lon: Double, curName: String)
    fun onDeleteSavedPointsBatch(items: List<SavedLocationItem>)
    fun onPickSavedPointAOnMap(lat: Double, lon: Double, label: String)
    fun onPauseResumeSimulation()
    fun onStopSimulation()
    fun onToggleJoystick()
    fun onQuickTeleport()
    fun onToggleRepeatLoop()
    fun onOpenCompleteAlertConfig()
    fun onOpenActiveLiveTarget()
    fun onSelectEngineRunMode(mode: String)
    fun onOpenTargetAppsPicker()
    fun onOpenSpeedRepeatConfig()
    fun onInstantSpeedChanged(speedKmh: Double, commitToDisk: Boolean)
    fun onOpenAntiDriftConfig()
    fun onOpenStepSpoofConfig()
    fun onOpenWifiCellConfig()
    fun onOpenExternalApiConfig()
    fun onOpenBackgroundProtectionConfig()
    fun onRefreshEngineStatus()
    fun onRequestRootAccess()
}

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
    private var currentTab = 0 // 0 = Konum, 1 = Marşrutlar, 2 = Fayl (.bak), 3 = Ayarlar
    private var batchMode = false
    private val selectedBatchIds = mutableSetOf<String>()
    private var locBatchMode = false
    private val selectedLocKeys = mutableSetOf<String>()
    private var locSearchQuery = ""
    private var routeSearchQuery = ""
    // Last item sets that were animated in; cards only stagger in when the set changes,
    // not on every re-render (batch toggles, telemetry ticks, typing).
    private var lastAnimatedRouteIds: List<String>? = null
    private var lastAnimatedLocKeys: List<String>? = null

    /** Height of every control in the top bar (menu, chips, selection toggle). */
    private val TOP_CTRL = 40f

    private val TEXT_SCALES = listOf(0.9f to "Kiçik", 1.0f to "Normal", 1.15f to "Böyük", 1.3f to "Çox böyük")

    private val ROUTE_SORTS = listOf(
        Triple("manual", "Əlavə sırası", "Marşrutların yaradıldığı və ya idxal olunduğu sıra"),
        Triple("name", "Ad (A–Z)", "Əlifba sırası ilə"),
        Triple("distance", "Məsafə", "Ən uzundan ən qısaya"),
        Triple("points", "Nöqtə sayı", "Ən çox nöqtəlidən aza")
    )

    /** True on first render or when [now] contains an item [before] did not (removals alone don't animate). */
    private fun hasNewItems(now: List<String>, before: List<String>?): Boolean =
        before == null || now.any { it !in before }
    private var locCardsContainer: LinearLayout? = null
    private var discoveredGeminiModels: List<String> = emptyList()
    private var lastUndoCounts: Map<String, Int> = emptyMap()
    private var lastSimStatus: SimUiStatus = SimUiStatus()
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private var lastRenderStructureKey = ""
    private var liveInfoTextView: TextView? = null
    private var liveProgressFill: View? = null
    private var liveProgressTrackWidth = 0
    private var liveSpeedChipTv: TextView? = null
    private var liveSpeedSeekBar: SeekBar? = null
    private var isDraggingSpeedSlider = false
    private var lastCardDurationSpeed = -1.0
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
    private val locBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val routesScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val routesBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val fileScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val fileBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val settingsScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val settingsBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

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
        elevation = UiKit.dpF(ctx, 18f)
    }

    private lateinit var fabCreate: FrameLayout

    private fun drawerWidthPx(): Int {
        val screenW = ctx.resources.displayMetrics.widthPixels
        return minOf(UiKit.dp(ctx, 296f), (screenW * 0.80f).toInt())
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

    fun exitLocationBatchModeIfActive(state: AppState): Boolean {
        if (!locBatchMode) return false
        locBatchMode = false
        selectedLocKeys.clear()
        lastRenderStructureKey = ""
        render(state, lastUndoCounts, lastSimStatus)
        return true
    }

    fun exitBatchModeIfActive(state: AppState): Boolean {
        if (!batchMode) return false
        batchMode = false
        selectedBatchIds.clear()
        lastRenderStructureKey = ""
        render(state, lastUndoCounts, lastSimStatus)
        return true
    }

    var onInternalTabTap: ((Int) -> Unit)? = null

    init {
        locScroll.addView(locBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        routesScroll.addView(routesBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        fileScroll.addView(fileBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        settingsScroll.addView(settingsBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentHost.addView(locScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(routesScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(fileScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        contentHost.addView(settingsScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        mainCol.addView(unifiedTopBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        mainCol.addView(topBarDivider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1))
        mainCol.addView(contentHost)
        rootView.addView(mainCol)

        fabCreate = FrameLayout(ctx).apply {
            isClickable = true
            isFocusable = true
            elevation = UiKit.dpF(ctx, 8f)
        }
        UiKit.attachPressSpring(fabCreate, 0.91f)
        val fabSz = UiKit.dp(ctx, 56f)
        rootView.addView(fabCreate, FrameLayout.LayoutParams(fabSz, fabSz, Gravity.BOTTOM or Gravity.END).apply {
            marginEnd = UiKit.dp(ctx, 18f)
            bottomMargin = UiKit.dp(ctx, 20f)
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
            lp.bottomMargin = UiKit.dp(ctx, 20f) + bottomPx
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
        val tabs = listOf(locScroll, routesScroll, fileScroll, settingsScroll)
        val incoming = tabs.getOrNull(tabIndex) ?: locScroll
        for (v in tabs) {
            if (v !== incoming) v.visibility = View.GONE
        }

        if (animate) {
            // Slide in from the side of travel: tabs to the right enter from the right.
            val dir = if (tabIndex >= fromTab) 1f else -1f
            incoming.alpha = 0f
            incoming.translationY = 0f
            incoming.translationX = dir * UiKit.dpF(ctx, 28f)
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
        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
        val structKey = buildString {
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
            append(batchMode).append('|').append(selectedBatchIds.size).append('|')
            append(locBatchMode).append('|').append(selectedLocKeys.size).append('|')
            append(selectedLocKeys.sumOf { it.hashCode() }).append('|')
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

        if (structKey == lastRenderStructureKey && currentTab <= 1) {
            updateLiveCommandCenterTelemetry(state, palette, prof, simStatus)
            return
        }
        lastRenderStructureKey = structKey

        renderUnifiedTopBar(state, prof, palette, simStatus)
        renderDrawer(state, prof, palette, simStatus)
        when (currentTab) {
            0 -> renderLocationTab(state, palette, prof, simStatus, favLocations)
            1 -> renderRoutesTab(state, palette, undoCounts, simStatus)
            2 -> renderFileTab(palette, prof)
            else -> renderSettingsTab(state, palette, simStatus)
        }
        renderFab(state, palette)
    }

    private fun speedProfileShortName(profCode: String): String = when (profCode) {
        "dynamic" -> "Dinamik"
        "walk" -> "Piyada"
        "fixed" -> "Sabit"
        else -> "Şəhər"
    }

    private fun formatSpeedBadgeText(settings: SimProfileSettings, speedKmh: Double = settings.workingSpeed): String {
        val m = speedProfileShortName(settings.speedProfile)
        return "$m · ${"%.0f".format(java.util.Locale.US, speedKmh)} km/s"
    }

    private fun updateLiveCommandCenterTelemetry(state: AppState, palette: ThemePalette, prof: ProfileWorkspace, simStatus: SimUiStatus) {
        liveInfoTextView?.text = buildCommandCenterDesc(prof, simStatus)
        if (!isDraggingSpeedSlider) {
            val spd = prof.settings.workingSpeed.toInt().coerceIn(1, 160)
            liveSpeedChipTv?.text = formatSpeedBadgeText(prof.settings)
            val sb = liveSpeedSeekBar
            if (sb != null && sb.progress != spd - 1) {
                sb.progress = spd - 1
            }
            if (currentTab == 1 && kotlin.math.abs(lastCardDurationSpeed - prof.settings.workingSpeed) >= 0.5) {
                rebuildRouteCardsContainer(state, palette, prof, lastUndoCounts)
            }
        }
        val fill = liveProgressFill
        if (fill != null && simStatus.routePlaying && simStatus.routeTotalM > 0.5) {
            val frac = (simStatus.routeDoneM / simStatus.routeTotalM).coerceIn(0.0, 1.0).toFloat()
            val parentW = (fill.parent as? View)?.width ?: liveProgressTrackWidth
            if (parentW > 0) {
                liveProgressTrackWidth = parentW
                val lp = fill.layoutParams
                lp.width = maxOf(UiKit.dp(ctx, 4f), (parentW * frac).toInt())
                fill.layoutParams = lp
            }
        }
    }

    private fun buildEngineTag(simStatus: SimUiStatus): String {
        val isErr = simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active
        return when {
            isErr -> "İnjeksiya Xətası"
            simStatus.hookMode == 2 && simStatus.selinuxLabel.isNotBlank() -> "Native Root · ${simStatus.selinuxLabel}"
            simStatus.hookMode == 2 -> "Native Root"
            simStatus.hookActive -> "LSPosed"
            simStatus.rootUidGranted -> "Root UID 0"
            else -> "GPS Mühərriki"
        }
    }

    private fun buildCommandCenterDesc(prof: ProfileWorkspace, simStatus: SimUiStatus): String {
        val prefix = buildEngineTag(simStatus)
        val detail = when {
            simStatus.mockDenied && simStatus.injectError.isNotBlank() -> simStatus.injectError
            simStatus.routePlaying && simStatus.activeRouteName.isNotBlank() ->
                "${BakCodec.formatDistance(simStatus.routeDoneM)} / ${BakCodec.formatDistance(simStatus.routeTotalM)} · ${"%.0f".format(java.util.Locale.US, simStatus.speedMs * 3.6)} km/s"
            simStatus.active ->
                "%.6f, %.6f · Sabit nöqtə işləyir".format(java.util.Locale.US, simStatus.lat, simStatus.lon)
            simStatus.joystickVisible -> "Üzən Joystick açıqdır"
            currentTab == 0 ->
                "%.6f, %.6f · Sabit başlamağa hazırdır".format(java.util.Locale.US, simStatus.fixedALat, simStatus.fixedALon)
            else -> {
                val selRoute = prof.routes.firstOrNull { it.id == prof.activeRouteId } ?: prof.routes.firstOrNull()
                if (selRoute != null) "Seçilmiş: ${selRoute.name}"
                else "%.5f, %.5f · Başlamağa hazırdır".format(java.util.Locale.US, simStatus.lat, simStatus.lon)
            }
        }
        return if (simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active) detail else "$prefix · $detail"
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
            setImageDrawable(VectorIconDrawable(AppIcon.PLUS, 0xFFFFFFFF.toInt(), 2.4f))
        }, FrameLayout.LayoutParams(UiKit.dp(ctx, 26f), UiKit.dp(ctx, 26f), Gravity.CENTER))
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
            val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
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
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(ctx, TOP_CTRL)).apply { marginEnd = UiKit.dp(ctx, 8f) }
        )
        unifiedTopBar.addView(
            UiKit.makeCircleIconButton(
                ctx, palette, if (isSelectionMode) AppIcon.CLOSE else AppIcon.LIST_CHECK, TOP_CTRL,
                if (isSelectionMode) palette.accent else palette.cardElevated,
                if (isSelectionMode) 0xFFFFFFFF.toInt() else palette.textMuted,
                if (isSelectionMode) 0 else palette.border
            ) {
                onToggleSelection()
                render(state, lastUndoCounts)
            }.apply { contentDescription = if (isSelectionMode) "Seçimi bitir" else "Çoxlu seçim" },
            LinearLayout.LayoutParams(UiKit.dp(ctx, TOP_CTRL), UiKit.dp(ctx, TOP_CTRL))
        )
    }

    private fun renderUnifiedTopBar(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        unifiedTopBar.removeAllViews()
        unifiedTopBar.setBackgroundColor(palette.surface)
        unifiedTopBar.elevation = UiKit.dpF(ctx, 3f)
        unifiedTopBar.setPadding(
            UiKit.dp(ctx, 12f),
            topInsetPx + UiKit.dp(ctx, 8f),
            UiKit.dp(ctx, 14f),
            UiKit.dp(ctx, 9f)
        )
        topBarDivider.setBackgroundColor(palette.border)

        unifiedTopBar.addView(
            UiKit.makeCircleIconButton(ctx, palette, AppIcon.MENU, TOP_CTRL, palette.cardElevated, palette.text, palette.border) {
                openDrawer()
            },
            LinearLayout.LayoutParams(UiKit.dp(ctx, TOP_CTRL), UiKit.dp(ctx, TOP_CTRL)).apply { marginEnd = UiKit.dp(ctx, 12f) }
        )

        val (secTitle, secSub) = when (currentTab) {
            0 -> "Konum" to "Sabit A nöqtəsi və Ünvana Get"
            1 -> "Marşrutlar" to "${prof.name} · ${prof.routes.size} marşrut"
            2 -> "Fayl (.bak)" to "${prof.name} · ${prof.lastBakName}"
            else -> "Ayarlar" to "Mühərrik, GPS, səs və xəritə"
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(ctx, 8f)
            }
        }
        titleCol.addView(TextView(ctx).apply {
            text = secTitle
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(ctx).apply {
            text = secSub
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        unifiedTopBar.addView(titleCol)

        when (currentTab) {
            0 -> {
                val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
                val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
                val curLabel = simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
                addTopBarMapAndBatchControls(
                    palette = palette,
                    state = state,
                    isSelectionMode = locBatchMode,
                    onOpenMap = { cb.onPickSavedPointAOnMap(curLat, curLon, curLabel) },
                    onToggleSelection = {
                        locBatchMode = !locBatchMode
                        if (!locBatchMode) selectedLocKeys.clear()
                    }
                )
            }
            1 -> {
                addTopBarMapAndBatchControls(
                    palette = palette,
                    state = state,
                    isSelectionMode = batchMode,
                    onOpenMap = { cb.onOpenRoutesMap() },
                    onToggleSelection = {
                        batchMode = !batchMode
                        if (!batchMode) selectedBatchIds.clear()
                    }
                )
            }
            2 -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Fayl Aç", AppIcon.OPEN_FILE, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onOpenBakFile()
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(ctx, TOP_CTRL))
                )
            }
            else -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Yoxla", AppIcon.SHIELD, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onRefreshEngineStatus()
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(ctx, TOP_CTRL))
                )
            }
        }
    }

    private fun renderDrawer(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        drawerScrim.setBackgroundColor(palette.overlayScrim)
        drawerPanel.removeAllViews()
        drawerPanel.setBackgroundColor(palette.surface)
        drawerPanel.setPadding(
            UiKit.dp(ctx, 14f),
            topInsetPx + UiKit.dp(ctx, 14f),
            UiKit.dp(ctx, 14f),
            bottomInsetPx + UiKit.dp(ctx, 12f)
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
            setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f))
        }
        val brandRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        brandRow.addView(FrameLayout(ctx).apply {
            background = UiKit.gradientBox(ctx, UiKit.readableUnderWhite(palette.accent, 3.0), 12f)
            UiKit.applyShadow(this, palette.accent, 3f)
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.ROUTES, 0xFFFFFFFF.toInt(), 2.2f))
            }, FrameLayout.LayoutParams(UiKit.dp(ctx, 20f), UiKit.dp(ctx, 20f), Gravity.CENTER))
        }, LinearLayout.LayoutParams(UiKit.dp(ctx, 36f), UiKit.dp(ctx, 36f)).apply { marginEnd = UiKit.dp(ctx, 11f) })
        brandRow.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = UiKit.font(Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        if (simStatus.active) {
            brandRow.addView(UiKit.makeBadge(ctx, if (simStatus.routePaused) "FASİLƏ" else "İŞLƏYİR", palette.accent, 0xFFFFFFFF.toInt(), 99f))
        }
        headerCard.addView(brandRow)
        headerCard.addView(TextView(ctx).apply {
            text = engineSummary
            setTextColor(if (simStatus.hookActive || simStatus.active) palette.accent else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(UiKit.dp(ctx, 47f), 0, 0, UiKit.dp(ctx, 12f))
        })

        // Profile Switcher inside Drawer Header
        val profRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.card, palette.ripple, UiKit.RADIUS_MD, palette.border, 1f)
            setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 9f))
            isClickable = true
            isFocusable = true
            // Round avatar with the profile's initials (first letters of up to two words).
            val initials = prof.name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
                .take(2).joinToString("") { it.first().uppercase(java.util.Locale("az")) }.ifEmpty { "?" }
            addView(TextView(ctx).apply {
                text = initials
                setTextColor(palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = UiKit.font(Typeface.BOLD)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(UiKit.withAlpha(palette.accent, 0x26))
                    setStroke(UiKit.dp(ctx, 1f), UiKit.withAlpha(palette.accent, 0x59))
                }
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 34f), UiKit.dp(ctx, 34f)).apply { marginEnd = UiKit.dp(ctx, 10f) })
            addView(LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(ctx).apply {
                    text = prof.name
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = UiKit.font(Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                addView(TextView(ctx).apply {
                    text = "Profil · ${prof.routes.size} marşrut"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_DOWN, palette.textMuted, 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f)))
            setOnClickListener {
                closeDrawer()
                cb.onOpenProfileManager()
            }
        }
        headerCard.addView(profRow)
        drawerPanel.addView(headerCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = UiKit.dp(ctx, 14f)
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
                setPadding(0, UiKit.dp(ctx, 8f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 8f))
                isClickable = true
                isFocusable = true
                // Accent bar marks the current tab.
                addView(View(ctx).apply {
                    background = UiKit.roundBox(ctx, if (sel) palette.accent else Color.TRANSPARENT, UiKit.RADIUS_PILL)
                }, LinearLayout.LayoutParams(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 24f)).apply { marginEnd = UiKit.dp(ctx, 8f) })
                addView(FrameLayout(ctx).apply {
                    background = if (sel) UiKit.gradientBox(ctx, UiKit.readableUnderWhite(palette.accent, 3.0), 11f)
                        else UiKit.roundBox(ctx, palette.cardElevated, 11f, palette.border, 1f)
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, if (sel) 0xFFFFFFFF.toInt() else tint, 2.1f))
                    }, FrameLayout.LayoutParams(UiKit.dp(ctx, 19f), UiKit.dp(ctx, 19f), Gravity.CENTER))
                }, LinearLayout.LayoutParams(UiKit.dp(ctx, 36f), UiKit.dp(ctx, 36f)).apply { marginEnd = UiKit.dp(ctx, 12f) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(ctx).apply {
                        text = title
                        setTextColor(if (sel) palette.accent else palette.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                        typeface = UiKit.font(if (sel) Typeface.BOLD else Typeface.NORMAL)
                    })
                    addView(TextView(ctx).apply {
                        text = sub
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        maxLines = 1
                        ellipsize = TextUtils.TruncateAt.END
                    })
                })
                setOnClickListener {
                    closeDrawer()
                    if (currentTab != idx) onInternalTabTap?.invoke(idx)
                }
            }
        }
        val itemLp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = UiKit.dp(ctx, 4f)
        }
        navList.addView(makeDrawerItem(0, "Konum", "Sabit A nöqtəsi və B ünvanı", AppIcon.GPS), itemLp)
        navList.addView(makeDrawerItem(1, "Marşrutlar", "${prof.routes.size} marşrut · xəritə redaktoru", AppIcon.ROUTES), itemLp)
        navList.addView(makeDrawerItem(2, "Fayl (.bak)", "Ehtiyat faylı aç və saxla", AppIcon.FOLDER), itemLp)
        navList.addView(makeDrawerItem(3, "Ayarlar", "Root/LSPosed, sürət, səs, xəritə", AppIcon.TOOLS), itemLp)

        val navScroll = ScrollView(ctx).apply {
            addView(navList)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }
        drawerPanel.addView(navScroll)

    }

    // Shared Live Control Card (Identical layout & emerald theme in both Konum and Marşrutlar)
    private fun buildUnifiedLiveCard(
        palette: ThemePalette,
        prof: ProfileWorkspace,
        simStatus: SimUiStatus,
        curLat: Double,
        curLon: Double,
        curLabel: String,
        isKonumSection: Boolean
    ): LinearLayout {
        liveInfoTextView = null
        liveProgressFill = null
        liveSpeedChipTv = null
        liveSpeedSeekBar = null
        val isErrorBanner = simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active
        val cardBg = when {
            isErrorBanner -> palette.dangerSoft
            simStatus.active || simStatus.joystickVisible -> palette.accentSoft
            else -> palette.card
        }
        val cardStroke = when {
            isErrorBanner -> palette.danger
            simStatus.active || simStatus.joystickVisible -> palette.accent
            else -> palette.border
        }
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, cardBg, 18f, cardStroke, if (simStatus.active || isErrorBanner) 1.2f else 0.8f)
            setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f))
        }

        val statusBadge = when {
            simStatus.active && simStatus.routePlaying && simStatus.routePaused -> "FASİLƏ"
            simStatus.active && simStatus.routePlaying -> "İŞLƏYİR"
            simStatus.active -> "İŞLƏYİR · SABİT"
            simStatus.joystickVisible -> "JOYSTICK"
            else -> "HAZIR"
        }
        val titleText = when {
            simStatus.active && simStatus.routePlaying && simStatus.activeRouteName.isNotBlank() -> simStatus.activeRouteName
            simStatus.active -> simStatus.fixedALabel.ifBlank { "Sabit Konum" }
            isKonumSection -> curLabel
            else -> prof.routes.firstOrNull { it.id == prof.activeRouteId }?.name
                ?: prof.routes.firstOrNull()?.name
                ?: "Konum Hazırdır"
        }

        val canOpenLiveMap = simStatus.active
        val topTapZone = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = canOpenLiveMap
            isFocusable = canOpenLiveMap
            setOnClickListener {
                if (canOpenLiveMap) cb.onOpenActiveLiveTarget()
            }
        }
        if (canOpenLiveMap) UiKit.attachPressSpring(topTapZone, 0.985f)

        val hdrRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dotColor = when {
            isErrorBanner -> palette.danger
            simStatus.active || simStatus.joystickVisible -> palette.accent
            simStatus.hookActive || simStatus.rootUidGranted -> palette.accent
            else -> palette.textMuted
        }
        val statusDot = View(ctx).apply {
            background = UiKit.roundBox(ctx, dotColor, 99f)
        }
        if (simStatus.active || simStatus.joystickVisible) UiKit.startPulseLoop(statusDot)
        hdrRow.addView(statusDot, LinearLayout.LayoutParams(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f)).apply {
            marginEnd = UiKit.dp(ctx, 7f)
        })
        hdrRow.addView(TextView(ctx).apply {
            text = titleText
            setTextColor(if (isErrorBanner) palette.danger else palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(ctx, 6f)
            }
        })
        hdrRow.addView(UiKit.makeBadge(
            ctx, statusBadge,
            if (simStatus.active) palette.accent else palette.cardElevated,
            if (simStatus.active) 0xFFFFFFFF.toInt() else palette.textMuted,
            99f
        ), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(ctx, 6f)
        })
        if (canOpenLiveMap) {
            hdrRow.addView(TextView(ctx).apply {
                text = "Xəritə"
                setTextColor(palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = UiKit.font(Typeface.BOLD)
                setPadding(0, 0, UiKit.dp(ctx, 2f), 0)
            })
            hdrRow.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_RIGHT, palette.accent, 2.2f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 13f), UiKit.dp(ctx, 13f)))
        }
        topTapZone.addView(hdrRow)

        val infoTv = TextView(ctx).apply {
            text = buildCommandCenterDesc(prof, simStatus)
            setTextColor(if (isErrorBanner) palette.danger else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 6f))
        }
        liveInfoTextView = infoTv
        topTapZone.addView(infoTv)
        card.addView(topTapZone)

        appendLiveProgressTrack(card, palette, simStatus)

        // Quick Utility Pill Row: 1-tap Loop Toggle | Speed Profile & Settings Sheet
        val quickPillsRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(ctx, 4f))
        }
        val loopOff = prof.settings.mockRepeatCount == 1
        val loopPillText = when {
            loopOff -> "Təkrar: Sönülü"
            prof.settings.mockRepeatCount < 0 -> "Təkrar: Sonsuz"
            else -> "Təkrar: ${prof.settings.mockRepeatCount}x"
        }
        quickPillsRow.addView(
            UiKit.makeChipButton(
                ctx, palette, loopPillText, AppIcon.REVERSE,
                if (loopOff) palette.surface else palette.accentSoft,
                if (loopOff) palette.textMuted else palette.accent,
                if (loopOff) palette.border else palette.accent,
                99f, 10f, 4.5f, 11.2f
            ) { cb.onToggleRepeatLoop() },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
        )
        val spdChip = UiKit.makeChipButton(
            ctx, palette, formatSpeedBadgeText(prof.settings), AppIcon.CAR,
            palette.surface, palette.accent, palette.border, 99f, 10f, 4.5f, 11.2f
        ) { cb.onOpenSpeedRepeatConfig() }
        liveSpeedChipTv = (spdChip.getChildAt(1) as? TextView)
        quickPillsRow.addView(spdChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        card.addView(quickPillsRow)

        appendInlineSpeedSlider(card, palette, prof)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
        val bLast = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        if (!simStatus.active) {
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Başlat", AppIcon.PLAY,
                palette.accent, 0xFFFFFFFF.toInt(), 0, 11f, 8f, 7.5f, 12f
            ) {
                if (isKonumSection) cb.onStartPointA(curLat, curLon, curLabel)
                else cb.onStartDefaultSimulation()
            }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Joystick", AppIcon.GPS,
                if (simStatus.joystickVisible) palette.accent else palette.surface,
                if (simStatus.joystickVisible) 0xFFFFFFFF.toInt() else palette.text,
                if (simStatus.joystickVisible) 0 else palette.border,
                11f, 8f, 7.5f, 12f
            ) { cb.onToggleJoystick() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Teleport", AppIcon.SHIELD,
                palette.surface, palette.text, palette.border, 11f, 8f, 7.5f, 12f
            ) { cb.onQuickTeleport() }, bLast)
        } else {
            if (simStatus.routePlaying) {
                btnRow.addView(UiKit.makeChipButton(
                    ctx, palette,
                    if (simStatus.routePaused) "Davam" else "Pauza",
                    if (simStatus.routePaused) AppIcon.PLAY else AppIcon.PAUSE,
                    palette.warningSoft, palette.warning, palette.warning, 11f, 6f, 7.5f, 11.5f
                ) { cb.onPauseResumeSimulation() }, bLp)
            }
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Dayandır", AppIcon.STOP,
                palette.danger, 0xFFFFFFFF.toInt(), 0, 11f, 6f, 7.5f, 11.5f
            ) { cb.onStopSimulation() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Joystick", AppIcon.GPS,
                if (simStatus.joystickVisible) palette.accent else palette.surface,
                if (simStatus.joystickVisible) 0xFFFFFFFF.toInt() else palette.text,
                if (simStatus.joystickVisible) 0 else palette.border,
                11f, 6f, 7.5f, 11.5f
            ) { cb.onToggleJoystick() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Teleport", AppIcon.SHIELD,
                palette.surface, palette.text, palette.border, 11f, 6f, 7.5f, 11.5f
            ) { cb.onQuickTeleport() }, bLast)
        }
        card.addView(btnRow)

        card.addView(
            UiKit.makeChipButton(
                ctx, palette, "Sabit A → B Ünvana Get", AppIcon.BRANCH,
                palette.surface, palette.accent, palette.accent,
                11f, 12f, 7.5f, 12.2f
            ) {
                if (isKonumSection) cb.onOpenGoToBFromPointA(curLat, curLon, curLabel)
                else cb.onOpenNavPlanner()
            },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 7f)
            }
        )
        return card
    }

    private fun appendLiveProgressTrack(card: LinearLayout, palette: ThemePalette, simStatus: SimUiStatus) {
        if (simStatus.active && simStatus.routePlaying && simStatus.routeTotalM > 0.5) {
            val track = FrameLayout(ctx).apply {
                background = UiKit.roundBox(ctx, palette.surface, 99f)
            }
            val frac = (simStatus.routeDoneM / simStatus.routeTotalM).coerceIn(0.0, 1.0).toFloat()
            val fill = View(ctx).apply {
                background = UiKit.roundBox(ctx, palette.accent, 99f)
            }
            val initW = maxOf(UiKit.dp(ctx, 4f), (UiKit.dp(ctx, 280f) * frac).toInt())
            track.addView(fill, FrameLayout.LayoutParams(initW, FrameLayout.LayoutParams.MATCH_PARENT))
            track.post {
                if (track.width > 0) {
                    liveProgressTrackWidth = track.width
                    val lp = fill.layoutParams
                    lp.width = maxOf(UiKit.dp(ctx, 4f), (track.width * frac).toInt())
                    fill.layoutParams = lp
                }
            }
            liveProgressFill = fill
            card.addView(track, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(ctx, 4f)).apply {
                bottomMargin = UiKit.dp(ctx, 7f)
            })
        }
    }

    private fun appendInlineSpeedSlider(card: LinearLayout, palette: ThemePalette, prof: ProfileWorkspace) {
        val sliderRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(ctx, 1f), 0, UiKit.dp(ctx, 8f))
        }
        sliderRow.addView(TextView(ctx).apply {
            text = "1"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        val curSpdInt = prof.settings.workingSpeed.toInt().coerceIn(1, 160)
        val spdSeek = UiKit.makeStyledSlider(
            ctx, palette, 1, 160, curSpdInt,
            palette.accent,
            onChanged = { newKmh ->
                isDraggingSpeedSlider = true
                liveSpeedChipTv?.text = formatSpeedBadgeText(prof.settings, newKmh.toDouble())
                cb.onInstantSpeedChanged(newKmh.toDouble(), false)
            },
            onStopTracking = { newKmh ->
                isDraggingSpeedSlider = false
                liveSpeedChipTv?.text = formatSpeedBadgeText(prof.settings, newKmh.toDouble())
                cb.onInstantSpeedChanged(newKmh.toDouble(), true)
            }
        )
        liveSpeedSeekBar = spdSeek
        sliderRow.addView(spdSeek, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginStart = UiKit.dp(ctx, 4f)
            marginEnd = UiKit.dp(ctx, 4f)
        })
        sliderRow.addView(TextView(ctx).apply {
            text = "160"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
        })
        card.addView(sliderRow)
    }

    // ---------------------------------------------------------------------
    // Section 0: Konum (Sabit A) + Ünvana Get (B)
    // ---------------------------------------------------------------------

    private data class BatchQuickAction(
        val label: String,
        val icon: AppIcon,
        val bgColor: Int,
        val textColor: Int,
        val borderColor: Int,
        val onClick: () -> Unit
    )

    private fun buildBatchSelectionBar(
        palette: ThemePalette,
        selectedCount: Int,
        totalCount: Int,
        onToggleAll: () -> Unit,
        onDeleteSelected: () -> Unit,
        singleActions: List<BatchQuickAction>
    ): LinearLayout {
        val batchOuter = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.cardElevated, 14f, palette.accent, 0.9f)
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 9f))
        }
        val topBatchRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topBatchRow.addView(TextView(ctx).apply {
            text = "$selectedCount seçilib"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            typeface = UiKit.font(Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topBatchRow.addView(
            UiKit.makeChipButton(
                ctx, palette,
                if (selectedCount == totalCount && totalCount > 0) "Heç biri" else "Hamısı",
                null, palette.surface, palette.text, 0, 9f, 9f, 5f, 12f
            ) { onToggleAll() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiKit.dp(ctx, 6f)
            }
        )
        if (selectedCount > 0) {
            topBatchRow.addView(
                UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 11.8f) {
                    onDeleteSelected()
                }
            )
        }
        batchOuter.addView(topBatchRow)

        if (selectedCount == 1 && singleActions.isNotEmpty()) {
            val singleRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
            }
            singleActions.forEachIndexed { idx, act ->
                val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    if (idx < singleActions.lastIndex) marginEnd = UiKit.dp(ctx, 6f)
                }
                singleRow.addView(
                    UiKit.makeChipButton(
                        ctx, palette, act.label, act.icon,
                        act.bgColor, act.textColor, act.borderColor,
                        9f, 7f, 5.5f, 11.2f
                    ) { act.onClick() },
                    lp
                )
            }
            batchOuter.addView(singleRow)
        }
        return batchOuter
    }

    private fun buildInlineSearchInput(
        palette: ThemePalette,
        hint: String,
        initialQuery: String,
        onQueryChanged: (String) -> Unit
    ): EditText {
        var current = initialQuery
        return UiKit.makeEditText(ctx, palette, hint, initialQuery).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            background = android.graphics.drawable.StateListDrawable().apply {
                addState(intArrayOf(android.R.attr.state_focused),
                    UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_PILL, palette.accent, 1.5f))
                addState(intArrayOf(), UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_PILL, palette.border, 1f))
            }
            minimumHeight = UiKit.dp(ctx, UiKit.HEIGHT_LG)
            setPadding(UiKit.dp(ctx, 16f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 9f))
            val icSz = UiKit.dp(ctx, 18f)
            setCompoundDrawablesRelative(
                VectorIconDrawable(AppIcon.SEARCH, palette.textMuted, 2.0f).apply { setBounds(0, 0, icSz, icSz) },
                null, null, null
            )
            compoundDrawablePadding = UiKit.dp(ctx, 10f)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val v = s?.toString() ?: ""
                    if (v != current) {
                        current = v
                        onQueryChanged(v)
                    }
                }
            })
        }
    }

    private fun buildSectionHeaderWithProfile(
        palette: ThemePalette,
        titleText: String,
        profileName: String
    ): LinearLayout {
        val secHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(ctx, 2f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 2f), UiKit.dp(ctx, 8f))
        }
        secHdr.addView(TextView(ctx).apply {
            text = titleText.uppercase(java.util.Locale("az"))
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.09f
            typeface = UiKit.font(Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        secHdr.addView(
            UiKit.makeChipButton(ctx, palette, profileName, AppIcon.USER, palette.card, palette.textMuted, palette.border, 99f, 9f, 4f, 11.2f) {
                cb.onOpenProfileManager()
            }
        )
        return secHdr
    }

    private fun buildUnifiedEmptyCard(
        palette: ThemePalette,
        icon: AppIcon,
        title: String,
        subtitle: String,
        ctaLabel: String? = null,
        onCta: (() -> Unit)? = null
    ): LinearLayout {
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_MD + 4f).apply {
                setStroke(UiKit.dp(ctx, 1.2f), palette.border, UiKit.dpF(ctx, 6f), UiKit.dpF(ctx, 5f))
            }
            setPadding(UiKit.dp(ctx, 22f), UiKit.dp(ctx, 30f), UiKit.dp(ctx, 22f), UiKit.dp(ctx, 28f))
            // Icon sits in a soft accent disc ringed by a faint halo.
            val halo = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(UiKit.withAlpha(palette.accent, 0x14))
                }
                addView(FrameLayout(ctx).apply {
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(UiKit.withAlpha(palette.accent, 0x26))
                        setStroke(UiKit.dp(ctx, 1f), UiKit.withAlpha(palette.accent, 0x40))
                    }
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, palette.accent, 1.9f))
                    }, FrameLayout.LayoutParams(UiKit.dp(ctx, 28f), UiKit.dp(ctx, 28f), Gravity.CENTER))
                }, FrameLayout.LayoutParams(UiKit.dp(ctx, 60f), UiKit.dp(ctx, 60f), Gravity.CENTER))
            }
            addView(halo, LinearLayout.LayoutParams(UiKit.dp(ctx, 84f), UiKit.dp(ctx, 84f)))
            addView(TextView(ctx).apply {
                text = title
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = UiKit.font(Typeface.BOLD)
                gravity = Gravity.CENTER
                setPadding(0, UiKit.dp(ctx, 12f), 0, UiKit.dp(ctx, 4f))
            })
            addView(TextView(ctx).apply {
                text = subtitle
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setLineSpacing(0f, 1.15f)
                gravity = Gravity.CENTER
                if (ctaLabel != null) setPadding(0, 0, 0, UiKit.dp(ctx, 16f))
            })
            if (ctaLabel != null && onCta != null) {
                addView(UiKit.makeChipButton(ctx, palette, ctaLabel, AppIcon.PLUS, palette.accent, 0xFFFFFFFF.toInt(), 0) {
                    onCta()
                })
            }
        }
    }

    private fun buildSelectableListCard(
        palette: ThemePalette,
        title: String,
        subtitle: String,
        icon: AppIcon,
        isRunning: Boolean,
        isSelected: Boolean,
        isBatchMode: Boolean,
        isBatchChecked: Boolean,
        extraBadgeText: String? = null,
        thumbPoints: List<RoutePoint>? = null,
        tagColor: Int = 0,
        onToggleBatch: () -> Unit,
        onShortTap: () -> Unit,
        onLongSelect: () -> Unit
    ): LinearLayout {
        val highlighted = isBatchChecked || isRunning || isSelected
        val stroke = if (highlighted) palette.accent else palette.border
        val bg = if (isRunning || isBatchChecked) palette.accentSoft else palette.card

        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, bg, palette.ripple, UiKit.RADIUS_MD + 2f,
                if (highlighted) UiKit.withAlpha(stroke, 0xB3) else stroke, if (highlighted) 1.4f else 1f)
            if (isRunning) UiKit.applyShadow(this, palette.accent, 3f)
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 12f))
            isClickable = true
            isFocusable = true
            isLongClickable = true
            setOnClickListener {
                if (isBatchMode) onToggleBatch() else onShortTap()
            }
            setOnLongClickListener { v ->
                v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                v.animate().cancel()
                v.scaleX = 1f
                v.scaleY = 1f
                onLongSelect()
                true
            }
        }
        UiKit.attachPressSpring(card, 0.985f)

        if (isBatchMode) {
            // Round selection mark: outlined ring when unchecked, filled accent disc with check when checked.
            val mark = FrameLayout(ctx).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    if (isBatchChecked) setColor(palette.accent)
                    else setStroke(UiKit.dp(ctx, 2f), palette.textMuted)
                }
                if (isBatchChecked) {
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(AppIcon.CHECK, 0xFFFFFFFF.toInt(), 3f))
                    }, FrameLayout.LayoutParams(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f), Gravity.CENTER))
                }
                isClickable = true
                setOnClickListener { onToggleBatch() }
            }
            card.addView(mark, LinearLayout.LayoutParams(UiKit.dp(ctx, 24f), UiKit.dp(ctx, 24f)).apply {
                marginStart = UiKit.dp(ctx, 6f)
                marginEnd = UiKit.dp(ctx, 14f)
            })
        } else {
            val iconActive = isRunning || isSelected
            // Active items get a solid gradient tile; idle ones a soft tinted tile in the accent hue.
            val tint = if (tagColor != 0) tagColor else palette.accent
            val indicator = FrameLayout(ctx).apply {
                background = if (iconActive) UiKit.gradientBox(ctx, UiKit.readableUnderWhite(tint, 3.0), 13f)
                    else UiKit.roundBox(ctx, UiKit.withAlpha(tint, 0x1F), 13f, UiKit.withAlpha(tint, 0x2E), 1f)
                // Routes show a miniature of their own shape; anything else (or a degenerate route) the icon.
                val thumb = thumbPoints?.let {
                    if (iconActive) RouteThumbDrawable(it, 0xFFFFFFFF.toInt(), 0xCCFFFFFF.toInt(), 0xFFFFFFFF.toInt(), ctx.resources.displayMetrics.density)
                    else RouteThumbDrawable(it, UiKit.shade(tint, 0.25f), tint, palette.danger, ctx.resources.displayMetrics.density)
                }?.takeIf { it.isDrawable }
                if (thumb != null) {
                    addView(ImageView(ctx).apply { setImageDrawable(thumb) },
                        FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                } else {
                    addView(ImageView(ctx).apply {
                        setImageDrawable(VectorIconDrawable(icon, if (iconActive) 0xFFFFFFFF.toInt() else tint, 2.0f))
                    }, FrameLayout.LayoutParams(UiKit.dp(ctx, 20f), UiKit.dp(ctx, 20f), Gravity.CENTER))
                }
            }
            val tileSz = UiKit.dp(ctx, if (thumbPoints != null) 48f else 42f)
            card.addView(indicator, LinearLayout.LayoutParams(tileSz, tileSz).apply {
                marginEnd = UiKit.dp(ctx, 12f)
            })
        }

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val titleLine = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        titleLine.addView(TextView(ctx).apply {
            text = title
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        when {
            isRunning -> {
                val b = UiKit.makeBadge(ctx, "İŞLƏYİR", palette.accent, 0xFFFFFFFF.toInt(), 99f)
                UiKit.startPulseLoop(b)
                titleLine.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginStart = UiKit.dp(ctx, 6f)
                })
            }
            isSelected -> {
                titleLine.addView(
                    UiKit.makeBadge(ctx, "SEÇİLMİŞ", palette.cardElevated, palette.accent, 99f),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    }
                )
            }
            !extraBadgeText.isNullOrBlank() -> {
                titleLine.addView(
                    UiKit.makeBadge(ctx, extraBadgeText, palette.warningSoft, palette.warning, 99f),
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    }
                )
            }
        }
        col.addView(titleLine)
        col.addView(TextView(ctx).apply {
            text = subtitle
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, UiKit.dp(ctx, 3f), 0, 0)
        })
        card.addView(col)
        if (!isBatchMode) {
            // Trailing chevron signals the card opens something on tap.
            card.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_RIGHT, UiKit.withAlpha(palette.textMuted, 0xB3), 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 18f), UiKit.dp(ctx, 18f)).apply { marginStart = UiKit.dp(ctx, 8f) })
        }
        return card
    }

    private fun renderLocationTab(
        state: AppState,
        palette: ThemePalette,
        prof: ProfileWorkspace,
        simStatus: SimUiStatus,
        favLocations: List<SavedLocationItem>
    ) {
        locBody.removeAllViews()
        locBody.setPadding(
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 14f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 96f) + bottomInsetPx
        )

        val curLat = if (simStatus.hasFixedA) simStatus.fixedALat else simStatus.lat
        val curLon = if (simStatus.hasFixedA) simStatus.fixedALon else simStatus.lon
        val curLabel = if (simStatus.active && simStatus.routePlaying && simStatus.activeRouteName.isNotBlank()) {
            simStatus.activeRouteName
        } else {
            simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
        }

        val heroCard = buildUnifiedLiveCard(palette, prof, simStatus, curLat, curLon, curLabel, isKonumSection = true)
        locBody.addView(heroCard)

        val missingBgPerms = !simStatus.batteryOptIgnored || !simStatus.bgLocationGranted || !simStatus.notifGranted
        if (missingBgPerms) {
            val warnCard = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.rippleBox(ctx, palette.warningSoft, palette.ripple, 14f, palette.warning, 0.9f)
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 9f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 9f))
                isClickable = true
                isFocusable = true
                setOnClickListener { cb.onOpenBackgroundProtectionConfig() }
            }
            warnCard.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.SHIELD, palette.warning, 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 18f), UiKit.dp(ctx, 18f)).apply { marginEnd = UiKit.dp(ctx, 9f) })
            warnCard.addView(TextView(ctx).apply {
                text = "Arxa fonda bağlanmamaq üçün batareya & icazələri aktiv edin"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = UiKit.font(Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
            })
            warnCard.addView(UiKit.makeBadge(ctx, "Aç", palette.warning, 0xFFFFFFFF.toInt(), 99f))
            locBody.addView(warnCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        }

        val favKeys = favLocations.map { locKey(it.lat, it.lon) }.toSet()
        selectedLocKeys.retainAll(favKeys)
        if (favLocations.isEmpty()) {
            locBatchMode = false
            selectedLocKeys.clear()
        }

        if (locBatchMode) {
            val chosenItems = favLocations.filter { selectedLocKeys.contains(locKey(it.lat, it.lon)) }
            val singleItem = if (selectedLocKeys.size == 1) chosenItems.firstOrNull() else null
            val singleActions = if (singleItem != null) {
                listOf(
                    BatchQuickAction("Adını Dəyiş", AppIcon.EDIT, palette.surface, palette.text, palette.border) {
                        locBatchMode = false
                        selectedLocKeys.clear()
                        cb.onRenameSavedPointA(singleItem.lat, singleItem.lon, singleItem.name)
                    },
                    BatchQuickAction("B-yə Get", AppIcon.BRANCH, palette.accentSoft, palette.accent, palette.accent) {
                        locBatchMode = false
                        selectedLocKeys.clear()
                        cb.onOpenGoToBFromPointA(singleItem.lat, singleItem.lon, singleItem.name)
                    },
                    BatchQuickAction("Xəritə", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                        locBatchMode = false
                        selectedLocKeys.clear()
                        cb.onPickSavedPointAOnMap(singleItem.lat, singleItem.lon, singleItem.name)
                    }
                )
            } else emptyList()

            locBody.addView(
                buildBatchSelectionBar(
                    palette = palette,
                    selectedCount = selectedLocKeys.size,
                    totalCount = favLocations.size,
                    onToggleAll = {
                        if (selectedLocKeys.size == favLocations.size) selectedLocKeys.clear()
                        else selectedLocKeys.addAll(favKeys)
                        render(state, lastUndoCounts)
                    },
                    onDeleteSelected = { cb.onDeleteSavedPointsBatch(chosenItems) },
                    singleActions = singleActions
                ),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(ctx, 10f)
                }
            )
        }

        if (favLocations.size >= 5) {
            locBody.addView(
                buildInlineSearchInput(palette, "Konum axtar...", locSearchQuery) { q ->
                    locSearchQuery = q
                    rebuildLocationCardsContainer(state, palette, simStatus)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(ctx, 10f)
                }
            )
        } else {
            locSearchQuery = ""
        }

        locBody.addView(buildSectionHeaderWithProfile(palette, "SAXLANMIŞ A NÖQTƏLƏRİ (${favLocations.size})", prof.name))

        locCardsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        locBody.addView(locCardsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        rebuildLocationCardsContainer(state, palette, simStatus)
    }

    private fun rebuildLocationCardsContainer(
        state: AppState,
        palette: ThemePalette,
        simStatus: SimUiStatus
    ) {
        val host = locCardsContainer ?: return
        host.removeAllViews()
        val favLocations = simStatus.savedLocations
        val q = locSearchQuery.trim().lowercase()
        val filtered = if (q.isEmpty()) favLocations else favLocations.filter {
            it.name.lowercase().contains(q) || locKey(it.lat, it.lon).contains(q)
        }

        if (filtered.isEmpty()) {
            val emptyBox = if (q.isNotEmpty()) {
                buildUnifiedEmptyCard(
                    palette, AppIcon.GPS,
                    "Axtarışa uyğun konum tapılmadı",
                    "Başqa ad və ya koordinat yoxlayın."
                )
            } else {
                buildUnifiedEmptyCard(
                    palette, AppIcon.GPS,
                    "Hələ saxlanmış sabit A nöqtəsi yoxdur",
                    "Sabit durmaq istədiyiniz ünvanı əlavə edin, sonra Başlat və ya B ünvanına keçid edin.",
                    "Sabit A Əlavə Et"
                ) { cb.onOpenAddPointA() }
            }
            host.addView(emptyBox)
            return
        }

        val added = ArrayList<View>()
        for (item in filtered) {
            val k = locKey(item.lat, item.lon)
            val isCurrentFixed = simStatus.active &&
                !simStatus.routePlaying &&
                kotlin.math.abs(simStatus.lat - item.lat) < 0.0002 &&
                kotlin.math.abs(simStatus.lon - item.lon) < 0.0002
            val isPrefSelected = simStatus.hasFixedA &&
                kotlin.math.abs(simStatus.fixedALat - item.lat) < 0.0002 &&
                kotlin.math.abs(simStatus.fixedALon - item.lon) < 0.0002
            val isBatchChecked = locBatchMode && selectedLocKeys.contains(k)

            val rowCard = buildSelectableListCard(
                palette = palette,
                title = item.name.ifBlank { "Sabit A" },
                subtitle = "%.5f, %.5f".format(java.util.Locale.US, item.lat, item.lon),
                icon = AppIcon.GPS,
                isRunning = isCurrentFixed,
                isSelected = isPrefSelected,
                isBatchMode = locBatchMode,
                isBatchChecked = isBatchChecked,
                onToggleBatch = {
                    if (selectedLocKeys.contains(k)) selectedLocKeys.remove(k)
                    else selectedLocKeys.add(k)
                    render(state, lastUndoCounts)
                },
                onShortTap = { cb.onSelectSavedPointA(item.lat, item.lon, item.name) },
                onLongSelect = {
                    if (!locBatchMode) {
                        locBatchMode = true
                        selectedLocKeys.clear()
                    }
                    if (!selectedLocKeys.contains(k)) selectedLocKeys.add(k)
                    render(state, lastUndoCounts)
                }
            )
            host.addView(rowCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 8f)
            })
            added.add(rowCard)
        }
        val keys = filtered.map { locKey(it.lat, it.lon) }
        if (q.isEmpty() && hasNewItems(keys, lastAnimatedLocKeys)) UiKit.staggerIn(added)
        if (q.isEmpty()) lastAnimatedLocKeys = keys
    }

    // ---------------------------------------------------------------------
    // Section 1: Marşrutlar + Unified Live Card + '...' Menu + FAB
    // ---------------------------------------------------------------------

    private fun renderRoutesTab(state: AppState, palette: ThemePalette, undoCounts: Map<String, Int>, simStatus: SimUiStatus) {
        routesBody.removeAllViews()
        routesBody.setPadding(
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 14f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 96f) + bottomInsetPx
        )

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
        selectedBatchIds.retainAll(prof.routes.map { it.id }.toSet())
        if (prof.routes.isEmpty()) {
            batchMode = false
            selectedBatchIds.clear()
        }

        val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
        val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
        val curLabel = simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
        val heroCard = buildUnifiedLiveCard(palette, prof, simStatus, curLat, curLon, curLabel, isKonumSection = false)
        routesBody.addView(heroCard)

        if (batchMode) {
            val singleRoute = if (selectedBatchIds.size == 1) prof.routes.firstOrNull { it.id == selectedBatchIds.first() } else null
            val singleActions = if (singleRoute != null) {
                val rId = singleRoute.id
                val rActive = rId == prof.activeRouteId
                val rUndo = undoCounts[rId] ?: 0
                val rPlaying = lastSimStatus.active && lastSimStatus.routePlaying && lastSimStatus.activeRouteId == rId
                listOf(
                    BatchQuickAction("Xəritə", AppIcon.GPS, palette.infoSoft, palette.info, palette.info) {
                        batchMode = false
                        selectedBatchIds.clear()
                        cb.onOpenMapForRoute(rId)
                    },
                    BatchQuickAction("Adını Dəyiş", AppIcon.EDIT, palette.surface, palette.text, palette.border) {
                        batchMode = false
                        selectedBatchIds.clear()
                        cb.onRenameRoute(rId)
                    },
                    BatchQuickAction("Daha çox", AppIcon.MORE, palette.accentSoft, palette.accent, palette.accent) {
                        batchMode = false
                        selectedBatchIds.clear()
                        render(state, lastUndoCounts)
                        DialogViews.showRouteCardOverflowSheet(ctx, palette, singleRoute, rActive, rUndo, rPlaying) { action ->
                            when (action) {
                                RouteCardMenuAction.TOGGLE_SIM ->
                                    if (rPlaying) cb.onStopSimulation() else cb.onStartRouteSimulation(rId)
                                RouteCardMenuAction.OPEN_MAP -> cb.onOpenMapForRoute(rId)
                                RouteCardMenuAction.SET_ACTIVE -> cb.onSetActiveRoute(rId)
                                RouteCardMenuAction.OPEN_SHORTCUT -> cb.onOpenMapForShortcut(rId)
                                RouteCardMenuAction.UNDO -> cb.onUndoRouteFromCard(rId)
                                RouteCardMenuAction.RENAME -> cb.onRenameRoute(rId)
                                RouteCardMenuAction.DUPLICATE -> cb.onDuplicateRoute(rId)
                                RouteCardMenuAction.COLOR -> cb.onPickRouteColor(rId)
                                RouteCardMenuAction.DELETE -> cb.onDeleteRoute(rId)
                            }
                        }
                    }
                )
            } else emptyList()

            routesBody.addView(
                buildBatchSelectionBar(
                    palette = palette,
                    selectedCount = selectedBatchIds.size,
                    totalCount = prof.routes.size,
                    onToggleAll = {
                        if (selectedBatchIds.size == prof.routes.size) selectedBatchIds.clear()
                        else selectedBatchIds.addAll(prof.routes.map { it.id })
                        render(state, lastUndoCounts)
                    },
                    onDeleteSelected = { cb.onDeleteBatch(selectedBatchIds.toList()) },
                    singleActions = singleActions
                ),
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(ctx, 10f)
                }
            )
        }

        if (prof.routes.size >= 3) {
            // Search (5+ routes) and a sort chip share one row.
            val tools = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            if (prof.routes.size >= 5) {
                tools.addView(
                    buildInlineSearchInput(palette, "Marşrut axtar...", routeSearchQuery) { q ->
                        routeSearchQuery = q
                        rebuildRouteCardsContainer(state, palette, prof, lastUndoCounts)
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 8f) }
                )
            } else {
                routeSearchQuery = ""
                tools.addView(View(ctx), LinearLayout.LayoutParams(0, 1, 1f))
            }
            val sortName = ROUTE_SORTS.firstOrNull { it.first == state.ui.routeSort }?.second ?: "Əlavə sırası"
            tools.addView(UiKit.makeChipButton(ctx, palette, sortName, AppIcon.LIST_CHECK, palette.card, palette.text, palette.border, 99f, 12f, 8f, 13f) {
                UiKit.showActionSheet(ctx, palette, "Sıralama", "Marşrutlar siyahısının düzülüşü",
                    ROUTE_SORTS.map { (mode, label, sub) ->
                        UiKit.SheetAction(if (mode == state.ui.routeSort) AppIcon.CHECK else AppIcon.LIST_CHECK, label, sub,
                            if (mode == state.ui.routeSort) palette.accent else palette.textMuted) { cb.onSetRouteSort(mode) }
                    }, icon = AppIcon.LIST_CHECK)
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(ctx, UiKit.HEIGHT_LG)))
            routesBody.addView(tools, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        } else {
            routeSearchQuery = ""
        }

        routesBody.addView(buildSectionHeaderWithProfile(palette, "MARŞRUTLAR (${prof.routes.size})", prof.name))

        cardsContainer = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        routesBody.addView(cardsContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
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
        lastCardDurationSpeed = prof.settings.workingSpeed

        val q = routeSearchQuery.trim().lowercase()
        val matched = if (q.isEmpty()) prof.routes else prof.routes.filter { it.name.lowercase().contains(q) }
        // Display order only; the stored route order is never changed.
        val collator = java.text.Collator.getInstance(java.util.Locale("az"))
        val filtered = when (state.ui.routeSort) {
            "name" -> matched.sortedWith { a, b -> collator.compare(a.name, b.name) }
            "distance" -> matched.sortedByDescending { BakCodec.routeDistanceMeters(it) }
            "points" -> matched.sortedByDescending { it.points.size }
            else -> matched
        }

        if (filtered.isEmpty()) {
            val emptyBox = if (q.isNotEmpty()) {
                buildUnifiedEmptyCard(
                    palette, AppIcon.ROUTES,
                    "Axtarışa uyğun marşrut tapılmadı",
                    "Başqa marşrut adı yoxlayın."
                )
            } else {
                buildUnifiedEmptyCard(
                    palette, AppIcon.ROUTES,
                    "Marşrut siyahısı boşdur",
                    "Yeni yol çəkin, AI ilə yaradın və ya .bak faylı açın.",
                    "Yeni Marşrut Yarat"
                ) { openRouteCreateHub(palette, prof) }
            }
            host.addView(emptyBox)
            return
        }

        // One-time hints, shown above the list until dismissed.
        if (q.isEmpty() && !batchMode) {
            val tip = when {
                "swipe_delete" !in state.ui.tipsSeen -> Triple("swipe_delete", "Sürüşdürüb silin",
                    "Marşrut kartını sola çəkin. Səhvən silsəniz, \"Geri al\" ilə qaytarın.")
                "long_select" !in state.ui.tipsSeen && filtered.size >= 2 -> Triple("long_select", "Çoxlu seçim",
                    "Karta uzun basın: bir neçə marşrutu birlikdə seçib idarə edin.")
                else -> null
            }
            if (tip != null) {
                host.addView(UiKit.makeTipCard(ctx, palette, AppIcon.SPARKLES, tip.second, tip.third) { cb.onDismissTip(tip.first) },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = UiKit.dp(ctx, 10f)
                    })
            }
        }

        val added = ArrayList<View>()
        for (route in filtered) {
            val isActive = route.id == prof.activeRouteId
            val isSimPlayingThis = lastSimStatus.active && lastSimStatus.routePlaying && lastSimStatus.activeRouteId == route.id
            val undoCount = undoCounts[route.id] ?: 0
            val distM = BakCodec.routeDistanceMeters(route)
            val estDurSec = distM / (prof.settings.workingSpeed / 3.6).coerceAtLeast(3.0)
            val subtitle = "${BakCodec.formatDistance(distM)} · ~${BakCodec.formatDuration(estDurSec)} · ${route.points.size} nöqtə"

            val card = buildSelectableListCard(
                palette = palette,
                title = route.name,
                subtitle = subtitle,
                icon = AppIcon.ROUTES,
                isRunning = isSimPlayingThis,
                isSelected = isActive,
                isBatchMode = batchMode,
                isBatchChecked = batchMode && selectedBatchIds.contains(route.id),
                extraBadgeText = if (!isSimPlayingThis && !isActive && undoCount > 0) "Geri ($undoCount)" else null,
                thumbPoints = route.points,
                tagColor = route.color,
                onToggleBatch = {
                    if (selectedBatchIds.contains(route.id)) selectedBatchIds.remove(route.id)
                    else selectedBatchIds.add(route.id)
                    render(state, lastUndoCounts)
                },
                onShortTap = { cb.onSetActiveRoute(route.id) },
                onLongSelect = {
                    if (!batchMode) {
                        batchMode = true
                        selectedBatchIds.clear()
                    }
                    if (!selectedBatchIds.contains(route.id)) selectedBatchIds.add(route.id)
                    render(state, lastUndoCounts)
                }
            )
            // Swipe left to delete; disabled in batch mode, where taps toggle selection.
            val row: View = if (batchMode) card else UiKit.wrapSwipeToDelete(ctx, palette, card) { cb.onDeleteRoute(route.id) }
            host.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 8f)
            })
            added.add(row)
        }
        val ids = filtered.map { it.id }
        if (q.isEmpty() && hasNewItems(ids, lastAnimatedRouteIds)) UiKit.staggerIn(added)
        if (q.isEmpty()) lastAnimatedRouteIds = ids
    }

    // ---------------------------------------------------------------------
    // Section 2: Fayl (.bak)
    // ---------------------------------------------------------------------

    private fun renderFileTab(palette: ThemePalette, prof: ProfileWorkspace) {
        fileBody.removeAllViews()
        fileBody.setPadding(
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 14f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 32f) + bottomInsetPx
        )

        fileBody.addView(makeGroupBox(palette, "Cari İş Sahəsi (Profil)") { grp ->
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.USER, prof.name,
                "${prof.lastBakName} · ${prof.routes.size} marşrut",
                "Dəyiş", palette.accent
            ) { cb.onOpenProfileManager() })
        })

        fileBody.addView(makeGroupBox(palette, "Saxlama (.bak)") { grp ->
            // "Fayl Aç" lives in the top bar of this tab; only save actions are listed here.
            if (prof.lastBakUri.isNotBlank()) {
                grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "Mövcud Faylın Üstünə Yaz", prof.lastBakName, "Saxla", palette.accent) {
                    cb.onOverwriteBakFile()
                })
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            }
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.FOLDER, "Fərqli .bak Kimi Saxla", "Yeni marşrut ehtiyat faylı yarat (.bak)", "", palette.info) {
                cb.onSaveAsBakFile()
            })
        })

        fileBody.addView(TextView(ctx).apply {
            // Version comes from the installed package, so it never goes stale.
            val ver = try { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName } catch (_: Exception) { null }
            text = "Marşrut Studiyası" + (if (ver.isNullOrBlank()) "" else " v$ver") + " · .bak ehtiyat nüsxəsi tam dəstəklənir"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, UiKit.dp(ctx, 10f), 0, 0)
        })
    }

    // ---------------------------------------------------------------------
    // Section 3: Ayarlar (Engine, GPS, Sensor, Theme & AI)
    // ---------------------------------------------------------------------

    private fun renderSettingsTab(state: AppState, palette: ThemePalette, simStatus: SimUiStatus) {
        settingsBody.removeAllViews()
        settingsBody.setPadding(
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 14f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 32f) + bottomInsetPx
        )

        val prof = state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
        buildSettingsSegment(state, prof, palette, simStatus)

        settingsBody.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası v2.3.0 · Native ptrace & LSPosed Mühərriki"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, UiKit.dp(ctx, 10f), 0, 0)
        })
    }

    private fun buildSettingsSegment(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        val statusLabel = when {
            simStatus.hookMode == 2 -> "Native Root Qoşulub"
            simStatus.rootUidGranted && simStatus.hookActive -> "Root + LSPosed Qoşulub"
            simStatus.hookActive && simStatus.selfXposed -> "LSPosed + IPC Qoşulub"
            simStatus.hookActive -> "LSPosed Qoşulub"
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
            simStatus.hookActive && simStatus.rootUidGranted -> "LSPosed android/GMS hookları və Root (UID 0) hazırdır"
            simStatus.hookActive -> "android (system_server) & GMS hookları qoşuludur"
            simStatus.rootUidGranted -> "Root UID 0 hazırdır; startda SELinux Permissive + inj64 qoşulacaq"
            simStatus.selfXposed -> "Modul qoşuludur; LSPosed Scope-da android & GMS seçin"
            else -> "Root icazəsi verin (inj64) və ya LSPosed aktivləşdirin"
        }
        val runModeLabel = when (simStatus.runMode) {
            "root" -> "Root Rejimi"
            "xposed" -> "LSPosed"
            else -> "Avtomatik"
        }
        val scopeTrailing = if (simStatus.globalMode) "Qlobal" else "${simStatus.targetCount} tətbiq"
        val scopeSub = if (simStatus.globalMode) {
            "Bütün tətbiqlər saxta konum alır (com.marsrut.studio xaric)"
        } else {
            "Yalnız seçilmiş ${simStatus.targetCount} tətbiqə tətbiq olunur"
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
                "Native ptrace (inj64) və ya LSPosed keçidi",
                runModeLabel, palette.accent
            ) {
                DialogViews.showSingleChoiceSheet(
                    ctx, palette, "Mühərrik İş Rejimi", "",
                    listOf(
                        Triple("auto", "Avtomatik (Tövsiyə)", "Əvvəl LSPosed Hook, yoxdursa su + SELinux Permissive + inj64"),
                        Triple("root", "Root Rejimi (inj64 + Permissive)", "Simulyasiya boyu setenforce 0 + system_server & GMS injeksiya (Stopda bərpa)"),
                        Triple("xposed", "LSPosed Sistem Hook", "Yalnız Zygisk/LSPosed Binder IPC ilə işlə")
                    ),
                    simStatus.runMode
                ) { cb.onSelectEngineRunMode(it) }
            })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.LIST_CHECK,
                "Hədəf Tətbiqlər (Scope)",
                scopeSub,
                scopeTrailing, palette.accent
            ) { cb.onOpenTargetAppsPicker() })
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

    private fun makeGroupBox(palette: ThemePalette, header: String, fill: (LinearLayout) -> Unit): LinearLayout {
        val outer = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 14f)
            }
        }
        outer.addView(TextView(ctx).apply {
            text = header.uppercase(java.util.Locale("az"))
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            letterSpacing = 0.09f
            typeface = UiKit.font(Typeface.BOLD)
            setPadding(UiKit.dp(ctx, 8f), 0, 0, UiKit.dp(ctx, 8f))
        })
        val card = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, palette.card, UiKit.RADIUS_MD + 4f, palette.border, 1f)
            setPadding(UiKit.dp(ctx, 4f), UiKit.dp(ctx, 6f), UiKit.dp(ctx, 4f), UiKit.dp(ctx, 6f))
        }
        fill(card)
        outer.addView(card)
        return outer
    }
}
