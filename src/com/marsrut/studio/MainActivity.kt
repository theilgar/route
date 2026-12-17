package com.marsrut.studio

import android.Manifest
import android.app.Activity
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.MotionEvent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.media.AudioManager
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Looper
import android.os.PowerManager
import android.provider.OpenableColumns
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import com.marsrut.studio.ipc.PrefsStore
import com.marsrut.studio.ipc.RootHelper
import com.marsrut.studio.ipc.SystemBridge
import com.marsrut.studio.model.SimState
import com.marsrut.studio.service.SimForegroundService
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Primary native Android Activity for Marşrut Studiyası v2.0.0.
 * Zero WebView, zero HTML/JS/CSS: orchestrates the 2-tab workspace, lazy interactive
 * tile/vector MapCanvasView, 3-mode route editor, multi-engine routing, Gemini AI, and SAF I/O.
 */
class MainActivity : Activity(), WorkspaceCallbacks, MapCanvasListener {

    companion object {
        private const val REQ_OPEN_FILE = 1001
        private const val UI_PREFS = "ui_prefs"
        private const val KEY_TEXT_SCALE = "text_scale"
        private const val REQ_SAVE_FILE = 1002
        private const val REQ_LOCATION = 2001
        private const val REQ_ENGINE_LOCATION = 2002
        private const val REQ_OVERLAY_JOYSTICK = 2004
        private const val REQ_POST_NOTIF = 2005
        private const val REQ_PICK_RINGTONE = 2006
        private const val REQ_BG_LOCATION = 2007
        private const val REQ_BATTERY_OPT = 2008
        private const val STATE_FILE_NAME = "workspace.json"
        private const val CRASH_FILE_NAME = "last_crash.txt"

        @JvmStatic
        fun isModuleLoadedByXposed(): Boolean = false
    }

    private lateinit var state: AppState
    private val undoStacks = mutableMapOf<String, MutableList<UndoEntry>>()
    private var undoSequence = AtomicInteger(0)

    private lateinit var rootFrame: FrameLayout
    private lateinit var workspaceScreens: WorkspaceScreens
    private lateinit var toastOverlay: ToastOverlay

    // Full-screen lazy map overlay views
    private lateinit var mapOverlay: FrameLayout
    private lateinit var mapCanvas: MapCanvasView
    private lateinit var topSearchBar: LinearLayout
    private lateinit var etSearch: EditText
    private lateinit var searchDropdown: LinearLayout
    private lateinit var rightFabStack: LinearLayout
    private lateinit var bottomDockContainer: FrameLayout

    private var mapOpen = false
    private var mapOpenedDirectlyForNav = false
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private lateinit var mapTopContainer: LinearLayout
    private var myLocation: Location? = null
    private var searchPin: SearchResultItem? = null
    private var teleportPin: Triple<Double, Double, String>? = null

    // Root / LSPosed Simulation Engine state
    private lateinit var prefsStore: PrefsStore
    private lateinit var simState: SimState
    private var simStatus = SimUiStatus()
    private var hookActiveCached = false
    private var hookModeCached = SystemBridge.HOOK_MODE_NONE
    private var lastShownInjectError = ""
    private var notifPermissionAsked = false
    private var pendingEngineAction: (() -> Unit)? = null
    private var pendingOverlayJoystick = false
    private var pendingSoundPickCallback: ((String, String) -> Unit)? = null
    private var savedLocationsCached: List<SavedLocationItem> = emptyList()

    private fun reloadSavedLocationsCache() {
        savedLocationsCached = prefsStore.loadFavorites().map { gp ->
            SavedLocationItem(
                name = gp.name.ifBlank { "%.5f, %.5f".format(Locale.US, gp.lat, gp.lon) },
                lat = gp.lat,
                lon = gp.lon
            )
        }
    }

    private val simBroadcastReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent == null || intent.action != SimForegroundService.ACTION_STATE_BROADCAST) return
            val prevActive = simStatus.active
            val prevPlaying = simStatus.routePlaying
            val prevPaused = simStatus.routePaused
            val prevRouteId = simStatus.activeRouteId
            val prevJoy = simStatus.joystickVisible

            hookActiveCached = intent.getBooleanExtra("hookActive", hookActiveCached)
            hookModeCached = intent.getIntExtra("hookMode", hookModeCached)
            val errMsg = intent.getStringExtra("injectError") ?: SimForegroundService.sLastInjectError
            val deniedNow = intent.getBooleanExtra("mockDenied", SimForegroundService.sMockSecurityDenied)
            val sePerm = intent.getBooleanExtra("selinuxPermissive", RootHelper.sSelinuxPermissive)
            val seLbl = intent.getStringExtra("selinuxLabel") ?: RootHelper.sSelinuxModeLabel
            val bcActive = intent.getBooleanExtra("active", false)
            val bcLat = intent.getDoubleExtra("lat", simState.lat)
            val bcLon = intent.getDoubleExtra("lon", simState.lon)
            val bcSpeed = intent.getFloatExtra("speed", 0f)
            val bcBearing = intent.getFloatExtra("bearing", simState.bearing)
            simState.active = bcActive
            if (bcActive) {
                simState.lat = bcLat
                simState.lon = bcLon
                simState.speed = bcSpeed
                simState.bearing = bcBearing
            }
            if (prevPlaying != intent.getBooleanExtra("routePlaying", false)) {
                reloadSavedLocationsCache()
            }
            refreshSimStatusSnapshot(
                activeOverride = bcActive,
                latOverride = bcLat,
                lonOverride = bcLon,
                speedOverride = bcSpeed,
                routePlaying = intent.getBooleanExtra("routePlaying", false),
                routePaused = intent.getBooleanExtra("routePaused", false),
                activeRouteId = intent.getStringExtra("activeRouteId") ?: "",
                activeRouteName = intent.getStringExtra("activeRouteName") ?: "",
                routeDoneM = intent.getDoubleExtra("routeDoneM", 0.0),
                routeTotalM = intent.getDoubleExtra("routeTotalM", 0.0),
                joystick = intent.getBooleanExtra("joystick", false),
                mockDenied = deniedNow,
                injectError = errMsg,
                selinuxPermissive = sePerm,
                selinuxLabel = seLbl
            )
            if (deniedNow && errMsg.isNotBlank() && errMsg != lastShownInjectError) {
                lastShownInjectError = errMsg
                showToast("İnjeksiya xətası: $errMsg", isError = true)
            } else if (!deniedNow && hookActiveCached) {
                lastShownInjectError = ""
            }
            if (mapOpen) {
                mapCanvas.setLiveCursorTarget(bcActive, bcLat, bcLon, bcBearing, bcSpeed)
                val stateChanged = (prevActive != simStatus.active || prevPlaying != simStatus.routePlaying ||
                    prevPaused != simStatus.routePaused || prevRouteId != simStatus.activeRouteId ||
                    prevJoy != simStatus.joystickVisible)
                val nowMs = System.currentTimeMillis()
                if (stateChanged) {
                    lastDockProgressRenderMs = nowMs
                    syncMapOverlays()
                    renderBottomDock()
                } else if (simStatus.routePlaying && nowMs - lastDockProgressRenderMs >= 400L) {
                    lastDockProgressRenderMs = nowMs
                    renderBottomDock()
                }
            } else {
                workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            }
        }
    }

    // Active editing state
    private var editActive = false
    private var editMode = EditMode.ROUTE
    private var routeTransport = TransportProfile.CAR
    private var routeWaypoints = mutableListOf<RouteWaypoint>()
    private var selectedVertexIdx = -1
    private val routingOpSeq = AtomicInteger(0)
    private var lastLiveDragMs = 0L

    private var shortcut = ShortcutState()
    private var optPreview = OptPreviewState()
    private var navPlan = NavPlanState()
    private var cardCollapsed = false
    private var lastDockProgressRenderMs = 0L

    private var pendingExportText: String = ""
    private val viewportSyncRunnable = Runnable {
        if (mapOpen && editActive && editMode == EditMode.ROUTE) {
            syncMapOverlays()
        }
    }

    // ---------------------------------------------------------------------
    // Lifecycle & Crash Handler
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashRecorder()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        state = loadWorkspaceFromDisk()
        applyThemePrefs()
        prefsStore = PrefsStore(this)
        SimForegroundService.ensureNotificationChannels(this)
        simState = prefsStore.loadState()
        if (!simState.mockSimEnabled && prefsStore.isMockSimEnabled()) {
            simState.mockSimEnabled = true
        }
        reloadSavedLocationsCache()
        syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
        refreshSimStatusSnapshot()

        buildRootHierarchy()
        applySystemBars()
        workspaceScreens.switchTab(0, state, buildUndoCountsMap(), animate = false, simStatus = simStatus)
        syncMapLayer()

        val filter = IntentFilter(SimForegroundService.ACTION_STATE_BROADCAST)
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(simBroadcastReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
        } else {
            registerReceiver(simBroadcastReceiver, filter)
        }
        refreshHookCheckAsync()
        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        if (intent?.getBooleanExtra("open_live_route", false) == true) {
            intent.removeExtra("open_live_route")
            onOpenActiveLiveTarget()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshHookCheckAsync()
        refreshSimStatusSnapshot()
        if (!mapOpen) {
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        }
        if (pendingOverlayJoystick && (Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this))) {
            pendingOverlayJoystick = false
            executeToggleJoystickNow()
        }
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(simBroadcastReceiver)
        } catch (_: Exception) {
        }
        super.onDestroy()
    }

    override fun onPause() {
        super.onPause()
        saveWorkspaceToDisk()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            searchDropdown.visibility == View.VISIBLE -> searchDropdown.visibility = View.GONE
            workspaceScreens.isDrawerOpen() -> workspaceScreens.closeDrawer()
            navPlan.active -> exitNavPlannerMode()
            editActive -> exitEditorMode()
            optPreview.active -> cancelOptimalPreview()
            mapOpen -> closeMapOverlay()
            workspaceScreens.exitLocationBatchModeIfActive(state) -> {}
            workspaceScreens.exitBatchModeIfActive(state) -> {}
            workspaceScreens.currentTabIndex() != 0 -> {
                workspaceScreens.switchTab(0, state, buildUndoCountsMap(), animate = true, simStatus = simStatus)
            }
            else -> moveTaskToBack(true)
        }
    }

    private fun installCrashRecorder() {
        val prevHandler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { t, e ->
            try {
                File(filesDir, CRASH_FILE_NAME).writeText("${t.name}: ${e.stackTraceToString()}")
            } catch (_: Exception) {
            }
            prevHandler?.uncaughtException(t, e)
        }
    }

    private fun applySystemBars() {
        val palette = ThemePalette.of(state.ui.theme)
        window.statusBarColor = palette.bg
        window.navigationBarColor = palette.surface
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            @Suppress("DEPRECATION")
            val flags = if (palette.isDark) {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            } else {
                View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
            }
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = flags
        }
    }

    // ---------------------------------------------------------------------
    // Workspace Persistence
    // ---------------------------------------------------------------------

    private fun loadWorkspaceFromDisk(): AppState {
        val f = File(filesDir, STATE_FILE_NAME)
        if (f.exists()) {
            try {
                val txt = f.readText(StandardCharsets.UTF_8)
                return BakCodec.loadAppStateJson(txt)
            } catch (_: Exception) {
            }
        }
        val starterRoute = BakCodec.createEmptyRoute("Bakı Şəhər Mərkəzi").apply {
            val pts = listOf(
                RoutePoint(40.3798, 49.8482, id = BakCodec.generateId(1), name = "28 May"),
                RoutePoint(40.4005, 49.8528, id = BakCodec.generateId(2), name = "Gənclik"),
                RoutePoint(40.4126, 49.8551, id = BakCodec.generateId(3), name = "Nərimanov")
            )
            points = pts.toMutableList()
            waypoints = pts.map { RouteWaypoint(it.latitude, it.longitude, it.name) }.toMutableList()
            BakCodec.syncRouteEndpoints(this)
        }
        val defaultProf = ProfileWorkspace(
            id = BakCodec.generateId(),
            name = "Əsas Profil",
            routes = mutableListOf(starterRoute),
            activeRouteId = starterRoute.id,
            selectedRouteId = starterRoute.id
        )
        return AppState(
            version = 2,
            activeProfileId = defaultProf.id,
            profiles = mutableListOf(defaultProf),
            ui = UiConfig()
        )
    }

    private fun saveWorkspaceToDisk() {
        try {
            val json = BakCodec.serializeAppStateJson(state)
            val tmp = File(filesDir, "$STATE_FILE_NAME.tmp")
            FileOutputStream(tmp).use { it.write(json.toByteArray(StandardCharsets.UTF_8)) }
            tmp.renameTo(File(filesDir, STATE_FILE_NAME))
        } catch (_: Exception) {
        }
    }

    private fun activeProfile(): ProfileWorkspace {
        return state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()
    }

    private fun selectedRoute(): RouteModel? {
        val prof = activeProfile()
        return prof.routes.firstOrNull { it.id == prof.selectedRouteId }
            ?: prof.routes.firstOrNull { it.id == prof.activeRouteId }
            ?: prof.routes.firstOrNull()
    }

    private fun findRoute(routeId: String): RouteModel? = activeProfile().routes.firstOrNull { it.id == routeId }

    private fun buildUndoCountsMap(): Map<String, Int> {
        val map = mutableMapOf<String, Int>()
        for ((k, list) in undoStacks) map[k] = list.size
        return map
    }

    private fun showToast(msg: String, isError: Boolean = false) {
        runOnUiThread {
            toastOverlay.show(msg, ThemePalette.of(state.ui.theme), isError)
        }
    }

    /** Toast with a "Geri al" action that reverts the last undo snapshot of [routeId]. */
    private fun showUndoToast(msg: String, routeId: String) {
        runOnUiThread {
            toastOverlay.show(msg, ThemePalette.of(state.ui.theme), actionLabel = "Geri al") {
                performStepUndo(routeId)
            }
        }
    }

    // ---------------------------------------------------------------------
    // UI Hierarchy Construction
    // ---------------------------------------------------------------------

    private fun buildRootHierarchy() {
        UiKit.initFonts(this)
        rootFrame = FrameLayout(this)
        workspaceScreens = WorkspaceScreens(this, this).apply {
            onInternalTabTap = { tabIdx ->
                workspaceScreens.switchTab(tabIdx, state, buildUndoCountsMap(), animate = true, simStatus = simStatus)
            }
        }
        rootFrame.addView(workspaceScreens.rootView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        buildMapOverlay()
        rootFrame.addView(mapOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        toastOverlay = ToastOverlay(this)
        rootFrame.addView(toastOverlay, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).apply {
            topMargin = UiKit.dp(this@MainActivity, 14f)
            marginStart = UiKit.dp(this@MainActivity, 16f)
            marginEnd = UiKit.dp(this@MainActivity, 16f)
        })

        rootFrame.setOnApplyWindowInsetsListener { _, insets ->
            @Suppress("DEPRECATION")
            topInsetPx = insets.systemWindowInsetTop
            @Suppress("DEPRECATION")
            bottomInsetPx = insets.systemWindowInsetBottom
            workspaceScreens.applySystemInsets(topInsetPx, bottomInsetPx)
            if (::mapTopContainer.isInitialized) {
                mapTopContainer.setPadding(
                    UiKit.dp(this@MainActivity, 14f),
                    topInsetPx + UiKit.dp(this@MainActivity, 10f),
                    UiKit.dp(this@MainActivity, 14f),
                    0
                )
            }
            if (::bottomDockContainer.isInitialized) {
                bottomDockContainer.setPadding(0, 0, 0, bottomInsetPx)
            }
            updateToastPosition()
            insets
        }

        setContentView(rootFrame)
        UiKit.installFontWalker(rootFrame)
    }

    private fun updateToastPosition() {
        val lp = toastOverlay.layoutParams as? FrameLayout.LayoutParams ?: return
        val targetTop = if (mapOpen) topInsetPx + UiKit.dp(this, 68f) else topInsetPx + UiKit.dp(this, 10f)
        if (lp.topMargin != targetTop) {
            lp.topMargin = targetTop
            toastOverlay.layoutParams = lp
        }
    }

    private fun buildMapOverlay() {
        mapOverlay = FrameLayout(this).apply { visibility = View.GONE }
        mapCanvas = MapCanvasView(this).apply { listener = this@MainActivity }
        mapOverlay.addView(mapCanvas, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        // Top Bar Container (Unified Floating Search Capsule + Search Dropdown)
        mapTopContainer = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(UiKit.dp(this@MainActivity, 14f), topInsetPx + UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 14f), 0)
        }
        topSearchBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        etSearch = EditText(this).apply {
            hint = "Axtar və ya koordinat..."
            isSingleLine = true
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setPadding(UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 8f))
            setOnEditorActionListener { _, actionId, _ ->
                if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                    executePlaceSearch(text.toString())
                    true
                } else false
            }
        }
        searchDropdown = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
            elevation = UiKit.dpF(this@MainActivity, 8f)
        }
        mapTopContainer.addView(topSearchBar)
        mapTopContainer.addView(searchDropdown, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 6f)
        })
        mapOverlay.addView(mapTopContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // Compact Right FAB Cluster (Fit + GPS only; shifts cleanly above BottomDock)
        rightFabStack = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(0, 0, UiKit.dp(this@MainActivity, 14f), UiKit.dp(this@MainActivity, 12f))
        }
        mapOverlay.addView(rightFabStack, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.END))

        // Bottom Dock (Route Card OR Optimal Preview OR Compact 3-Mode Editor Dock)
        bottomDockContainer = FrameLayout(this).apply {
            elevation = UiKit.dpF(this@MainActivity, 12f)
            setPadding(0, 0, 0, bottomInsetPx)
            addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val dockH = (bottom - top).coerceAtLeast(0)
                rightFabStack.translationY = -dockH.toFloat()
                mapCanvas.setAttributionBottomOffset(dockH)
            }
        }
        mapOverlay.addView(bottomDockContainer, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
    }

    private fun refreshWorkspaceAndMap() {
        saveWorkspaceToDisk()
        syncSettingsToEngine(pushIfActive = SimForegroundService.sLiveState.active, syncStepFromProfile = false)
        refreshSimStatusSnapshot()
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        if (mapOpen) {
            renderMapTopAndFabs()
            renderBottomDock()
            syncMapOverlays()
        }
    }

    private fun syncMapLayer() {
        val layerId = TileLayerId.resolve(state.ui.provider, state.ui.layer)
        mapCanvas.setTileLayer(layerId, state.ui.theme == "dark")
    }

    private fun openMapOverlay(fitToRoute: Boolean = true) {
        mapOpen = true
        updateToastPosition()
        searchDropdown.visibility = View.GONE
        syncMapLayer()
        renderMapTopAndFabs()
        renderBottomDock()
        syncMapOverlays()

        mapOverlay.visibility = View.VISIBLE
        mapOverlay.alpha = 0f
        mapOverlay.translationY = UiKit.dpF(this, 24f)
        mapOverlay.animate().alpha(1f).translationY(0f).setDuration(220).setInterpolator(DecelerateInterpolator()).start()

        if (fitToRoute) {
            mapOverlay.post { fitCameraToSelectedRoute(animate = false) }
        }
    }

    private fun closeMapOverlay() {
        if (::mapCanvas.isInitialized) mapCanvas.removeCallbacks(viewportSyncRunnable)
        hideKeyboard()
        editActive = false
        optPreview = OptPreviewState()
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        navPlan.pendingAddPoint = null
        navPlan.pendingAddLabel = ""
        navPlan.pendingAddStartNow = false
        mapOpenedDirectlyForNav = false
        searchDropdown.visibility = View.GONE
        mapOpen = false
        updateToastPosition()
        mapOverlay.animate().alpha(0f).translationY(UiKit.dpF(this, 20f)).setDuration(180).withEndAction {
            mapOverlay.visibility = View.GONE
        }.start()
        refreshSimStatusSnapshot()
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
    }

    private fun fitCameraToSelectedRoute(animate: Boolean = true) {
        val r = selectedRoute()
        val pts = when {
            navPlan.active -> {
                val chosenCoords = if (navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
                    listOfNotNull(navPlan.pendingAddPoint)
                } else {
                    navPlan.candidates.getOrNull(navPlan.selectedIdx)?.coords
                }
                when {
                    !chosenCoords.isNullOrEmpty() -> chosenCoords
                    navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A -> listOfNotNull(navPlan.pendingAddPoint)
                    else -> listOfNotNull(navPlan.pointA, navPlan.pointB)
                }.ifEmpty {
                    listOfNotNull(myLocation?.let { RouteWaypoint(it.latitude, it.longitude) })
                        .ifEmpty { listOf(RouteWaypoint(40.4093, 49.8671)) }
                }
            }
            r != null && r.points.isNotEmpty() -> r.points.map { RouteWaypoint(it.latitude, it.longitude) }
            myLocation != null -> listOf(RouteWaypoint(myLocation!!.latitude, myLocation!!.longitude))
            else -> listOf(RouteWaypoint(40.4093, 49.8671))
        }
        val topPad = topInsetPx + UiKit.dp(this, 76f)
        val bottomPad = maxOf(UiKit.dp(this, 180f), bottomDockContainer.height + UiKit.dp(this, 24f))
        mapCanvas.fitBounds(pts, topPad, bottomPad, animate)
    }

    private fun renderMapTopAndFabs() {
        val palette = ThemePalette.of(state.ui.theme)
        topSearchBar.removeAllViews()

        // Unified floating Google Maps style pill: [ <-  Search...  | Search | Layers ]
        val pill = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBox(this@MainActivity, palette.surface, 999f, palette.border, 0.8f)
            elevation = UiKit.dpF(this@MainActivity, 8f)
            setPadding(UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 3f), UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 3f))
        }

        pill.addView(
            UiKit.makeCircleIconButton(this, palette, AppIcon.BACK, 38f, Color.TRANSPARENT, palette.text, 0) {
                onBackPressed()
            },
            LinearLayout.LayoutParams(UiKit.dp(this, 38f), UiKit.dp(this, 38f))
        )

        etSearch.setTextColor(palette.text)
        etSearch.setHintTextColor(palette.textMuted)
        etSearch.setBackgroundColor(Color.TRANSPARENT)
        if (etSearch.parent != null) (etSearch.parent as ViewGroup).removeView(etSearch)
        pill.addView(etSearch, LinearLayout.LayoutParams(0, UiKit.dp(this, 40f), 1f))

        pill.addView(
            UiKit.makeCircleIconButton(this, palette, AppIcon.SEARCH, 38f, palette.accentSoft, palette.accent, 0) {
                executePlaceSearch(etSearch.text.toString())
            },
            LinearLayout.LayoutParams(UiKit.dp(this, 38f), UiKit.dp(this, 38f)).apply { marginEnd = UiKit.dp(this@MainActivity, 4f) }
        )

        pill.addView(View(this).apply {
            setBackgroundColor(palette.border)
        }, LinearLayout.LayoutParams(maxOf(1, UiKit.dp(this, 1f)), UiKit.dp(this, 20f)).apply { marginEnd = UiKit.dp(this@MainActivity, 2f) })

        pill.addView(
            UiKit.makeCircleIconButton(this, palette, AppIcon.LAYERS, 38f, Color.TRANSPARENT, palette.text, 0) {
                showMapLayerPickerSheet()
            },
            LinearLayout.LayoutParams(UiKit.dp(this, 38f), UiKit.dp(this, 38f))
        )

        topSearchBar.addView(pill, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 48f)))

        // Sleek 2-button Right FAB stack (Fit + GPS only; pinch / double-tap / double-tap-slide handles zoom)
        rightFabStack.removeAllViews()
        val gap = LinearLayout.LayoutParams(UiKit.dp(this, 44f), UiKit.dp(this, 44f)).apply { bottomMargin = UiKit.dp(this@MainActivity, 8f) }
        val last = LinearLayout.LayoutParams(UiKit.dp(this, 44f), UiKit.dp(this, 44f))
        rightFabStack.addView(UiKit.makeCircleIconButton(this, palette, AppIcon.FIT, 44f, palette.surface, palette.accent, palette.border) {
            fitCameraToSelectedRoute(animate = true)
        }.apply { elevation = UiKit.dpF(this@MainActivity, 6f) }, gap)
        rightFabStack.addView(UiKit.makeCircleIconButton(this, palette, AppIcon.GPS, 44f, palette.surface, palette.info, palette.border) {
            requestCurrentLocationAndCenter()
        }.apply { elevation = UiKit.dpF(this@MainActivity, 6f) }, last)
    }

    private fun showMapLayerPickerSheet() {
        val palette = ThemePalette.of(state.ui.theme)
        val choices = listOf(
            Triple("google|street", "Google Maps Küçə", "Küçələr, binalar və yer adları"),
            Triple("google|sat", "Google Peyk Hibrid", "Peyk görüntüsü üzərində yollar"),
            Triple("carto|street", "CARTO Voyager HD", "Yumşaq rəngli, oxunaqlı küçə xəritəsi"),
            Triple("carto|dark", "CARTO Qaranlıq", "Qaranlıq mövzu ilə uyğun xəritə"),
            Triple("osm|street", "OpenStreetMap Standart", "Açıq mənbəli standart xəritə"),
            Triple("osm|sat", "Esri World Peyk", "Yüksək dəqiqlikli peyk görüntüsü")
        )
        val current = if (state.ui.layer == "dark") "carto|dark" else "${state.ui.provider}|${state.ui.layer}"
        DialogViews.showSingleChoiceSheet(this, palette, "Xəritə qatı", "Təchizatçı və görünüş", choices, current, AppIcon.LAYERS) { id ->
            state.ui.provider = id.substringBefore('|')
            state.ui.layer = id.substringAfter('|')
            syncMapLayer()
            refreshWorkspaceAndMap()
        }
    }

    private fun executePlaceSearch(query: String) {
        hideKeyboard()
        val trimmed = query.trim()
        if (trimmed.isBlank()) {
            searchDropdown.visibility = View.GONE
            return
        }
        showToast("Axtarılır...")
        thread {
            val items = NetworkEngines.searchPlaces(trimmed, limit = 6)
            runOnUiThread {
                val palette = ThemePalette.of(state.ui.theme)
                searchDropdown.removeAllViews()
                searchDropdown.background = UiKit.roundBox(this, palette.surface, 14f, palette.border, 1f)
                searchDropdown.setPadding(UiKit.dp(this, 6f), UiKit.dp(this, 6f), UiKit.dp(this, 6f), UiKit.dp(this, 6f))
                if (items.isEmpty()) {
                    searchDropdown.visibility = View.GONE
                    showToast("Heç nə tapılmadı", isError = true)
                    return@runOnUiThread
                }
                for (item in items) {
                    val row = buildSearchResultRow(palette, item) {
                        searchDropdown.visibility = View.GONE
                        if (navPlan.active) {
                            searchPin = null
                            when (navPlan.pickTarget) {
                                MapPickTarget.SIMPLE_ADD_A -> {
                                    navPlan.pendingAddLabel = item.shortName
                                    navPlan.pendingAddPoint = RouteWaypoint(item.latitude, item.longitude, item.shortName)
                                    mapCanvas.animateTo(item.latitude, item.longitude, maxOf(mapCanvas.zoom, 15.6))
                                    renderBottomDock()
                                    syncMapOverlays()
                                }
                                MapPickTarget.PICK_A -> {
                                    setNavPointA(item.latitude, item.longitude, item.shortName)
                                    mapCanvas.animateTo(item.latitude, item.longitude, maxOf(mapCanvas.zoom, 15.2))
                                }
                                else -> {
                                    setNavPointB(item.latitude, item.longitude, item.shortName)
                                    mapCanvas.animateTo(item.latitude, item.longitude, maxOf(mapCanvas.zoom, 15.2))
                                }
                            }
                        } else {
                            searchPin = item
                            mapCanvas.animateTo(item.latitude, item.longitude, maxOf(mapCanvas.zoom, 15.5))
                            syncMapOverlays()
                        }
                    }
                    searchDropdown.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = UiKit.dp(this@MainActivity, 2f)
                    })
                }
                searchDropdown.visibility = View.VISIBLE
            }
        }
    }

    /** One place-search result: pin tile, short name, full address underneath. */
    private fun buildSearchResultRow(palette: ThemePalette, item: SearchResultItem, onClick: () -> Unit): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(this@MainActivity, palette.surface, palette.ripple, UiKit.RADIUS_SM, 0, 0f)
            setPadding(UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 8f))
            minimumHeight = UiKit.dp(this@MainActivity, 48f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(FrameLayout(this@MainActivity).apply {
                background = UiKit.roundBox(this@MainActivity, palette.accentSoft, UiKit.RADIUS_SM)
                addView(ImageView(this@MainActivity).apply {
                    setImageDrawable(VectorIconDrawable(AppIcon.PIN, palette.accent, 2.0f))
                }, FrameLayout.LayoutParams(UiKit.dp(this@MainActivity, 18f), UiKit.dp(this@MainActivity, 18f), Gravity.CENTER))
            }, LinearLayout.LayoutParams(UiKit.dp(this@MainActivity, 34f), UiKit.dp(this@MainActivity, 34f)).apply { marginEnd = UiKit.dp(this@MainActivity, 10f) })
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                addView(TextView(this@MainActivity).apply {
                    text = item.shortName.ifBlank { item.title }
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                    typeface = UiKit.font(Typeface.BOLD)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
                if (item.title.isNotBlank() && item.title != item.shortName) addView(TextView(this@MainActivity).apply {
                    text = item.title
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                    setPadding(0, UiKit.dp(this@MainActivity, 2f), 0, 0)
                })
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    private fun transportIcon(p: TransportProfile): AppIcon = when (p) {
        TransportProfile.CAR -> AppIcon.CAR
        TransportProfile.FOOT -> AppIcon.FOOT
        TransportProfile.BIKE -> AppIcon.BIKE
        TransportProfile.STRAIGHT -> AppIcon.STRAIGHT
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        val focusView = currentFocus
        imm.hideSoftInputFromWindow(focusView?.windowToken ?: etSearch.windowToken, 0)
        focusView?.clearFocus()
        etSearch.clearFocus()
    }

    // ---------------------------------------------------------------------
    // Bottom Dock Rendering (Route Card / Optimal Preview / 3-Mode Editor)
    // ---------------------------------------------------------------------

    private fun renderBottomDock() {
        val palette = ThemePalette.of(state.ui.theme)
        bottomDockContainer.removeAllViews()
        val route = selectedRoute()

        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(this@MainActivity, palette.surface, 22f, palette.border, 0.8f)
            elevation = UiKit.dpF(this@MainActivity, 10f)
            setPadding(UiKit.dp(this@MainActivity, 14f), 0, UiKit.dp(this@MainActivity, 14f), UiKit.dp(this@MainActivity, 12f))
        }
        // Grab strip (same handle as bottom sheets). On the route card: drag down to collapse,
        // drag up to expand, tap to toggle.
        val collapsible = route != null && !navPlan.active && !editActive && !optPreview.active
        val grab = FrameLayout(this).apply {
            addView(View(this@MainActivity).apply {
                background = UiKit.roundBox(this@MainActivity, UiKit.withAlpha(palette.textMuted, 0x66), UiKit.RADIUS_PILL)
            }, FrameLayout.LayoutParams(UiKit.dp(this@MainActivity, 36f), UiKit.dp(this@MainActivity, 4f), Gravity.CENTER))
            if (collapsible) {
                contentDescription = if (cardCollapsed) "Kartı açmaq üçün yuxarı çəkin" else "Kartı yığmaq üçün aşağı çəkin"
                var downY = 0f
                setOnTouchListener { _, ev ->
                    when (ev.actionMasked) {
                        MotionEvent.ACTION_DOWN -> { downY = ev.rawY; card.animate().cancel() }
                        MotionEvent.ACTION_MOVE -> {
                            val dy = ev.rawY - downY
                            card.translationY = (dy * 0.4f).coerceIn(-UiKit.dpF(this@MainActivity, 20f), UiKit.dpF(this@MainActivity, 36f))
                        }
                        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                            val dy = ev.rawY - downY
                            val th = UiKit.dpF(this@MainActivity, 28f)
                            val want = when {
                                dy > th -> true
                                dy < -th -> false
                                ev.actionMasked == MotionEvent.ACTION_UP && kotlin.math.abs(dy) < UiKit.dpF(this@MainActivity, 6f) -> !cardCollapsed
                                else -> cardCollapsed
                            }
                            card.animate().translationY(0f).setDuration(160L).start()
                            if (want != cardCollapsed) {
                                card.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
                                cardCollapsed = want
                                state.ui.cardCollapsed = want
                                renderBottomDock()
                            }
                        }
                    }
                    true
                }
            }
        }
        card.addView(grab, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, 20f)))

        when {
            navPlan.active -> buildNavPlannerDockContent(card, palette)
            editActive && route != null -> buildEditorDockContent(card, palette, route)
            optPreview.active && route != null -> buildOptimalPreviewContent(card, palette, route)
            route != null -> buildRouteInfoCardContent(card, palette, route)
            else -> {
                card.addView(TextView(this).apply {
                    text = "Seçilmiş marşrut yoxdur — A → B Ünvana Get və ya Pin qoyun"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                    setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 10f))
                })
                val emptyRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                emptyRow.addView(
                    UiKit.makeChipButton(this, palette, "Sabit A → B Ünvana Get", AppIcon.BRANCH, palette.accent, 0xFFFFFFFF.toInt(), 0, 11f, 12f, 8.5f, 13f) {
                        onOpenNavPlanner()
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f).apply { marginEnd = UiKit.dp(this@MainActivity, 8f) }
                )
                emptyRow.addView(
                    UiKit.makeChipButton(this, palette, "Teleport", AppIcon.SHIELD, palette.cardElevated, palette.text, palette.border, 11f, 10f, 8.5f, 12.5f) {
                        openTeleportDialog(mapCanvas.centerLat, mapCanvas.centerLon, "Xəritə Mərkəzi")
                    },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                )
                card.addView(emptyRow)
            }
        }

        val m = UiKit.dp(this, 10f)
        bottomDockContainer.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = m
            marginEnd = m
            bottomMargin = m
        })
    }

    private fun buildRouteInfoCardContent(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val isActive = route.id == activeProfile().activeRouteId
        val distM = BakCodec.routeDistanceMeters(route)
        val durS = distM / (activeProfile().settings.workingSpeed / 3.6).coerceAtLeast(3.0)

        val head = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                cardCollapsed = !cardCollapsed
                state.ui.cardCollapsed = cardCollapsed
                renderBottomDock()
            }
        }
        // Route color dot ties the card to its line on the map (and to the list tile).
        head.addView(View(this).apply {
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(if (route.color != 0) route.color else palette.accent)
                setStroke(UiKit.dp(this@MainActivity, 2f), UiKit.withAlpha(if (route.color != 0) route.color else palette.accent, 0x55))
            }
        }, LinearLayout.LayoutParams(UiKit.dp(this, 12f), UiKit.dp(this, 12f)).apply { marginEnd = UiKit.dp(this@MainActivity, 10f) })
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@MainActivity).apply {
                text = route.name
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = UiKit.font(Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
            })
            if (cardCollapsed) {
                addView(TextView(this@MainActivity).apply {
                    text = "${BakCodec.formatDistance(distM)} · ~${BakCodec.formatDuration(durS)} · ${route.points.size} nöqtə"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                })
            }
        }
        head.addView(titleCol)
        if (isActive) {
            head.addView(UiKit.makeBadge(this, "SEÇİLMİŞ", palette.cardElevated, palette.accent, 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiKit.dp(this@MainActivity, 8f)
            })
        }
        val chev = ImageView(this).apply {
            setImageDrawable(VectorIconDrawable(if (cardCollapsed) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, palette.textMuted, 2.2f))
        }
        head.addView(chev, LinearLayout.LayoutParams(UiKit.dp(this, 22f), UiKit.dp(this, 22f)))
        box.addView(head)

        if (cardCollapsed) return

        // Route metrics as three equal tiles
        val stats = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val gap = UiKit.dp(this, 8f)
        stats.addView(UiKit.makeStatTile(this, palette, AppIcon.ROUTES, BakCodec.formatDistance(distM), "Məsafə"),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        stats.addView(UiKit.makeStatTile(this, palette, AppIcon.PLAY, "~${BakCodec.formatDuration(durS)}", "Təxmini müddət", palette.info),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = gap })
        stats.addView(UiKit.makeStatTile(this, palette, AppIcon.POINTS, "${route.points.size}", "Nöqtə", palette.purple),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        box.addView(stats, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 12f)
        })

        // Live Simulation Engine Banner when active or Joystick visible
        if (simStatus.active || simStatus.joystickVisible) {
            box.addView(buildLiveSimBanner(palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@MainActivity, 10f)
            })
        }

        val isSimPlayingThis = simStatus.active && simStatus.routePlaying && simStatus.activeRouteId == route.id

        // Row 1: Primary Konum & Simulation Controls (always visible, zero scroll!)
        val row1 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, UiKit.dp(this@MainActivity, 7f))
        }
        val r1Lp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
        val r1LastLp = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

        row1.addView(UiKit.makeChipButton(
            this, palette,
            if (isSimPlayingThis) "Dayandır" else "Başlat",
            if (isSimPlayingThis) AppIcon.STOP else AppIcon.PLAY,
            if (isSimPlayingThis) palette.danger else palette.accent,
            0xFFFFFFFF.toInt(), 0, 11f, 8f, 8f, 12f
        ) {
            if (isSimPlayingThis) onStopSimulation() else startRouteSimulation(route)
        }, r1Lp)
        if (isSimPlayingThis) {
            row1.addView(UiKit.makeChipButton(
                this, palette,
                if (simStatus.routePaused) "Davam" else "Pauza",
                if (simStatus.routePaused) AppIcon.PLAY else AppIcon.PAUSE,
                palette.warningSoft, palette.warning, palette.warning, 11f, 8f, 8f, 12f
            ) {
                onPauseResumeSimulation()
            }, r1Lp)
        }
        row1.addView(UiKit.makeChipButton(
            this, palette, "Teleport", AppIcon.SHIELD,
            palette.cardElevated, palette.text, palette.border, 11f, 8f, 8f, 12f
        ) {
            val pt = teleportPin ?: searchPin?.let { Triple(it.latitude, it.longitude, it.shortName) }
                ?: route.points.firstOrNull()?.let { Triple(it.latitude, it.longitude, route.name) }
                ?: Triple(mapCanvas.centerLat, mapCanvas.centerLon, "Xəritə Mərkəzi")
            openTeleportDialog(pt.first, pt.second, pt.third)
        }, r1Lp)
        row1.addView(UiKit.makeChipButton(
            this, palette, "Joystick", AppIcon.GPS,
            if (simStatus.joystickVisible) palette.accent else palette.cardElevated,
            if (simStatus.joystickVisible) 0xFFFFFFFF.toInt() else palette.text,
            if (simStatus.joystickVisible) 0 else palette.border, 11f, 8f, 8f, 12f
        ) {
            onToggleJoystick()
        }, r1LastLp)
        box.addView(row1)

        // Row 2: primary "edit" action + overflow sheet for the secondary route tools
        val row2 = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row2.addView(UiKit.makeChipButton(this, palette, "Redaktə et", AppIcon.EDIT, palette.accent, 0xFFFFFFFF.toInt(), 0, 12f, 12f, 8f, 13f) {
            enterEditorMode(EditMode.ROUTE)
        }, LinearLayout.LayoutParams(0, UiKit.dp(this, UiKit.HEIGHT_LG), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 8f) })
        row2.addView(UiKit.makeChipButton(this, palette, "Daha çox", AppIcon.MORE, palette.cardElevated, palette.text, palette.border, 12f, 12f, 8f, 13f) {
            val actions = mutableListOf(
                UiKit.SheetAction(AppIcon.BRANCH, "A → B Get", "İki ünvan arasında marşrut planla") { onOpenNavPlanner() },
                UiKit.SheetAction(AppIcon.BOLT, "Optimal", "Daha qısa yol variantlarına bax", palette.info) { startOptimalPreview(route) }
            )
            if (!isActive) {
                actions.add(UiKit.SheetAction(AppIcon.CHECK, "Seçilmiş Et", "Başlanğıc seçimi kimi işarələ (işə salmır)") { onSetActiveRoute(route.id) })
            }
            actions.add(UiKit.SheetAction(AppIcon.SPARKLES, "Rəngi Dəyiş", "Siyahıda və xəritədə marşrut rəngi", palette.purple) { onPickRouteColor(route.id) })
            actions.add(UiKit.SheetAction(AppIcon.TOOLS, "Alətlər", "Əks çevir, sıxlaşdır, sadələşdir, adını dəyiş", palette.textMuted) { openToolsForRoute(route) })
            UiKit.showActionSheet(this, palette, route.name, "Marşrut əməliyyatları", actions,
                icon = AppIcon.ROUTES)
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, UiKit.dp(this, UiKit.HEIGHT_LG)))
        box.addView(row2)
    }

    private fun buildLiveSimBanner(palette: ThemePalette): LinearLayout {
        val engineTag = when {
            simStatus.hookMode == 2 && simStatus.selinuxLabel.isNotBlank() ->
                "Native Root · ${simStatus.selinuxLabel}"
            simStatus.hookMode == 2 -> "Native Root ptrace"
            simStatus.hookActive -> "LSPosed Qoşulub"
            simStatus.mockDenied -> "İnjeksiya Xətası"
            else -> "Konum Xidməti"
        }
        val subtitle = when {
            simStatus.routePlaying ->
                "${BakCodec.formatDistance(simStatus.routeDoneM)} / ${BakCodec.formatDistance(simStatus.routeTotalM)} · %.1f m/s".format(Locale.US, simStatus.speedMs)
            simStatus.active ->
                "Sabit nöqtə işləyir: %.5f, %.5f".format(Locale.US, simStatus.lat, simStatus.lon)
            else -> "Üzən Joystick açıqdır"
        }
        return LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBox(this@MainActivity, palette.accentSoft, 13f, palette.accent, 1f)
            setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 7f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val liveRid = SimForegroundService.sActiveRouteId.ifBlank { simStatus.activeRouteId }
                val liveRoute = if (liveRid.isNotBlank()) findRoute(liveRid) else null
                when {
                    liveRoute != null && activeProfile().selectedRouteId != liveRoute.id ->
                        onOpenMapForRoute(liveRoute.id)
                    SimForegroundService.sLiveState.active ->
                        mapCanvas.animateTo(SimForegroundService.sLiveState.lat, SimForegroundService.sLiveState.lon, maxOf(mapCanvas.zoom, 16.0))
                    else -> fitCameraToSelectedRoute(animate = true)
                }
            }
            UiKit.attachPressSpring(this, 0.985f)

            val col = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                addView(TextView(this@MainActivity).apply {
                    text = engineTag + if (simStatus.routePaused) " (Fasilədə)" else if (simStatus.active) " · İŞLƏYİR" else ""
                    setTextColor(palette.accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = UiKit.font(Typeface.BOLD)
                })
                addView(TextView(this@MainActivity).apply {
                    text = subtitle
                    setTextColor(palette.text)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = TextUtils.TruncateAt.END
                })
            }
            addView(col)
            if (simStatus.routePlaying) {
                addView(
                    UiKit.makeCircleIconButton(
                        this@MainActivity, palette,
                        if (simStatus.routePaused) AppIcon.PLAY else AppIcon.PAUSE,
                        32f, palette.surface, palette.accent, palette.accent
                    ) {
                        sendSimServiceAction(SimForegroundService.ACTION_PAUSE_RESUME)
                    },
                    LinearLayout.LayoutParams(UiKit.dp(this@MainActivity, 32f), UiKit.dp(this@MainActivity, 32f)).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
                )
            }
            if (simStatus.active) {
                addView(
                    UiKit.makeChipButton(this@MainActivity, palette, "Dayandır", AppIcon.STOP, palette.danger, 0xFFFFFFFF.toInt(), 0, 9f, 9f, 5f, 11.5f) {
                        onStopSimulation()
                    }
                )
            }
        }
    }

    // ---------------------------------------------------------------------
    // Whole-Route Optimal Preview Panel
    // ---------------------------------------------------------------------

    private fun startOptimalPreview(route: RouteModel) {
        val wps = BakCodec.deriveWaypointsFromRoute(route, maxHandles = 10)
        if (wps.size < 2) {
            showToast("Optimal hesablama üçün ən az 2 nöqtə lazımdır", isError = true)
            return
        }
        optPreview = OptPreviewState(
            active = true,
            routeId = route.id,
            strategy = RouteStrategy.FASTEST,
            waypoints = wps
        )
        routeTransport = TransportProfile.CAR
        renderBottomDock()
        fetchOptimalPreviewCandidates()
    }

    private fun fetchOptimalPreviewCandidates() {
        val route = selectedRoute() ?: return
        val wps = optPreview.waypoints
        val strat = optPreview.strategy
        val prof = routeTransport
        val seq = ++optPreview.reqSeq
        optPreview.loading = true
        renderBottomDock()

        thread {
            val cands = NetworkEngines.computeOptimalCandidates(
                waypoints = wps,
                profile = prof,
                strategy = strat,
                googleKey = state.ui.googleRoutesKey,
                routeEngine = state.ui.routeEngine
            )
            runOnUiThread {
                if (!optPreview.active || optPreview.reqSeq != seq || optPreview.routeId != route.id) return@runOnUiThread
                optPreview.loading = false
                optPreview.candidates = cands
                optPreview.selectedIdx = 0
                renderBottomDock()
                syncMapOverlays()
            }
        }
    }

    private fun buildOptimalPreviewContent(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val hdr = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        hdr.addView(TextView(this).apply {
            text = "Optimal Marşrut Seçimi"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = UiKit.font(Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        hdr.addView(UiKit.makeChipButton(this, palette, "Ləğv et", AppIcon.CLOSE, palette.cardElevated, palette.textMuted, palette.border, 10f, 10f, 6f, 12f) {
            cancelOptimalPreview()
        })
        box.addView(hdr)

        // Strategy row
        val stratScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val stratRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
        val gap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
        for (st in RouteStrategy.values()) {
            val sel = optPreview.strategy == st
            stratRow.addView(UiKit.makeChipButton(
                this, palette, st.labelAz, null,
                if (sel) palette.accent else palette.cardElevated, if (sel) 0xFFFFFFFF.toInt() else palette.text, if (sel) 0 else palette.border,
                10f, 11f, 6f, 12f
            ) {
                optPreview.strategy = st
                fetchOptimalPreviewCandidates()
            }, gap)
        }
        stratScroll.addView(stratRow)
        box.addView(stratScroll)

        // Candidate cards
        val origDist = BakCodec.routeDistanceMeters(route)
        if (optPreview.loading) {
            box.addView(TextView(this).apply {
                text = "OSRM, Valhalla və seçilmiş mühərriklərdən yollar hesablanır..."
                setTextColor(palette.info)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, UiKit.dp(this@MainActivity, 8f))
            })
        } else if (optPreview.candidates.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "Alternativ tapılmadı. İnternet bağlantısını və ya strategiyanı yoxlayın."
                setTextColor(palette.danger)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, UiKit.dp(this@MainActivity, 8f))
            })
        } else {
            val cScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
            val cRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, 0) }
            optPreview.candidates.forEachIndexed { idx, cand ->
                val sel = idx == optPreview.selectedIdx
                val diff = cand.distanceMeters - origDist
                val diffStr = if (diff <= -5) " (-${BakCodec.formatDistance(-diff)})" else if (diff >= 5) " (+${BakCodec.formatDistance(diff)})" else ""
                cRow.addView(UiKit.makeChipButton(
                    this, palette, "${cand.label} · ${BakCodec.formatDistance(cand.distanceMeters)}$diffStr", null,
                    if (sel) palette.info else palette.cardElevated,
                    if (sel) 0xFFFFFFFF.toInt() else palette.text,
                    if (sel) 0 else palette.border, 10f, 11f, 7f, 12f
                ) {
                    optPreview.selectedIdx = idx
                    renderBottomDock()
                    syncMapOverlays()
                }, gap)
            }
            cScroll.addView(cRow)
            box.addView(cScroll)

            val btnApply = UiKit.makeChipButton(
                this, palette, "Seçilən Yolu Tətbiq Et", AppIcon.CHECK, palette.accent, 0xFFFFFFFF.toInt(), 0, 12f, 14f, 10f, 13.5f
            ) {
                val chosen = optPreview.candidates.getOrNull(optPreview.selectedIdx) ?: return@makeChipButton
                pushUndo(route)
                route.points = chosen.coords.mapIndexed { i, c ->
                    RoutePoint(c.latitude, c.longitude, id = BakCodec.generateId(i), name = c.name)
                }.toMutableList()
                route.waypoints = (chosen.waypoints ?: optPreview.waypoints).toMutableList()
                BakCodec.syncRouteEndpoints(route)
                optPreview = OptPreviewState()
                showToast("Optimal marşrut tətbiq edildi")
                refreshWorkspaceAndMap()
            }
            box.addView(btnApply, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(this@MainActivity, 10f) })
        }
    }

    private fun cancelOptimalPreview() {
        optPreview = OptPreviewState()
        renderBottomDock()
        syncMapOverlays()
    }

    // ---------------------------------------------------------------------
    // Fixed A -> Destination B Navigation Planner ("A → B Ünvana Get")
    // ---------------------------------------------------------------------

    private fun resolveCurrentNavPointA(): RouteWaypoint? {
        return when {
            simStatus.active -> RouteWaypoint(
                simStatus.lat, simStatus.lon,
                SimForegroundService.sActiveRouteName.ifBlank { "Cari Sabit Konum" }
            )
            navPlan.pointA != null -> navPlan.pointA
            prefsStore.hasNavPointA() -> RouteWaypoint(
                prefsStore.getNavPointALat(),
                prefsStore.getNavPointALon(),
                prefsStore.getNavPointALabel()
            )
            teleportPin != null -> teleportPin!!.let { RouteWaypoint(it.first, it.second, it.third) }
            myLocation != null -> RouteWaypoint(myLocation!!.latitude, myLocation!!.longitude, "Real Konumum")
            else -> null
        }
    }

    override fun onOpenNavPlanner() {
        editActive = false
        optPreview = OptPreviewState()
        searchPin = null
        if (!mapOpen) mapOpenedDirectlyForNav = true
        navPlan.active = true
        navPlan.holdAtA = prefsStore.isNavHoldAtA()
        navPlan.stayAtB = prefsStore.isNavStayAtB()
        val defaultA = resolveCurrentNavPointA()
        if (defaultA != null) {
            navPlan.pointA = defaultA
            navPlan.pickTarget = if (navPlan.pointB == null) MapPickTarget.PICK_B else MapPickTarget.NONE
        } else {
            navPlan.pickTarget = MapPickTarget.PICK_A
        }
        openMapOverlay(fitToRoute = false)
        if (navPlan.pointA != null && navPlan.pointB != null && navPlan.candidates.isEmpty()) {
            fetchNavPlanCandidates()
        } else if (navPlan.pointA != null) {
            mapOverlay.post {
                mapCanvas.animateTo(navPlan.pointA!!.latitude, navPlan.pointA!!.longitude, maxOf(mapCanvas.zoom, 15.2))
            }
        }
    }

    private fun enterNavPlannerModeWithA(lat: Double, lon: Double, label: String) {
        editActive = false
        optPreview = OptPreviewState()
        searchPin = null
        navPlan.active = true
        navPlan.holdAtA = true
        prefsStore.setNavHoldAtA(true)
        navPlan.stayAtB = prefsStore.isNavStayAtB()
        if (!mapOpen) openMapOverlay(fitToRoute = false)
        setNavPointA(lat, lon, label, forceAnchor = true)
    }

    private fun enterNavPlannerModeWithB(lat: Double, lon: Double, label: String) {
        editActive = false
        optPreview = OptPreviewState()
        searchPin = null
        navPlan.active = true
        navPlan.holdAtA = prefsStore.isNavHoldAtA()
        navPlan.stayAtB = prefsStore.isNavStayAtB()
        if (navPlan.pointA == null) {
            val a = resolveCurrentNavPointA()
                ?: RouteWaypoint(mapCanvas.centerLat, mapCanvas.centerLon, "Başlanğıc A")
            navPlan.pointA = a
            prefsStore.setNavPointA(a.latitude, a.longitude, a.name)
        }
        if (!mapOpen) openMapOverlay(fitToRoute = false)
        setNavPointB(lat, lon, label)
    }

    private fun exitNavPlannerMode() {
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        navPlan.pendingAddPoint = null
        navPlan.pendingAddLabel = ""
        navPlan.pendingAddStartNow = false
        if (SimForegroundService.sActiveRouteId != "__nav_ab__") {
            navPlan.pointB = null
            navPlan.candidates = emptyList()
            navPlan.selectedIdx = 0
        }
        if (mapOpenedDirectlyForNav && mapOpen) {
            closeMapOverlay()
            return
        }
        renderBottomDock()
        syncMapOverlays()
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
    }

    private fun clearNavPointB() {
        navPlan.reqSeq++
        navPlan.loading = false
        navPlan.pointB = null
        navPlan.candidates = emptyList()
        navPlan.selectedIdx = 0
        if (simStatus.active && simStatus.routePlaying && simStatus.activeRouteId == "__nav_ab__") {
            sendSimServiceAction(SimForegroundService.ACTION_STOP_SIM)
            simState.active = false
            prefsStore.saveState(simState)
            refreshSimStatusSnapshot(activeOverride = false, routePlaying = false, routePaused = false, activeRouteId = "")
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        }
        if (navPlan.active) {
            navPlan.pickTarget = MapPickTarget.PICK_B
            renderBottomDock()
            syncMapOverlays()
        }
        showToast("B nöqtəsi silindi")
    }

    private fun setNavPointA(lat: Double, lon: Double, label: String, forceAnchor: Boolean = navPlan.holdAtA) {
        val cleanLbl = label.ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        val wp = RouteWaypoint(lat, lon, cleanLbl)
        navPlan.pointA = wp
        prefsStore.setNavPointA(lat, lon, cleanLbl)
        navPlan.pickTarget = if (navPlan.pointB == null) MapPickTarget.PICK_B else MapPickTarget.NONE
        if (forceAnchor) {
            startPointSimulation(lat, lon, cleanLbl, alsoJoystick = false)
        }
        if (navPlan.pointB != null) {
            fetchNavPlanCandidates()
        } else {
            renderBottomDock()
            syncMapOverlays()
            if (!forceAnchor) {
                showToast("Sabit A təyin edildi — indi hədəf B ünvanını seçin")
            }
        }
    }

    private fun setNavPointB(lat: Double, lon: Double, label: String) {
        val cleanLbl = label.ifBlank { "Hədəf B: %.5f, %.5f".format(Locale.US, lat, lon) }
        if (navPlan.pointA == null) {
            val a = resolveCurrentNavPointA()
                ?: RouteWaypoint(mapCanvas.centerLat, mapCanvas.centerLon, "Başlanğıc A")
            navPlan.pointA = a
            prefsStore.setNavPointA(a.latitude, a.longitude, a.name)
        }
        navPlan.pointB = RouteWaypoint(lat, lon, cleanLbl)
        navPlan.pickTarget = MapPickTarget.NONE
        fetchNavPlanCandidates()
    }

    private fun swapNavEndpoints() {
        val a = navPlan.pointA ?: return
        val b = navPlan.pointB ?: return
        navPlan.pointA = b
        navPlan.pointB = a
        prefsStore.setNavPointA(b.latitude, b.longitude, b.name)
        if (navPlan.holdAtA && !(simStatus.active && simStatus.routePlaying)) {
            startPointSimulation(b.latitude, b.longitude, b.name, alsoJoystick = false)
        }
        fetchNavPlanCandidates()
    }

    private fun fetchNavPlanCandidates() {
        val a = navPlan.pointA ?: return
        val b = navPlan.pointB ?: return
        val prof = navPlan.profile
        val seq = ++navPlan.reqSeq
        if (prof == TransportProfile.STRAIGHT) {
            val d = BakCodec.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            navPlan.loading = false
            navPlan.candidates = listOf(
                RouteCandidate("Birbaşa xətt", prof.labelAz, d, d / 10.0, listOf(a, b))
            )
            navPlan.selectedIdx = 0
            renderBottomDock()
            syncMapOverlays()
            mapOverlay.post { fitCameraToSelectedRoute(animate = true) }
            return
        }
        navPlan.loading = true
        navPlan.candidates = emptyList()
        renderBottomDock()
        syncMapOverlays()

        thread {
            val cands = NetworkEngines.computeOptimalCandidates(
                waypoints = listOf(a, b),
                profile = prof,
                strategy = RouteStrategy.FASTEST,
                googleKey = state.ui.googleRoutesKey,
                routeEngine = state.ui.routeEngine
            )
            val resolved = if (cands.isNotEmpty()) cands else {
                val d = BakCodec.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
                listOf(RouteCandidate("Birbaşa yol", prof.labelAz, d, d / 10.0, listOf(a, b)))
            }
            runOnUiThread {
                if (!navPlan.active || navPlan.reqSeq != seq) return@runOnUiThread
                navPlan.loading = false
                navPlan.candidates = resolved
                navPlan.selectedIdx = 0
                renderBottomDock()
                syncMapOverlays()
                mapOverlay.post { fitCameraToSelectedRoute(animate = true) }
            }
        }
    }

    private fun startNavPlanPlayback() {
        val a = navPlan.pointA
        val b = navPlan.pointB
        if (a == null || b == null) {
            showToast("Əvvəlcə A və B nöqtələrini təyin edin", isError = true)
            return
        }
        val chosen = navPlan.candidates.getOrNull(navPlan.selectedIdx)
        val coords = if (chosen != null && chosen.coords.size >= 2) chosen.coords else listOf(a, b)
        startNavPlanPlaybackWithCoords(a, b, coords)
    }

    private fun startNavPlanPlaybackWithCoords(a: RouteWaypoint, b: RouteWaypoint, coords: List<RouteWaypoint>) {
        val aLbl = a.name.ifBlank { "Sabit A" }
        val bLbl = b.name.ifBlank { "%.4f, %.4f".format(Locale.US, b.latitude, b.longitude) }
        val routeName = "$aLbl → $bLbl"
        val geoPts = coords.mapIndexed { idx, wp ->
            val pName = when (idx) {
                0 -> aLbl
                coords.lastIndex -> bLbl
                else -> ""
            }
            SimState.GeoPoint(wp.latitude, wp.longitude, simState.alt, 0, pName, "")
        }
        runWithLocationPermission {
            SimForegroundService.setActiveRoutePoints("__nav_ab__", routeName, geoPts)
            simState.lat = a.latitude
            simState.lon = a.longitude
            simState.active = true
            syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
            prefsStore.addOrPromoteFavorite(SimState.GeoPoint(b.latitude, b.longitude, simState.alt, 0, bLbl, ""))
            reloadSavedLocationsCache()
            val repOverride = if (navPlan.stayAtB) 1 else -1
            sendSimServiceAction(SimForegroundService.ACTION_START_ROUTE) {
                putExtra(SimForegroundService.EXTRA_REPEAT_OVERRIDE, repOverride)
            }
            refreshSimStatusSnapshot(
                activeOverride = true,
                latOverride = a.latitude,
                lonOverride = a.longitude,
                routePlaying = true,
                routePaused = false,
                activeRouteId = "__nav_ab__",
                activeRouteName = routeName
            )
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            if (mapOpen) {
                renderBottomDock()
                syncMapOverlays()
            }
            showToast("Gediş başlandı: $routeName")
        }
    }

    private fun completeSimplePickA(
        lat: Double,
        lon: Double,
        label: String,
        startNowOverride: Boolean = navPlan.holdAtA
    ) {
        val cleanLbl = label.trim().ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        navPlan.pointA = RouteWaypoint(lat, lon, cleanLbl)
        prefsStore.setNavPointA(lat, lon, cleanLbl)
        prefsStore.addOrPromoteFavorite(SimState.GeoPoint(lat, lon, simState.alt, 0, cleanLbl, ""))
        reloadSavedLocationsCache()
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        navPlan.pendingAddPoint = null
        navPlan.pendingAddLabel = ""
        navPlan.pendingAddStartNow = false
        if (mapOpen) closeMapOverlay()
        if (startNowOverride) {
            startPointSimulation(lat, lon, cleanLbl, alsoJoystick = false)
        } else {
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast("Sabit A əlavə edildi: $cleanLbl")
        }
    }

    private fun executeMoveSimpleAToB(
        aLat: Double,
        aLon: Double,
        aLabel: String,
        bLat: Double,
        bLon: Double,
        bLabel: String,
        profile: TransportProfile
    ) {
        val wpA = RouteWaypoint(aLat, aLon, aLabel)
        val wpB = RouteWaypoint(bLat, bLon, bLabel)
        navPlan.pointA = wpA
        navPlan.pointB = wpB
        navPlan.profile = profile
        navPlan.holdAtA = true
        navPlan.stayAtB = true
        prefsStore.setNavPointA(aLat, aLon, aLabel)
        prefsStore.addOrPromoteFavorite(SimState.GeoPoint(aLat, aLon, simState.alt, 0, aLabel, ""))
        reloadSavedLocationsCache()

        if (profile == TransportProfile.STRAIGHT) {
            startNavPlanPlaybackWithCoords(wpA, wpB, listOf(wpA, wpB))
            return
        }
        showToast("Yol hesablanır: $aLabel → $bLabel...")
        thread {
            val coords = NetworkEngines.computeQuickRoute(
                waypoints = listOf(wpA, wpB),
                profile = profile,
                googleKey = state.ui.googleRoutesKey,
                routeEngine = state.ui.routeEngine
            )
            runOnUiThread {
                val resolved = if (coords.size >= 2) coords else listOf(wpA, wpB)
                startNavPlanPlaybackWithCoords(wpA, wpB, resolved)
            }
        }
    }

    override fun onOpenAddPointA() {
        val initLat = if (simStatus.active) simStatus.lat else simStatus.fixedALat
        val initLon = if (simStatus.active) simStatus.lon else simStatus.fixedALon
        SimEngineDialogs.showAddPointADialog(
            this,
            ThemePalette.of(state.ui.theme),
            initLat,
            initLon,
            onSavePointA = { lat, lon, label, startNow ->
                navPlan.holdAtA = startNow
                completeSimplePickA(lat, lon, label, startNow)
            },
            onPickFromMap = { prefillLabel, startNow ->
                editActive = false
                optPreview = OptPreviewState()
                searchPin = null
                mapOpenedDirectlyForNav = !mapOpen
                navPlan.active = true
                navPlan.holdAtA = startNow
                navPlan.pickTarget = MapPickTarget.SIMPLE_ADD_A
                navPlan.pendingAddPoint = null
                navPlan.pendingAddLabel = prefillLabel
                navPlan.pendingAddStartNow = startNow
                openMapOverlay(fitToRoute = false)
                mapOverlay.post { mapCanvas.animateTo(initLat, initLon, maxOf(mapCanvas.zoom, 15.2)) }
            }
        )
    }

    override fun onSelectSavedPointA(lat: Double, lon: Double, label: String) {
        val cleanLbl = label.ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        navPlan.pointA = RouteWaypoint(lat, lon, cleanLbl)
        prefsStore.setNavPointA(lat, lon, cleanLbl)
        refreshSimStatusSnapshot()
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        showToast("Seçildi: $cleanLbl · Başlamaq üçün 'Başlat' vurun")
    }

    override fun onStartPointA(lat: Double, lon: Double, label: String) {
        val cleanLbl = label.ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        navPlan.pointA = RouteWaypoint(lat, lon, cleanLbl)
        prefsStore.setNavPointA(lat, lon, cleanLbl)
        startPointSimulation(lat, lon, cleanLbl, alsoJoystick = false, promoteFavorite = false)
    }

    override fun onOpenGoToBFromPointA(aLat: Double, aLon: Double, aLabel: String) {
        val cleanA = aLabel.ifBlank { "Sabit A" }
        navPlan.pointA = RouteWaypoint(aLat, aLon, cleanA)
        prefsStore.setNavPointA(aLat, aLon, cleanA)
        SimEngineDialogs.showGoToDestinationBDialog(
            this,
            ThemePalette.of(state.ui.theme),
            prefsStore,
            aLat, aLon, cleanA,
            onStartMoveToB = { bLat, bLon, bLabel, profile ->
                executeMoveSimpleAToB(aLat, aLon, cleanA, bLat, bLon, bLabel, profile)
            },
            onPickBFromMap = { profile ->
                editActive = false
                optPreview = OptPreviewState()
                searchPin = null
                mapOpenedDirectlyForNav = !mapOpen
                navPlan.active = true
                navPlan.pointA = RouteWaypoint(aLat, aLon, cleanA)
                navPlan.pointB = null
                navPlan.profile = profile
                navPlan.stayAtB = true
                navPlan.pickTarget = MapPickTarget.SIMPLE_PICK_B
                openMapOverlay(fitToRoute = false)
                mapOverlay.post { mapCanvas.animateTo(aLat, aLon, maxOf(mapCanvas.zoom, 14.8)) }
            }
        )
    }

    override fun onRenameSavedPointA(lat: Double, lon: Double, curName: String) {
        UiKit.showPromptDialog(this, ThemePalette.of(state.ui.theme), "Nöqtənin Adı", "Yeni ad", curName) { name ->
            if (name.isNotBlank()) {
                prefsStore.renameFavorite(lat, lon, name)
                if (prefsStore.hasNavPointA() &&
                    kotlin.math.abs(prefsStore.getNavPointALat() - lat) < 0.00002 &&
                    kotlin.math.abs(prefsStore.getNavPointALon() - lon) < 0.00002
                ) {
                    prefsStore.setNavPointA(lat, lon, name)
                }
                reloadSavedLocationsCache()
                refreshSimStatusSnapshot()
                workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
                showToast("Ad yeniləndi")
            }
        }
    }

    override fun onDeleteSavedPointA(lat: Double, lon: Double) {
        UiKit.showConfirmDialog(
            this, ThemePalette.of(state.ui.theme),
            "Nöqtəni sil?",
            "Bu saxlanmış sabit A nöqtəsi siyahıdan silinsin?",
            "Sil",
            danger = true
        ) {
            prefsStore.deleteFavorite(lat, lon)
            reloadSavedLocationsCache()
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast("Nöqtə silindi")
        }
    }

    override fun onDeleteSavedPointsBatch(items: List<SavedLocationItem>) {
        if (items.isEmpty()) return
        UiKit.showConfirmDialog(
            this, ThemePalette.of(state.ui.theme),
            "Seçilmiş konumları sil?",
            "${items.size} saxlanmış konum siyahıdan silinəcək.",
            "Sil",
            danger = true
        ) {
            prefsStore.deleteFavoritesBatch(items.map { doubleArrayOf(it.lat, it.lon) })
            workspaceScreens.exitLocationBatchModeIfActive(state)
            reloadSavedLocationsCache()
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast("${items.size} konum silindi")
        }
    }

    override fun onPickSavedPointAOnMap(lat: Double, lon: Double, label: String) {
        editActive = false
        optPreview = OptPreviewState()
        searchPin = null
        mapOpenedDirectlyForNav = !mapOpen
        navPlan.active = true
        navPlan.pointA = RouteWaypoint(lat, lon, label)
        if (SimForegroundService.sActiveRouteId != "__nav_ab__") {
            navPlan.pointB = null
            navPlan.candidates = emptyList()
            navPlan.selectedIdx = 0
        }
        navPlan.pickTarget = MapPickTarget.NONE
        openMapOverlay(fitToRoute = false)
        mapOverlay.post { mapCanvas.animateTo(lat, lon, maxOf(mapCanvas.zoom, 15.4)) }
    }

    private fun saveNavPlanAsRoute() {
        val a = navPlan.pointA
        val b = navPlan.pointB
        if (a == null || b == null) {
            showToast("Yadda saxlamaq üçün A və B təyin olunmalıdır", isError = true)
            return
        }
        val chosen = navPlan.candidates.getOrNull(navPlan.selectedIdx)
        val coords = if (chosen != null && chosen.coords.size >= 2) chosen.coords else listOf(a, b)
        val aLbl = a.name.ifBlank { "Başlanğıc A" }
        val bLbl = b.name.ifBlank { "Ünvan B" }
        val pts = coords.mapIndexed { i, c ->
            RoutePoint(c.latitude, c.longitude, id = BakCodec.generateId(i), name = c.name)
        }
        val prof = activeProfile()
        val newRoute = BakCodec.createEmptyRoute("$aLbl → $bLbl", pts)
        newRoute.waypoints = mutableListOf(a.copy(), b.copy())
        BakCodec.syncRouteEndpoints(newRoute)
        prof.routes.add(0, newRoute)
        prof.selectedRouteId = newRoute.id
        if (prof.activeRouteId == null) prof.activeRouteId = newRoute.id
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        refreshWorkspaceAndMap()
        showToast("Marşrut siyahıya saxlanıldı")
    }

    private fun buildSimpleAddPointADockContent(box: LinearLayout, palette: ThemePalette) {
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(this@MainActivity, 8f)
            }
            addView(TextView(this@MainActivity).apply {
                text = "Yeni Sabit A Nöqtəsi"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = UiKit.font(Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "Xəritəyə toxunun, pini sürüşdürün və ya ünvan axtarın"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            })
        }
        hdr.addView(titleCol)
        hdr.addView(UiKit.makeChipButton(this, palette, "Ləğv et", AppIcon.CLOSE, palette.cardElevated, palette.textMuted, palette.border, 10f, 9f, 5f, 11.5f) {
            exitNavPlannerMode()
        })
        box.addView(hdr)

        val picked = navPlan.pendingAddPoint
        val statusRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBox(this@MainActivity, if (picked != null) palette.accentSoft else palette.cardElevated, 11f, if (picked != null) palette.accent else palette.border, 0.9f)
            setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 7f))
        }
        statusRow.addView(TextView(this).apply {
            text = if (picked != null) {
                "Seçilmiş: %.5f, %.5f".format(Locale.US, picked.latitude, picked.longitude)
            } else {
                "Məkan seçilməyib — xəritəyə toxunun"
            }
            setTextColor(if (picked != null) palette.accent else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(this@MainActivity, 6f)
            }
        })
        statusRow.addView(UiKit.makeChipButton(this, palette, "Mərkəzi seç", AppIcon.GPS, palette.surface, palette.accent, palette.accent, 9f, 8f, 4f, 11f) {
            navPlan.pendingAddPoint = RouteWaypoint(mapCanvas.centerLat, mapCanvas.centerLon, navPlan.pendingAddLabel)
            renderBottomDock()
            syncMapOverlays()
        })
        box.addView(statusRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 8f)
        })

        val etName = UiKit.makeEditText(this, palette, "Məkan adı (məs: Ev, İş, Metro)", navPlan.pendingAddLabel).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 12f), UiKit.dp(this@MainActivity, 8f))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    navPlan.pendingAddLabel = s?.toString() ?: ""
                }
            })
        }
        box.addView(etName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 7f)
        })

        val actionRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        actionRow.addView(UiKit.makeChipButton(
            this, palette,
            if (navPlan.pendingAddStartNow) "Saxla + Başlat: Açıq" else "Yalnız Saxla",
            null,
            if (navPlan.pendingAddStartNow) palette.accentSoft else palette.cardElevated,
            if (navPlan.pendingAddStartNow) palette.accent else palette.textMuted,
            if (navPlan.pendingAddStartNow) palette.accent else palette.border,
            10f, 9f, 7.5f, 11.5f
        ) {
            navPlan.pendingAddStartNow = !navPlan.pendingAddStartNow
            renderBottomDock()
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
            marginEnd = UiKit.dp(this@MainActivity, 7f)
        })
        actionRow.addView(UiKit.makeChipButton(
            this, palette,
            "Sabit A Saxla",
            AppIcon.CHECK,
            if (picked != null) palette.accent else palette.cardElevated,
            if (picked != null) 0xFFFFFFFF.toInt() else palette.textMuted,
            if (picked != null) 0 else palette.border,
            10f, 10f, 7.5f, 12.2f
        ) {
            val pt = navPlan.pendingAddPoint
            if (pt == null) {
                showToast("Əvvəlcə xəritədən nöqtə seçin", isError = true)
            } else {
                completeSimplePickA(pt.latitude, pt.longitude, navPlan.pendingAddLabel, navPlan.pendingAddStartNow)
            }
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f))
        box.addView(actionRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 7f)
        })
    }

    private fun buildNavPlannerDockContent(box: LinearLayout, palette: ThemePalette) {
        if (navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
            buildSimpleAddPointADockContent(box, palette)
            return
        }
        val hdr = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                cardCollapsed = !cardCollapsed
                state.ui.cardCollapsed = cardCollapsed
                renderBottomDock()
            }
        }
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@MainActivity).apply {
                text = "Sabit A → B Ünvana Get"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                typeface = UiKit.font(Typeface.BOLD)
            })
            if (cardCollapsed) {
                val bTxt = navPlan.pointB?.name?.ifBlank { "B" } ?: "B seçilməyib"
                addView(TextView(this@MainActivity).apply {
                    text = "${navPlan.pointA?.name ?: "A"} → $bTxt"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
            }
        }
        hdr.addView(titleCol)
        if (navPlan.pointA != null && navPlan.pointB != null) {
            hdr.addView(
                UiKit.makeChipButton(this, palette, "A↔B", null, palette.cardElevated, palette.textMuted, palette.border, 10f, 8f, 4.5f, 11.2f) {
                    swapNavEndpoints()
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = UiKit.dp(this@MainActivity, 5f)
                }
            )
        }
        hdr.addView(
            ImageView(this).apply {
                setImageDrawable(VectorIconDrawable(if (cardCollapsed) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, palette.textMuted, 2.2f))
            },
            LinearLayout.LayoutParams(UiKit.dp(this, 20f), UiKit.dp(this, 20f)).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
        )
        hdr.addView(UiKit.makeChipButton(this, palette, "Çıx", AppIcon.CLOSE, palette.cardElevated, palette.textMuted, palette.border, 10f, 9f, 5f, 11.5f) {
            exitNavPlannerMode()
        })
        box.addView(hdr)

        if (cardCollapsed) return

        if (simStatus.active && simStatus.routePlaying && simStatus.activeRouteId == "__nav_ab__") {
            box.addView(buildLiveSimBanner(palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@MainActivity, 7f)
            })
        }

        if (navPlan.pickTarget != MapPickTarget.NONE) {
            val isSimpleAdd = navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A
            val isA = isSimpleAdd || navPlan.pickTarget == MapPickTarget.PICK_A
            val targetName = if (isA) "Sabit A nöqtəsi" else "Hədəf B ünvanı"
            val pickClr = if (isA) palette.accent else palette.danger
            val bannerRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundBox(this@MainActivity, if (isA) palette.accentSoft else palette.dangerSoft, 10f)
                setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 5f), UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 5f))
            }
            bannerRow.addView(TextView(this).apply {
                text = "$targetName üçün xəritəyə toxun və ya axtar"
                setTextColor(pickClr)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                typeface = UiKit.font(Typeface.BOLD)
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (!isSimpleAdd) {
                bannerRow.addView(UiKit.makeChipButton(this, palette, "Hazır", null, palette.surface, pickClr, pickClr, 8f, 8f, 3f, 11f) {
                    navPlan.pickTarget = MapPickTarget.NONE
                    renderBottomDock()
                    syncMapOverlays()
                })
            }
            box.addView(bannerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@MainActivity, 6f)
            })
            if (isSimpleAdd) return
        }

        // Compact Single-Line Point A Row (tap row = search/pick/coords, GPS icon = tap map)
        val aRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(this@MainActivity, palette.cardElevated, palette.ripple, 11f, if (navPlan.pickTarget == MapPickTarget.PICK_A) palette.accent else palette.border, 1f)
            setPadding(UiKit.dp(this@MainActivity, 9f), UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 7f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                SimEngineDialogs.showAddPointADialog(
                    this@MainActivity,
                    palette,
                    navPlan.pointA?.latitude ?: simStatus.fixedALat,
                    navPlan.pointA?.longitude ?: simStatus.fixedALon,
                    onSavePointA = { lat, lon, label, startNow ->
                        navPlan.holdAtA = startNow
                        prefsStore.setNavHoldAtA(startNow)
                        setNavPointA(lat, lon, label, forceAnchor = startNow)
                    },
                    onPickFromMap = { _, startNow ->
                        navPlan.holdAtA = startNow
                        prefsStore.setNavHoldAtA(startNow)
                        navPlan.pickTarget = MapPickTarget.PICK_A
                        renderBottomDock()
                        syncMapOverlays()
                    }
                )
            }
        }
        aRow.addView(UiKit.makeBadge(this, "A", palette.accent, 0xFFFFFFFF.toInt(), 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(this@MainActivity, 8f)
        })
        aRow.addView(TextView(this).apply {
            val a = navPlan.pointA
            text = if (a != null) {
                "${a.name.ifBlank { "Sabit A" }} · %.4f, %.4f".format(Locale.US, a.latitude, a.longitude)
            } else "Sabit A nöqtəsini seçin..."
            setTextColor(if (a != null) palette.text else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(this@MainActivity, 6f)
            }
        })
        aRow.addView(UiKit.makeChipButton(
            this, palette,
            if (navPlan.holdAtA) "Sabit: ON" else "Sabit: OFF",
            null,
            if (navPlan.holdAtA) palette.accentSoft else palette.surface,
            if (navPlan.holdAtA) palette.accent else palette.textMuted,
            if (navPlan.holdAtA) palette.accent else palette.border,
            99f, 8f, 3.5f, 10.8f
        ) {
            navPlan.holdAtA = !navPlan.holdAtA
            prefsStore.setNavHoldAtA(navPlan.holdAtA)
            if (navPlan.holdAtA && navPlan.pointA != null && !(simStatus.active && simStatus.routePlaying)) {
                val pt = navPlan.pointA!!
                startPointSimulation(pt.latitude, pt.longitude, pt.name, alsoJoystick = false)
            }
            renderBottomDock()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(this@MainActivity, 5f)
        })
        aRow.addView(UiKit.makeCircleIconButton(
            this, palette, AppIcon.GPS, 30f,
            if (navPlan.pickTarget == MapPickTarget.PICK_A) palette.accent else palette.surface,
            if (navPlan.pickTarget == MapPickTarget.PICK_A) 0xFFFFFFFF.toInt() else palette.accent,
            if (navPlan.pickTarget == MapPickTarget.PICK_A) 0 else palette.border
        ) {
            navPlan.pickTarget = if (navPlan.pickTarget == MapPickTarget.PICK_A) MapPickTarget.NONE else MapPickTarget.PICK_A
            renderBottomDock()
            syncMapOverlays()
        })
        box.addView(aRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 7f)
        })

        // Compact Single-Line Point B Row (tap row = search/saved dialog, X = CLEAR B, GPS icon = tap map)
        val bRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(this@MainActivity, palette.cardElevated, palette.ripple, 11f, if (navPlan.pickTarget == MapPickTarget.PICK_B) palette.danger else palette.border, 1f)
            setPadding(UiKit.dp(this@MainActivity, 9f), UiKit.dp(this@MainActivity, 7f), UiKit.dp(this@MainActivity, 6f), UiKit.dp(this@MainActivity, 7f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val curA = navPlan.pointA ?: resolveCurrentNavPointA()
                    ?: RouteWaypoint(mapCanvas.centerLat, mapCanvas.centerLon, "Sabit A")
                SimEngineDialogs.showGoToDestinationBDialog(
                    this@MainActivity,
                    palette,
                    prefsStore,
                    curA.latitude, curA.longitude, curA.name,
                    onStartMoveToB = { bLat, bLon, bLbl, prof ->
                        navPlan.profile = prof
                        navPlan.pointA = curA
                        setNavPointB(bLat, bLon, bLbl)
                    },
                    onPickBFromMap = { prof ->
                        navPlan.profile = prof
                        navPlan.pickTarget = MapPickTarget.PICK_B
                        renderBottomDock()
                        syncMapOverlays()
                    }
                )
            }
        }
        bRow.addView(UiKit.makeBadge(this, "B", palette.danger, 0xFFFFFFFF.toInt(), 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = UiKit.dp(this@MainActivity, 8f)
        })
        bRow.addView(TextView(this).apply {
            val b = navPlan.pointB
            text = if (b != null) {
                "${b.name.ifBlank { "Hədəf B" }} · %.4f, %.4f".format(Locale.US, b.latitude, b.longitude)
            } else "Ünvan axtarın və ya xəritədən B seçin..."
            setTextColor(if (b != null) palette.text else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = UiKit.dp(this@MainActivity, 5f)
            }
        })
        if (navPlan.pointB != null) {
            bRow.addView(UiKit.makeCircleIconButton(
                this, palette, AppIcon.CLOSE, 30f,
                palette.dangerSoft, palette.danger, palette.danger
            ) {
                clearNavPointB()
            }, LinearLayout.LayoutParams(UiKit.dp(this, 30f), UiKit.dp(this, 30f)).apply {
                marginEnd = UiKit.dp(this@MainActivity, 5f)
            })
        }
        bRow.addView(UiKit.makeCircleIconButton(
            this, palette, AppIcon.GPS, 30f,
            if (navPlan.pickTarget == MapPickTarget.PICK_B) palette.danger else palette.surface,
            if (navPlan.pickTarget == MapPickTarget.PICK_B) 0xFFFFFFFF.toInt() else palette.danger,
            if (navPlan.pickTarget == MapPickTarget.PICK_B) 0 else palette.border
        ) {
            navPlan.pickTarget = if (navPlan.pickTarget == MapPickTarget.PICK_B) MapPickTarget.NONE else MapPickTarget.PICK_B
            renderBottomDock()
            syncMapOverlays()
        })
        box.addView(bRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = UiKit.dp(this@MainActivity, 5f)
        })

        // Transport + Stay-at-B row
        val tScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val tRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(this@MainActivity, 6f), 0, UiKit.dp(this@MainActivity, 4f))
        }
        val tProfiles = listOf(
            TransportProfile.CAR to AppIcon.CAR,
            TransportProfile.FOOT to AppIcon.FOOT,
            TransportProfile.BIKE to AppIcon.BIKE,
            TransportProfile.STRAIGHT to AppIcon.STRAIGHT
        )
        for ((p, ico) in tProfiles) {
            val sel = navPlan.profile == p
            tRow.addView(UiKit.makeChipButton(
                this, palette, p.labelAz, ico,
                if (sel) palette.accent else palette.cardElevated,
                if (sel) 0xFFFFFFFF.toInt() else palette.text,
                if (sel) 0 else palette.border,
                9f, 8f, 4.5f, 11.2f
            ) {
                navPlan.profile = p
                if (navPlan.pointA != null && navPlan.pointB != null) fetchNavPlanCandidates() else renderBottomDock()
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiKit.dp(this@MainActivity, 5f)
            })
        }
        tRow.addView(UiKit.makeChipButton(
            this, palette,
            if (navPlan.stayAtB) "B-də sabit qal (1x)" else "Dövr (Sonsuz)",
            AppIcon.REVERSE,
            if (navPlan.stayAtB) palette.accentSoft else palette.cardElevated,
            if (navPlan.stayAtB) palette.accent else palette.textMuted,
            if (navPlan.stayAtB) palette.accent else palette.border,
            9f, 8f, 4.5f, 11.2f
        ) {
            navPlan.stayAtB = !navPlan.stayAtB
            prefsStore.setNavStayAtB(navPlan.stayAtB)
            renderBottomDock()
        })
        tScroll.addView(tRow)
        box.addView(tScroll)

        if (navPlan.pointA != null && navPlan.pointB == null) {
            box.addView(
                UiKit.makeChipButton(
                    this, palette, "Bu A Nöqtəsində Sabit Başlat", AppIcon.SHIELD,
                    palette.accent, 0xFFFFFFFF.toInt(), 0, 11f, 12f, 8f, 12.5f
                ) {
                    val a = navPlan.pointA!!
                    startPointSimulation(a.latitude, a.longitude, a.name, alsoJoystick = false)
                },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    topMargin = UiKit.dp(this@MainActivity, 4f)
                }
            )
            return
        }

        // Route Candidates strip when A and B are set
        if (navPlan.pointA != null && navPlan.pointB != null) {
            if (navPlan.loading) {
                box.addView(TextView(this).apply {
                    text = "A → B yolu hesablanır..."
                    setTextColor(palette.info)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, UiKit.dp(this@MainActivity, 3f), 0, UiKit.dp(this@MainActivity, 5f))
                })
            } else if (navPlan.candidates.isNotEmpty()) {
                val cScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                val cRow = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    setPadding(0, UiKit.dp(this@MainActivity, 2f), 0, UiKit.dp(this@MainActivity, 5f))
                }
                navPlan.candidates.forEachIndexed { idx, cand ->
                    val sel = idx == navPlan.selectedIdx
                    val durS = cand.distanceMeters / (activeProfile().settings.workingSpeed / 3.6).coerceAtLeast(3.0)
                    cRow.addView(UiKit.makeChipButton(
                        this, palette,
                        "${cand.label} · ${BakCodec.formatDistance(cand.distanceMeters)} · ~${BakCodec.formatDuration(durS)}",
                        null,
                        if (sel) palette.infoSoft else palette.cardElevated,
                        if (sel) palette.info else palette.text,
                        if (sel) palette.info else palette.border,
                        9f, 9f, 4.5f, 11f
                    ) {
                        navPlan.selectedIdx = idx
                        renderBottomDock()
                        syncMapOverlays()
                    }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        marginEnd = UiKit.dp(this@MainActivity, 6f)
                    })
                }
                cScroll.addView(cRow)
                box.addView(cScroll)
            }

            // Primary Action Row
            val actRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                setPadding(0, UiKit.dp(this@MainActivity, 3f), 0, 0)
            }
            val isNavPlaying = simStatus.active && simStatus.routePlaying && simStatus.activeRouteId == "__nav_ab__"
            if (isNavPlaying) {
                actRow.addView(UiKit.makeChipButton(
                    this, palette,
                    if (simStatus.routePaused) "Davam" else "Pauza",
                    if (simStatus.routePaused) AppIcon.PLAY else AppIcon.PAUSE,
                    palette.warningSoft, palette.warning, palette.warning, 11f, 10f, 8f, 12.2f
                ) { onPauseResumeSimulation() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiKit.dp(this@MainActivity, 6f)
                })
                actRow.addView(UiKit.makeChipButton(
                    this, palette, "Dayandır", AppIcon.STOP,
                    palette.danger, 0xFFFFFFFF.toInt(), 0, 11f, 10f, 8f, 12.2f
                ) { onStopSimulation() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                    marginEnd = UiKit.dp(this@MainActivity, 6f)
                })
            } else {
                actRow.addView(UiKit.makeChipButton(
                    this, palette, "B-yə Get · Başlat", AppIcon.PLAY,
                    palette.accent, 0xFFFFFFFF.toInt(), 0, 11f, 12f, 8f, 12.5f
                ) { startNavPlanPlayback() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.45f).apply {
                    marginEnd = UiKit.dp(this@MainActivity, 8f)
                })
            }
            actRow.addView(UiKit.makeChipButton(
                this, palette, "Marşrut kimi Saxla", AppIcon.SAVE,
                palette.accentSoft, palette.accent, palette.accent, 11f, 8f, 8f, 11.5f
            ) { saveNavPlanAsRoute() }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            box.addView(actRow)
        }
    }

    // ---------------------------------------------------------------------
    // Focused 3-Mode Editor (Yol Çək | Nöqtələr | Qısalt / Alt)
    // ---------------------------------------------------------------------

    private fun enterEditorMode(mode: EditMode) {
        val route = selectedRoute() ?: return
        optPreview = OptPreviewState()
        editActive = true
        editMode = mode
        selectedVertexIdx = -1

        if (mode == EditMode.ROUTE) {
            routeWaypoints = BakCodec.deriveWaypointsFromRoute(route, maxHandles = 12).toMutableList()
        } else if (mode == EditMode.SHORTCUT) {
            initShortcutStateForRoute(route, preserveSub = false)
        }
        renderBottomDock()
        syncMapOverlays()
    }

    private fun exitEditorMode() {
        editActive = false
        selectedVertexIdx = -1
        shortcut = ShortcutState()
        renderBottomDock()
        syncMapOverlays()
        workspaceScreens.render(state, buildUndoCountsMap())
    }

    private fun initShortcutStateForRoute(route: RouteModel, preserveSub: Boolean) {
        val pts = route.points
        if (pts.size < 2) {
            showToast("Qısaltmaq üçün ən az 2 nöqtə lazımdır", isError = true)
            editMode = EditMode.ROUTE
            return
        }
        val prevSub = if (preserveSub) shortcut.sub else ShortcutSubMode.PICK
        val sIdx = 0
        val eIdx = (pts.lastIndex).coerceAtLeast(1)
        shortcut = ShortcutState(
            routeId = route.id,
            sub = prevSub,
            activeHandle = 1,
            startIdx = sIdx,
            endIdx = eIdx,
            profile = TransportProfile.CAR,
            strategy = RouteStrategy.SHORTEST
        )
    }

    private fun buildEditorDockContent(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val undoCnt = undoStacks[route.id]?.size ?: 0
        val canStepUndo = undoCnt > 0 || (editMode == EditMode.SHORTCUT && shortcut.sub == ShortcutSubMode.DRAW && shortcut.viaUndoStack.isNotEmpty())

        // Header: title + Undo + Done
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topRow.addView(TextView(this).apply {
            text = "Redaktor"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            typeface = UiKit.font(Typeface.BOLD)
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        topRow.addView(UiKit.makeChipButton(
            this, palette, if (undoCnt > 0) "Geri al ($undoCnt)" else "Geri al", AppIcon.UNDO,
            if (canStepUndo) palette.warningSoft else palette.cardElevated,
            if (canStepUndo) palette.warning else palette.textMuted,
            if (canStepUndo) palette.warning else palette.border, 10f, 9f, 6f, 12f
        ) {
            if (canStepUndo) performStepUndo(route.id) else showToast("Geri alınacaq addım yoxdur")
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) })

        topRow.addView(UiKit.makeChipButton(
            this, palette, "Bitti", AppIcon.CHECK, palette.accent, 0xFFFFFFFF.toInt(), 0, 10f, 11f, 6f, 12f
        ) {
            exitEditorMode()
        })
        box.addView(topRow)

        val modes = listOf(EditMode.ROUTE, EditMode.VERTEX, EditMode.SHORTCUT)
        box.addView(UiKit.makeSegmentedControl(
            this, palette,
            listOf(AppIcon.ROUTES to "Yol Çək", AppIcon.POINTS to "Nöqtələr", AppIcon.BRANCH to "Qısalt"),
            modes.indexOf(editMode).coerceAtLeast(0)
        ) { i ->
            enterEditorMode(modes[i])
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, UiKit.HEIGHT_LG)).apply {
            topMargin = UiKit.dp(this@MainActivity, 10f)
        })

        box.addView(UiKit.makeDivider(this, palette, 8f))

        when (editMode) {
            EditMode.ROUTE -> buildRouteDrawEditor(box, palette, route)
            EditMode.VERTEX -> buildVertexEditor(box, palette, route)
            EditMode.SHORTCUT -> buildShortcutEditor(box, palette, route)
        }
    }

    private fun buildRouteDrawEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val profRow = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val pInner = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val pGap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }

        val profiles = listOf(
            TransportProfile.CAR to AppIcon.CAR,
            TransportProfile.FOOT to AppIcon.FOOT,
            TransportProfile.BIKE to AppIcon.BIKE,
            TransportProfile.STRAIGHT to AppIcon.STRAIGHT
        )
        for ((p, ic) in profiles) {
            pInner.addView(UiKit.makeFilterChip(this, palette, p.labelAz, ic, routeTransport == p) {
                routeTransport = p
                if (routeWaypoints.size >= 2) rebuildRouteFromWaypoints(route) else renderBottomDock()
            }, pGap)
        }
        profRow.addView(pInner)
        box.addView(profRow)

        box.addView(TextView(this).apply {
            text = "Xəritəyə toxunaraq dayancaq artırın, markerləri və '+' tutacaqları sürüşdürün (${routeWaypoints.size} dayancaq)"
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setPadding(0, UiKit.dp(this@MainActivity, 7f), 0, UiKit.dp(this@MainActivity, 7f))
        })

        val actRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val btnLp = LinearLayout.LayoutParams(0, UiKit.dp(this@MainActivity, 38f), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 8f) }
        val btnLpEnd = LinearLayout.LayoutParams(0, UiKit.dp(this, 38f), 1f)
        actRow.addView(UiKit.makeChipButton(this, palette, "Sonuncunu sil", AppIcon.UNDO, palette.dangerSoft, palette.danger, palette.danger, 10f, 10f, 6f, 12f) {
            if (routeWaypoints.isNotEmpty()) {
                pushUndo(route)
                routeWaypoints.removeAt(routeWaypoints.lastIndex)
                rebuildRouteFromWaypoints(route)
            }
        }, btnLp)
        actRow.addView(UiKit.makeChipButton(this, palette, "Yenidən çək", AppIcon.ROUTES, palette.cardElevated, palette.text, palette.border, 10f, 10f, 6f, 12f) {
            if (routeWaypoints.size >= 2) rebuildRouteFromWaypoints(route)
            else showToast("Ən az 2 dayancaq qoyun", isError = true)
        }, btnLpEnd)
        box.addView(actRow)
    }

    private fun buildVertexEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        val total = route.points.size
        box.addView(TextView(this).apply {
            text = if (selectedVertexIdx in 0 until total) {
                "Seçilmiş nöqtə #${selectedVertexIdx + 1} / $total (${BakCodec.formatDistance(BakCodec.routeDistanceMeters(route))})"
            } else {
                "Qırmızı nöqtəyə toxunun və ya sürüşdürün. Yaxınlaşdırıb (zoom) '+' ilə ara nöqtə artırın."
            }
            setTextColor(palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 8f))
        })

        if (selectedVertexIdx in 0 until total) {
            val pt = route.points[selectedVertexIdx]
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val lp = LinearLayout.LayoutParams(0, UiKit.dp(this@MainActivity, 38f), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
            val lpEnd = LinearLayout.LayoutParams(0, UiKit.dp(this, 38f), 1f)

            row.addView(UiKit.makeChipButton(this, palette, "Redaktə et", AppIcon.EDIT, palette.accent, 0xFFFFFFFF.toInt(), 0, 10f, 8f, 6f, 12f) {
                openSelectedVertexModal(route, selectedVertexIdx)
            }, lp)
            row.addView(UiKit.makeChipButton(this, palette, "Sil", AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger, 10f, 8f, 6f, 12f) {
                deleteVertexAt(route, selectedVertexIdx)
            }, lp)
            row.addView(UiKit.makeChipButton(this, palette, "Kəs", AppIcon.SCISSORS, palette.warningSoft, palette.warning, palette.warning, 10f, 8f, 6f, 12f) {
                truncateRouteAfter(route, selectedVertexIdx)
            }, lpEnd)
            box.addView(row)
        }
    }

    private fun buildShortcutEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        // Sub-tabs: 1-2 Seç | Əl ilə çək | Alternativlər
        val subs = listOf(
            ShortcutSubMode.PICK to "1–2 Seç",
            ShortcutSubMode.DRAW to "Əl ilə çək",
            ShortcutSubMode.ALT to "Alternativlər"
        )
        box.addView(UiKit.makeSegmentedControl(
            this, palette, subs.map { null to it.second },
            subs.indexOfFirst { it.first == shortcut.sub }.coerceAtLeast(0), compact = true
        ) { idx ->
            val sub = subs[idx].first
            shortcut.sub = sub
            if (sub == ShortcutSubMode.ALT) {
                val key = "${shortcut.startIdx}:${shortcut.endIdx}:${shortcut.profile.id}:${shortcut.strategy.id}"
                if (shortcut.computedSpanKey != key || shortcut.candidates.isEmpty()) {
                    fetchShortcutAltCandidates(route)
                    return@makeSegmentedControl
                }
            }
            renderBottomDock()
            syncMapOverlays()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, UiKit.dp(this, UiKit.HEIGHT_MD)))

        val maxIdx = route.points.lastIndex.coerceAtLeast(1)
        when (shortcut.sub) {
            ShortcutSubMode.PICK -> {
                val isH1 = shortcut.activeHandle == 1
                // Compact row 1: tappable Nöqtə 1 pill + SeekBar 1
                val s1Row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, UiKit.dp(this@MainActivity, 6f), 0, 0)
                }
                s1Row.addView(UiKit.makeChipButton(
                    this, palette, "1 · #${shortcut.startIdx + 1}", null,
                    if (isH1) palette.accent else palette.accentSoft,
                    if (isH1) 0xFFFFFFFF.toInt() else palette.accent,
                    0, 99f, 10f, 4f, 11.5f
                ) { shortcut.activeHandle = 1; renderBottomDock(); syncMapOverlays() })
                val sb1 = SeekBar(this).apply {
                    max = maxIdx
                    progress = shortcut.startIdx.coerceIn(0, (shortcut.endIdx - 1).coerceAtLeast(0))
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                            if (fromUser) {
                                shortcut.startIdx = p.coerceIn(0, (shortcut.endIdx - 1).coerceAtLeast(0))
                                syncMapOverlays()
                            }
                        }
                        override fun onStartTrackingTouch(s: SeekBar?) { shortcut.activeHandle = 1 }
                        override fun onStopTrackingTouch(s: SeekBar?) { renderBottomDock() }
                    })
                }
                UiKit.styleSeekBar(sb1, palette, palette.accent)
                s1Row.addView(sb1, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(s1Row)

                // Compact row 2: tappable Nöqtə 2 pill + SeekBar 2
                val s2Row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
                s2Row.addView(UiKit.makeChipButton(
                    this, palette, "2 · #${shortcut.endIdx + 1}", null,
                    if (!isH1) palette.danger else palette.dangerSoft,
                    if (!isH1) 0xFFFFFFFF.toInt() else palette.danger,
                    0, 99f, 10f, 4f, 11.5f
                ) { shortcut.activeHandle = 2; renderBottomDock(); syncMapOverlays() })
                val sb2 = SeekBar(this).apply {
                    max = maxIdx
                    progress = shortcut.endIdx.coerceIn((shortcut.startIdx + 1).coerceAtMost(maxIdx), maxIdx)
                    setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                        override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                            if (fromUser) {
                                shortcut.endIdx = p.coerceIn((shortcut.startIdx + 1).coerceAtMost(maxIdx), maxIdx)
                                syncMapOverlays()
                            }
                        }
                        override fun onStartTrackingTouch(s: SeekBar?) { shortcut.activeHandle = 2 }
                        override fun onStopTrackingTouch(s: SeekBar?) { renderBottomDock() }
                    })
                }
                UiKit.styleSeekBar(sb2, palette, palette.danger)
                s2Row.addView(sb2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(s2Row)

                val spanDist = BakCodec.coordsDistanceMeters(
                    route.points.subList(shortcut.startIdx, shortcut.endIdx + 1).map { RouteWaypoint(it.latitude, it.longitude) }
                )
                val goRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, UiKit.dp(this@MainActivity, 4f), 0, 0) }
                goRow.addView(TextView(this@MainActivity).apply {
                    text = "Aralıq: ${BakCodec.formatDistance(spanDist)} · sonra yuxarıdan üsul seçin"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                box.addView(goRow)
            }

            ShortcutSubMode.DRAW -> {
                val pRow = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                val pIn = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
                val pGap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
                for (p in TransportProfile.values()) {
                    pIn.addView(UiKit.makeFilterChip(this, palette, p.labelAz, transportIcon(p), shortcut.profile == p) {
                        shortcut.profile = p
                        recomputeShortcutDrawPreview(route)
                    }, pGap)
                }
                pRow.addView(pIn)
                box.addView(pRow)

                box.addView(TextView(this).apply {
                    text = if (shortcut.loading) "Yeni parça hesablanır..." else "Xəritəyə toxunaraq 1 → 2 arasına ara nöqtələr (${shortcut.viaPoints.size}) qoyun"
                    setTextColor(if (shortcut.loading) palette.info else palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    setPadding(0, UiKit.dp(this@MainActivity, 7f), 0, UiKit.dp(this@MainActivity, 7f))
                })

                val aRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                val bLp = LinearLayout.LayoutParams(0, UiKit.dp(this@MainActivity, 38f), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
                val bLpEnd = LinearLayout.LayoutParams(0, UiKit.dp(this, 38f), 1.3f)

                aRow.addView(UiKit.makeChipButton(this, palette, "Təmizlə", AppIcon.TRASH, palette.cardElevated, palette.textMuted, palette.border, 9f, 8f, 6f, 12f) {
                    if (shortcut.viaPoints.isNotEmpty()) {
                        shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                        shortcut.viaPoints.clear()
                        recomputeShortcutDrawPreview(route)
                    }
                }, bLp)
                aRow.addView(UiKit.makeChipButton(this, palette, "Ləğv et", AppIcon.CLOSE, palette.dangerSoft, palette.danger, palette.danger, 9f, 8f, 6f, 12f) {
                    shortcut.viaPoints.clear()
                    shortcut.viaUndoStack.clear()
                    shortcut.candidates = emptyList()
                    shortcut.sub = ShortcutSubMode.PICK
                    renderBottomDock()
                    syncMapOverlays()
                }, bLp)
                aRow.addView(UiKit.makeChipButton(
                    this, palette,
                    if (shortcut.loading) "Gözləyin..." else "Tətbiq et", AppIcon.CHECK,
                    if (shortcut.loading) palette.cardElevated else palette.accent,
                    0xFFFFFFFF.toInt(), 0, 9f, 10f, 6f, 12.5f
                ) {
                    if (!shortcut.loading) applyShortcutChanges(route)
                }, bLpEnd)
                box.addView(aRow)
            }

            ShortcutSubMode.ALT -> {
                val origSpanM = BakCodec.coordsDistanceMeters(
                    route.points.subList(shortcut.startIdx, shortcut.endIdx + 1).map { RouteWaypoint(it.latitude, it.longitude) }
                )
                val sRow = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                val sIn = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
                val gap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
                for (st in listOf(RouteStrategy.SHORTEST, RouteStrategy.FASTEST, RouteStrategy.NO_HIGHWAYS)) {
                    sIn.addView(UiKit.makeFilterChip(this, palette, st.labelAz, null, shortcut.strategy == st) {
                        shortcut.strategy = st
                        fetchShortcutAltCandidates(route)
                    }, gap)
                }
                sRow.addView(sIn)
                box.addView(sRow)

                if (shortcut.loading) {
                    box.addView(TextView(this).apply {
                        text = "Alternativ qısa yollar axtarılır..."
                        setTextColor(palette.info)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, UiKit.dp(this@MainActivity, 8f))
                    })
                } else if (shortcut.candidates.isEmpty()) {
                    box.addView(TextView(this).apply {
                        text = "Alternativ yol tapılmadı."
                        setTextColor(palette.danger)
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                        setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, UiKit.dp(this@MainActivity, 8f))
                    })
                } else {
                    val cScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                    val cIn = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
                    shortcut.candidates.forEachIndexed { idx, cand ->
                        val sel = idx == shortcut.selectedIdx
                        val diff = cand.distanceMeters - origSpanM
                        val diffTxt = if (diff <= -5) " (-${BakCodec.formatDistance(-diff)})" else if (diff >= 5) " (+${BakCodec.formatDistance(diff)})" else ""
                        cIn.addView(UiKit.makeFilterChip(
                            this, palette, "${cand.label} · ${BakCodec.formatDistance(cand.distanceMeters)}$diffTxt", null, sel
                        ) {
                            shortcut.selectedIdx = idx
                            renderBottomDock()
                            syncMapOverlays()
                        }, gap)
                    }
                    cScroll.addView(cIn)
                    box.addView(cScroll)
                }

                val bRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
                val bLp = LinearLayout.LayoutParams(0, UiKit.dp(this@MainActivity, 38f), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 8f) }
                val bLpEnd = LinearLayout.LayoutParams(0, UiKit.dp(this, 38f), 1.4f)
                bRow.addView(UiKit.makeChipButton(this, palette, "Ləğv et", AppIcon.CLOSE, palette.dangerSoft, palette.danger, palette.danger, 9f, 8f, 6f, 12f) {
                    shortcut.sub = ShortcutSubMode.PICK
                    shortcut.candidates = emptyList()
                    renderBottomDock()
                    syncMapOverlays()
                }, bLp)
                bRow.addView(UiKit.makeChipButton(
                    this, palette, "Tətbiq et", AppIcon.CHECK,
                    if (shortcut.candidates.isNotEmpty()) palette.accent else palette.cardElevated,
                    0xFFFFFFFF.toInt(), 0, 9f, 10f, 6f, 12.5f
                ) {
                    if (shortcut.candidates.isNotEmpty()) applyShortcutChanges(route)
                    else showToast("Əvvəlcə alternativ seçin", isError = true)
                }, bLpEnd)
                box.addView(bRow)
            }
        }
    }

    // ---------------------------------------------------------------------
    // Async Routing Logic for Yol Çək & Qısalt / Alt
    // ---------------------------------------------------------------------

    private fun rebuildRouteFromWaypoints(route: RouteModel) {
        if (routeWaypoints.isEmpty()) {
            route.points.clear()
            route.waypoints = mutableListOf()
            BakCodec.syncRouteEndpoints(route)
            refreshWorkspaceAndMap()
            return
        }
        if (routeWaypoints.size == 1) {
            val wp = routeWaypoints[0]
            route.points = mutableListOf(RoutePoint(wp.latitude, wp.longitude, id = BakCodec.generateId(0), name = wp.name))
            route.waypoints = routeWaypoints.toMutableList()
            BakCodec.syncRouteEndpoints(route)
            refreshWorkspaceAndMap()
            return
        }

        val snapshotWps = routeWaypoints.map { it.copy() }
        val profile = routeTransport
        val seq = routingOpSeq.incrementAndGet()
        showToast("Yol hesablanır...")

        thread {
            val coords = NetworkEngines.computeQuickRoute(snapshotWps, profile, state.ui.googleRoutesKey, state.ui.routeEngine)
            runOnUiThread {
                if (routingOpSeq.get() != seq) return@runOnUiThread
                route.points = coords.mapIndexed { idx, c ->
                    RoutePoint(c.latitude, c.longitude, id = BakCodec.generateId(idx), name = c.name)
                }.toMutableList()
                route.waypoints = snapshotWps.toMutableList()
                BakCodec.syncRouteEndpoints(route)
                refreshWorkspaceAndMap()
            }
        }
    }

    private fun recomputeShortcutDrawPreview(route: RouteModel) {
        val p1 = route.points.getOrNull(shortcut.startIdx) ?: return
        val p2 = route.points.getOrNull(shortcut.endIdx) ?: return
        val pts = mutableListOf(RouteWaypoint(p1.latitude, p1.longitude))
        pts.addAll(shortcut.viaPoints)
        pts.add(RouteWaypoint(p2.latitude, p2.longitude))

        val profile = shortcut.profile
        val seq = ++shortcut.reqSeq
        shortcut.loading = true
        renderBottomDock()
        syncMapOverlays()

        thread {
            val coords = NetworkEngines.computeQuickRoute(pts, profile, state.ui.googleRoutesKey, state.ui.routeEngine)
            runOnUiThread {
                if (shortcut.reqSeq != seq || shortcut.routeId != route.id) return@runOnUiThread
                shortcut.loading = false
                val dist = BakCodec.coordsDistanceMeters(coords)
                shortcut.candidates = listOf(
                    RouteCandidate("Əl ilə çəkilmiş", profile.labelAz, dist, dist / 10.0, coords)
                )
                shortcut.selectedIdx = 0
                renderBottomDock()
                syncMapOverlays()
            }
        }
    }

    private fun fetchShortcutAltCandidates(route: RouteModel) {
        val p1 = route.points.getOrNull(shortcut.startIdx) ?: return
        val p2 = route.points.getOrNull(shortcut.endIdx) ?: return
        val wps = listOf(RouteWaypoint(p1.latitude, p1.longitude), RouteWaypoint(p2.latitude, p2.longitude))
        val spanKey = "${shortcut.startIdx}:${shortcut.endIdx}:${shortcut.profile.id}:${shortcut.strategy.id}"
        val seq = ++shortcut.reqSeq
        shortcut.loading = true
        shortcut.candidates = emptyList()
        renderBottomDock()
        syncMapOverlays()

        thread {
            val cands = NetworkEngines.computeOptimalCandidates(
                waypoints = wps,
                profile = shortcut.profile,
                strategy = shortcut.strategy,
                googleKey = state.ui.googleRoutesKey,
                routeEngine = state.ui.routeEngine
            )
            runOnUiThread {
                if (shortcut.reqSeq != seq || shortcut.routeId != route.id) return@runOnUiThread
                shortcut.loading = false
                shortcut.computedSpanKey = spanKey
                shortcut.candidates = cands
                shortcut.selectedIdx = 0
                renderBottomDock()
                syncMapOverlays()
            }
        }
    }

    private fun applyShortcutChanges(route: RouteModel) {
        val chosenCoords = when (shortcut.sub) {
            ShortcutSubMode.DRAW -> {
                val cand = shortcut.candidates.getOrNull(shortcut.selectedIdx)
                if (cand != null && cand.coords.size >= 2) {
                    cand.coords
                } else {
                    val p1 = route.points.getOrNull(shortcut.startIdx) ?: return
                    val p2 = route.points.getOrNull(shortcut.endIdx) ?: return
                    val raw = mutableListOf(RouteWaypoint(p1.latitude, p1.longitude))
                    raw.addAll(shortcut.viaPoints)
                    raw.add(RouteWaypoint(p2.latitude, p2.longitude))
                    raw
                }
            }
            ShortcutSubMode.ALT -> shortcut.candidates.getOrNull(shortcut.selectedIdx)?.coords ?: return
            ShortcutSubMode.PICK -> return
        }

        if (chosenCoords.size < 2) {
            showToast("Yeni yol parçası yaratmaq üçün ara nöqtə qoyun", isError = true)
            return
        }

        pushUndo(route)
        val stitched = BakCodec.spliceRouteSpan(route, shortcut.startIdx, shortcut.endIdx, chosenCoords)
        route.points = stitched.toMutableList()
        route.waypoints = BakCodec.deriveWaypointsFromRoute(route, 12).toMutableList()
        BakCodec.syncRouteEndpoints(route)

        // Reset shortcut handles cleanly for further chained edits!
        shortcut.viaPoints.clear()
        shortcut.viaUndoStack.clear()
        shortcut.candidates = emptyList()
        shortcut.computedSpanKey = ""
        shortcut.startIdx = 0
        shortcut.endIdx = route.points.lastIndex.coerceAtLeast(1)
        shortcut.sub = ShortcutSubMode.PICK

        showToast("Yeni yol hissəsi tətbiq edildi")
        refreshWorkspaceAndMap()
    }

    // ---------------------------------------------------------------------
    // Undo Stack Management
    // ---------------------------------------------------------------------

    private fun pushUndo(route: RouteModel) {
        val list = undoStacks.getOrPut(route.id) { mutableListOf() }
        list.add(UndoEntry(route.id, BakCodec.cloneRoute(route)))
        if (list.size > 30) list.removeAt(0)
    }

    private fun performStepUndo(routeId: String) {
        if (mapOpen && editActive && editMode == EditMode.SHORTCUT && shortcut.sub == ShortcutSubMode.DRAW && shortcut.viaUndoStack.isNotEmpty()) {
            val prevVias = shortcut.viaUndoStack.removeAt(shortcut.viaUndoStack.lastIndex)
            shortcut.viaPoints = prevVias.toMutableList()
            val route = findRoute(routeId)
            if (route != null) recomputeShortcutDrawPreview(route)
            showToast("Ara nöqtə geri alındı")
            return
        }

        val list = undoStacks[routeId]
        if (list.isNullOrEmpty()) {
            showToast("Geri alınacaq dəyişiklik yoxdur")
            return
        }
        val prev = list.removeAt(list.lastIndex).snapshot
        val prof = activeProfile()
        val idx = prof.routes.indexOfFirst { it.id == routeId }
        if (idx >= 0) {
            prof.routes[idx] = prev
            if (editActive && editMode == EditMode.ROUTE) {
                routeWaypoints = BakCodec.deriveWaypointsFromRoute(prev, 12).toMutableList()
            } else if (editActive && editMode == EditMode.SHORTCUT) {
                shortcut.startIdx = shortcut.startIdx.coerceIn(0, (prev.points.lastIndex - 1).coerceAtLeast(0))
                shortcut.endIdx = shortcut.endIdx.coerceIn((shortcut.startIdx + 1).coerceAtMost(prev.points.lastIndex.coerceAtLeast(1)), prev.points.lastIndex.coerceAtLeast(1))
                shortcut.candidates = emptyList()
                shortcut.computedSpanKey = ""
            }
            selectedVertexIdx = -1
            showToast("Son dəyişiklik geri alındı")
            refreshWorkspaceAndMap()
        }
    }

    // ---------------------------------------------------------------------
    // Map Overlays Synchronizer
    // ---------------------------------------------------------------------

    private fun syncMapOverlays() {
        val route = selectedRoute()
        val markers = mutableListOf<MapMarker>()
        val midpoints = mutableListOf<MapMarker>()
        val altLines = mutableListOf<PolylineOverlay>()
        var mainCoords: List<RouteWaypoint> = emptyList()
        var pickSpan: List<RouteWaypoint> = emptyList()
        var redSpan: List<RouteWaypoint> = emptyList()

        if (navPlan.active) {
            if (navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
                navPlan.pendingAddPoint?.let { p ->
                    markers.add(MapMarker("pending_add_a", MapMarkerKind.START_A, p.latitude, p.longitude, "A", 0, draggable = true, selected = true))
                }
            } else {
                val selIdx = navPlan.selectedIdx.coerceIn(0, maxOf(0, navPlan.candidates.lastIndex))
                if (navPlan.candidates.isNotEmpty()) {
                    val chosen = navPlan.candidates[selIdx]
                    mainCoords = chosen.coords
                    if (navPlan.candidates.size > 1) {
                        buildCandidateOverlays(navPlan.candidates, selIdx, altLines, markers)
                    }
                } else if (navPlan.pointA != null && navPlan.pointB != null) {
                    mainCoords = listOf(navPlan.pointA!!, navPlan.pointB!!)
                }
                navPlan.pointA?.let { a ->
                    markers.add(MapMarker("nav_a", MapMarkerKind.START_A, a.latitude, a.longitude, "A", 0, draggable = true, selected = navPlan.pickTarget == MapPickTarget.PICK_A))
                }
                navPlan.pointB?.let { b ->
                    markers.add(MapMarker("nav_b", MapMarkerKind.END_B, b.latitude, b.longitude, "B", 1, draggable = true, selected = navPlan.pickTarget == MapPickTarget.PICK_B))
                }
            }
        } else if (route != null && route.points.isNotEmpty()) {
            mainCoords = route.points.map { RouteWaypoint(it.latitude, it.longitude) }

            val firstPt = route.points.first()
            val lastPt = route.points.last()
            markers.add(MapMarker("start_a", MapMarkerKind.START_A, firstPt.latitude, firstPt.longitude, "A", 0, draggable = editActive && editMode != EditMode.SHORTCUT))
            if (route.points.size >= 2) {
                markers.add(MapMarker("end_b", MapMarkerKind.END_B, lastPt.latitude, lastPt.longitude, "B", route.points.lastIndex, draggable = editActive && editMode != EditMode.SHORTCUT))
            }

            if (editActive) {
                when (editMode) {
                    EditMode.ROUTE -> {
                        // Draw intermediate numbered waypoints + viewport-aware '+' reshape pins
                        for (i in 1 until routeWaypoints.lastIndex) {
                            val wp = routeWaypoints[i]
                            markers.add(MapMarker("wp_$i", MapMarkerKind.WAYPOINT, wp.latitude, wp.longitude, "$i", i, draggable = true))
                        }
                        if (route.points.size >= 4) {
                            markers.addAll(mapCanvas.computeVisibleReshapeHandles(route.points, routeWaypoints, maxHandles = 5))
                        }
                    }
                    EditMode.VERTEX -> {
                        for (i in 1 until route.points.lastIndex) {
                            val pt = route.points[i]
                            markers.add(MapMarker("vx_$i", MapMarkerKind.VERTEX, pt.latitude, pt.longitude, "", i, draggable = true, selected = i == selectedVertexIdx))
                        }
                        if (mapCanvas.zoom >= 14.2) {
                            for (i in 0 until route.points.lastIndex) {
                                val a = route.points[i]
                                val b = route.points[i + 1]
                                if (BakCodec.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude) > 12.0) {
                                    midpoints.add(MapMarker("mid_$i", MapMarkerKind.MIDPOINT_ADD, (a.latitude + b.latitude) * 0.5, (a.longitude + b.longitude) * 0.5, "+", i))
                                }
                            }
                        }
                    }
                    EditMode.SHORTCUT -> {
                        val sIdx = shortcut.startIdx.coerceIn(0, route.points.lastIndex)
                        val eIdx = shortcut.endIdx.coerceIn(sIdx, route.points.lastIndex)
                        val p1 = route.points[sIdx]
                        val p2 = route.points[eIdx]
                        val span = route.points.subList(sIdx, eIdx + 1).map { RouteWaypoint(it.latitude, it.longitude) }

                        if (shortcut.sub == ShortcutSubMode.PICK) {
                            pickSpan = span
                        } else {
                            redSpan = span
                        }

                        if (shortcut.sub == ShortcutSubMode.DRAW) {
                            shortcut.viaPoints.forEachIndexed { i, wp ->
                                markers.add(MapMarker("via_$i", MapMarkerKind.SHORTCUT_VIA, wp.latitude, wp.longitude, "V${i + 1}", i, draggable = true))
                            }
                            val previewCoords = shortcut.candidates.firstOrNull()?.coords
                            if (previewCoords != null && previewCoords.size >= 2) {
                                altLines.add(PolylineOverlay("draw_prev", previewCoords, 0xFF38BDF8.toInt(), 5.5f, dashed = true, isSelected = true))
                            }
                        } else if (shortcut.sub == ShortcutSubMode.ALT) {
                            buildCandidateOverlays(shortcut.candidates, shortcut.selectedIdx, altLines, markers)
                        }

                        markers.add(MapMarker("sc_1", MapMarkerKind.SHORTCUT_1, p1.latitude, p1.longitude, "1", sIdx, draggable = true, selected = shortcut.activeHandle == 1))
                        markers.add(MapMarker("sc_2", MapMarkerKind.SHORTCUT_2, p2.latitude, p2.longitude, "2", eIdx, draggable = true, selected = shortcut.activeHandle == 2))
                    }
                }
            } else if (optPreview.active) {
                buildCandidateOverlays(optPreview.candidates, optPreview.selectedIdx, altLines, markers)
            }
        }

        myLocation?.let { loc ->
            markers.add(MapMarker("my_loc", MapMarkerKind.MY_LOCATION, loc.latitude, loc.longitude))
        }
        mapCanvas.setLiveCursorTarget(
            simStatus.active,
            simStatus.lat,
            simStatus.lon,
            SimForegroundService.sLiveState.bearing,
            simStatus.speedMs
        )
        if (!(navPlan.active && navPlan.pointA != null)) {
            teleportPin?.let { (tLat, tLon, tLabel) ->
                markers.add(MapMarker("teleport_pin", MapMarkerKind.TELEPORT_PIN, tLat, tLon, "TP"))
            }
        }
        searchPin?.let { pin ->
            markers.add(MapMarker("search_pin", MapMarkerKind.SEARCH_PIN, pin.latitude, pin.longitude, pin.shortName))
        }

        mapCanvas.setMainRouteColor(route?.color ?: 0)
        mapCanvas.setRouteOverlays(mainCoords, pickSpan, redSpan, altLines, markers, midpoints, selectedVertexIdx)
    }

    private fun buildCandidateOverlays(
        candidates: List<RouteCandidate>,
        selectedIdx: Int,
        outLines: MutableList<PolylineOverlay>,
        outMarkers: MutableList<MapMarker>
    ) {
        candidates.forEachIndexed { idx, cand ->
            val sel = idx == selectedIdx
            outLines.add(
                PolylineOverlay(
                    id = "cand_$idx",
                    coords = cand.coords,
                    color = if (sel) 0xFF38BDF8.toInt() else 0xAA60A5FA.toInt(),
                    widthDp = if (sel) 5.5f else 4.2f,
                    dashed = !sel,
                    selectableIndex = idx,
                    isSelected = sel
                )
            )
            val midPt = cand.coords[cand.coords.size / 2]
            outMarkers.add(
                MapMarker(
                    id = "alt_badge_$idx",
                    kind = MapMarkerKind.ALT_BADGE,
                    latitude = midPt.latitude,
                    longitude = midPt.longitude,
                    label = BakCodec.formatDistance(cand.distanceMeters),
                    index = idx,
                    selected = sel
                )
            )
        }
    }

    // ---------------------------------------------------------------------
    // MapCanvasListener Implementation
    // ---------------------------------------------------------------------

    override fun onMapTap(lat: Double, lon: Double) {
        searchDropdown.visibility = View.GONE
        if (navPlan.active) {
            when (navPlan.pickTarget) {
                MapPickTarget.SIMPLE_ADD_A -> {
                    navPlan.pendingAddPoint = RouteWaypoint(lat, lon, navPlan.pendingAddLabel)
                    renderBottomDock()
                    syncMapOverlays()
                }
                MapPickTarget.PICK_A -> setNavPointA(lat, lon, "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon))
                MapPickTarget.PICK_B, MapPickTarget.SIMPLE_PICK_B -> setNavPointB(lat, lon, "Hədəf B: %.5f, %.5f".format(Locale.US, lat, lon))
                MapPickTarget.NONE -> Unit
            }
            return
        }
        val route = selectedRoute() ?: return
        if (!editActive) return

        when (editMode) {
            EditMode.ROUTE -> {
                pushUndo(route)
                if (routeWaypoints.isEmpty() && route.points.isNotEmpty()) {
                    routeWaypoints = BakCodec.deriveWaypointsFromRoute(route, 12).toMutableList()
                }
                routeWaypoints.add(RouteWaypoint(lat, lon))
                rebuildRouteFromWaypoints(route)
            }
            EditMode.VERTEX -> {
                selectedVertexIdx = -1
                renderBottomDock()
                syncMapOverlays()
            }
            EditMode.SHORTCUT -> {
                when (shortcut.sub) {
                    ShortcutSubMode.PICK -> {
                        if (shortcut.activeHandle == 1) {
                            val idx = BakCodec.nearestIndexInRange(route.points, lat, lon, 0, (shortcut.endIdx - 1).coerceAtLeast(0))
                            shortcut.startIdx = idx
                        } else {
                            val idx = BakCodec.nearestIndexInRange(route.points, lat, lon, (shortcut.startIdx + 1).coerceAtMost(route.points.lastIndex), route.points.lastIndex)
                            shortcut.endIdx = idx
                        }
                        renderBottomDock()
                        syncMapOverlays()
                    }
                    ShortcutSubMode.DRAW -> {
                        shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                        shortcut.viaPoints.add(RouteWaypoint(lat, lon))
                        recomputeShortcutDrawPreview(route)
                    }
                    ShortcutSubMode.ALT -> Unit
                }
            }
        }
    }

    override fun onMapLongPress(lat: Double, lon: Double) {
        if (editActive || optPreview.active) return
        teleportPin = Triple(lat, lon, "Xəritə Pini")
        syncMapOverlays()
        openTeleportDialog(lat, lon, "Xəritə Pini")
    }

    override fun onMarkerTap(marker: MapMarker) {
        if (marker.kind == MapMarkerKind.TELEPORT_PIN) {
            val tp = teleportPin ?: Triple(marker.latitude, marker.longitude, "Xəritə Pini")
            openTeleportDialog(tp.first, tp.second, tp.third)
            return
        }
        if (navPlan.active) {
            when (marker.kind) {
                MapMarkerKind.ALT_BADGE -> onAlternativeLineTap(marker.index)
                MapMarkerKind.SEARCH_PIN -> searchPin?.let { openTeleportDialog(it.latitude, it.longitude, it.shortName) }
                MapMarkerKind.START_A -> {
                    if (navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
                        showToast("Pini sürüşdürün və ya altda 'Sabit A Saxla' vurun")
                        return
                    }
                    val a = navPlan.pointA ?: return
                    SimEngineDialogs.showNavEndpointActionDialog(
                        this, ThemePalette.of(state.ui.theme),
                        isEndpointB = false, label = a.name, lat = a.latitude, lon = a.longitude,
                        onRepositionOnMap = {
                            navPlan.pickTarget = MapPickTarget.PICK_A
                            renderBottomDock()
                            syncMapOverlays()
                            showToast("Sabit A üçün xəritəyə toxunun")
                        },
                        onTeleportAsFixedA = { startPointSimulation(a.latitude, a.longitude, a.name, alsoJoystick = false) },
                        onDeletePoint = null
                    )
                }
                MapMarkerKind.END_B -> {
                    val b = navPlan.pointB ?: return
                    SimEngineDialogs.showNavEndpointActionDialog(
                        this, ThemePalette.of(state.ui.theme),
                        isEndpointB = true, label = b.name, lat = b.latitude, lon = b.longitude,
                        onRepositionOnMap = {
                            navPlan.pickTarget = MapPickTarget.PICK_B
                            renderBottomDock()
                            syncMapOverlays()
                            showToast("Hədəf B üçün xəritəyə toxunun")
                        },
                        onTeleportAsFixedA = {
                            clearNavPointB()
                            enterNavPlannerModeWithA(b.latitude, b.longitude, b.name)
                        },
                        onDeletePoint = { clearNavPointB() }
                    )
                }
                else -> Unit
            }
            return
        }
        if (marker.kind == MapMarkerKind.SEARCH_PIN && !editActive) {
            searchPin?.let { openTeleportDialog(it.latitude, it.longitude, it.shortName) }
            return
        }
        val route = selectedRoute() ?: return
        when (marker.kind) {
            MapMarkerKind.ALT_BADGE -> onAlternativeLineTap(marker.index)
            MapMarkerKind.SEARCH_PIN -> {
                if (editActive && editMode == EditMode.ROUTE) {
                    pushUndo(route)
                    routeWaypoints.add(RouteWaypoint(marker.latitude, marker.longitude, marker.label))
                    searchPin = null
                    rebuildRouteFromWaypoints(route)
                } else {
                    searchPin?.let { openTeleportDialog(it.latitude, it.longitude, it.shortName) }
                }
            }
            MapMarkerKind.START_A, MapMarkerKind.END_B -> {
                if (editActive && editMode == EditMode.VERTEX && route.points.isNotEmpty()) {
                    selectedVertexIdx = if (marker.kind == MapMarkerKind.START_A) 0 else route.points.lastIndex
                    renderBottomDock()
                    syncMapOverlays()
                } else if (editActive && editMode == EditMode.ROUTE && marker.kind == MapMarkerKind.END_B) {
                    if (routeWaypoints.size > 2) {
                        UiKit.showConfirmDialog(this, ThemePalette.of(state.ui.theme), "B nöqtəsini sil?", "Son dayancaq (B) marşrutdan silinsin?", "Sil", true) {
                            pushUndo(route)
                            routeWaypoints.removeAt(routeWaypoints.lastIndex)
                            rebuildRouteFromWaypoints(route)
                        }
                    } else if (route.points.size > 2) {
                        deleteVertexAt(route, route.points.lastIndex)
                    } else {
                        showToast("Marşrutda ən az 2 nöqtə qalmalıdır", isError = true)
                    }
                }
            }
            MapMarkerKind.WAYPOINT -> {
                if (editActive && editMode == EditMode.ROUTE && marker.index in 1 until routeWaypoints.lastIndex) {
                    UiKit.showConfirmDialog(this, ThemePalette.of(state.ui.theme), "Dayancağı sil?", "Dayancaq #${marker.index} silinsin?", "Sil", true) {
                        pushUndo(route)
                        routeWaypoints.removeAt(marker.index)
                        rebuildRouteFromWaypoints(route)
                    }
                }
            }
            MapMarkerKind.VERTEX -> {
                if (editActive && editMode == EditMode.VERTEX && marker.index in 0 until route.points.size) {
                    selectedVertexIdx = marker.index
                    renderBottomDock()
                    syncMapOverlays()
                }
            }
            MapMarkerKind.MIDPOINT_ADD -> {
                if (editActive && editMode == EditMode.VERTEX && marker.index in 0 until route.points.lastIndex) {
                    pushUndo(route)
                    val newPt = RoutePoint(marker.latitude, marker.longitude, id = BakCodec.generateId())
                    route.points.add(marker.index + 1, newPt)
                    selectedVertexIdx = marker.index + 1
                    refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.SHORTCUT_1 -> {
                shortcut.activeHandle = 1
                renderBottomDock()
                syncMapOverlays()
            }
            MapMarkerKind.SHORTCUT_2 -> {
                shortcut.activeHandle = 2
                renderBottomDock()
                syncMapOverlays()
            }
            MapMarkerKind.SHORTCUT_VIA -> {
                if (editActive && editMode == EditMode.SHORTCUT && shortcut.sub == ShortcutSubMode.DRAW && marker.index in shortcut.viaPoints.indices) {
                    shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                    shortcut.viaPoints.removeAt(marker.index)
                    recomputeShortcutDrawPreview(route)
                }
            }
            else -> Unit
        }
    }

    override fun onMarkerDragMove(marker: MapMarker, lat: Double, lon: Double) {
        if (navPlan.active) {
            if (navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
                if (marker.kind == MapMarkerKind.START_A) {
                    navPlan.pendingAddPoint = RouteWaypoint(lat, lon, navPlan.pendingAddLabel)
                    syncMapOverlays()
                }
                return
            }
            if (marker.kind == MapMarkerKind.START_A) {
                navPlan.pointA = RouteWaypoint(lat, lon, navPlan.pointA?.name ?: "Sabit A")
                syncMapOverlays()
            } else if (marker.kind == MapMarkerKind.END_B) {
                navPlan.pointB = RouteWaypoint(lat, lon, navPlan.pointB?.name ?: "Hədəf B")
                syncMapOverlays()
            }
            return
        }
        val route = selectedRoute() ?: return
        val now = System.currentTimeMillis()
        when (marker.kind) {
            MapMarkerKind.SHORTCUT_1 -> {
                val maxEnd = (shortcut.endIdx - 1).coerceAtLeast(0)
                val newIdx = BakCodec.nearestIndexInRange(route.points, lat, lon, 0, maxEnd)
                if (newIdx != shortcut.startIdx && now - lastLiveDragMs >= 32L) {
                    lastLiveDragMs = now
                    shortcut.activeHandle = 1
                    shortcut.startIdx = newIdx
                    syncMapOverlays()
                }
            }
            MapMarkerKind.SHORTCUT_2 -> {
                val minStart = (shortcut.startIdx + 1).coerceAtMost(route.points.lastIndex)
                val newIdx = BakCodec.nearestIndexInRange(route.points, lat, lon, minStart, route.points.lastIndex)
                if (newIdx != shortcut.endIdx && now - lastLiveDragMs >= 32L) {
                    lastLiveDragMs = now
                    shortcut.activeHandle = 2
                    shortcut.endIdx = newIdx
                    syncMapOverlays()
                }
            }
            MapMarkerKind.VERTEX, MapMarkerKind.START_A, MapMarkerKind.END_B -> {
                if (editMode == EditMode.VERTEX && marker.index in route.points.indices) {
                    route.points[marker.index].latitude = lat
                    route.points[marker.index].longitude = lon
                    syncMapOverlays()
                }
            }
            else -> Unit
        }
    }

    override fun onMarkerDragEnd(marker: MapMarker, lat: Double, lon: Double) {
        if (navPlan.active) {
            if (navPlan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
                if (marker.kind == MapMarkerKind.START_A) {
                    navPlan.pendingAddPoint = RouteWaypoint(lat, lon, navPlan.pendingAddLabel)
                    renderBottomDock()
                    syncMapOverlays()
                }
                return
            }
            if (marker.kind == MapMarkerKind.START_A) {
                setNavPointA(lat, lon, "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon))
            } else if (marker.kind == MapMarkerKind.END_B) {
                setNavPointB(lat, lon, "Hədəf B: %.5f, %.5f".format(Locale.US, lat, lon))
            }
            return
        }
        val route = selectedRoute() ?: return
        when (marker.kind) {
            MapMarkerKind.START_A -> {
                pushUndo(route)
                if (editMode == EditMode.ROUTE && routeWaypoints.isNotEmpty()) {
                    routeWaypoints[0].latitude = lat
                    routeWaypoints[0].longitude = lon
                    rebuildRouteFromWaypoints(route)
                } else if (route.points.isNotEmpty()) {
                    route.points[0].latitude = lat
                    route.points[0].longitude = lon
                    BakCodec.syncRouteEndpoints(route)
                    refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.END_B -> {
                pushUndo(route)
                if (editMode == EditMode.ROUTE && routeWaypoints.isNotEmpty()) {
                    routeWaypoints[routeWaypoints.lastIndex].latitude = lat
                    routeWaypoints[routeWaypoints.lastIndex].longitude = lon
                    rebuildRouteFromWaypoints(route)
                } else if (route.points.size >= 2) {
                    route.points[route.points.lastIndex].latitude = lat
                    route.points[route.points.lastIndex].longitude = lon
                    BakCodec.syncRouteEndpoints(route)
                    refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.WAYPOINT -> {
                if (marker.index in routeWaypoints.indices) {
                    pushUndo(route)
                    routeWaypoints[marker.index].latitude = lat
                    routeWaypoints[marker.index].longitude = lon
                    rebuildRouteFromWaypoints(route)
                }
            }
            MapMarkerKind.RESHAPE_PLUS -> {
                if (marker.index in route.points.indices && routeWaypoints.size >= 2) {
                    pushUndo(route)
                    // Insert new shaping waypoint in chronological order along waypoints
                    val newWp = RouteWaypoint(lat, lon)
                    var bestInsert = routeWaypoints.lastIndex
                    var bestScore = Double.MAX_VALUE
                    for (i in 0 until routeWaypoints.lastIndex) {
                        val a = routeWaypoints[i]
                        val b = routeWaypoints[i + 1]
                        val d = BakCodec.haversineMeters(a.latitude, a.longitude, lat, lon) +
                            BakCodec.haversineMeters(lat, lon, b.latitude, b.longitude) -
                            BakCodec.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
                        if (d < bestScore) {
                            bestScore = d
                            bestInsert = i + 1
                        }
                    }
                    routeWaypoints.add(bestInsert, newWp)
                    rebuildRouteFromWaypoints(route)
                }
            }
            MapMarkerKind.VERTEX -> {
                if (marker.index in route.points.indices) {
                    pushUndo(route)
                    route.points[marker.index].latitude = lat
                    route.points[marker.index].longitude = lon
                    BakCodec.syncRouteEndpoints(route)
                    refreshWorkspaceAndMap()
                }
            }
            MapMarkerKind.SHORTCUT_1 -> {
                shortcut.startIdx = BakCodec.nearestIndexInRange(route.points, lat, lon, 0, (shortcut.endIdx - 1).coerceAtLeast(0))
                renderBottomDock()
                syncMapOverlays()
            }
            MapMarkerKind.SHORTCUT_2 -> {
                shortcut.endIdx = BakCodec.nearestIndexInRange(route.points, lat, lon, (shortcut.startIdx + 1).coerceAtMost(route.points.lastIndex), route.points.lastIndex)
                renderBottomDock()
                syncMapOverlays()
            }
            MapMarkerKind.SHORTCUT_VIA -> {
                if (marker.index in shortcut.viaPoints.indices) {
                    shortcut.viaUndoStack.add(shortcut.viaPoints.map { it.copy() })
                    shortcut.viaPoints[marker.index].latitude = lat
                    shortcut.viaPoints[marker.index].longitude = lon
                    recomputeShortcutDrawPreview(route)
                }
            }
            else -> Unit
        }
    }

    override fun onAlternativeLineTap(candidateIndex: Int) {
        if (editActive && editMode == EditMode.SHORTCUT && shortcut.sub == ShortcutSubMode.ALT) {
            if (candidateIndex in shortcut.candidates.indices) {
                shortcut.selectedIdx = candidateIndex
                renderBottomDock()
                syncMapOverlays()
            }
        } else if (optPreview.active) {
            if (candidateIndex in optPreview.candidates.indices) {
                optPreview.selectedIdx = candidateIndex
                renderBottomDock()
                syncMapOverlays()
            }
        } else if (navPlan.active) {
            if (candidateIndex in navPlan.candidates.indices) {
                navPlan.selectedIdx = candidateIndex
                renderBottomDock()
                syncMapOverlays()
            }
        }
    }

    override fun onViewportChanged(zoom: Double, centerLat: Double, centerLon: Double) {
        if (editActive && editMode == EditMode.ROUTE && ::mapCanvas.isInitialized) {
            mapCanvas.removeCallbacks(viewportSyncRunnable)
            mapCanvas.postDelayed(viewportSyncRunnable, 110L)
        }
    }

    // ---------------------------------------------------------------------
    // Vertex Helpers
    // ---------------------------------------------------------------------

    private fun openSelectedVertexModal(route: RouteModel, idx: Int) {
        val pt = route.points.getOrNull(idx) ?: return
        DialogViews.showVertexInspectorDialog(
            this, ThemePalette.of(state.ui.theme), idx, route.points.size, pt,
            onSave = { nLat, nLon, nStick, nName ->
                pushUndo(route)
                pt.latitude = nLat
                pt.longitude = nLon
                pt.stickTime = nStick
                pt.name = nName
                BakCodec.syncRouteEndpoints(route)
                refreshWorkspaceAndMap()
            },
            onDelete = { deleteVertexAt(route, idx) },
            onTruncateAfter = { truncateRouteAfter(route, idx) }
        )
    }

    private fun deleteVertexAt(route: RouteModel, idx: Int) {
        if (route.points.size <= 2) {
            showToast("Marşrutda ən az 2 nöqtə qalmalıdır", isError = true)
            return
        }
        pushUndo(route)
        route.points.removeAt(idx)
        selectedVertexIdx = -1
        BakCodec.syncRouteEndpoints(route)
        refreshWorkspaceAndMap()
        showUndoToast("Nöqtə #${idx + 1} silindi", route.id)
    }

    private fun truncateRouteAfter(route: RouteModel, idx: Int) {
        if (idx < 1 || idx >= route.points.lastIndex) return
        val removed = route.points.lastIndex - idx
        pushUndo(route)
        route.points = route.points.subList(0, idx + 1).toMutableList()
        selectedVertexIdx = idx
        BakCodec.syncRouteEndpoints(route)
        refreshWorkspaceAndMap()
        showUndoToast("$removed nöqtə kəsildi", route.id)
    }

    // ---------------------------------------------------------------------
    // WorkspaceCallbacks Implementation
    // ---------------------------------------------------------------------

    override fun onOpenProfileManager() {
        DialogViews.showProfileManagerDialog(
            this, ThemePalette.of(state.ui.theme), state,
            onSelectProfile = { profId ->
                state.activeProfileId = profId
                syncSettingsToEngine(pushIfActive = SimForegroundService.sLiveState.active, syncStepFromProfile = true)
                refreshWorkspaceAndMap()
            },
            onCreateProfile = { name ->
                val np = ProfileWorkspace(
                    id = BakCodec.generateId(),
                    name = name,
                    lastBakName = BakCodec.suggestedBakFilename(name)
                )
                state.profiles.add(np)
                state.activeProfileId = np.id
                showToast("Profil yaradıldı: $name")
                refreshWorkspaceAndMap()
            },
            onRenameProfile = { profId, newName ->
                state.profiles.firstOrNull { it.id == profId }?.let {
                    it.name = newName
                    it.lastBakName = BakCodec.suggestedBakFilename(newName)
                }
                refreshWorkspaceAndMap()
            },
            onDuplicateProfile = { profId ->
                val src = state.profiles.firstOrNull { it.id == profId } ?: return@showProfileManagerDialog
                val dupName = "${src.name} (Kopya)"
                val copy = src.copy(
                    id = BakCodec.generateId(),
                    name = dupName,
                    routes = src.routes.map { r -> BakCodec.cloneRoute(r).apply { id = BakCodec.generateId(undoSequence.incrementAndGet()) } }.toMutableList(),
                    lastBakName = BakCodec.suggestedBakFilename(dupName),
                    lastBakUri = ""
                )
                copy.activeRouteId = copy.routes.firstOrNull()?.id
                copy.selectedRouteId = copy.activeRouteId
                state.profiles.add(copy)
                state.activeProfileId = copy.id
                showToast("Profil kopyalandı")
                refreshWorkspaceAndMap()
            },
            onDeleteProfile = { profId ->
                if (state.profiles.size > 1) {
                    state.profiles.removeAll { it.id == profId }
                    if (state.activeProfileId == profId) {
                        state.activeProfileId = state.profiles.first().id
                    }
                    refreshWorkspaceAndMap()
                }
            }
        )
    }

    override fun onOpenRoutesMap() {
        val prof = activeProfile()
        val route = prof.routes.firstOrNull { it.id == prof.activeRouteId }
            ?: selectedRoute()
            ?: prof.routes.firstOrNull()
        if (route != null) {
            onOpenMapForRoute(route.id)
        } else {
            editActive = false
            optPreview = OptPreviewState()
            navPlan.active = false
            navPlan.pickTarget = MapPickTarget.NONE
            openMapOverlay(fitToRoute = false)
        }
    }

    override fun onOpenMapForRoute(routeId: String) {
        activeProfile().selectedRouteId = routeId
        editActive = false
        optPreview = OptPreviewState()
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        openMapOverlay(fitToRoute = true)
    }

    override fun onOpenMapForShortcut(routeId: String) {
        activeProfile().selectedRouteId = routeId
        optPreview = OptPreviewState()
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        openMapOverlay(fitToRoute = true)
        enterEditorMode(EditMode.SHORTCUT)
    }

    override fun onStartInteractiveNewRoute() {
        val prof = activeProfile()
        val newRoute = BakCodec.createEmptyRoute("Yeni Marşrut ${prof.routes.size + 1}")
        prof.routes.add(0, newRoute)
        prof.selectedRouteId = newRoute.id
        if (prof.activeRouteId == null) prof.activeRouteId = newRoute.id
        navPlan.active = false
        navPlan.pickTarget = MapPickTarget.NONE
        routeWaypoints = mutableListOf()
        openMapOverlay(fitToRoute = false)
        enterEditorMode(EditMode.ROUTE)
    }

    override fun onCreateTemplateRoute() {
        val prof = activeProfile()
        val lat = mapCanvas.centerLat
        val lon = mapCanvas.centerLon
        val pts = listOf(
            RoutePoint(lat - 0.002, lon - 0.002, id = BakCodec.generateId(1), name = "Başlanğıc"),
            RoutePoint(lat + 0.002, lon + 0.002, id = BakCodec.generateId(2), name = "Son")
        )
        val newRoute = BakCodec.createEmptyRoute("Yeni Marşrut ${prof.routes.size + 1}", pts)
        prof.routes.add(0, newRoute)
        prof.selectedRouteId = newRoute.id
        openMapOverlay(fitToRoute = true)
    }

    override fun onOpenAiPlanner() {
        DialogViews.showGeminiPlannerDialog(
            this, ThemePalette.of(state.ui.theme), state.ui.geminiKey, state.ui.geminiModel,
            mapCanvas.centerLat, mapCanvas.centerLon,
            onSaveApiKey = { cleanKey ->
                state.ui.geminiKey = cleanKey
                saveWorkspaceToDisk()
            },
            onRoutesReady = { result, replaceExisting ->
                val prof = activeProfile()
                if (replaceExisting) {
                    prof.routes.clear()
                    undoStacks.clear()
                }
                for (r in result.routes) prof.routes.add(r)
                prof.selectedRouteId = result.routes.firstOrNull()?.id
                if (prof.activeRouteId == null || replaceExisting) prof.activeRouteId = prof.selectedRouteId
                showToast("AI (${result.usedModel}): ${result.routes.size} marşrut yaradıldı")
                refreshWorkspaceAndMap()
                openMapOverlay(fitToRoute = true)
            }
        )
    }

    override fun onSetActiveRoute(routeId: String) {
        val prof = activeProfile()
        val route = findRoute(routeId) ?: return
        prof.activeRouteId = routeId
        prof.selectedRouteId = routeId
        refreshWorkspaceAndMap()
        showToast("Seçildi: ${route.name} · Başlamaq üçün 'Başlat' vurun")
    }

    override fun onUndoRouteFromCard(routeId: String) {
        performStepUndo(routeId)
    }

    override fun onRenameRoute(routeId: String) {
        val route = findRoute(routeId) ?: return
        UiKit.showPromptDialog(this, ThemePalette.of(state.ui.theme), "Marşrutun Adı", "Yeni ad", route.name) { name ->
            if (name.isNotBlank()) {
                pushUndo(route)
                route.name = name
                refreshWorkspaceAndMap()
            }
        }
    }

    override fun onDuplicateRoute(routeId: String) {
        val src = findRoute(routeId) ?: return
        val copy = BakCodec.cloneRoute(src).apply {
            id = BakCodec.generateId(undoSequence.incrementAndGet())
            name = "${src.name} (Kopya)"
        }
        activeProfile().routes.add(0, copy)
        showToast("Marşrut kopyalandı")
        refreshWorkspaceAndMap()
    }

    override fun onPickRouteColor(routeId: String) {
        val route = findRoute(routeId) ?: return
        UiKit.showColorPicker(this, ThemePalette.of(state.ui.theme), "Marşrut rəngi", route.color) { c ->
            route.color = c
            refreshWorkspaceAndMap()
        }
    }

    override fun onDeleteRoute(routeId: String) {
        // Immediate delete (swipe or card menu); the toast's "Geri al" restores it.
        val route = findRoute(routeId) ?: return
        removeRoutesWithUndo(listOf(routeId), "\"${route.name}\" silindi")
    }

    /**
     * Removes [ids] from the active profile and offers a "Geri al" toast that puts the routes back
     * at their original positions, together with their edit history and selection state.
     */
    private fun removeRoutesWithUndo(ids: List<String>, message: String) {
        val prof = activeProfile()
        val removed = prof.routes.withIndex().filter { ids.contains(it.value.id) }.map { it.index to it.value }
        if (removed.isEmpty()) return
        val savedStacks = ids.associateWith { undoStacks[it] }
        val prevSelected = prof.selectedRouteId
        val prevActive = prof.activeRouteId

        prof.routes.removeAll { ids.contains(it.id) }
        ids.forEach { undoStacks.remove(it) }
        if (!prof.routes.any { it.id == prof.selectedRouteId }) prof.selectedRouteId = prof.routes.firstOrNull()?.id
        if (!prof.routes.any { it.id == prof.activeRouteId }) prof.activeRouteId = prof.routes.firstOrNull()?.id
        refreshWorkspaceAndMap()

        runOnUiThread {
            toastOverlay.show(message, ThemePalette.of(state.ui.theme), actionLabel = "Geri al") {
                if (activeProfile() !== prof) return@show
                // Ascending original indices, so each insert lands where it was.
                for ((i, r) in removed) {
                    if (prof.routes.none { it.id == r.id }) prof.routes.add(i.coerceAtMost(prof.routes.size), r)
                }
                savedStacks.forEach { (id, stack) -> if (stack != null) undoStacks[id] = stack }
                prof.selectedRouteId = prevSelected
                prof.activeRouteId = prevActive
                refreshWorkspaceAndMap()
                showToast(if (removed.size == 1) "Marşrut bərpa olundu" else "${removed.size} marşrut bərpa olundu")
            }
        }
    }

    override fun onDeleteAllRoutes() {
        val prof = activeProfile()
        UiKit.showConfirmDialog(
            this, ThemePalette.of(state.ui.theme),
            "Bütün marşrutları sil?",
            "${prof.name} profilindəki ${prof.routes.size} marşrutun hamısı silinəcək.",
            "Hamısını Sil", true
        ) {
            prof.routes.clear()
            undoStacks.clear()
            prof.activeRouteId = null
            prof.selectedRouteId = null
            refreshWorkspaceAndMap()
        }
    }

    override fun onDeleteBatch(selectedIds: List<String>) {
        if (selectedIds.isEmpty()) return
        UiKit.showConfirmDialog(this, ThemePalette.of(state.ui.theme), "Seçilmişləri sil?", "${selectedIds.size} marşrut silinəcək.", "Sil", true) {
            removeRoutesWithUndo(selectedIds, "${selectedIds.size} marşrut silindi")
        }
    }

    private fun openToolsForRoute(route: RouteModel) {
        DialogViews.showRouteToolsDialog(this, ThemePalette.of(state.ui.theme), route) { act ->
            when (act) {
                RouteToolAction.REVERSE -> {
                    pushUndo(route)
                    val rev = BakCodec.reverseRoute(route)
                    route.points = rev.points
                    route.waypoints = rev.waypoints
                    BakCodec.syncRouteEndpoints(route)
                    showToast("Marşrut əksinə çevrildi (B -> A)")
                    refreshWorkspaceAndMap()
                }
                RouteToolAction.DENSIFY -> {
                    pushUndo(route)
                    route.points = BakCodec.densifyPoints(route.points, 30.0).toMutableList()
                    BakCodec.syncRouteEndpoints(route)
                    showToast("Sıxlaşdırıldı (${route.points.size} nöqtə)")
                    refreshWorkspaceAndMap()
                }
                RouteToolAction.SIMPLIFY -> {
                    pushUndo(route)
                    route.points = BakCodec.simplifyPoints(route.points, 20.0).toMutableList()
                    BakCodec.syncRouteEndpoints(route)
                    showToast("Sadələşdirildi (${route.points.size} nöqtə)")
                    refreshWorkspaceAndMap()
                }
                RouteToolAction.JITTER -> {
                    pushUndo(route)
                    route.points = BakCodec.applyGpsJitter(route.points, 2.5).toMutableList()
                    showToast("GPS titrəyişi tətbiq edildi")
                    refreshWorkspaceAndMap()
                }
                RouteToolAction.NORMALIZE_WAYPOINTS -> {
                    pushUndo(route)
                    route.waypoints = BakCodec.deriveWaypointsFromRoute(route, 12).toMutableList()
                    showToast("Dayancaq nöqtələri yeniləndi (${route.waypoints?.size ?: 0})")
                    refreshWorkspaceAndMap()
                }
                RouteToolAction.RENAME -> onRenameRoute(route.id)
                RouteToolAction.OPEN_GOOGLE_MAPS -> openExternalNavigation(route, waze = false)
                RouteToolAction.OPEN_WAZE -> openExternalNavigation(route, waze = true)
            }
        }
    }

    private fun openExternalNavigation(route: RouteModel, waze: Boolean) {
        val last = route.points.lastOrNull() ?: return
        val first = route.points.firstOrNull() ?: last
        val uri = if (waze) {
            Uri.parse("https://waze.com/ul?ll=${last.latitude},${last.longitude}&navigate=yes")
        } else {
            Uri.parse("https://www.google.com/maps/dir/?api=1&origin=${first.latitude},${first.longitude}&destination=${last.latitude},${last.longitude}")
        }
        try {
            startActivity(Intent(Intent.ACTION_VIEW, uri))
        } catch (_: Exception) {
            showToast("Müvafiq tətbiq açılmadı", isError = true)
        }
    }

    // ---------------------------------------------------------------------
    // File & Settings Callbacks + SAF File I/O
    // ---------------------------------------------------------------------

    override fun onOpenBakFile() {
        val i = Intent(Intent.ACTION_OPEN_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "*/*"
        }
        startActivityForResult(i, REQ_OPEN_FILE)
    }

    override fun onOverwriteBakFile() {
        val prof = activeProfile()
        if (prof.lastBakUri.isBlank()) {
            onSaveAsBakFile()
            return
        }
        pendingExportText = BakCodec.buildBakText(prof)
        try {
            val uri = Uri.parse(prof.lastBakUri)
            writeBytesToUri(uri, pendingExportText.toByteArray(StandardCharsets.UTF_8))
            showToast("${prof.lastBakName} yeniləndi!")
        } catch (e: Exception) {
            onSaveAsBakFile()
        }
    }

    override fun onSaveAsBakFile() {
        val prof = activeProfile()
        pendingExportText = BakCodec.buildBakText(prof)
        val suggested = prof.lastBakName.ifBlank { BakCodec.suggestedBakFilename(prof.name) }
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_TITLE, suggested)
        }
        startActivityForResult(i, REQ_SAVE_FILE)
    }

    override fun onSelectRouteEngine(engine: String) {
        state.ui.routeEngine = engine
        refreshWorkspaceAndMap()
    }

    override fun onGoogleRoutesKeyChanged(key: String) {
        state.ui.googleRoutesKey = BakCodec.sanitizeApiKey(key)
        showToast("Google Routes açarı yadda saxlanıldı")
        refreshWorkspaceAndMap()
    }

    override fun onGeminiKeyChanged(key: String) {
        state.ui.geminiKey = BakCodec.sanitizeApiKey(key)
        showToast("Gemini açarı yadda saxlanıldı")
        refreshWorkspaceAndMap()
    }

    override fun onVerifyGeminiKey(key: String, callback: (GeminiVerifyResult) -> Unit) {
        val clean = BakCodec.sanitizeApiKey(key)
        thread {
            val res = GeminiClient.verifyGeminiKey(clean)
            runOnUiThread { callback(res) }
        }
    }

    override fun onSelectGeminiModel(model: String) {
        state.ui.geminiModel = model
        refreshWorkspaceAndMap()
    }

    /** Applies followSystem/dynamicColor prefs to the resolved theme and palette accents. */
    private fun applyThemePrefs() {
        if (state.ui.followSystem) {
            val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
                android.content.res.Configuration.UI_MODE_NIGHT_YES
            state.ui.theme = if (night) "dark" else "light"
        }
        if (state.ui.dynamicColor && android.os.Build.VERSION.SDK_INT >= 31) {
            ThemePalette.dynamicAccentLight = getColor(android.R.color.system_accent1_600)
            ThemePalette.dynamicAccentDark = getColor(android.R.color.system_accent1_300)
        } else {
            ThemePalette.dynamicAccentLight = 0
            ThemePalette.dynamicAccentDark = 0
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::rootFrame.isInitialized) return
        val before = state.ui.theme
        applyThemePrefs()
        // Night mode flipped while following the system, or wallpaper colors changed.
        if (state.ui.theme != before) onToggleTheme(state.ui.theme) else refreshWorkspaceAndMap()
    }

    override fun onSetFollowSystemTheme(enabled: Boolean) {
        state.ui.followSystem = enabled
        val before = state.ui.theme
        applyThemePrefs()
        if (state.ui.theme != before) onToggleTheme(state.ui.theme) else refreshWorkspaceAndMap()
    }

    override fun onDismissTip(id: String) {
        state.ui.tipsSeen.add(id)
        refreshWorkspaceAndMap()
    }

    // Text size lives in SharedPreferences because it must be known in attachBaseContext,
    // before the workspace state is loaded.
    override fun currentTextScale(): Float = getSharedPreferences(UI_PREFS, MODE_PRIVATE).getFloat(KEY_TEXT_SCALE, 1f)

    override fun onSetTextScale(scale: Float) {
        getSharedPreferences(UI_PREFS, MODE_PRIVATE).edit().putFloat(KEY_TEXT_SCALE, scale).apply()
        saveWorkspaceToDisk()
        recreate()
    }

    override fun attachBaseContext(newBase: Context) {
        val scale = newBase.getSharedPreferences(UI_PREFS, MODE_PRIVATE).getFloat(KEY_TEXT_SCALE, 1f)
        if (kotlin.math.abs(scale - 1f) < 0.01f) {
            super.attachBaseContext(newBase)
            return
        }
        super.attachBaseContext(newBase)
        // Override only fontScale (other fields stay undefined), so it survives the
        // uiMode/orientation changes this activity handles itself.
        applyOverrideConfiguration(android.content.res.Configuration().apply {
            fontScale = newBase.resources.configuration.fontScale * scale
        })
    }

    override fun onSetRouteSort(mode: String) {
        state.ui.routeSort = mode
        refreshWorkspaceAndMap()
    }

    override fun onSetDynamicColor(enabled: Boolean) {
        state.ui.dynamicColor = enabled
        applyThemePrefs()
        applySystemBars()
        syncMapLayer()
        refreshWorkspaceAndMap()
    }

    override fun onToggleTheme(themeName: String) {
        state.ui.theme = themeName
        // Auto-sync street <-> dark map layer so Dark UI immediately darkens map tiles!
        if (themeName == "dark" && state.ui.layer == "street") {
            state.ui.layer = "dark"
        } else if (themeName == "light" && state.ui.layer == "dark") {
            state.ui.layer = "street"
        }
        applySystemBars()
        syncMapLayer()
        refreshWorkspaceAndMap()
    }

    override fun onSelectMapProvider(provider: String) {
        state.ui.provider = provider
        if (state.ui.layer == "dark" && provider == "google") state.ui.layer = "street"
        syncMapLayer()
        refreshWorkspaceAndMap()
    }

    override fun onSelectMapLayer(layerMode: String) {
        state.ui.layer = layerMode
        syncMapLayer()
        refreshWorkspaceAndMap()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQ_BATTERY_OPT) {
            refreshSimStatusSnapshot()
            if (!mapOpen) workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            if (isBatteryOptimizationIgnored()) {
                showToast("Batareya optimizasiyası söndürüldü — arxa fon qorunur")
            }
            return
        }
        if (requestCode == REQ_PICK_RINGTONE) {
            if (resultCode != RESULT_OK || data == null) return
            val pickedUri: Uri? = if (Build.VERSION.SDK_INT >= 33) {
                data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI, Uri::class.java)
            } else {
                @Suppress("DEPRECATION")
                data.getParcelableExtra(RingtoneManager.EXTRA_RINGTONE_PICKED_URI)
            }
            val uriStr: String
            val title: String
            when {
                pickedUri == null -> {
                    uriStr = "silent"
                    title = "Səssiz (Yalnız bildiriş)"
                }
                pickedUri == Settings.System.DEFAULT_NOTIFICATION_URI -> {
                    uriStr = ""
                    title = "Standart sistem səsi"
                }
                else -> {
                    runCatching {
                        contentResolver.takePersistableUriPermission(
                            pickedUri,
                            Intent.FLAG_GRANT_READ_URI_PERMISSION
                        )
                    }
                    uriStr = pickedUri.toString()
                    val resolved = runCatching {
                        RingtoneManager.getRingtone(this, pickedUri)?.getTitle(this)
                    }.getOrNull()?.trim().orEmpty()
                    val disp = runCatching { queryDisplayName(pickedUri) }.getOrNull().orEmpty()
                    title = resolved.ifBlank { disp.ifBlank { "Sistem Səsi" } }
                }
            }
            prefsStore.setRouteCompleteSoundUri(uriStr)
            prefsStore.setRouteCompleteSoundTitle(title)
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            pendingSoundPickCallback?.invoke(uriStr, title)
            showToast("Bildiriş səsi seçildi: $title")
            return
        }
        val uri = data?.data ?: return
        if (resultCode != RESULT_OK) return

        try {
            if (requestCode == REQ_OPEN_FILE) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: Exception) {
                }
                val text = readTextFromUri(uri)
                val name = queryDisplayName(uri)
                val bundle = when {
                    name.endsWith(".gpx", true) || text.trimStart().startsWith("<") ->
                        ImportedBundle("routes", name, uri.toString(), BakCodec.parseGpxText(text, name))
                    name.endsWith(".geojson", true) || text.contains("\"FeatureCollection\"") ->
                        ImportedBundle("routes", name, uri.toString(), BakCodec.parseGeoJsonText(text, name))
                    else -> BakCodec.parseBakText(text, name, uri.toString())
                }
                if (bundle.routes.isEmpty()) {
                    showToast("Faylda etibarlı marşrut tapılmadı", isError = true)
                    return
                }
                DialogViews.showImportChoiceDialog(this, ThemePalette.of(state.ui.theme), bundle, activeProfile().name) { mode ->
                    applyImportedBundle(bundle, mode)
                }
            } else if (requestCode == REQ_SAVE_FILE) {
                try {
                    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                } catch (_: Exception) {
                }
                writeBytesToUri(uri, pendingExportText.toByteArray(StandardCharsets.UTF_8))
                val savedName = queryDisplayName(uri)
                if (requestCode == REQ_SAVE_FILE) {
                    activeProfile().lastBakUri = uri.toString()
                    if (savedName.isNotBlank()) activeProfile().lastBakName = savedName
                }
                showToast("$savedName saxlanıldı!")
                refreshWorkspaceAndMap()
            }
        } catch (e: Exception) {
            showToast("Fayl xətası: ${e.message}", isError = true)
        }
    }

    private fun applyImportedBundle(bundle: ImportedBundle, mode: ImportMode) {
        when (mode) {
            ImportMode.NEW_PROFILE -> {
                val baseTitle = bundle.fileName.substringBeforeLast('.').ifBlank { "İdxal Profili" }
                val np = ProfileWorkspace(
                    id = BakCodec.generateId(),
                    name = baseTitle,
                    header = bundle.header,
                    settings = bundle.settings,
                    extraData = bundle.extraData,
                    extraRouteKeys = bundle.extraRouteKeys,
                    routes = bundle.routes,
                    activeRouteId = bundle.activeRouteId ?: bundle.routes.firstOrNull()?.id,
                    selectedRouteId = bundle.routes.firstOrNull()?.id,
                    lastBakName = bundle.fileName,
                    lastBakUri = if (bundle.kind == "bak") bundle.uriStr else ""
                )
                state.profiles.add(np)
                state.activeProfileId = np.id
            }
            ImportMode.APPEND_CURRENT -> {
                val prof = activeProfile()
                for (r in bundle.routes) prof.routes.add(r)
                prof.selectedRouteId = bundle.routes.firstOrNull()?.id
                if (prof.activeRouteId == null) prof.activeRouteId = prof.selectedRouteId
            }
            ImportMode.REPLACE_CURRENT -> {
                val prof = activeProfile()
                prof.routes = bundle.routes
                if (bundle.kind == "bak") {
                    prof.header = bundle.header
                    prof.settings = bundle.settings
                    prof.extraData = bundle.extraData
                    prof.extraRouteKeys = bundle.extraRouteKeys
                    prof.lastBakName = bundle.fileName
                    prof.lastBakUri = bundle.uriStr
                }
                prof.activeRouteId = bundle.activeRouteId ?: bundle.routes.firstOrNull()?.id
                prof.selectedRouteId = prof.activeRouteId
                undoStacks.clear()
            }
        }
        if (bundle.kind == "bak") {
            val prof = activeProfile()
            simState.stepEnabled = prof.settings.isMockStep
            simState.stepStrideHz = prof.settings.mockStrideFrequency.toFloat().coerceIn(0.5f, 8.0f)
            prefsStore.saveState(simState)
        }
        showToast("${bundle.routes.size} marşrut əlavə edildi")
        refreshWorkspaceAndMap()
        if (mapOpen) fitCameraToSelectedRoute(animate = true)
    }

    private fun readTextFromUri(uri: Uri): String {
        contentResolver.openInputStream(uri)?.use { stream ->
            val buf = ByteArrayOutputStream()
            val arr = ByteArray(16384)
            var n: Int
            while (stream.read(arr).also { n = it } != -1) buf.write(arr, 0, n)
            return buf.toString(StandardCharsets.UTF_8.name())
        }
        return ""
    }

    private fun writeBytesToUri(uri: Uri, bytes: ByteArray) {
        contentResolver.openOutputStream(uri, "wt")?.use { out ->
            out.write(bytes)
            out.flush()
        } ?: throw IllegalStateException("Fayla yazmaq mümkün olmadı")
    }

    private fun queryDisplayName(uri: Uri): String {
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
            if (c.moveToFirst()) return c.getString(0) ?: ""
        }
        return uri.lastPathSegment?.substringAfterLast('/') ?: "data.bak"
    }

    // ---------------------------------------------------------------------
    // LocationManager (GPS My Location)
    // ---------------------------------------------------------------------

    private fun requestCurrentLocationAndCenter() {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_LOCATION)
            return
        }
        fetchLastOrFreshLocation()
    }

    @Deprecated("Deprecated in Java")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQ_LOCATION && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            fetchLastOrFreshLocation()
        } else if (requestCode == REQ_ENGINE_LOCATION) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                val pending = pendingEngineAction
                pendingEngineAction = null
                pending?.invoke()
            } else {
                pendingEngineAction = null
                showToast("Konum xidməti üçün Məkan icazəsi vacibdir", isError = true)
            }
        } else if (requestCode == REQ_POST_NOTIF) {
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                showToast("Bildiriş icazəsi aktivləşdirildi")
            } else {
                openAppNotificationSettings()
            }
        } else if (requestCode == REQ_BG_LOCATION) {
            refreshSimStatusSnapshot()
            if (!mapOpen) workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            if (grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
                showToast("Arxa fon məkan icazəsi aktivləşdirildi")
            } else {
                openAppBatterySettings()
            }
        }
    }

    private fun isBatteryOptimizationIgnored(): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val pm = getSystemService(POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(packageName) }.getOrDefault(false)
    }

    private fun isBgLocationGranted(): Boolean {
        if (Build.VERSION.SDK_INT < 29) return true
        return checkSelfPermission(Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED
    }

    private fun isNotifPermissionGranted(): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestBatteryOptimizationExempt() {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName"))
            @Suppress("DEPRECATION")
            startActivityForResult(i, REQ_BATTERY_OPT)
        } catch (_: Exception) {
            openAppBatterySettings()
        }
    }

    private fun openAppBatterySettings() {
        try {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        } catch (_: Exception) {
            runCatching { startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    private fun requestBackgroundLocationPermission() {
        if (Build.VERSION.SDK_INT < 29) return
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), REQ_ENGINE_LOCATION)
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
            } catch (_: Exception) {
                openAppBatterySettings()
            }
        } else {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), REQ_BG_LOCATION)
        }
    }

    @Suppress("MissingPermission")
    private fun fetchLastOrFreshLocation(center: Boolean = true) {
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return
        val last = listOfNotNull(
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
            lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        ).maxByOrNull { it.time }

        if (last != null) {
            myLocation = last
            if (center) mapCanvas.animateTo(last.latitude, last.longitude, maxOf(mapCanvas.zoom, 15.8))
            syncMapOverlays()
        }

        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider != null) {
            try {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        myLocation = location
                        if (center) mapCanvas.animateTo(location.latitude, location.longitude, maxOf(mapCanvas.zoom, 15.8))
                        syncMapOverlays()
                    }
                    @Deprecated("Deprecated")
                    override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) {}
                }, Looper.getMainLooper())
            } catch (_: Exception) {
            }
        }
    }

    // ---------------------------------------------------------------------
    // Root & LSPosed Simulation Engine Controls + Settings Callbacks
    // ---------------------------------------------------------------------

    private fun runWithLocationPermission(action: () -> Unit) {
        val fine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!fine && !coarse) {
            val mode = prefsStore.getRunMode()
            if (mode == "root" || RootHelper.sRootUidGranted) {
                thread {
                    RootHelper.requestRootAndGrantPermissions(this)
                    runOnUiThread {
                        refreshSimStatusSnapshot()
                        val nowFine = checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        val nowCoarse = checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
                        if (nowFine || nowCoarse) {
                            action()
                        } else {
                            requestStandardLocationThen(action)
                        }
                    }
                }
                return
            }
            requestStandardLocationThen(action)
            return
        }
        if (Build.VERSION.SDK_INT >= 33 && !notifPermissionAsked) {
            notifPermissionAsked = true
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIF)
            }
        }
        if (!isBatteryOptimizationIgnored() && !prefsStore.isBgPermissionPrompted()) {
            prefsStore.setBgPermissionPrompted(true)
            requestBatteryOptimizationExempt()
        }
        action()
    }

    private fun requestStandardLocationThen(action: () -> Unit) {
        pendingEngineAction = action
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= 33 && !notifPermissionAsked) {
            notifPermissionAsked = true
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                perms.add(Manifest.permission.POST_NOTIFICATIONS)
            }
        }
        requestPermissions(perms.toTypedArray(), REQ_ENGINE_LOCATION)
    }

    private fun copySimConfigToServiceLive() {
        val live = SimForegroundService.sLiveState
        live.alt = simState.alt
        live.accuracy = simState.accuracy
        live.jitterEnabled = simState.jitterEnabled
        live.jitterRadiusMeters = simState.jitterRadiusMeters
        live.globalMode = simState.globalMode
        live.targetPackages.clear()
        live.targetPackages.addAll(simState.targetPackages)
        live.wifiEnabled = simState.wifiEnabled
        live.wifiSsid = simState.wifiSsid
        live.wifiBssid = simState.wifiBssid
        live.wifiRssi = simState.wifiRssi
        live.wifiFreq = simState.wifiFreq
        live.cellEnabled = simState.cellEnabled
        live.cellMcc = simState.cellMcc
        live.cellMnc = simState.cellMnc
        live.cellLac = simState.cellLac
        live.cellCi = simState.cellCi
        live.cellPci = simState.cellPci
        live.cellDbm = simState.cellDbm
        live.mockSimEnabled = simState.mockSimEnabled
        live.stepEnabled = simState.stepEnabled
        live.stepStrideHz = simState.stepStrideHz
        live.stepTotal = simState.stepTotal
    }

    private fun syncSettingsToEngine(pushIfActive: Boolean = false, syncStepFromProfile: Boolean = false) {
        if (!::prefsStore.isInitialized || !::simState.isInitialized) return
        val prof = activeProfile()
        prefsStore.setWorkingSpeedKmh(prof.settings.workingSpeed.toFloat())
        prefsStore.setFloatingSpeed(prof.settings.mockFloatingSpeed)
        prefsStore.setRepeatCount(prof.settings.mockRepeatCount)
        prefsStore.setRepeatIntervalSec(prof.settings.mockRepeatInterval)
        prefsStore.setSpeedProfile(prof.settings.speedProfile)
        prefsStore.setCornerSlowdown(prof.settings.cornerSlowdown)
        prefsStore.setCornerSlowdownPct(prof.settings.cornerSlowdownPct)
        prefsStore.setStraightBoost(prof.settings.straightBoost)
        prefsStore.setStraightBoostPct(prof.settings.straightBoostPct)
        prefsStore.setNaturalWavePct(prof.settings.naturalWavePct)
        prefsStore.setLaunchRamp(prof.settings.launchRamp)
        prefsStore.setThemeDark(state.ui.theme == "dark")
        if (syncStepFromProfile) {
            simState.stepEnabled = prof.settings.isMockStep
            simState.stepStrideHz = prof.settings.mockStrideFrequency.toFloat().coerceIn(0.5f, 8.0f)
        }
        prefsStore.saveState(simState)
        copySimConfigToServiceLive()
        if (pushIfActive && SimForegroundService.sLiveState.active) {
            sendSimServiceAction(SimForegroundService.ACTION_PUSH_STATE)
        }
    }

    private fun sendSimServiceAction(action: String, extras: (Intent.() -> Unit)? = null) {
        val intent = Intent(this, SimForegroundService::class.java).apply {
            this.action = action
            extras?.invoke(this)
        }
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
    }

    private fun refreshHookCheckAsync() {
        thread {
            val mode = SystemBridge.getHookBackendMode()
            runOnUiThread {
                hookModeCached = mode
                hookActiveCached = mode != SystemBridge.HOOK_MODE_NONE
                refreshSimStatusSnapshot()
                if (!mapOpen) {
                    workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
                }
            }
        }
    }

    private fun refreshSimStatusSnapshot(
        activeOverride: Boolean? = null,
        latOverride: Double? = null,
        lonOverride: Double? = null,
        speedOverride: Float? = null,
        routePlaying: Boolean = SimForegroundService.sRoutePlaying,
        routePaused: Boolean = SimForegroundService.sRoutePaused,
        activeRouteId: String = SimForegroundService.sActiveRouteId,
        activeRouteName: String = SimForegroundService.sActiveRouteName,
        routeDoneM: Double = simStatus.routeDoneM,
        routeTotalM: Double = simStatus.routeTotalM,
        joystick: Boolean = SimForegroundService.sJoystickVisible,
        mockDenied: Boolean = SimForegroundService.sMockSecurityDenied,
        injectError: String = SimForegroundService.sLastInjectError,
        selinuxPermissive: Boolean = RootHelper.sSelinuxPermissive,
        selinuxLabel: String = RootHelper.sSelinuxModeLabel
    ) {
        val live = SimForegroundService.sLiveState
        val isActive = activeOverride ?: live.active
        val curLat = latOverride ?: if (isActive) live.lat else simState.lat
        val curLon = lonOverride ?: if (isActive) live.lon else simState.lon
        simStatus = SimUiStatus(
            active = isActive,
            routePlaying = routePlaying,
            routePaused = routePaused,
            activeRouteId = activeRouteId,
            activeRouteName = activeRouteName,
            lat = curLat,
            lon = curLon,
            speedMs = speedOverride ?: live.speed,
            routeDoneM = routeDoneM,
            routeTotalM = routeTotalM,
            joystickVisible = joystick,
            hookActive = hookActiveCached,
            hookMode = hookModeCached,
            selinuxPermissive = selinuxPermissive,
            selinuxLabel = selinuxLabel,
            selfXposed = isModuleLoadedByXposed(),
            rootUidGranted = RootHelper.sRootUidGranted,
            mockDenied = mockDenied,
            injectError = injectError,
            runMode = prefsStore.getRunMode(),
            globalMode = simState.globalMode,
            targetCount = simState.targetPackages.size,
            jitterEnabled = simState.jitterEnabled,
            jitterRadiusM = simState.jitterRadiusMeters,
            wifiEnabled = simState.wifiEnabled,
            wifiSsid = simState.wifiSsid,
            cellEnabled = simState.cellEnabled,
            cellMcc = simState.cellMcc,
            cellMnc = simState.cellMnc,
            mockSimEnabled = simState.mockSimEnabled,
            stepEnabled = simState.stepEnabled,
            stepTotal = live.stepTotal.coerceAtLeast(simState.stepTotal),
            stepStrideHz = simState.stepStrideHz,
            updateIntervalMs = prefsStore.getUpdateIntervalMs(),
            externalApiEnabled = prefsStore.isExternalApiEnabled(),
            routeCompleteAlert = prefsStore.isRouteCompleteAlertEnabled(),
            routeCompleteSoundUri = prefsStore.getRouteCompleteSoundUri(),
            routeCompleteSoundTitle = prefsStore.getRouteCompleteSoundTitle(),
            routeCompleteVolumePct = prefsStore.getRouteCompleteVolumePct(),
            routeCompleteVibrate = prefsStore.isRouteCompleteVibrateEnabled(),
            hasFixedA = prefsStore.hasNavPointA() || isActive,
            fixedALat = when {
                prefsStore.hasNavPointA() -> prefsStore.getNavPointALat()
                isActive -> curLat
                else -> simState.lat
            },
            fixedALon = when {
                prefsStore.hasNavPointA() -> prefsStore.getNavPointALon()
                isActive -> curLon
                else -> simState.lon
            },
            fixedALabel = when {
                prefsStore.hasNavPointA() -> prefsStore.getNavPointALabel()
                isActive && !routePlaying && activeRouteName.isNotBlank() -> activeRouteName
                else -> "Sabit A"
            },
            savedLocations = savedLocationsCached,
            batteryOptIgnored = isBatteryOptimizationIgnored(),
            bgLocationGranted = isBgLocationGranted(),
            notifGranted = isNotifPermissionGranted(),
            overlayGranted = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(this)
        )
    }

    private fun startRouteSimulation(route: RouteModel) {
        if (route.points.isEmpty()) {
            showToast("Marşrutda nöqtə yoxdur", isError = true)
            return
        }
        if (route.points.size == 1) {
            val pt = route.points[0]
            startPointSimulation(pt.latitude, pt.longitude, pt.name.ifBlank { route.name }, alsoJoystick = false)
            return
        }
        runWithLocationPermission {
            val geoPts = route.points.map { pt ->
                SimState.GeoPoint(pt.latitude, pt.longitude, pt.altitude, pt.stickTime, pt.name, "")
            }
            SimForegroundService.setActiveRoutePoints(route.id, route.name, geoPts)
            val first = geoPts.first()
            simState.lat = first.lat
            simState.lon = first.lon
            simState.active = true
            syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
            SimForegroundService.sLiveState.lat = first.lat
            SimForegroundService.sLiveState.lon = first.lon
            SimForegroundService.sLiveState.active = true
            teleportPin = null
            sendSimServiceAction(SimForegroundService.ACTION_START_ROUTE)
            refreshSimStatusSnapshot(
                activeOverride = true,
                latOverride = first.lat,
                lonOverride = first.lon,
                routePlaying = true,
                routePaused = false,
                activeRouteId = route.id,
                activeRouteName = route.name
            )
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            if (mapOpen) {
                renderBottomDock()
                syncMapOverlays()
            }
            showToast("Canlı simulyasiya başlandı: ${route.name}")
        }
    }

    private fun startPointSimulation(
        lat: Double,
        lon: Double,
        label: String,
        alsoJoystick: Boolean = false,
        promoteFavorite: Boolean = true
    ) {
        runWithLocationPermission {
            teleportPin = Triple(lat, lon, label)
            simState.lat = lat
            simState.lon = lon
            simState.active = true
            syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
            if (promoteFavorite) {
                prefsStore.addOrPromoteFavorite(SimState.GeoPoint(lat, lon, simState.alt, 0, label.ifBlank { "Teleport" }, ""))
                reloadSavedLocationsCache()
            }
            sendSimServiceAction(SimForegroundService.ACTION_START_POINT) {
                putExtra("lat", lat)
                putExtra("lon", lon)
                putExtra("alt", simState.alt)
                putExtra("label", label)
            }
            if (alsoJoystick && !SimForegroundService.sJoystickVisible) {
                executeToggleJoystickNow()
            }
            refreshSimStatusSnapshot(activeOverride = true, latOverride = lat, lonOverride = lon, routePlaying = false, activeRouteId = "")
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            if (mapOpen) {
                renderBottomDock()
                syncMapOverlays()
            }
            showToast("Konum dəyişdirildi: %.5f, %.5f".format(Locale.US, lat, lon))
        }
    }

    private fun openTeleportDialog(lat: Double, lon: Double, labelHint: String) {
        SimEngineDialogs.showPointTeleportSheet(
            this,
            ThemePalette.of(state.ui.theme),
            lat, lon, labelHint,
            onTeleportStart = { nLat, nLon, nLbl ->
                startPointSimulation(nLat, nLon, nLbl, alsoJoystick = false)
            },
            onTeleportWithJoystick = { nLat, nLon, nLbl ->
                startPointSimulation(nLat, nLon, nLbl, alsoJoystick = true)
            },
            onSetAsFixedA = { nLat, nLon, nLbl ->
                enterNavPlannerModeWithA(nLat, nLon, nLbl)
            },
            onGoToAsB = { nLat, nLon, nLbl ->
                enterNavPlannerModeWithB(nLat, nLon, nLbl)
            },
            onClearPin = if (teleportPin != null || searchPin != null) {
                {
                    teleportPin = null
                    searchPin = null
                    syncMapOverlays()
                    showToast("Pin xəritədən silindi")
                }
            } else null
        )
    }

    private fun executeToggleJoystickNow() {
        if (Build.VERSION.SDK_INT >= 23 && !Settings.canDrawOverlays(this)) {
            val mode = prefsStore.getRunMode()
            if (mode == "root" || mode == "auto" || RootHelper.sRootUidGranted) {
                thread {
                    val granted = RootHelper.requestRootAndGrantPermissions(this)
                    runOnUiThread {
                        refreshSimStatusSnapshot()
                        if (!mapOpen) workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
                        if (granted && Settings.canDrawOverlays(this)) {
                            runWithLocationPermission {
                                syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
                                sendSimServiceAction(SimForegroundService.ACTION_TOGGLE_JOYSTICK)
                            }
                        } else {
                            showOverlayPermissionPrompt()
                        }
                    }
                }
                return
            }
            showOverlayPermissionPrompt()
            return
        }
        runWithLocationPermission {
            syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
            sendSimServiceAction(SimForegroundService.ACTION_TOGGLE_JOYSTICK)
        }
    }

    private fun showOverlayPermissionPrompt() {
        UiKit.showConfirmDialog(
            this,
            ThemePalette.of(state.ui.theme),
            "Üst Pəncərə İcazəsi",
            "Üzən Joystick-in digər tətbiqlərin (Bolt, Waze, Maps) üstündə görünməsi üçün 'Digər tətbiqlərin üstündə göstər' icazəsini verin.",
            "Ayarları Aç",
            danger = false
        ) {
            pendingOverlayJoystick = true
            val i = Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName"))
            startActivityForResult(i, REQ_OVERLAY_JOYSTICK)
        }
    }

    override fun onStartRouteSimulation(routeId: String) {
        val route = findRoute(routeId) ?: return
        startRouteSimulation(route)
    }

    override fun onStartDefaultSimulation() {
        val prof = activeProfile()
        val route = prof.routes.firstOrNull { it.id == prof.activeRouteId }
            ?: selectedRoute()
            ?: prof.routes.firstOrNull()
        if (route != null && route.points.size >= 2) {
            startRouteSimulation(route)
        } else {
            val pt = route?.points?.firstOrNull()
            val lat = pt?.latitude ?: simState.lat
            val lon = pt?.longitude ?: simState.lon
            val lbl = route?.name ?: "Sabit Nöqtə"
            startPointSimulation(lat, lon, lbl, alsoJoystick = false)
        }
    }

    override fun onPauseResumeSimulation() {
        sendSimServiceAction(SimForegroundService.ACTION_PAUSE_RESUME)
    }

    override fun onQuickTeleport() {
        val route = selectedRoute()
        val pt = teleportPin
            ?: searchPin?.let { Triple(it.latitude, it.longitude, it.shortName) }
            ?: route?.points?.firstOrNull()?.let { Triple(it.latitude, it.longitude, route.name) }
            ?: Triple(simStatus.lat, simStatus.lon, "Cari Konum")
        openTeleportDialog(pt.first, pt.second, pt.third)
    }

    override fun onToggleRepeatLoop() {
        val prof = activeProfile()
        val nextCount = if (prof.settings.mockRepeatCount == 1) -1 else 1
        prof.settings.mockRepeatCount = nextCount
        prefsStore.setRepeatCount(nextCount)
        saveWorkspaceToDisk()
        refreshSimStatusSnapshot()
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        showToast(
            if (nextCount == 1) "Təkrar söndürüldü (B nöqtəsində sabit qalacaq)"
            else "Təkrar aktiv edildi (Sonsuz dövr)"
        )
    }

    override fun onOpenCompleteAlertConfig() {
        SimForegroundService.ensureNotificationChannels(this)
        SimEngineDialogs.showCompleteSoundSheet(
            ctx = this,
            palette = ThemePalette.of(state.ui.theme),
            prefs = prefsStore,
            onPickSystemSound = { onPicked ->
                pendingSoundPickCallback = onPicked
                try {
                    val existing: Uri? = when (val cur = prefsStore.getRouteCompleteSoundUri()) {
                        "silent" -> null
                        "" -> Settings.System.DEFAULT_NOTIFICATION_URI
                        else -> runCatching { Uri.parse(cur) }.getOrNull()
                    }
                    val pickIntent = Intent(RingtoneManager.ACTION_RINGTONE_PICKER).apply {
                        putExtra(RingtoneManager.EXTRA_RINGTONE_TYPE, RingtoneManager.TYPE_ALL)
                        putExtra(RingtoneManager.EXTRA_RINGTONE_TITLE, "Tamamlanma Bildirişi Səsi Seç")
                        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_DEFAULT, true)
                        putExtra(RingtoneManager.EXTRA_RINGTONE_DEFAULT_URI, Settings.System.DEFAULT_NOTIFICATION_URI)
                        putExtra(RingtoneManager.EXTRA_RINGTONE_SHOW_SILENT, true)
                        putExtra(RingtoneManager.EXTRA_RINGTONE_EXISTING_URI, existing)
                    }
                    @Suppress("DEPRECATION")
                    startActivityForResult(pickIntent, REQ_PICK_RINGTONE)
                } catch (e: Exception) {
                    showToast("Sistem səs seçicisi açılmadı: ${e.message}", isError = true)
                }
            },
            onTestSound = { uriStr, volPct, vibrateEnabled ->
                SimForegroundService.playCompletionAudioPreview(this, uriStr, volPct, vibrateEnabled)
                val am = getSystemService(Context.AUDIO_SERVICE) as? AudioManager
                when {
                    am != null && am.ringerMode != AudioManager.RINGER_MODE_NORMAL ->
                        showToast("Telefon hazırda Səssiz/Vibrasiya rejimindədir — səs yalnız Normal rejimdə çalar")
                    uriStr == "silent" ->
                        showToast(if (vibrateEnabled) "Səs 'Səssiz' seçilib — yalnız vibrasiya test edildi" else "Bildiriş səsi 'Səssiz' rejimdədir")
                    else ->
                        showToast("Bildiriş səsi test edilir ($volPct%)")
                }
            },
            onOpenChannelSettings = {
                openCompleteChannelSettings()
            },
            onRequestNotificationPermission = {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    if (!notifPermissionAsked || shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
                        notifPermissionAsked = true
                        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIF)
                    } else {
                        openAppNotificationSettings()
                    }
                } else if (nm != null && !nm.areNotificationsEnabled()) {
                    openAppNotificationSettings()
                } else {
                    openCompleteChannelSettings()
                }
            },
            onUpdated = {
                refreshSimStatusSnapshot()
                workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            }
        )
    }

    private fun openCompleteChannelSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                SimForegroundService.ensureNotificationChannels(this)
                startActivity(Intent(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                    putExtra(Settings.EXTRA_CHANNEL_ID, SimForegroundService.CHANNEL_COMPLETE_ID)
                })
                return
            }
        } catch (_: Exception) {}
        openAppNotificationSettings()
    }

    private fun openAppNotificationSettings() {
        try {
            if (Build.VERSION.SDK_INT >= 26) {
                startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                    putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                })
                return
            }
        } catch (_: Exception) {}
        runCatching {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    override fun onOpenActiveLiveTarget() {
        val liveRid = SimForegroundService.sActiveRouteId
            .ifBlank { simStatus.activeRouteId }
        if (liveRid == "__nav_ab__") {
            onOpenNavPlanner()
            return
        }
        if (simStatus.active && !simStatus.routePlaying) {
            onPickSavedPointAOnMap(
                SimForegroundService.sLiveState.lat,
                SimForegroundService.sLiveState.lon,
                simStatus.fixedALabel
            )
            return
        }
        val effectiveRid = liveRid.ifBlank { activeProfile().activeRouteId ?: "" }
        val targetRoute = (if (effectiveRid.isNotBlank()) findRoute(effectiveRid) else null) ?: selectedRoute()
        when {
            targetRoute != null -> onOpenMapForRoute(targetRoute.id)
            SimForegroundService.sLiveState.active || simStatus.joystickVisible -> {
                editActive = false
                optPreview = OptPreviewState()
                openMapOverlay(fitToRoute = false)
                mapOverlay.post {
                    mapCanvas.animateTo(
                        SimForegroundService.sLiveState.lat,
                        SimForegroundService.sLiveState.lon,
                        maxOf(mapCanvas.zoom, 16.0)
                    )
                }
            }
            else -> showToast("Açılacaq aktiv marşrut yoxdur")
        }
    }

    override fun onStopSimulation() {
        teleportPin = null
        sendSimServiceAction(SimForegroundService.ACTION_STOP_SIM)
        simState.active = false
        prefsStore.saveState(simState)
        // Drop the injected coordinate immediately; fetch the real fix once the
        // service has pushed the inactive state to the location hook backend.
        myLocation = null
        if (mapOpen && ::mapCanvas.isInitialized) syncMapOverlays()
        if (::mapCanvas.isInitialized) {
            mapCanvas.postDelayed({
                if (!SimForegroundService.sLiveState.active) fetchLastOrFreshLocation(center = false)
            }, 500L)
        }
        refreshSimStatusSnapshot(activeOverride = false, routePlaying = false, routePaused = false, activeRouteId = "")
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        if (mapOpen) {
            renderBottomDock()
            syncMapOverlays()
        }
        showToast("Canlı konum dayandırıldı")
    }

    override fun onToggleJoystick() {
        executeToggleJoystickNow()
    }

    override fun onSelectEngineRunMode(mode: String) {
        prefsStore.setRunMode(mode)
        if (mode == "root") {
            requestRootAccessAsync(showSuccessToast = true)
            if (SimForegroundService.sLiveState.active) {
                sendSimServiceAction(SimForegroundService.ACTION_PUSH_STATE)
            }
            return
        }
        if (SimForegroundService.sLiveState.active) {
            sendSimServiceAction(SimForegroundService.ACTION_PUSH_STATE)
        }
        refreshSimStatusSnapshot()
        workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        showToast("Mühərrik rejimi yeniləndi")
    }

    private fun requestRootAccessAsync(showSuccessToast: Boolean = true) {
        thread {
            val ok = RootHelper.requestRootAndGrantPermissions(this)
            runOnUiThread {
                refreshSimStatusSnapshot()
                workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
                if (ok) {
                    if (showSuccessToast) {
                        showToast("Root icazəsi (UID 0) və Overlay icazələri aktiv edildi!")
                    }
                    if (SimForegroundService.sLiveState.active) {
                        sendSimServiceAction(SimForegroundService.ACTION_PUSH_STATE)
                    }
                } else {
                    val err = RootHelper.sLastError.ifBlank { "KernelSU / Magisk pəncərəsindən Root icazəsi rədd edildi və ya su tapılmadı" }
                    showToast("Root xətası: $err", isError = true)
                }
            }
        }
    }

    override fun onRequestRootAccess() {
        requestRootAccessAsync(showSuccessToast = true)
    }

    override fun onOpenTargetAppsPicker() {
        SimEngineDialogs.showAppPickerSheet(
            this,
            ThemePalette.of(state.ui.theme),
            simState.globalMode,
            simState.targetPackages
        ) { globalMode, selected ->
            simState.globalMode = globalMode
            simState.targetPackages.clear()
            simState.targetPackages.addAll(selected)
            syncSettingsToEngine(pushIfActive = true, syncStepFromProfile = false)
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast(if (globalMode) "Qlobal rejim aktiv edildi" else "${selected.size} hədəf tətbiq seçildi")
        }
    }

    override fun onInstantSpeedChanged(speedKmh: Double, commitToDisk: Boolean) {
        val prof = activeProfile()
        val clamped = speedKmh.coerceIn(1.0, 450.0)
        prof.settings.workingSpeed = clamped
        prefsStore.setWorkingSpeedKmh(clamped.toFloat())
        if (SimForegroundService.sLiveState.active) {
            sendSimServiceAction(SimForegroundService.ACTION_SET_SPEED) {
                putExtra("speed_kmh", clamped.toFloat())
            }
        }
        if (commitToDisk) {
            saveWorkspaceToDisk()
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
        }
    }

    override fun onOpenSpeedRepeatConfig() {
        val prof = activeProfile()
        SimEngineDialogs.showSpeedRepeatSheet(
            this,
            ThemePalette.of(state.ui.theme),
            prof.settings
        ) { updated, commitToDisk ->
            prof.settings.workingSpeed = updated.workingSpeed
            prof.settings.mockFloatingSpeed = updated.mockFloatingSpeed
            prof.settings.mockRepeatCount = updated.mockRepeatCount
            prof.settings.mockRepeatInterval = updated.mockRepeatInterval
            prof.settings.speedProfile = updated.speedProfile
            prof.settings.cornerSlowdown = updated.cornerSlowdown
            prof.settings.cornerSlowdownPct = updated.cornerSlowdownPct
            prof.settings.straightBoost = updated.straightBoost
            prof.settings.straightBoostPct = updated.straightBoostPct
            prof.settings.naturalWavePct = updated.naturalWavePct
            prof.settings.launchRamp = updated.launchRamp
            syncSettingsToEngine(pushIfActive = false, syncStepFromProfile = false)
            if (SimForegroundService.sLiveState.active) {
                sendSimServiceAction(SimForegroundService.ACTION_SET_SPEED) {
                    putExtra("speed_kmh", updated.workingSpeed.toFloat())
                }
            }
            if (commitToDisk) {
                refreshWorkspaceAndMap()
            } else {
                refreshSimStatusSnapshot()
            }
        }
    }

    override fun onOpenAntiDriftConfig() {
        SimEngineDialogs.showAntiDriftSheet(
            this,
            ThemePalette.of(state.ui.theme),
            simState,
            prefsStore.getUpdateIntervalMs()
        ) { jitterOn, radiusM, accM, altM, ivMs ->
            simState.jitterEnabled = jitterOn
            simState.jitterRadiusMeters = radiusM
            simState.accuracy = accM
            simState.alt = altM
            prefsStore.setUpdateIntervalMs(ivMs)
            syncSettingsToEngine(pushIfActive = true, syncStepFromProfile = false)
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast("Anti-drift & GPS parametrləri yeniləndi")
        }
    }

    override fun onOpenStepSpoofConfig() {
        val prof = activeProfile()
        SimEngineDialogs.showStepSpoofSheet(
            this,
            ThemePalette.of(state.ui.theme),
            prof.settings,
            simState
        ) { enabled, strideHz, reset ->
            prof.settings.isMockStep = enabled
            prof.settings.mockStrideFrequency = strideHz.toDouble()
            simState.stepEnabled = enabled
            simState.stepStrideHz = strideHz
            if (reset) {
                simState.stepTotal = 0L
                SimForegroundService.sLiveState.stepTotal = 0L
            }
            refreshWorkspaceAndMap()
            showToast(if (enabled) "Addım simulyasiyası aktiv edildi" else "Addım simulyasiyası söndürüldü")
        }
    }

    override fun onOpenWifiCellConfig() {
        SimEngineDialogs.showWifiCellSpoofSheet(
            this,
            ThemePalette.of(state.ui.theme),
            simState
        ) { wifiOn, ssid, bssid, rssi, freq, cellOn, mcc, mnc, lac, ci, pci, dbm, mockSimOn ->
            simState.wifiEnabled = wifiOn
            simState.wifiSsid = ssid
            simState.wifiBssid = bssid
            simState.wifiRssi = rssi
            simState.wifiFreq = freq
            simState.cellEnabled = cellOn
            simState.cellMcc = mcc
            simState.cellMnc = mnc
            simState.cellLac = lac
            simState.cellCi = ci
            simState.cellPci = pci
            simState.cellDbm = dbm
            simState.mockSimEnabled = mockSimOn
            prefsStore.setMockSimEnabled(mockSimOn)
            syncSettingsToEngine(pushIfActive = true, syncStepFromProfile = false)
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast("Wi-Fi, CellInfo & SIM parametrləri saxlanıldı")
        }
    }

    override fun onOpenExternalApiConfig() {
        SimEngineDialogs.showExternalApiSheet(
            this,
            ThemePalette.of(state.ui.theme),
            prefsStore.isExternalApiEnabled()
        ) { enabled ->
            prefsStore.setExternalApiEnabled(enabled)
            refreshSimStatusSnapshot()
            workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
            showToast(if (enabled) "Xarici ADB/Tasker API aktiv edildi" else "Xarici API söndürüldü")
        }
    }

    override fun onOpenBackgroundProtectionConfig() {
        refreshSimStatusSnapshot()
        SimEngineDialogs.showBackgroundProtectionSheet(
            ctx = this,
            palette = ThemePalette.of(state.ui.theme),
            status = simStatus,
            onRequestBatteryExempt = { requestBatteryOptimizationExempt() },
            onOpenAppBatterySettings = { openAppBatterySettings() },
            onRequestBgLocation = { requestBackgroundLocationPermission() },
            onRequestNotif = {
                if (Build.VERSION.SDK_INT >= 33 &&
                    checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                ) {
                    requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), REQ_POST_NOTIF)
                } else {
                    openAppNotificationSettings()
                }
            },
            onRequestOverlay = { showOverlayPermissionPrompt() },
            onGrantAllViaRoot = { requestRootAccessAsync(showSuccessToast = true) }
        )
    }

    override fun onRefreshEngineStatus() {
        thread {
            val mode = SystemBridge.getHookBackendMode()
            val hookOk = mode != SystemBridge.HOOK_MODE_NONE
            val selfXp = isModuleLoadedByXposed()
            if (prefsStore.getRunMode() == "root") {
                RootHelper.requestRootAndGrantPermissions(this)
            }
            runOnUiThread {
                hookModeCached = mode
                hookActiveCached = hookOk
                refreshSimStatusSnapshot()
                workspaceScreens.render(state, buildUndoCountsMap(), simStatus)
                val seInfo = if (RootHelper.sSelinuxModeLabel.isNotBlank()) " [SELinux: ${RootHelper.sSelinuxModeLabel}]" else ""
                val msg = when {
                    mode == SystemBridge.HOOK_MODE_NATIVE -> "Native Root ptrace (inj64) & ART hook aktivdir$seInfo"
                    hookOk && RootHelper.sRootUidGranted -> "LSPosed sistem hooku & Root (UID 0) tam aktivdir!"
                    hookOk -> "LSPosed sistem hooku & Binder IPC aktivdir!"
                    RootHelper.sRootUidGranted -> "Root (UID 0) hazırdır; Başladanda inj64 + SELinux Permissive qoşulacaq$seInfo"
                    selfXp -> "Modul LSPosed-da aktivdir, amma 'android' (Sistem Çərçivəsi) Scope-da işarələyin"
                    SimForegroundService.sLastInjectError.isNotBlank() -> SimForegroundService.sLastInjectError
                    else -> "LSPosed-da modulu aktivləşdirin və ya 'Root İcazəsi'nə toxunun"
                }
                showToast(msg, isError = !hookOk && !RootHelper.sRootUidGranted)
            }
        }
    }
}
