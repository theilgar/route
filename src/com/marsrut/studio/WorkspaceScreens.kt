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
import android.widget.*

/** Actions emitted from the modern 2-tab workspace screens back to [MainActivity]. */
interface WorkspaceCallbacks {
    fun onOpenProfileManager()
    fun onOpenMapForRoute(routeId: String)
    fun onOpenMapForShortcut(routeId: String)
    fun onStartInteractiveNewRoute()
    fun onCreateTemplateRoute()
    fun onOpenAiPlanner()
    fun onSetActiveRoute(routeId: String)
    fun onUndoRouteFromCard(routeId: String)
    fun onRenameRoute(routeId: String)
    fun onDuplicateRoute(routeId: String)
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
    fun onDeleteSavedPointA(lat: Double, lon: Double)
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
    private var routeSearchQuery = ""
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
        currentTab = tabIndex
        val tabs = listOf(locScroll, routesScroll, fileScroll, settingsScroll)
        val incoming = tabs.getOrNull(tabIndex) ?: locScroll
        for (v in tabs) {
            if (v !== incoming) v.visibility = View.GONE
        }

        if (animate) {
            incoming.alpha = 0f
            incoming.translationY = UiKit.dpF(ctx, 8f)
            incoming.visibility = View.VISIBLE
            incoming.animate().alpha(1f).translationY(0f).setDuration(180).setInterpolator(DecelerateInterpolator()).start()
        } else {
            incoming.visibility = View.VISIBLE
            incoming.alpha = 1f
            incoming.translationY = 0f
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
            append(prof.name).append('|').append(prof.routes.size).append('|')
            append(prof.activeRouteId).append('|').append(prof.lastBakUri).append('|')
            append(prof.settings.speedProfile).append('|').append(prof.settings.cornerSlowdown).append('|')
            append(prof.settings.cornerSlowdownPct).append('|').append(prof.settings.straightBoost).append('|')
            append(prof.settings.straightBoostPct).append('|').append(prof.settings.naturalWavePct).append('|')
            append(prof.settings.mockRepeatCount).append('|')
            append(prof.routes.sumOf { it.name.hashCode() + it.points.size }).append('|')
            append(undoCounts.entries.sumOf { it.key.hashCode() * 31 + it.value }).append('|')
            append(batchMode).append('|').append(selectedBatchIds.size).append('|')
            append(locBatchMode).append('|').append(selectedLocKeys.size).append('|')
            append(selectedLocKeys.sumOf { it.hashCode() }).append('|')
            append(routeSearchQuery).append('|')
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
                if (selRoute != null) "Standart seçim: ${selRoute.name}"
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
        fabCreate.background = UiKit.rippleBox(ctx, palette.accent, palette.ripple, 18f, 0, 0f)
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
            DialogViews.showCreateHubSheet(
                ctx, palette, prof.routes.size,
                onInteractiveDraw = { cb.onStartInteractiveNewRoute() },
                onEmptyRoute = { cb.onCreateTemplateRoute() },
                onAiPlan = { cb.onOpenAiPlanner() },
                onOpenFile = { cb.onOpenBakFile() },
                onDeleteAll = { cb.onDeleteAllRoutes() }
            )
        }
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
            UiKit.makeCircleIconButton(ctx, palette, AppIcon.MENU, 40f, palette.cardElevated, palette.text, palette.border) {
                openDrawer()
            },
            LinearLayout.LayoutParams(UiKit.dp(ctx, 40f), UiKit.dp(ctx, 40f)).apply { marginEnd = UiKit.dp(ctx, 11f) }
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 18.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        titleCol.addView(TextView(ctx).apply {
            text = secSub
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        })
        unifiedTopBar.addView(titleCol)

        when (currentTab) {
            0 -> {
                val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
                val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
                val curLabel = simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Xəritə", AppIcon.GPS, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onPickSavedPointAOnMap(curLat, curLon, curLabel)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
                )
                unifiedTopBar.addView(
                    UiKit.makeCircleIconButton(
                        ctx, palette, if (locBatchMode) AppIcon.CLOSE else AppIcon.LIST_CHECK, 38f,
                        if (locBatchMode) palette.accent else palette.cardElevated,
                        if (locBatchMode) 0xFFFFFFFF.toInt() else palette.textMuted,
                        if (locBatchMode) 0 else palette.border
                    ) {
                        locBatchMode = !locBatchMode
                        if (!locBatchMode) selectedLocKeys.clear()
                        render(state, lastUndoCounts)
                    }
                )
            }
            1 -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "AI", AppIcon.SPARKLES, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onOpenAiPlanner()
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
                )
                unifiedTopBar.addView(
                    UiKit.makeCircleIconButton(
                        ctx, palette, if (batchMode) AppIcon.CLOSE else AppIcon.LIST_CHECK, 38f,
                        if (batchMode) palette.accent else palette.cardElevated,
                        if (batchMode) 0xFFFFFFFF.toInt() else palette.textMuted,
                        if (batchMode) 0 else palette.border
                    ) {
                        batchMode = !batchMode
                        if (!batchMode) selectedBatchIds.clear()
                        render(state, lastUndoCounts)
                    }
                )
            }
            2 -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Fayl Aç", AppIcon.OPEN_FILE, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onOpenBakFile()
                    }
                )
            }
            else -> {
                unifiedTopBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Yoxla", AppIcon.SHIELD, palette.accentSoft, palette.accent, 0, 99f, 11f, 6.5f, 12f) {
                        cb.onRefreshEngineStatus()
                    }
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
            background = UiKit.roundBox(ctx, palette.cardElevated, 16f, palette.border, 0.8f)
            setPadding(UiKit.dp(ctx, 13f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 13f), UiKit.dp(ctx, 12f))
        }
        val brandRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        brandRow.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
            setPadding(0, UiKit.dp(ctx, 3f), 0, UiKit.dp(ctx, 10f))
        })

        // Profile Switcher inside Drawer Header
        val profRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.card, palette.ripple, 11f, palette.border, 0.7f)
            setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f))
            isClickable = true
            isFocusable = true
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.USER, palette.accent, 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 16f), UiKit.dp(ctx, 16f)).apply { marginEnd = UiKit.dp(ctx, 8f) })
            addView(TextView(ctx).apply {
                text = prof.name
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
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
                    if (sel) palette.accentSoft else Color.TRANSPARENT,
                    palette.ripple, 13f, 0
                )
                setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 11f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 11f))
                isClickable = true
                isFocusable = true
                addView(ImageView(ctx).apply {
                    setImageDrawable(VectorIconDrawable(icon, tint, 2.1f))
                }, LinearLayout.LayoutParams(UiKit.dp(ctx, 21f), UiKit.dp(ctx, 21f)).apply { marginEnd = UiKit.dp(ctx, 13f) })
                addView(LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    addView(TextView(ctx).apply {
                        text = title
                        setTextColor(if (sel) palette.accent else palette.text)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                        typeface = Typeface.create("sans-serif-medium", if (sel) Typeface.BOLD else Typeface.NORMAL)
                    })
                    addView(TextView(ctx).apply {
                        text = sub
                        setTextColor(palette.textMuted)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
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

        // Footer: Quick Theme Switch + Version
        drawerPanel.addView(UiKit.makeDivider(ctx, palette, 6f))
        val isDark = state.ui.theme == "dark"
        val themeBtn = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.cardElevated, palette.ripple, 12f, palette.border, 0.7f)
            setPadding(UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f))
            isClickable = true
            isFocusable = true
            addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(if (isDark) AppIcon.MOON else AppIcon.SUN, palette.accent, 2.0f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 18f), UiKit.dp(ctx, 18f)).apply { marginEnd = UiKit.dp(ctx, 10f) })
            addView(TextView(ctx).apply {
                text = if (isDark) "Qaranlıq Mövzu" else "Açıq Mövzu"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            addView(UiKit.makeBadge(ctx, "Dəyiş", palette.accentSoft, palette.accent, 99f))
            setOnClickListener {
                cb.onToggleTheme(if (isDark) "light" else "dark")
            }
        }
        drawerPanel.addView(themeBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 6f)
        })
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

        val canOpenLiveMap = simStatus.active || (!isKonumSection && prof.routes.isNotEmpty())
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
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
        })
        card.addView(sliderRow)
    }

    // ---------------------------------------------------------------------
    // Section 0: Konum (Sabit A) + Ünvana Get (B)
    // ---------------------------------------------------------------------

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
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
                text = "${selectedLocKeys.size} konum seçilib"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            topBatchRow.addView(
                UiKit.makeChipButton(ctx, palette, "Hamısı", null, palette.surface, palette.text, 0, 9f, 9f, 5f, 12f) {
                    if (selectedLocKeys.size == favLocations.size) selectedLocKeys.clear()
                    else selectedLocKeys.addAll(favKeys)
                    render(state, lastUndoCounts)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
            )
            if (selectedLocKeys.isNotEmpty()) {
                val chosenItems = favLocations.filter { selectedLocKeys.contains(locKey(it.lat, it.lon)) }
                topBatchRow.addView(
                    UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 11.8f) {
                        cb.onDeleteSavedPointsBatch(chosenItems)
                    }
                )
            }
            batchOuter.addView(topBatchRow)

            if (selectedLocKeys.size == 1) {
                val singleItem = favLocations.firstOrNull { selectedLocKeys.contains(locKey(it.lat, it.lon)) }
                if (singleItem != null) {
                    val singleActions = LinearLayout(ctx).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                        setPadding(0, UiKit.dp(ctx, 8f), 0, 0)
                    }
                    val actLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
                    val actLast = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    singleActions.addView(
                        UiKit.makeChipButton(ctx, palette, "Adını Dəyiş", AppIcon.EDIT, palette.surface, palette.text, palette.border, 9f, 7f, 5.5f, 11.2f) {
                            locBatchMode = false
                            selectedLocKeys.clear()
                            cb.onRenameSavedPointA(singleItem.lat, singleItem.lon, singleItem.name)
                        },
                        actLp
                    )
                    singleActions.addView(
                        UiKit.makeChipButton(ctx, palette, "B-yə Get", AppIcon.BRANCH, palette.accentSoft, palette.accent, palette.accent, 9f, 7f, 5.5f, 11.2f) {
                            locBatchMode = false
                            selectedLocKeys.clear()
                            cb.onOpenGoToBFromPointA(singleItem.lat, singleItem.lon, singleItem.name)
                        },
                        actLp
                    )
                    singleActions.addView(
                        UiKit.makeChipButton(ctx, palette, "Xəritə", AppIcon.GPS, palette.infoSoft, palette.info, palette.info, 9f, 7f, 5.5f, 11.2f) {
                            locBatchMode = false
                            selectedLocKeys.clear()
                            cb.onPickSavedPointAOnMap(singleItem.lat, singleItem.lon, singleItem.name)
                        },
                        actLast
                    )
                    batchOuter.addView(singleActions)
                }
            }
            locBody.addView(batchOuter, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        }

        // Saved Simple Locations List ("Saxlanmış A Nöqtələri")
        val secHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(ctx, 2f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 2f), UiKit.dp(ctx, 8f))
        }
        secHdr.addView(TextView(ctx).apply {
            text = "SAXLANMIŞ A NÖQTƏLƏRİ (${favLocations.size})"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        locBody.addView(secHdr)

        if (favLocations.isEmpty()) {
            val emptyLoc = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER
                background = UiKit.roundBox(ctx, palette.card, 16f, palette.border, 0.8f)
                setPadding(UiKit.dp(ctx, 18f), UiKit.dp(ctx, 26f), UiKit.dp(ctx, 18f), UiKit.dp(ctx, 26f))
            }
            emptyLoc.addView(TextView(ctx).apply {
                text = "Hələ saxlanmış sadə A nöqtəsi yoxdur"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            emptyLoc.addView(TextView(ctx).apply {
                text = "Sabit durmaq istədiyiniz ünvanı əlavə edin, sonra Başlat və ya B ünvanına keçid edin."
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
                gravity = Gravity.CENTER
                setPadding(0, UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 12f))
            })
            emptyLoc.addView(UiKit.makeChipButton(ctx, palette, "Sabit A Əlavə Et", AppIcon.PLUS, palette.accent, 0xFFFFFFFF.toInt(), 0) {
                cb.onOpenAddPointA()
            })
            locBody.addView(emptyLoc)
        } else {
            for (item in favLocations) {
                val k = locKey(item.lat, item.lon)
                val isCurrentFixed = simStatus.active &&
                    kotlin.math.abs(simStatus.lat - item.lat) < 0.0002 &&
                    kotlin.math.abs(simStatus.lon - item.lon) < 0.0002
                val isPrefSelected = simStatus.hasFixedA &&
                    kotlin.math.abs(simStatus.fixedALat - item.lat) < 0.0002 &&
                    kotlin.math.abs(simStatus.fixedALon - item.lon) < 0.0002
                val isBatchChecked = locBatchMode && selectedLocKeys.contains(k)
                val stroke = when {
                    isBatchChecked || isCurrentFixed || isPrefSelected -> palette.accent
                    else -> palette.border
                }
                val bg = if (isCurrentFixed || isBatchChecked) palette.accentSoft else palette.card

                val rowCard = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = UiKit.rippleBox(ctx, bg, palette.ripple, 14f, stroke, if (isCurrentFixed || isPrefSelected || isBatchChecked) 1.2f else 0.8f)
                    setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f))
                    isClickable = true
                    isFocusable = true
                    isLongClickable = true
                    setOnClickListener {
                        if (locBatchMode) {
                            if (selectedLocKeys.contains(k)) selectedLocKeys.remove(k)
                            else selectedLocKeys.add(k)
                            render(state, lastUndoCounts)
                        } else {
                            cb.onSelectSavedPointA(item.lat, item.lon, item.name)
                        }
                    }
                    setOnLongClickListener { v ->
                        v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                        v.animate().cancel()
                        v.scaleX = 1f
                        v.scaleY = 1f
                        if (!locBatchMode) {
                            locBatchMode = true
                            selectedLocKeys.clear()
                        }
                        if (!selectedLocKeys.contains(k)) {
                            selectedLocKeys.add(k)
                        }
                        render(state, lastUndoCounts)
                        true
                    }
                }
                UiKit.attachPressSpring(rowCard, 0.985f)

                if (locBatchMode) {
                    rowCard.addView(CheckBox(ctx).apply {
                        isChecked = selectedLocKeys.contains(k)
                        buttonTintList = android.content.res.ColorStateList.valueOf(palette.accent)
                        setOnClickListener {
                            if (isChecked) selectedLocKeys.add(k) else selectedLocKeys.remove(k)
                            render(state, lastUndoCounts)
                        }
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = UiKit.dp(ctx, 8f)
                    })
                } else {
                    val indicator = FrameLayout(ctx).apply {
                        background = UiKit.roundBox(ctx, if (isCurrentFixed || isPrefSelected) palette.accentSoft else palette.cardElevated, 11f)
                        addView(ImageView(ctx).apply {
                            setImageDrawable(VectorIconDrawable(AppIcon.GPS, if (isCurrentFixed || isPrefSelected) palette.accent else palette.textMuted, 2.0f))
                        }, FrameLayout.LayoutParams(UiKit.dp(ctx, 18f), UiKit.dp(ctx, 18f), Gravity.CENTER))
                    }
                    rowCard.addView(indicator, LinearLayout.LayoutParams(UiKit.dp(ctx, 36f), UiKit.dp(ctx, 36f)).apply {
                        marginEnd = UiKit.dp(ctx, 11f)
                    })
                }

                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                val titleLine = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                titleLine.addView(TextView(ctx).apply {
                    text = item.name.ifBlank { "Sabit A" }
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14.5f)
                    typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                if (isCurrentFixed) {
                    val b = UiKit.makeBadge(ctx, "İŞLƏYİR", palette.accent, 0xFFFFFFFF.toInt(), 99f)
                    UiKit.startPulseLoop(b)
                    titleLine.addView(b, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    })
                } else if (isPrefSelected) {
                    titleLine.addView(UiKit.makeBadge(ctx, "SEÇİLMİŞ", palette.cardElevated, palette.accent, 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    })
                }
                col.addView(titleLine)
                col.addView(TextView(ctx).apply {
                    text = "%.5f, %.5f".format(java.util.Locale.US, item.lat, item.lon)
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.8f)
                    setPadding(0, UiKit.dp(ctx, 2f), 0, 0)
                })
                rowCard.addView(col)

                locBody.addView(rowCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(ctx, 8f)
                })
            }
        }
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

        val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
        val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
        val curLabel = simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
        val heroCard = buildUnifiedLiveCard(palette, prof, simStatus, curLat, curLon, curLabel, isKonumSection = false)
        routesBody.addView(heroCard)

        // Batch Bar (shown only when batchMode enabled)
        if (batchMode) {
            val batchBar = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundBox(ctx, palette.cardElevated, 14f, palette.accent, 0.9f)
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
                if (selectedBatchIds.size == 1) {
                    val singleId = selectedBatchIds.first()
                    batchBar.addView(
                        UiKit.makeChipButton(ctx, palette, "Standart et", AppIcon.CHECK, palette.accent, 0xFFFFFFFF.toInt(), 0, 9f, 8f, 5f, 11.5f) {
                            batchMode = false
                            selectedBatchIds.clear()
                            cb.onSetActiveRoute(singleId)
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
                    )
                }
                batchBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 8f, 5f, 11.5f) {
                        cb.onDeleteBatch(selectedBatchIds.toList())
                    }
                )
            }
            routesBody.addView(batchBar, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 10f)
            })
        }

        // Inline Search Filter when >= 5 routes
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
                topMargin = UiKit.dp(ctx, 10f)
            })
        } else {
            routeSearchQuery = ""
        }

        val secHdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(UiKit.dp(ctx, 2f), UiKit.dp(ctx, 16f), UiKit.dp(ctx, 2f), UiKit.dp(ctx, 6f))
        }
        secHdr.addView(TextView(ctx).apply {
            text = "MARŞRUTLAR (${prof.routes.size})"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        secHdr.addView(
            UiKit.makeChipButton(ctx, palette, prof.name, AppIcon.USER, palette.card, palette.textMuted, palette.border, 99f, 9f, 4f, 11.2f) {
                cb.onOpenProfileManager()
            }
        )
        routesBody.addView(secHdr)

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
            val isSimPlayingThis = lastSimStatus.active && lastSimStatus.routePlaying && lastSimStatus.activeRouteId == route.id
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
                    if (isSimPlayingThis) palette.accent else palette.border,
                    if (isSimPlayingThis || isActive) 1.2f else 0.7f
                )
                setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 12f))
                isClickable = true
                isLongClickable = true
                setOnClickListener {
                    if (batchMode) {
                        if (selectedBatchIds.contains(route.id)) selectedBatchIds.remove(route.id)
                        else selectedBatchIds.add(route.id)
                        render(state, lastUndoCounts)
                    } else {
                        cb.onOpenMapForRoute(route.id)
                    }
                }
                setOnLongClickListener { v ->
                    v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                    v.animate().cancel()
                    v.scaleX = 1f
                    v.scaleY = 1f
                    if (!batchMode) {
                        batchMode = true
                        selectedBatchIds.clear()
                    }
                    if (!selectedBatchIds.contains(route.id)) {
                        selectedBatchIds.add(route.id)
                    }
                    render(state, lastUndoCounts)
                    true
                }
            }
            UiKit.attachPressSpring(card, 0.98f)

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

            if (isSimPlayingThis) {
                val badge = UiKit.makeBadge(ctx, "İŞLƏYİR", palette.accent, 0xFFFFFFFF.toInt(), 99f)
                UiKit.startPulseLoop(badge)
                card.addView(
                    badge,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    }
                )
            } else if (isActive) {
                card.addView(
                    UiKit.makeBadge(ctx, "SEÇİLMİŞ", palette.cardElevated, palette.textMuted, 99f),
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
                    UiKit.makeCircleIconButton(
                        ctx, palette,
                        if (isSimPlayingThis) AppIcon.STOP else AppIcon.PLAY,
                        40f,
                        if (isSimPlayingThis) palette.danger else palette.accentSoft,
                        if (isSimPlayingThis) 0xFFFFFFFF.toInt() else palette.accent,
                        0
                    ) {
                        if (isSimPlayingThis) cb.onStopSimulation() else cb.onStartRouteSimulation(route.id)
                    },
                    LinearLayout.LayoutParams(UiKit.dp(ctx, 40f), UiKit.dp(ctx, 40f)).apply { marginStart = UiKit.dp(ctx, 8f) }
                )
                card.addView(
                    UiKit.makeCircleIconButton(ctx, palette, AppIcon.MORE, 38f, android.graphics.Color.TRANSPARENT, palette.textMuted, 0) {
                        DialogViews.showRouteCardOverflowSheet(ctx, palette, route, isActive, undoCount, isSimPlayingThis) { action ->
                            when (action) {
                                RouteCardMenuAction.TOGGLE_SIM ->
                                    if (isSimPlayingThis) cb.onStopSimulation() else cb.onStartRouteSimulation(route.id)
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
                    LinearLayout.LayoutParams(UiKit.dp(ctx, 36f), UiKit.dp(ctx, 36f)).apply { marginStart = UiKit.dp(ctx, 2f) }
                )
            }

            host.addView(card, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 8f)
            })
        }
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

        fileBody.addView(makeGroupBox(palette, "Fayl Əməliyyatları (.bak / GPX / GeoJSON)") { grp ->
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.OPEN_FILE, "Fayl Aç", ".bak, GPX və ya GeoJSON faylı idxal et", "", palette.accent) {
                cb.onOpenBakFile()
            })
            if (prof.lastBakUri.isNotBlank()) {
                grp.addView(UiKit.makeDivider(ctx, palette, 2f))
                grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.CHECK, "Mövcud Faylın Üstünə Yaz", prof.lastBakName, "Saxla", palette.accent) {
                    cb.onOverwriteBakFile()
                })
            }
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "Fərqli .bak Kimi Saxla", "Yeni marşrut ehtiyat faylı yarat (.bak)", "", palette.accent) {
                cb.onSaveAsBakFile()
            })
        })

        fileBody.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası v2.3.0 · .bak ehtiyat nüsxəsi tam dəstəklənir"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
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
        val spdDynDesc = if (prof.settings.speedProfile == "fixed") {
            "Sabit"
        } else {
            val cStr = if (prof.settings.cornerSlowdown) "Döngə -${prof.settings.cornerSlowdownPct}%" else ""
            val bStr = if (prof.settings.straightBoost) "Düz +${prof.settings.straightBoostPct}%" else ""
            listOfNotNull(
                speedProfileShortName(prof.settings.speedProfile),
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
