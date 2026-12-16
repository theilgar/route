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

    // Simulation Engine Controls
    fun onStartRouteSimulation(routeId: String)
    fun onStartDefaultSimulation()
    fun onOpenNavPlanner()
    fun onOpenAddPointA()
    fun onStartPointA(lat: Double, lon: Double, label: String)
    fun onOpenGoToBFromPointA(aLat: Double, aLon: Double, aLabel: String)
    fun onRenameSavedPointA(lat: Double, lon: Double, curName: String)
    fun onDeleteSavedPointA(lat: Double, lon: Double)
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
    fun onRefreshEngineStatus()
    fun onRequestRootAccess()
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
    private val locScroll = ScrollView(ctx).apply { isFillViewport = true }
    private val locBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val routesScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val routesBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    private val settingsScroll = ScrollView(ctx).apply { isFillViewport = true; visibility = View.GONE }
    private val settingsBody = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }

    private val bottomBar = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
    private lateinit var fabCreate: FrameLayout

    private var currentTab = 0 // 0 = Konum, 1 = Marşrutlar, 2 = Fayl & Ayarlar
    private var settingsSegment = 0 // 0 = Fayl, 1 = Ayarlar
    private var batchMode = false
    private val selectedBatchIds = mutableSetOf<String>()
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
    private var lastRenderedTab = -1
    private var lastRenderedSeg = -1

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
        settingsScroll.addView(settingsBody, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        contentHost.addView(locScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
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
        UiKit.attachPressSpring(fabCreate, 0.91f)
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
        val tabs = listOf(locScroll, routesScroll, settingsScroll)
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
            append(currentTab).append('|').append(settingsSegment).append('|')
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
            append(routeSearchQuery).append('|')
            append(favLocations.size).append('|')
            append(favLocations.sumOf { it.name.hashCode() * 31 + (it.lat * 1e5).toInt() + (it.lon * 1e5).toInt() }).append('|')
            append(simStatus.hasFixedA).append('|').append(simStatus.fixedALabel).append('|')
            append((simStatus.fixedALat * 1e5).toInt()).append('|').append((simStatus.fixedALon * 1e5).toInt()).append('|')
            append(simStatus.active).append('|').append(simStatus.routePlaying).append('|')
            append(simStatus.routePaused).append('|').append(simStatus.activeRouteId).append('|')
            append(simStatus.joystickVisible).append('|').append(simStatus.hookMode).append('|')
            append(simStatus.hookActive).append('|').append(simStatus.rootUidGranted).append('|')
            append(simStatus.rootMockReady).append('|').append(simStatus.mockDenied).append('|')
            append(simStatus.injectError).append('|').append(simStatus.selinuxLabel).append('|')
            append(simStatus.runMode).append('|').append(simStatus.globalMode).append('|')
            append(simStatus.targetCount).append('|').append(simStatus.wifiEnabled).append('|')
            append(simStatus.cellEnabled).append('|').append(simStatus.stepEnabled).append('|')
            append(simStatus.updateIntervalMs).append('|').append(simStatus.jitterEnabled).append('|')
            append(simStatus.routeCompleteAlert).append('|').append(simStatus.routeCompleteSoundUri).append('|')
            append(simStatus.routeCompleteSoundTitle).append('|').append(simStatus.routeCompleteVolumePct).append('|')
            append(simStatus.routeCompleteVibrate)
        }

        if (structKey == lastRenderStructureKey && currentTab <= 1) {
            updateLiveCommandCenterTelemetry(state, palette, prof, simStatus)
            return
        }
        lastRenderStructureKey = structKey

        when (currentTab) {
            0 -> renderLocationTab(state, palette, prof, simStatus, favLocations)
            1 -> renderRoutesTab(state, palette, undoCounts, simStatus)
            else -> renderSettingsTab(state, palette, simStatus)
        }
        renderBottomNav(palette)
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

    private fun buildCommandCenterDesc(prof: ProfileWorkspace, simStatus: SimUiStatus): String {
        return when {
            simStatus.mockDenied && simStatus.injectError.isNotBlank() -> simStatus.injectError
            simStatus.routePlaying && simStatus.activeRouteName.isNotBlank() ->
                "${simStatus.activeRouteName} · ${BakCodec.formatDistance(simStatus.routeDoneM)} / ${BakCodec.formatDistance(simStatus.routeTotalM)} · ${"%.0f".format(java.util.Locale.US, simStatus.speedMs * 3.6)} km/s"
            simStatus.active ->
                "%.6f, %.6f · Sabit Aktiv".format(java.util.Locale.US, simStatus.lat, simStatus.lon)
            simStatus.joystickVisible -> "Üzən Joystick xidməti aktivdir"
            currentTab == 0 ->
                "%.6f, %.6f · Sabit başlamağa hazırdır".format(java.util.Locale.US, simStatus.fixedALat, simStatus.fixedALon)
            else -> {
                val activeRoute = prof.routes.firstOrNull { it.id == prof.activeRouteId } ?: prof.routes.firstOrNull()
                if (activeRoute != null) "Hazır marşrut: ${activeRoute.name}"
                else "%.5f, %.5f · Başlamağa hazırdır".format(java.util.Locale.US, simStatus.lat, simStatus.lon)
            }
        }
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
                onMergeRoutes = { cb.onOpenMergeRoutes() },
                onDeleteAll = { cb.onDeleteAllRoutes() }
            )
        }
    }

    private fun renderBottomNav(palette: ThemePalette) {
        bottomBar.removeAllViews()
        bottomBar.setBackgroundColor(palette.surface)
        bottomBar.elevation = UiKit.dpF(ctx, 10f)
        bottomBar.setPadding(UiKit.dp(ctx, 10f), UiKit.dp(ctx, 6f), UiKit.dp(ctx, 10f), UiKit.dp(ctx, 8f) + bottomInsetPx)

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
                addView(pill, LinearLayout.LayoutParams(UiKit.dp(ctx, 52f), UiKit.dp(ctx, 28f)))
                addView(TextView(ctx).apply {
                    text = label
                    setTextColor(tint)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.2f)
                    typeface = Typeface.create("sans-serif-medium", if (active) Typeface.BOLD else Typeface.NORMAL)
                    maxLines = 1
                    setPadding(0, UiKit.dp(ctx, 2f), 0, 0)
                })
                setOnClickListener {
                    if (currentTab != idx) onInternalTabTap?.invoke(idx)
                }
                UiKit.attachPressSpring(this, 0.94f)
            }
        }

        val lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        bottomBar.addView(makeNavItem(0, "Konum", AppIcon.GPS), lp)
        bottomBar.addView(makeNavItem(1, "Marşrutlar", AppIcon.ROUTES), lp)
        bottomBar.addView(makeNavItem(2, "Ayarlar", AppIcon.FOLDER), lp)
        if (lastRenderedTab != currentTab) {
            lastRenderedTab = currentTab
            val targetPill = (bottomBar.getChildAt(currentTab) as? LinearLayout)?.getChildAt(0)
            targetPill?.apply {
                scaleX = 0.85f
                animate().scaleX(1f).setDuration(190L)
                    .setInterpolator(android.view.animation.OvershootInterpolator(1.3f)).start()
            }
        }
    }

    // Shared helpers for Hero Live Card (Progress Track + Inline Speed Slider)
    private fun appendLiveProgressTrack(card: LinearLayout, palette: ThemePalette, simStatus: SimUiStatus) {
        if (simStatus.active && simStatus.routePlaying && simStatus.routeTotalM > 0.5) {
            val track = FrameLayout(ctx).apply {
                background = UiKit.roundBox(ctx, palette.surface, 99f)
            }
            val frac = (simStatus.routeDoneM / simStatus.routeTotalM).coerceIn(0.0, 1.0).toFloat()
            val fill = View(ctx).apply {
                background = UiKit.roundBox(ctx, palette.purple, 99f)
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

    private fun appendInlineSpeedSlider(card: LinearLayout, palette: ThemePalette, prof: ProfileWorkspace, simStatus: SimUiStatus) {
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
            if (simStatus.active) palette.purple else palette.accent,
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
    // Tab 0: Fake Location-style Simple Fixed Points ("Konum") + Ünvana Get (B)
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
            topInsetPx + UiKit.dp(ctx, 12f),
            UiKit.dp(ctx, 16f),
            UiKit.dp(ctx, 96f)
        )

        val curLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
        val curLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
        val curLabel = if (simStatus.active && simStatus.routePlaying && simStatus.activeRouteName.isNotBlank()) {
            simStatus.activeRouteName
        } else {
            simStatus.fixedALabel.ifBlank { "Sabit A Nöqtəsi" }
        }

        // Top Bar
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val hdrCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        hdrCol.addView(TextView(ctx).apply {
            text = "Konum (Sabit A)"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        hdrCol.addView(TextView(ctx).apply {
            text = "Sadə sabit nöqtə qoy, başlat və istənilən B ünvanına get"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        })
        topRow.addView(hdrCol)
        topRow.addView(
            UiKit.makeChipButton(ctx, palette, "Xəritə", AppIcon.GPS, palette.card, palette.accent, palette.border, 99f, 11f, 6.5f, 12f) {
                cb.onPickSavedPointAOnMap(curLat, curLon, curLabel)
            }
        )
        locBody.addView(topRow)

        // Active Point A Control Card
        liveInfoTextView = null
        liveProgressFill = null
        liveSpeedChipTv = null
        liveSpeedSeekBar = null
        val isErrorBanner = simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active
        val cardBg = when {
            isErrorBanner -> palette.dangerSoft
            simStatus.active || simStatus.joystickVisible -> palette.purpleSoft
            else -> palette.card
        }
        val cardStroke = when {
            isErrorBanner -> palette.danger
            simStatus.active || simStatus.joystickVisible -> palette.purple
            else -> palette.border
        }
        val heroCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, cardBg, 18f, cardStroke, if (simStatus.active || isErrorBanner) 1.2f else 0.8f)
            setPadding(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f), UiKit.dp(ctx, 14f), UiKit.dp(ctx, 12f))
        }

        val engineTag = when {
            isErrorBanner -> "İnjeksiya Xətası"
            simStatus.hookMode == 2 -> "Native Root"
            simStatus.hookActive -> "LSPosed"
            simStatus.rootUidGranted -> "Root UID 0"
            else -> "Sabit Konum"
        }
        val badgeStr = when {
            simStatus.active && simStatus.routePlaying && simStatus.routePaused -> "FASİLƏ"
            simStatus.active && simStatus.routePlaying -> "GEDİR (B)"
            simStatus.active -> "SABİT (CANLI)"
            else -> "HAZIR"
        }

        val topTap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener {
                if (simStatus.routePlaying) cb.onOpenActiveLiveTarget()
                else cb.onPickSavedPointAOnMap(curLat, curLon, curLabel)
            }
        }
        val hRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val dot = View(ctx).apply {
            background = UiKit.roundBox(ctx, if (isErrorBanner) palette.danger else if (simStatus.active) palette.accent else palette.textMuted, 99f)
        }
        if (simStatus.active || simStatus.joystickVisible) UiKit.startPulseLoop(dot)
        hRow.addView(dot, LinearLayout.LayoutParams(UiKit.dp(ctx, 9f), UiKit.dp(ctx, 9f)).apply { marginEnd = UiKit.dp(ctx, 7f) })
        hRow.addView(TextView(ctx).apply {
            text = curLabel
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
        })
        hRow.addView(UiKit.makeBadge(
            ctx, "$engineTag · $badgeStr",
            if (simStatus.active) palette.surface else palette.cardElevated,
            if (simStatus.active) palette.purple else palette.textMuted, 99f
        ))
        topTap.addView(hRow)

        val infoTv = TextView(ctx).apply {
            text = buildCommandCenterDesc(prof, simStatus)
            setTextColor(if (isErrorBanner) palette.danger else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.2f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.END
            setPadding(0, UiKit.dp(ctx, 4f), 0, UiKit.dp(ctx, 7f))
        }
        liveInfoTextView = infoTv
        topTap.addView(infoTv)
        heroCard.addView(topTap)

        appendLiveProgressTrack(heroCard, palette, simStatus)

        val spdBar = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, UiKit.dp(ctx, 4f))
        }
        val locSpdChip = UiKit.makeChipButton(
            ctx, palette, formatSpeedBadgeText(prof.settings), AppIcon.CAR,
            palette.surface, palette.accent, palette.border, 99f, 10f, 4.5f, 11.2f
        ) { cb.onOpenSpeedRepeatConfig() }
        liveSpeedChipTv = (locSpdChip.getChildAt(1) as? TextView)
        spdBar.addView(locSpdChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) })
        spdBar.addView(UiKit.makeChipButton(
            ctx, palette, "+ Yeni A", AppIcon.PLUS,
            palette.surface, palette.text, palette.border, 99f, 11f, 4.5f, 11.2f
        ) { cb.onOpenAddPointA() })
        heroCard.addView(spdBar)

        appendInlineSpeedSlider(heroCard, palette, prof, simStatus)

        val actRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val aLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
        val aLast = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        if (!simStatus.active) {
            actRow.addView(UiKit.makeChipButton(ctx, palette, "Başlat (A)", AppIcon.PLAY, palette.purple, 0xFFFFFFFF.toInt(), 0, 11f, 8f, 8f, 12f) {
                cb.onStartPointA(curLat, curLon, curLabel)
            }, aLp)
            actRow.addView(UiKit.makeChipButton(
                ctx, palette, "Joystick", AppIcon.GPS,
                if (simStatus.joystickVisible) palette.accent else palette.cardElevated,
                if (simStatus.joystickVisible) 0xFFFFFFFF.toInt() else palette.text,
                if (simStatus.joystickVisible) 0 else palette.border,
                11f, 8f, 8f, 12f
            ) { cb.onToggleJoystick() }, aLp)
        } else {
            if (simStatus.routePlaying) {
                actRow.addView(UiKit.makeChipButton(
                    ctx, palette,
                    if (simStatus.routePaused) "Davam" else "Pauza",
                    if (simStatus.routePaused) AppIcon.PLAY else AppIcon.PAUSE,
                    palette.warningSoft, palette.warning, palette.warning, 11f, 6f, 8f, 11.5f
                ) { cb.onPauseResumeSimulation() }, aLp)
            }
            actRow.addView(UiKit.makeChipButton(ctx, palette, "Dayandır", AppIcon.STOP, palette.danger, 0xFFFFFFFF.toInt(), 0, 11f, 6f, 8f, 11.5f) {
                cb.onStopSimulation()
            }, aLp)
            if (!simStatus.routePlaying) {
                actRow.addView(UiKit.makeChipButton(
                    ctx, palette, "Joystick", AppIcon.GPS,
                    if (simStatus.joystickVisible) palette.accent else palette.surface,
                    if (simStatus.joystickVisible) 0xFFFFFFFF.toInt() else palette.text,
                    if (simStatus.joystickVisible) 0 else palette.border,
                    11f, 6f, 8f, 11.5f
                ) { cb.onToggleJoystick() }, aLp)
            }
        }
        actRow.addView(UiKit.makeChipButton(ctx, palette, "Ünvana Get", AppIcon.BRANCH, palette.accent, 0xFFFFFFFF.toInt(), 0, 11f, 8f, 8f, 12f) {
            cb.onOpenGoToBFromPointA(curLat, curLon, curLabel)
        }, aLast)
        heroCard.addView(actRow)

        locBody.addView(heroCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 12f)
        })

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
                text = "Sabit durmaq istədiyiniz ünvanı əlavə edin, sonra istənilən B ünvanına gedin."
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
                val isCurrentFixed = simStatus.active &&
                    kotlin.math.abs(simStatus.lat - item.lat) < 0.0002 &&
                    kotlin.math.abs(simStatus.lon - item.lon) < 0.0002
                val isPrefSelected = !simStatus.active && simStatus.hasFixedA &&
                    kotlin.math.abs(simStatus.fixedALat - item.lat) < 0.0002 &&
                    kotlin.math.abs(simStatus.fixedALon - item.lon) < 0.0002
                val stroke = if (isCurrentFixed) palette.purple else if (isPrefSelected) palette.accent else palette.border
                val bg = if (isCurrentFixed) palette.purpleSoft else palette.card

                val rowCard = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    background = UiKit.rippleBox(ctx, bg, palette.ripple, 14f, stroke, if (isCurrentFixed || isPrefSelected) 1.2f else 0.8f)
                    setPadding(UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f), UiKit.dp(ctx, 8f), UiKit.dp(ctx, 11f))
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { cb.onStartPointA(item.lat, item.lon, item.name) }
                }
                UiKit.attachPressSpring(rowCard, 0.985f)

                val col = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        marginEnd = UiKit.dp(ctx, 8f)
                    }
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
                    titleLine.addView(UiKit.makeBadge(ctx, "Aktiv A", palette.purple, 0xFFFFFFFF.toInt(), 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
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

                rowCard.addView(
                    UiKit.makeChipButton(ctx, palette, "B-yə Get", AppIcon.BRANCH, palette.accentSoft, palette.accent, palette.accent, 10f, 9f, 5.5f, 11.2f) {
                        cb.onOpenGoToBFromPointA(item.lat, item.lon, item.name)
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = UiKit.dp(ctx, 4f)
                    }
                )
                rowCard.addView(
                    UiKit.makeCircleIconButton(ctx, palette, AppIcon.TRASH, 32f, palette.dangerSoft, palette.danger, 0) {
                        cb.onDeleteSavedPointA(item.lat, item.lon)
                    },
                    LinearLayout.LayoutParams(UiKit.dp(ctx, 32f), UiKit.dp(ctx, 32f)).apply {
                        marginEnd = UiKit.dp(ctx, 2f)
                    }
                )
                rowCard.addView(
                    UiKit.makeCircleIconButton(ctx, palette, AppIcon.MORE, 32f, Color.TRANSPARENT, palette.textMuted, 0) {
                        showSavedPointActionsMenu(palette, item)
                    }
                )
                locBody.addView(rowCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = UiKit.dp(ctx, 8f)
                })
            }
        }
    }

    private fun showSavedPointActionsMenu(palette: ThemePalette, item: SavedLocationItem) {
        val box = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(ctx).apply {
            text = item.name.ifBlank { "Sabit A Nöqtəsi" }
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
        })
        box.addView(TextView(ctx).apply {
            text = "%.6f, %.6f".format(java.util.Locale.US, item.lat, item.lon)
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, UiKit.dp(ctx, 2f), 0, UiKit.dp(ctx, 12f))
        })
        lateinit var dlg: android.app.Dialog
        fun addMenuRow(lbl: String, ico: AppIcon, tint: Int, bg: Int, onAct: () -> Unit) {
            box.addView(UiKit.makeChipButton(ctx, palette, lbl, ico, bg, tint, 0, 12f, 14f, 10f, 13.5f) {
                dlg.dismiss()
                onAct()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                bottomMargin = UiKit.dp(ctx, 8f)
            })
        }
        addMenuRow("Sabit A kimi Başlat", AppIcon.PLAY, palette.purple, palette.purpleSoft) {
            cb.onStartPointA(item.lat, item.lon, item.name)
        }
        addMenuRow("Buradan B ünvanına Get", AppIcon.BRANCH, palette.accent, palette.accentSoft) {
            cb.onOpenGoToBFromPointA(item.lat, item.lon, item.name)
        }
        addMenuRow("Xəritədə Göstər", AppIcon.GPS, palette.info, palette.infoSoft) {
            cb.onPickSavedPointAOnMap(item.lat, item.lon, item.name)
        }
        addMenuRow("Adını Dəyişdir", AppIcon.EDIT, palette.text, palette.cardElevated) {
            cb.onRenameSavedPointA(item.lat, item.lon, item.name)
        }
        addMenuRow("Siyahıdan Sil", AppIcon.TRASH, palette.danger, palette.dangerSoft) {
            cb.onDeleteSavedPointA(item.lat, item.lon)
        }
        dlg = UiKit.createBottomSheet(ctx, palette, box)
        dlg.show()
    }

    // ---------------------------------------------------------------------
    // Tab 1: Ultra-Clean Marşrutlar List + '...' Menu + Floating '+' FAB
    // ---------------------------------------------------------------------

    private fun renderRoutesTab(state: AppState, palette: ThemePalette, undoCounts: Map<String, Int>, simStatus: SimUiStatus) {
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
        UiKit.attachPressSpring(profPill, 0.96f)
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
                if (selectedBatchIds.size == 1) {
                    val singleId = selectedBatchIds.first()
                    batchBar.addView(
                        UiKit.makeChipButton(ctx, palette, "Aktiv et", AppIcon.CHECK, palette.info, 0xFFFFFFFF.toInt(), 0, 9f, 8f, 5f, 11.5f) {
                            batchMode = false
                            selectedBatchIds.clear()
                            cb.onSetActiveRoute(singleId)
                        },
                        LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
                    )
                }
                batchBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Köçür", AppIcon.USER, palette.accent, 0xFFFFFFFF.toInt(), 0, 9f, 8f, 5f, 11.5f) {
                        cb.onTransferBatch(selectedBatchIds.toList())
                    },
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(ctx, 6f) }
                )
                batchBar.addView(
                    UiKit.makeChipButton(ctx, palette, "Sil", AppIcon.TRASH, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 8f, 5f, 11.5f) {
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

        // 3b. Konum İdarəetmə Mərkəzi (always accessible quick engine & sim control card)
        liveInfoTextView = null
        liveProgressFill = null
        liveSpeedChipTv = null
        liveSpeedSeekBar = null
        val isErrorBanner = simStatus.mockDenied && simStatus.injectError.isNotBlank() && !simStatus.active
        val cardBg = when {
            isErrorBanner -> palette.dangerSoft
            simStatus.active || simStatus.joystickVisible -> palette.purpleSoft
            else -> palette.card
        }
        val cardStroke = when {
            isErrorBanner -> palette.danger
            simStatus.active || simStatus.joystickVisible -> palette.purple
            else -> palette.border
        }
        val cmdCard = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(ctx, cardBg, 16f, cardStroke, if (simStatus.active || isErrorBanner) 1.2f else 0.8f)
            setPadding(UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f), UiKit.dp(ctx, 13f), UiKit.dp(ctx, 11f))
        }

        val engineStatusTag = when {
            isErrorBanner -> "İnjeksiya Xətası"
            simStatus.hookMode == 2 && simStatus.selinuxLabel.isNotBlank() ->
                "Native Root · ${simStatus.selinuxLabel}"
            simStatus.hookMode == 2 -> "Native Root ptrace"
            simStatus.hookActive -> "LSPosed Sistem Hook"
            simStatus.rootUidGranted -> "Root UID 0 Hazır"
            simStatus.runMode == "noroot" -> "Rootsuz Mock Rejimi"
            else -> "Konum İdarəetmə Mərkəzi"
        }

        val topTapZone = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true
            isFocusable = true
            setOnClickListener { cb.onOpenActiveLiveTarget() }
        }
        UiKit.attachPressSpring(topTapZone, 0.985f)

        val hdrRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val dotColor = when {
            isErrorBanner -> palette.danger
            simStatus.active -> palette.accent
            simStatus.hookActive || simStatus.rootUidGranted -> palette.purple
            else -> palette.textMuted
        }
        val statusDot = View(ctx).apply {
            background = UiKit.roundBox(ctx, dotColor, 99f)
        }
        if (simStatus.active || simStatus.joystickVisible) {
            UiKit.startPulseLoop(statusDot)
        }
        hdrRow.addView(statusDot, LinearLayout.LayoutParams(UiKit.dp(ctx, 8f), UiKit.dp(ctx, 8f)).apply {
            marginEnd = UiKit.dp(ctx, 7f)
        })
        val statusSuffix = when {
            simStatus.active && simStatus.routePaused -> " · FASİLƏ"
            simStatus.active -> " · CANLI"
            simStatus.joystickVisible -> " · JOYSTICK"
            else -> ""
        }
        hdrRow.addView(TextView(ctx).apply {
            text = "$engineStatusTag$statusSuffix"
            setTextColor(if (isErrorBanner) palette.danger else if (simStatus.active || simStatus.joystickVisible) palette.purple else palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(ctx, 6f)
            }
        })
        if (simStatus.active || prof.routes.isNotEmpty()) {
            hdrRow.addView(TextView(ctx).apply {
                text = "Xəritə"
                setTextColor(if (simStatus.active) palette.purple else palette.accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
                setPadding(0, 0, UiKit.dp(ctx, 3f), 0)
            })
            hdrRow.addView(ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(AppIcon.CHEVRON_RIGHT, if (simStatus.active) palette.purple else palette.accent, 2.2f))
            }, LinearLayout.LayoutParams(UiKit.dp(ctx, 14f), UiKit.dp(ctx, 14f)))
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
        cmdCard.addView(topTapZone)

        appendLiveProgressTrack(cmdCard, palette, simStatus)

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
            ) {
                cb.onToggleRepeatLoop()
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(ctx, 6f) }
        )
        val spdChip = UiKit.makeChipButton(
            ctx, palette, formatSpeedBadgeText(prof.settings), AppIcon.CAR,
            palette.surface, palette.accent, palette.border, 99f, 10f, 4.5f, 11.2f
        ) {
            cb.onOpenSpeedRepeatConfig()
        }
        liveSpeedChipTv = (spdChip.getChildAt(1) as? TextView)
        quickPillsRow.addView(spdChip, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        cmdCard.addView(quickPillsRow)

        appendInlineSpeedSlider(cmdCard, palette, prof, simStatus)

        val btnRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val bLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = UiKit.dp(ctx, 6f)
        }
        val bLastLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        if (!simStatus.active) {
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Başlat", AppIcon.PLAY,
                palette.purple, 0xFFFFFFFF.toInt(), 0, 11f, 8f, 7.5f, 12f
            ) { cb.onStartDefaultSimulation() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Joystick", AppIcon.GPS,
                if (simStatus.joystickVisible) palette.accent else palette.cardElevated,
                if (simStatus.joystickVisible) 0xFFFFFFFF.toInt() else palette.text,
                if (simStatus.joystickVisible) 0 else palette.border,
                11f, 8f, 7.5f, 12f
            ) { cb.onToggleJoystick() }, bLp)
            btnRow.addView(UiKit.makeChipButton(
                ctx, palette, "Teleport", AppIcon.SHIELD,
                palette.infoSoft, palette.info, palette.info, 11f, 8f, 7.5f, 12f
            ) { cb.onQuickTeleport() }, bLastLp)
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
                palette.surface, palette.info, palette.border, 11f, 6f, 7.5f, 11.5f
            ) { cb.onQuickTeleport() }, bLastLp)
        }

        cmdCard.addView(btnRow)
        cmdCard.addView(
            UiKit.makeChipButton(
                ctx, palette, "Sabit A → B Ünvana Get", AppIcon.BRANCH,
                palette.accentSoft, palette.accent, palette.accent,
                11f, 12f, 7.5f, 12.2f
            ) { cb.onOpenNavPlanner() },
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(ctx, 7f)
            }
        )
        routesBody.addView(cmdCard, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 8f)
        })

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
                    if (isSimPlayingThis) palette.purple else if (isActive) palette.accent else palette.border,
                    if (isSimPlayingThis || isActive) 1.3f else 0.7f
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
                val badge = UiKit.makeBadge(ctx, "CANLI", palette.purpleSoft, palette.purple, 99f)
                UiKit.startPulseLoop(badge)
                card.addView(
                    badge,
                    LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginStart = UiKit.dp(ctx, 6f)
                    }
                )
            } else if (isActive) {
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
                    UiKit.makeCircleIconButton(
                        ctx, palette,
                        if (isSimPlayingThis) AppIcon.STOP else AppIcon.PLAY,
                        40f,
                        if (isSimPlayingThis) palette.danger else palette.purpleSoft,
                        if (isSimPlayingThis) 0xFFFFFFFF.toInt() else palette.purple,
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
    // Tab 2: Clean Segmented "Fayl | Ayarlar" with Modern Settings Rows
    // ---------------------------------------------------------------------

    private fun renderSettingsTab(state: AppState, palette: ThemePalette, simStatus: SimUiStatus) {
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
                render(state, lastUndoCounts, simStatus)
            }
        }
        segContainer.addView(makeSeg(0, "Fayl İdarəsi", AppIcon.FOLDER), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        segContainer.addView(makeSeg(1, "Ayarlar & API", AppIcon.TOOLS), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        settingsBody.addView(segContainer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(ctx, 12f)
            bottomMargin = UiKit.dp(ctx, 14f)
        })

        val segChanged = lastRenderedSeg != -1 && lastRenderedSeg != settingsSegment
        lastRenderedSeg = settingsSegment

        if (settingsSegment == 0) {
            buildFileSegment(palette, prof)
        } else {
            buildSettingsSegment(state, prof, palette, simStatus)
        }

        if (segChanged) {
            settingsBody.alpha = 0.25f
            settingsBody.translationY = UiKit.dpF(ctx, 8f)
            settingsBody.animate().alpha(1f).translationY(0f).setDuration(180L).setInterpolator(DecelerateInterpolator()).start()
        }

        settingsBody.addView(TextView(ctx).apply {
            text = "Marşrut Studiyası v2.3.0 · Native ptrace & LSPosed Mühərriki"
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
            grp.addView(UiKit.makeSettingsRow(ctx, palette, AppIcon.SAVE, "Fərqli .bak Kimi Saxla", "Yeni marşrut ehtiyat faylı yarat (.bak)", "", palette.accent) {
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

    private fun buildSettingsSegment(state: AppState, prof: ProfileWorkspace, palette: ThemePalette, simStatus: SimUiStatus) {
        val statusLabel = when {
            simStatus.hookMode == 2 -> "Native Root Aktiv"
            simStatus.rootUidGranted && simStatus.hookActive -> "Root + LSPosed Aktiv"
            simStatus.hookActive && simStatus.selfXposed -> "LSPosed + IPC Aktiv"
            simStatus.hookActive -> "LSPosed Sistem Aktiv"
            simStatus.mockDenied -> "İnjeksiya Xətası"
            simStatus.rootUidGranted -> "UID 0 Hazır"
            simStatus.rootMockReady -> "TestProvider Aktiv"
            else -> "Yoxla"
        }
        val statusSub = when {
            simStatus.injectError.isNotBlank() && !simStatus.hookActive -> simStatus.injectError
            simStatus.hookMode == 2 -> {
                val se = if (simStatus.selinuxLabel.isNotBlank()) " · SELinux: ${simStatus.selinuxLabel}" else ""
                "inj64 + libmarsrut_art.so android & GMS-də aktivdir$se"
            }
            simStatus.hookActive && simStatus.rootUidGranted -> "LSPosed android/GMS hookları və Root (UID 0) hazırdır"
            simStatus.hookActive -> "android (system_server) & GMS hookları aktivdir"
            simStatus.rootUidGranted -> "Root UID 0 hazırdır; startda SELinux Permissive + inj64 qoşulacaq"
            simStatus.selfXposed -> "Modul aktivdir; LSPosed Scope-da android & GMS seçin"
            else -> "Root icazəsi verin (inj64) və ya LSPosed aktivləşdirin"
        }
        val runModeLabel = when (simStatus.runMode) {
            "root" -> "Root Rejimi"
            "xposed" -> "LSPosed"
            "noroot" -> "Rootsuz"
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
                if (simStatus.rootUidGranted) "Mock Location, Overlay və Lokasiya icazələri Root ilə verildi"
                else "Toxunaraq su Root icazəsi istəyin və icazələri avtomatik açın",
                if (simStatus.rootUidGranted) "UID 0 Aktiv" else "İcazə İstə",
                if (simStatus.rootUidGranted) palette.accent else palette.purple,
                false
            ) { cb.onRequestRootAccess() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.BOLT,
                "İş Rejimi",
                "Native ptrace (inj64) və ya LSPosed / Rootsuz Mock keçidi",
                runModeLabel, palette.purple
            ) {
                DialogViews.showSingleChoiceSheet(
                    ctx, palette, "Mühərrik İş Rejimi", "",
                    listOf(
                        Triple("auto", "Avtomatik (Tövsiyə)", "Əvvəl LSPosed Hook, yoxdursa su + SELinux Permissive + inj64"),
                        Triple("root", "Root Rejimi (inj64 + Permissive)", "Simulyasiya boyu setenforce 0 + system_server & GMS injeksiya (Stopda bərpa)"),
                        Triple("xposed", "LSPosed Sistem Hook", "Yalnız Zygisk/LSPosed Binder IPC ilə işlə"),
                        Triple("noroot", "Rootsuz (Tərtibatçı Seçimləri)", "su istəmədən Developer Mock Location (TestProvider) ilə işlə")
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
                if (simStatus.joystickVisible) "Aktiv" else "Sönülü",
                if (simStatus.joystickVisible) palette.accent else palette.info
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
            append(if (simStatus.cellEnabled) "Cell: ${simStatus.cellMcc}/${simStatus.cellMnc}" else "Cell: Sönülü")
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
                    if (simStatus.jitterEnabled) "Aktiv" else "Sönülü",
                    simStatus.jitterRadiusM,
                    simStatus.updateIntervalMs
                ),
                "${simStatus.updateIntervalMs}ms", palette.info
            ) { cb.onOpenAntiDriftConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.FOOT,
                "Addım Sensoru (Step Counter)",
                "Hərəkət zamanı STEP_COUNTER & STEP_DETECTOR siqnalı",
                if (prof.settings.isMockStep || simStatus.stepEnabled) {
                    "%.1f Hz".format(java.util.Locale.US, prof.settings.mockStrideFrequency)
                } else "Sönülü",
                palette.warning
            ) { cb.onOpenStepSpoofConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            grp.addView(UiKit.makeSettingsRow(
                ctx, palette, AppIcon.WIFI,
                "Wi-Fi & Mobil Qüllə (CellInfo)",
                wifiCellSummary,
                if (simStatus.wifiEnabled || simStatus.cellEnabled) "Aktiv" else "Sönülü",
                palette.purple
            ) { cb.onOpenWifiCellConfig() })
            grp.addView(UiKit.makeDivider(ctx, palette, 2f))
            val completeSummary = if (!simStatus.routeCompleteAlert) {
                "Sonlu marşrut bitəndə bildiriş və səs sönülüdür"
            } else if (simStatus.routeCompleteSoundUri == "silent") {
                if (simStatus.routeCompleteVibrate) "Səssiz bildiriş · Vibrasiya aktiv" else "Səssiz bildiriş"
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
