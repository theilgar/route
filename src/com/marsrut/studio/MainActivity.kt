package com.marsrut.studio

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.animation.DecelerateInterpolator
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.nio.charset.StandardCharsets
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
        private const val REQ_SAVE_FILE = 1002
        private const val REQ_SAVE_COPY = 1003
        private const val REQ_EXPORT_GPX = 1004
        private const val REQ_EXPORT_GEOJSON = 1005
        private const val REQ_LOCATION = 2001
        private const val STATE_FILE_NAME = "workspace.json"
        private const val CRASH_FILE_NAME = "last_crash.txt"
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
    private var topInsetPx = 0
    private var bottomInsetPx = 0
    private lateinit var mapTopContainer: LinearLayout
    private var myLocation: Location? = null
    private var searchPin: SearchResultItem? = null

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
    private var cardCollapsed = false

    // Playback state
    private val mainHandler = Handler(Looper.getMainLooper())
    private var playbackActive = false
    private var playbackPlaying = false
    private var playbackDistanceM = 0.0
    private var playbackSpeedMultiplier = 10
    private var playbackLastTickMs = 0L
    private var playbackTotalM = 0.0
    private var playbackCumDists: DoubleArray = DoubleArray(0)

    private val playbackRunnable = object : Runnable {
        override fun run() {
            if (!playbackActive || !playbackPlaying || playbackTotalM <= 1.0) return
            val now = System.currentTimeMillis()
            val dtSec = ((now - playbackLastTickMs).coerceIn(16L, 250L)) / 1000.0
            playbackLastTickMs = now

            val baseMetersPerSec = (activeProfile().settings.workingSpeed / 3.6).coerceAtLeast(6.0)
            playbackDistanceM += baseMetersPerSec * playbackSpeedMultiplier * dtSec
            if (playbackDistanceM >= playbackTotalM) {
                playbackDistanceM = playbackTotalM
                playbackPlaying = false
                renderBottomDock()
            } else {
                updatePlaybackCursorOnly()
                mainHandler.postDelayed(this, 33L)
            }
        }
    }

    private var pendingExportText: String = ""

    // ---------------------------------------------------------------------
    // Lifecycle & Crash Handler
    // ---------------------------------------------------------------------

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashRecorder()
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE)

        state = loadWorkspaceFromDisk()
        buildRootHierarchy()
        applySystemBars()
        workspaceScreens.switchTab(0, state, buildUndoCountsMap(), animate = false)
        syncMapLayer()
    }

    override fun onPause() {
        super.onPause()
        saveWorkspaceToDisk()
        pausePlayback()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            searchDropdown.visibility == View.VISIBLE -> searchDropdown.visibility = View.GONE
            editActive -> exitEditorMode()
            optPreview.active -> cancelOptimalPreview()
            playbackActive -> stopPlayback()
            mapOpen -> closeMapOverlay()
            else -> super.onBackPressed()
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

    // ---------------------------------------------------------------------
    // UI Hierarchy Construction
    // ---------------------------------------------------------------------

    private fun buildRootHierarchy() {
        rootFrame = FrameLayout(this)
        workspaceScreens = WorkspaceScreens(this, this).apply {
            onInternalTabTap = { tabIdx ->
                workspaceScreens.switchTab(tabIdx, state, buildUndoCountsMap(), animate = true)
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
        workspaceScreens.render(state, buildUndoCountsMap())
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
        hideKeyboard()
        stopPlayback()
        editActive = false
        optPreview = OptPreviewState()
        searchDropdown.visibility = View.GONE
        mapOpen = false
        updateToastPosition()
        mapOverlay.animate().alpha(0f).translationY(UiKit.dpF(this, 20f)).setDuration(180).withEndAction {
            mapOverlay.visibility = View.GONE
        }.start()
        workspaceScreens.render(state, buildUndoCountsMap())
    }

    private fun fitCameraToSelectedRoute(animate: Boolean = true) {
        val r = selectedRoute()
        val pts = when {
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
            UiKit.makeCircleIconButton(this, palette, AppIcon.SEARCH, 36f, palette.accentSoft, palette.accent, 0) {
                executePlaceSearch(etSearch.text.toString())
            },
            LinearLayout.LayoutParams(UiKit.dp(this, 36f), UiKit.dp(this, 36f)).apply { marginEnd = UiKit.dp(this@MainActivity, 4f) }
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
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        box.addView(TextView(this).apply {
            text = "Xəritə Qatları & Təchizatçı"
            setTextColor(palette.text)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 10f))
        })

        lateinit var dlg: android.app.Dialog
        val choices = listOf(
            Triple("google", "street", "Google Maps Küçə"),
            Triple("google", "sat", "Google Peyk Hibrid"),
            Triple("carto", "street", "CARTO Voyager HD"),
            Triple("carto", "dark", "CARTO Qaranlıq (Dark Mode)"),
            Triple("osm", "street", "OpenStreetMap Standart"),
            Triple("osm", "sat", "Esri World Peyk")
        )
        for ((prov, lay, title) in choices) {
            val isSel = state.ui.provider == prov && state.ui.layer == lay || (lay == "dark" && state.ui.layer == "dark")
            val btn = UiKit.makeChipButton(
                this, palette, title, AppIcon.LAYERS,
                if (isSel) palette.accentSoft else palette.cardElevated,
                if (isSel) palette.accent else palette.text,
                if (isSel) palette.accent else palette.border,
                12f, 14f, 11f, 14f
            ) {
                state.ui.provider = prov
                state.ui.layer = lay
                syncMapLayer()
                refreshWorkspaceAndMap()
                dlg.dismiss()
            }
            box.addView(btn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = UiKit.dp(this@MainActivity, 8f) })
        }
        dlg = UiKit.createBottomSheet(this, palette, box)
        dlg.show()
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
                    val row = UiKit.makeChipButton(this, palette, item.title, AppIcon.SEARCH, palette.cardElevated, palette.text, 0, 10f, 10f, 9f, 13f) {
                        searchPin = item
                        searchDropdown.visibility = View.GONE
                        mapCanvas.animateTo(item.latitude, item.longitude, maxOf(mapCanvas.zoom, 15.5))
                        syncMapOverlays()
                    }
                    searchDropdown.addView(row, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                        bottomMargin = UiKit.dp(this@MainActivity, 4f)
                    })
                }
                searchDropdown.visibility = View.VISIBLE
            }
        }
    }

    private fun hideKeyboard() {
        val imm = getSystemService(INPUT_METHOD_SERVICE) as? InputMethodManager ?: return
        imm.hideSoftInputFromWindow(etSearch.windowToken, 0)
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
            setPadding(UiKit.dp(this@MainActivity, 14f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 14f), UiKit.dp(this@MainActivity, 12f))

            val handle = View(this@MainActivity).apply {
                background = UiKit.roundBox(this@MainActivity, palette.border, 99f)
            }
            addView(handle, LinearLayout.LayoutParams(UiKit.dp(this@MainActivity, 36f), UiKit.dp(this@MainActivity, 4f)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                bottomMargin = UiKit.dp(this@MainActivity, 6f)
            })
        }

        when {
            editActive && route != null -> buildEditorDockContent(card, palette, route)
            optPreview.active && route != null -> buildOptimalPreviewContent(card, palette, route)
            route != null -> buildRouteInfoCardContent(card, palette, route)
            else -> {
                card.addView(TextView(this).apply {
                    text = "Seçilmiş marşrut yoxdur"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                })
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
        val titleCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(TextView(this@MainActivity).apply {
                text = route.name
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
                typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            })
            addView(TextView(this@MainActivity).apply {
                text = "${BakCodec.formatDistance(distM)} · ~${BakCodec.formatDuration(durS)} · ${route.points.size} nöqtə"
                setTextColor(palette.textMuted)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            })
        }
        head.addView(titleCol)
        if (isActive) {
            head.addView(UiKit.makeBadge(this, "Aktiv", palette.accent, 0xFFFFFFFF.toInt()), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                marginEnd = UiKit.dp(this@MainActivity, 8f)
            })
        }
        val chev = ImageView(this).apply {
            setImageDrawable(VectorIconDrawable(if (cardCollapsed) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, palette.textMuted, 2.2f))
        }
        head.addView(chev, LinearLayout.LayoutParams(UiKit.dp(this, 22f), UiKit.dp(this, 22f)))
        box.addView(head)

        if (cardCollapsed) return

        // Playback Bar when active
        if (playbackActive && playbackTotalM > 1.0) {
            box.addView(buildPlaybackControls(palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = UiKit.dp(this@MainActivity, 10f)
            })
        }

        // Action strip
        val scroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, 0)
        }
        val lp = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 7f) }

        row.addView(UiKit.makeChipButton(this, palette, "Redaktə et", AppIcon.EDIT, palette.accent, 0xFFFFFFFF.toInt(), 0) {
            enterEditorMode(EditMode.ROUTE)
        }, lp)
        row.addView(UiKit.makeChipButton(this, palette, "Qısalt / Alt", AppIcon.BRANCH, palette.warningSoft, palette.warning, palette.warning) {
            enterEditorMode(EditMode.SHORTCUT)
        }, lp)
        row.addView(UiKit.makeChipButton(this, palette, if (playbackActive) "Dayandır" else "Oynat", if (playbackActive) AppIcon.STOP else AppIcon.PLAY, palette.cardElevated, palette.text, palette.border) {
            if (playbackActive) stopPlayback() else startPlayback(route)
        }, lp)
        row.addView(UiKit.makeChipButton(this, palette, "Optimal", AppIcon.BOLT, palette.infoSoft, palette.info, palette.info) {
            startOptimalPreview(route)
        }, lp)
        if (!isActive) {
            row.addView(UiKit.makeChipButton(this, palette, "Aktiv et", AppIcon.CHECK, palette.accentSoft, palette.accent, palette.accent) {
                onSetActiveRoute(route.id)
            }, lp)
        }
        row.addView(UiKit.makeChipButton(this, palette, "Alətlər", AppIcon.TOOLS, palette.cardElevated, palette.text, palette.border) {
            openToolsForRoute(route)
        })
        scroll.addView(row)
        box.addView(scroll)
    }

    private fun buildPlaybackControls(palette: ThemePalette): LinearLayout {
        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = UiKit.roundBox(this@MainActivity, palette.cardElevated, 13f, palette.border, 1f)
            setPadding(UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 8f), UiKit.dp(this@MainActivity, 10f), UiKit.dp(this@MainActivity, 8f))

            val ctrlRow = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            ctrlRow.addView(UiKit.makeCircleIconButton(
                this@MainActivity, palette, if (playbackPlaying) AppIcon.PAUSE else AppIcon.PLAY, 34f, palette.accent, 0xFFFFFFFF.toInt(), 0
            ) {
                if (playbackPlaying) pausePlayback() else resumePlayback()
            }, LinearLayout.LayoutParams(UiKit.dp(this@MainActivity, 34f), UiKit.dp(this@MainActivity, 34f)).apply { marginEnd = UiKit.dp(this@MainActivity, 8f) })

            ctrlRow.addView(TextView(this@MainActivity).apply {
                text = "${BakCodec.formatDistance(playbackDistanceM)} / ${BakCodec.formatDistance(playbackTotalM)}"
                setTextColor(palette.text)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })

            for (spd in listOf(1, 3, 10, 25)) {
                val sel = playbackSpeedMultiplier == spd
                ctrlRow.addView(UiKit.makeChipButton(
                    this@MainActivity, palette, "${spd}x", null,
                    if (sel) palette.accent else palette.surface, if (sel) 0xFFFFFFFF.toInt() else palette.textMuted,
                    if (sel) 0 else palette.border, 8f, 8f, 4f, 11.5f
                ) {
                    playbackSpeedMultiplier = spd
                    renderBottomDock()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = UiKit.dp(this@MainActivity, 4f) })
            }
            addView(ctrlRow)

            val sb = SeekBar(this@MainActivity).apply {
                max = 1000
                progress = ((playbackDistanceM / max(1.0, playbackTotalM)) * 1000).roundToInt().coerceIn(0, 1000)
                setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(s: SeekBar?, p: Int, fromUser: Boolean) {
                        if (fromUser) {
                            playbackDistanceM = (p / 1000.0) * playbackTotalM
                            updatePlaybackCursorOnly()
                        }
                    }
                    override fun onStartTrackingTouch(s: SeekBar?) {}
                    override fun onStopTrackingTouch(s: SeekBar?) { renderBottomDock() }
                })
            }
            addView(sb, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = UiKit.dp(this@MainActivity, 4f) })
        }
    }

    // ---------------------------------------------------------------------
    // Whole-Route Optimal Preview Panel
    // ---------------------------------------------------------------------

    private fun startOptimalPreview(route: RouteModel) {
        stopPlayback()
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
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
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                setPadding(0, UiKit.dp(this@MainActivity, 10f), 0, UiKit.dp(this@MainActivity, 8f))
            })
        } else if (optPreview.candidates.isEmpty()) {
            box.addView(TextView(this).apply {
                text = "Alternativ tapılmadı. İnternet bağlantısını və ya strategiyanı yoxlayın."
                setTextColor(palette.danger)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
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
    // Focused 3-Mode Editor (Yol Çək | Nöqtələr | Qısalt / Alt)
    // ---------------------------------------------------------------------

    private fun enterEditorMode(mode: EditMode) {
        val route = selectedRoute() ?: return
        stopPlayback()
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

        // Top Bar: Mode Pills + Undo + Done
        val topRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val modeScroll = HorizontalScrollView(this).apply {
            isHorizontalScrollBarEnabled = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
        }
        val modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val modeGap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }

        val modes = listOf(
            Triple(EditMode.ROUTE, AppIcon.ROUTES, "Yol Çək"),
            Triple(EditMode.VERTEX, AppIcon.POINTS, "Nöqtələr"),
            Triple(EditMode.SHORTCUT, AppIcon.BRANCH, "Qısalt / Alt")
        )
        for ((m, ic, lbl) in modes) {
            val sel = editMode == m
            modeRow.addView(UiKit.makeChipButton(
                this, palette, lbl, ic,
                if (sel) palette.accent else palette.cardElevated,
                if (sel) 0xFFFFFFFF.toInt() else palette.text,
                if (sel) 0 else palette.border, 10f, 10f, 6f, 12f
            ) {
                enterEditorMode(m)
            }, modeGap)
        }
        modeScroll.addView(modeRow)
        topRow.addView(modeScroll)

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
            val sel = routeTransport == p
            pInner.addView(UiKit.makeChipButton(
                this, palette, p.labelAz, ic,
                if (sel) palette.info else palette.cardElevated,
                if (sel) 0xFFFFFFFF.toInt() else palette.text,
                if (sel) 0 else palette.border, 10f, 10f, 6f, 12f
            ) {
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
        actRow.addView(UiKit.makeChipButton(this, palette, "Son dayancağı sil", AppIcon.MINUS, palette.dangerSoft, palette.danger, palette.danger, 10f, 10f, 6f, 12f) {
            if (routeWaypoints.isNotEmpty()) {
                pushUndo(route)
                routeWaypoints.removeAt(routeWaypoints.lastIndex)
                rebuildRouteFromWaypoints(route)
            }
        }, btnLp)
        actRow.addView(UiKit.makeChipButton(this, palette, "Yolu Yenidən Çək", AppIcon.ROUTES, palette.cardElevated, palette.text, palette.border, 10f, 10f, 6f, 12f) {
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
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            setPadding(0, 0, 0, UiKit.dp(this@MainActivity, 8f))
        })

        if (selectedVertexIdx in 0 until total) {
            val pt = route.points[selectedVertexIdx]
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            val lp = LinearLayout.LayoutParams(0, UiKit.dp(this@MainActivity, 38f), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
            val lpEnd = LinearLayout.LayoutParams(0, UiKit.dp(this, 38f), 1f)

            row.addView(UiKit.makeChipButton(this, palette, "Yoxla / Redaktə", AppIcon.EDIT, palette.info, 0xFFFFFFFF.toInt(), 0, 10f, 8f, 6f, 12f) {
                openSelectedVertexModal(route, selectedVertexIdx)
            }, lp)
            row.addView(UiKit.makeChipButton(this, palette, "Sil", AppIcon.TRASH, palette.dangerSoft, palette.danger, palette.danger, 10f, 8f, 6f, 12f) {
                deleteVertexAt(route, selectedVertexIdx)
            }, lp)
            row.addView(UiKit.makeChipButton(this, palette, "Kəs", AppIcon.TOOLS, palette.warningSoft, palette.warning, palette.warning, 10f, 8f, 6f, 12f) {
                truncateRouteAfter(route, selectedVertexIdx)
            }, lpEnd)
            box.addView(row)
        }
    }

    private fun buildShortcutEditor(box: LinearLayout, palette: ThemePalette, route: RouteModel) {
        // Sub-tabs: 1-2 Seç | Əl ilə çək | Alternativlər
        val subRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        val subLp = LinearLayout.LayoutParams(0, UiKit.dp(this@MainActivity, 36f), 1f).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
        val subLpEnd = LinearLayout.LayoutParams(0, UiKit.dp(this, 36f), 1f)
        val subs = listOf(
            ShortcutSubMode.PICK to "1-2 Seç",
            ShortcutSubMode.DRAW to "Əl ilə çək",
            ShortcutSubMode.ALT to "Alternativlər"
        )
        subs.forEachIndexed { idx, (sub, lbl) ->
            val sel = shortcut.sub == sub
            val b = UiKit.makeChipButton(
                this, palette, lbl, null,
                if (sel) palette.warning else palette.cardElevated,
                if (sel) 0xFFFFFFFF.toInt() else palette.text,
                if (sel) 0 else palette.border, 9f, 8f, 5f, 12f
            ) {
                shortcut.sub = sub
                if (sub == ShortcutSubMode.ALT) {
                    val key = "${shortcut.startIdx}:${shortcut.endIdx}:${shortcut.profile.id}:${shortcut.strategy.id}"
                    if (shortcut.computedSpanKey != key || shortcut.candidates.isEmpty()) {
                        fetchShortcutAltCandidates(route)
                        return@makeChipButton
                    }
                }
                renderBottomDock()
                syncMapOverlays()
            }
            subRow.addView(b, if (idx < subs.lastIndex) subLp else subLpEnd)
        }
        box.addView(subRow)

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
                s2Row.addView(sb2, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
                box.addView(s2Row)

                val spanDist = BakCodec.coordsDistanceMeters(
                    route.points.subList(shortcut.startIdx, shortcut.endIdx + 1).map { RouteWaypoint(it.latitude, it.longitude) }
                )
                val goRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL; setPadding(0, UiKit.dp(this@MainActivity, 4f), 0, 0) }
                goRow.addView(TextView(this@MainActivity).apply {
                    text = "Aralıq: ${BakCodec.formatDistance(spanDist)}"
                    setTextColor(palette.textMuted)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                goRow.addView(UiKit.makeChipButton(this, palette, "Əl ilə çək ->", AppIcon.ROUTES, palette.accent, 0xFFFFFFFF.toInt(), 0, 9f, 10f, 6f, 12f) {
                    shortcut.sub = ShortcutSubMode.DRAW
                    renderBottomDock()
                    syncMapOverlays()
                }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) })
                goRow.addView(UiKit.makeChipButton(this, palette, "Alt tap ->", AppIcon.BOLT, palette.info, 0xFFFFFFFF.toInt(), 0, 9f, 10f, 6f, 12f) {
                    shortcut.sub = ShortcutSubMode.ALT
                    fetchShortcutAltCandidates(route)
                })
                box.addView(goRow)
            }

            ShortcutSubMode.DRAW -> {
                val pRow = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
                val pIn = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; setPadding(0, UiKit.dp(this@MainActivity, 8f), 0, 0) }
                val pGap = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = UiKit.dp(this@MainActivity, 6f) }
                for (p in TransportProfile.values()) {
                    val sel = shortcut.profile == p
                    pIn.addView(UiKit.makeChipButton(
                        this, palette, p.labelAz, null,
                        if (sel) palette.info else palette.cardElevated, if (sel) 0xFFFFFFFF.toInt() else palette.text, if (sel) 0 else palette.border,
                        9f, 10f, 5f, 12f
                    ) {
                        shortcut.profile = p
                        recomputeShortcutDrawPreview(route)
                    }, pGap)
                }
                pRow.addView(pIn)
                box.addView(pRow)

                box.addView(TextView(this).apply {
                    text = if (shortcut.loading) "Yeni parça hesablanır..." else "Xəritəyə toxunaraq 1 -> 2 arasına ara nöqtələr (${shortcut.viaPoints.size}) qoyun"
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
                    val sel = shortcut.strategy == st
                    sIn.addView(UiKit.makeChipButton(
                        this, palette, st.labelAz, null,
                        if (sel) palette.info else palette.cardElevated, if (sel) 0xFFFFFFFF.toInt() else palette.text, if (sel) 0 else palette.border,
                        9f, 10f, 5f, 12f
                    ) {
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
                        cIn.addView(UiKit.makeChipButton(
                            this, palette, "${cand.label} · ${BakCodec.formatDistance(cand.distanceMeters)}$diffTxt", null,
                            if (sel) palette.info else palette.cardElevated, if (sel) 0xFFFFFFFF.toInt() else palette.text,
                            if (sel) 0 else palette.border, 9f, 10f, 6f, 12f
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

        if (route != null && route.points.isNotEmpty()) {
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

            if (playbackActive && playbackCumDists.isNotEmpty()) {
                BakCodec.sampleAtDistance(route.points, playbackCumDists, playbackDistanceM)?.let { (pLat, pLon) ->
                    markers.add(MapMarker("playback", MapMarkerKind.PLAYBACK_CURSOR, pLat, pLon))
                }
            }
        }

        myLocation?.let { loc ->
            markers.add(MapMarker("my_loc", MapMarkerKind.MY_LOCATION, loc.latitude, loc.longitude))
        }
        searchPin?.let { pin ->
            markers.add(MapMarker("search_pin", MapMarkerKind.SEARCH_PIN, pin.latitude, pin.longitude, pin.shortName))
        }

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

    override fun onMarkerTap(marker: MapMarker) {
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
                    searchPin?.let { showToast("${it.shortName}: %.5f, %.5f".format(it.latitude, it.longitude)) }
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
        }
    }

    override fun onViewportChanged(zoom: Double, centerLat: Double, centerLon: Double) {
        if (editActive && editMode == EditMode.ROUTE) {
            syncMapOverlays()
        }
    }

    // ---------------------------------------------------------------------
    // Vertex Helpers & Playback Helpers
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
    }

    private fun truncateRouteAfter(route: RouteModel, idx: Int) {
        if (idx < 1 || idx >= route.points.lastIndex) return
        pushUndo(route)
        route.points = route.points.subList(0, idx + 1).toMutableList()
        selectedVertexIdx = idx
        BakCodec.syncRouteEndpoints(route)
        refreshWorkspaceAndMap()
    }

    private fun startPlayback(route: RouteModel) {
        if (route.points.size < 2) {
            showToast("Oynatmaq üçün ən az 2 nöqtə lazımdır", isError = true)
            return
        }
        playbackCumDists = BakCodec.buildCumulativeDistances(route.points)
        playbackTotalM = playbackCumDists.lastOrNull() ?: 0.0
        if (playbackTotalM <= 1.0) return
        playbackActive = true
        playbackDistanceM = 0.0
        playbackPlaying = true
        playbackLastTickMs = System.currentTimeMillis()
        renderBottomDock()
        syncMapOverlays()
        mainHandler.removeCallbacks(playbackRunnable)
        mainHandler.postDelayed(playbackRunnable, 33L)
    }

    private fun pausePlayback() {
        playbackPlaying = false
        mainHandler.removeCallbacks(playbackRunnable)
        if (mapOpen && playbackActive) renderBottomDock()
    }

    private fun resumePlayback() {
        if (!playbackActive) return
        if (playbackDistanceM >= playbackTotalM) playbackDistanceM = 0.0
        playbackPlaying = true
        playbackLastTickMs = System.currentTimeMillis()
        renderBottomDock()
        mainHandler.postDelayed(playbackRunnable, 33L)
    }

    private fun stopPlayback() {
        playbackActive = false
        playbackPlaying = false
        mainHandler.removeCallbacks(playbackRunnable)
        if (mapOpen) {
            renderBottomDock()
            syncMapOverlays()
        }
    }

    private fun updatePlaybackCursorOnly() {
        syncMapOverlays()
    }

    // ---------------------------------------------------------------------
    // WorkspaceCallbacks Implementation
    // ---------------------------------------------------------------------

    override fun onOpenProfileManager() {
        DialogViews.showProfileManagerDialog(
            this, ThemePalette.of(state.ui.theme), state,
            onSelectProfile = { profId ->
                state.activeProfileId = profId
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

    override fun onOpenMapForRoute(routeId: String) {
        activeProfile().selectedRouteId = routeId
        editActive = false
        optPreview = OptPreviewState()
        openMapOverlay(fitToRoute = true)
    }

    override fun onOpenMapForShortcut(routeId: String) {
        activeProfile().selectedRouteId = routeId
        optPreview = OptPreviewState()
        openMapOverlay(fitToRoute = true)
        enterEditorMode(EditMode.SHORTCUT)
    }

    override fun onStartInteractiveNewRoute() {
        val prof = activeProfile()
        val newRoute = BakCodec.createEmptyRoute("Yeni Marşrut ${prof.routes.size + 1}")
        prof.routes.add(0, newRoute)
        prof.selectedRouteId = newRoute.id
        if (prof.activeRouteId == null) prof.activeRouteId = newRoute.id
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

    override fun onOpenMergeRoutes() {
        val prof = activeProfile()
        if (prof.routes.size < 2) {
            showToast("Birləşdirmək üçün ən az 2 marşrut lazımdır", isError = true)
            return
        }
        DialogViews.showMergeRoutesDialog(this, ThemePalette.of(state.ui.theme), prof.routes) { selected, title ->
            val combinedPts = mutableListOf<RoutePoint>()
            for (r in selected) {
                for (pt in r.points) {
                    val last = combinedPts.lastOrNull()
                    if (last == null || BakCodec.haversineMeters(last.latitude, last.longitude, pt.latitude, pt.longitude) > 3.0) {
                        combinedPts.add(pt.copyPoint(BakCodec.generateId(combinedPts.size)))
                    }
                }
            }
            val merged = BakCodec.createEmptyRoute(title, combinedPts)
            prof.routes.add(0, merged)
            prof.selectedRouteId = merged.id
            showToast("Marşrutlar birləşdirildi")
            refreshWorkspaceAndMap()
        }
    }

    override fun onSetActiveRoute(routeId: String) {
        activeProfile().activeRouteId = routeId
        showToast("Aktiv marşrut dəyişdirildi")
        refreshWorkspaceAndMap()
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

    override fun onDeleteRoute(routeId: String) {
        val prof = activeProfile()
        val route = findRoute(routeId) ?: return
        UiKit.showConfirmDialog(this, ThemePalette.of(state.ui.theme), "Marşrutu sil?", "\"${route.name}\" silinəcək.", "Sil", true) {
            prof.routes.removeAll { it.id == routeId }
            undoStacks.remove(routeId)
            if (prof.selectedRouteId == routeId) prof.selectedRouteId = prof.routes.firstOrNull()?.id
            if (prof.activeRouteId == routeId) prof.activeRouteId = prof.routes.firstOrNull()?.id
            refreshWorkspaceAndMap()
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

    override fun onTransferBatch(selectedIds: List<String>) {
        if (selectedIds.isEmpty()) return
        DialogViews.showCrossProfileTransferDialog(this, ThemePalette.of(state.ui.theme), state, selectedIds.size) { targetId, newName, moveMode ->
            val srcProf = activeProfile()
            val targetProf = if (targetId != null) {
                state.profiles.firstOrNull { it.id == targetId }
            } else if (!newName.isNullOrBlank()) {
                val created = ProfileWorkspace(id = BakCodec.generateId(), name = newName, lastBakName = BakCodec.suggestedBakFilename(newName))
                state.profiles.add(created)
                created
            } else null

            if (targetProf == null) return@showCrossProfileTransferDialog
            val moving = srcProf.routes.filter { selectedIds.contains(it.id) }
            for (r in moving) {
                val cloned = BakCodec.cloneRoute(r).apply {
                    if (!moveMode) id = BakCodec.generateId(undoSequence.incrementAndGet())
                }
                targetProf.routes.add(cloned)
            }
            if (moveMode) {
                srcProf.routes.removeAll { selectedIds.contains(it.id) }
                if (!srcProf.routes.any { it.id == srcProf.activeRouteId }) srcProf.activeRouteId = srcProf.routes.firstOrNull()?.id
                if (!srcProf.routes.any { it.id == srcProf.selectedRouteId }) srcProf.selectedRouteId = srcProf.routes.firstOrNull()?.id
            }
            if (targetProf.activeRouteId == null) targetProf.activeRouteId = targetProf.routes.firstOrNull()?.id
            if (targetProf.selectedRouteId == null) targetProf.selectedRouteId = targetProf.activeRouteId
            showToast("${moving.size} marşrut '${targetProf.name}' profilinə ${if (moveMode) "köçürüldü" else "kopyalandı"}")
            refreshWorkspaceAndMap()
        }
    }

    override fun onDeleteBatch(selectedIds: List<String>) {
        if (selectedIds.isEmpty()) return
        UiKit.showConfirmDialog(this, ThemePalette.of(state.ui.theme), "Seçilmişləri sil?", "${selectedIds.size} marşrut silinəcək.", "Sil", true) {
            val prof = activeProfile()
            prof.routes.removeAll { selectedIds.contains(it.id) }
            selectedIds.forEach { undoStacks.remove(it) }
            if (!prof.routes.any { it.id == prof.selectedRouteId }) prof.selectedRouteId = prof.routes.firstOrNull()?.id
            if (!prof.routes.any { it.id == prof.activeRouteId }) prof.activeRouteId = prof.routes.firstOrNull()?.id
            refreshWorkspaceAndMap()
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

    override fun onExportGpx() {
        val prof = activeProfile()
        pendingExportText = BakCodec.buildGpxText(prof.routes)
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/gpx+xml"
            putExtra(Intent.EXTRA_TITLE, "${prof.name}.gpx")
        }
        startActivityForResult(i, REQ_EXPORT_GPX)
    }

    override fun onExportGeoJson() {
        val prof = activeProfile()
        pendingExportText = BakCodec.buildGeoJsonText(prof.routes)
        val i = Intent(Intent.ACTION_CREATE_DOCUMENT).apply {
            addCategory(Intent.CATEGORY_OPENABLE)
            type = "application/geo+json"
            putExtra(Intent.EXTRA_TITLE, "${prof.name}.geojson")
        }
        startActivityForResult(i, REQ_EXPORT_GEOJSON)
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
            } else if (requestCode == REQ_SAVE_FILE || requestCode == REQ_SAVE_COPY || requestCode == REQ_EXPORT_GPX || requestCode == REQ_EXPORT_GEOJSON) {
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
        }
    }

    @Suppress("MissingPermission")
    private fun fetchLastOrFreshLocation() {
        val lm = getSystemService(LOCATION_SERVICE) as? LocationManager ?: return
        val last = listOfNotNull(
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
            lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        ).maxByOrNull { it.time }

        if (last != null) {
            myLocation = last
            mapCanvas.animateTo(last.latitude, last.longitude, maxOf(mapCanvas.zoom, 15.8))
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
                        mapCanvas.animateTo(location.latitude, location.longitude, maxOf(mapCanvas.zoom, 15.8))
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
}
