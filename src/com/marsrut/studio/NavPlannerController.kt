package com.marsrut.studio

import android.graphics.Typeface
import android.text.Editable
import android.text.TextUtils
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.marsrut.studio.ipc.PrefsStore
import com.marsrut.studio.model.SimState
import com.marsrut.studio.service.SimForegroundService
import java.util.Locale

/**
 * What the A → B planner needs from the screen beyond [DockHost]: the map, the saved locations and
 * the location engine. Starting and stopping the engine stays in MainActivity, behind these calls.
 */
internal interface NavPlannerHost : DockHost {
    val prefs: PrefsStore
    val simStatus: SimUiStatus
    /** Altitude the engine gives new points. */
    val simAltitude: Double
    val map: MapCanvasView
    val mapOpen: Boolean
    /** True when the planner opened the map itself, so leaving the planner closes it again. */
    var mapOpenedDirectlyForNav: Boolean
    /** The dock card's collapsed state, shared with the route card. */
    var cardCollapsed: Boolean
    /** Point A when nothing else gives one: the teleport pin, then the device's location. */
    fun fallbackPointA(): RouteWaypoint?
    fun clearSearchPin()
    /** Opens the map without fitting it to the selected route. */
    fun openMap()
    fun closeMap()
    /** Runs [action] once the map has laid out. */
    fun postOnMap(action: () -> Unit)
    /** Fits the camera to what the dock shows, animated. */
    fun fitCamera()
    fun reloadSavedLocations()
    /** Redraws the workspace list behind the map with the current engine status. */
    fun renderWorkspaceWithStatus()
    /** Re-reads the engine status, then redraws the workspace list. */
    fun refreshStatusAndWorkspace()
    fun startPointSimulation(lat: Double, lon: Double, label: String, promoteFavorite: Boolean = true)
    /** Plays [coords] from A to B in the engine as the planner's route ([NavPlannerController.NAV_ROUTE_ID]). */
    fun startNavRoute(a: RouteWaypoint, b: RouteWaypoint, coords: List<RouteWaypoint>, aLabel: String, bLabel: String, stayAtB: Boolean)
    /** Stops the engine if it is playing the planner's route. */
    fun stopNavRouteIfPlaying()
    fun pauseResumeSimulation()
    fun stopSimulation()
    fun buildLiveSimBanner(palette: ThemePalette): View
}

/**
 * The A → B planner dock mode ("Sabit A → B Ünvana Get") and the Konum tab's point actions that
 * feed it: the fixed point A and destination B, picked on the map, by search or in dialogs; the
 * A → B route candidates; playing the plan in the engine or saving it as a route.
 */
internal class NavPlannerController(private val host: NavPlannerHost) {
    /** The planner's points, pick mode and candidates; the map overlay reads it too. */
    val plan = NavPlanState()
    private val candidatesTask = LatestTask { !host.activity.isDestroyed }
    private val moveTask = LatestTask { !host.activity.isDestroyed }

    private val ctx get() = host.activity
    private val prefs get() = host.prefs
    private fun dp(v: Float): Int = UiKit.dp(ctx, v)

    private fun animateMapTo(lat: Double, lon: Double, minZoom: Double) {
        host.postOnMap { host.map.animateTo(lat, lon, maxOf(host.map.zoom, minZoom)) }
    }

    private fun isNavRoutePlaying(): Boolean {
        val s = host.simStatus
        return s.active && s.routePlaying && s.activeRouteId == NAV_ROUTE_ID
    }

    // ---------------------------------------------------------------------
    // Entering and leaving the planner
    // ---------------------------------------------------------------------

    private fun currentPointA(): RouteWaypoint? {
        val s = host.simStatus
        return when {
            s.active -> RouteWaypoint(
                s.lat, s.lon,
                SimForegroundService.sActiveRouteName.ifBlank { "Cari Sabit Konum" }
            )
            plan.pointA != null -> plan.pointA
            prefs.hasNavPointA() -> RouteWaypoint(
                prefs.getNavPointALat(),
                prefs.getNavPointALon(),
                prefs.getNavPointALabel()
            )
            else -> host.fallbackPointA()
        }
    }

    fun open() {
        host.clearSearchPin()
        if (!host.mapOpen) host.mapOpenedDirectlyForNav = true
        host.dock = DockMode.NavPlanner
        plan.holdAtA = prefs.isNavHoldAtA()
        plan.stayAtB = prefs.isNavStayAtB()
        val defaultA = currentPointA()
        if (defaultA != null) {
            plan.pointA = defaultA
            plan.pickTarget = if (plan.pointB == null) MapPickTarget.PICK_B else MapPickTarget.NONE
        } else {
            plan.pickTarget = MapPickTarget.PICK_A
        }
        host.openMap()
        val a = plan.pointA
        if (a != null && plan.pointB != null && plan.candidates.isEmpty()) {
            fetchCandidates()
        } else if (a != null) {
            animateMapTo(a.latitude, a.longitude, 15.2)
        }
    }

    fun enterWithA(lat: Double, lon: Double, label: String) {
        host.clearSearchPin()
        host.dock = DockMode.NavPlanner
        plan.holdAtA = true
        prefs.setNavHoldAtA(true)
        plan.stayAtB = prefs.isNavStayAtB()
        if (!host.mapOpen) host.openMap()
        setPointA(lat, lon, label, forceAnchor = true)
    }

    fun enterWithB(lat: Double, lon: Double, label: String) {
        host.clearSearchPin()
        host.dock = DockMode.NavPlanner
        plan.holdAtA = prefs.isNavHoldAtA()
        plan.stayAtB = prefs.isNavStayAtB()
        if (plan.pointA == null) {
            val a = currentPointA()
                ?: RouteWaypoint(host.map.centerLat, host.map.centerLon, "Başlanğıc A")
            plan.pointA = a
            prefs.setNavPointA(a.latitude, a.longitude, a.name)
        }
        if (!host.mapOpen) host.openMap()
        setPointB(lat, lon, label)
    }

    /** Back to the route card if the A → B planner is showing; any other mode stays as it is. */
    fun leave() {
        if (host.dock == DockMode.NavPlanner) host.dock = DockMode.RouteCard
    }

    /** Stops waiting for a map tap to place A or B. */
    fun stopPicking() {
        plan.pickTarget = MapPickTarget.NONE
    }

    /** The map closed: drop any pick in progress and the half-made new A. */
    fun onMapClosed() {
        plan.pickTarget = MapPickTarget.NONE
        plan.pendingAddPoint = null
        plan.pendingAddLabel = ""
        plan.pendingAddStartNow = false
    }

    fun exit() {
        leave()
        onMapClosed()
        if (SimForegroundService.sActiveRouteId != NAV_ROUTE_ID) {
            plan.pointB = null
            plan.candidates = emptyList()
            plan.selectedIdx = 0
        }
        if (host.mapOpenedDirectlyForNav && host.mapOpen) {
            host.closeMap()
            return
        }
        host.renderDock()
        host.syncOverlays()
        host.renderWorkspaceWithStatus()
    }

    /** What the camera frames in the planner: the chosen candidate, else the picked points. Empty when none is set. */
    fun cameraPoints(): List<RouteWaypoint> {
        val chosenCoords = if (plan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
            listOfNotNull(plan.pendingAddPoint)
        } else {
            plan.candidates.getOrNull(plan.selectedIdx)?.coords
        }
        return when {
            !chosenCoords.isNullOrEmpty() -> chosenCoords
            plan.pickTarget == MapPickTarget.SIMPLE_ADD_A -> listOfNotNull(plan.pendingAddPoint)
            else -> listOfNotNull(plan.pointA, plan.pointB)
        }
    }

    // ---------------------------------------------------------------------
    // Points A and B
    // ---------------------------------------------------------------------

    private fun clearPointB() {
        candidatesTask.cancel()
        plan.loading = false
        plan.pointB = null
        plan.candidates = emptyList()
        plan.selectedIdx = 0
        host.stopNavRouteIfPlaying()
        if (host.dock == DockMode.NavPlanner) {
            plan.pickTarget = MapPickTarget.PICK_B
            host.renderDock()
            host.syncOverlays()
        }
        host.showToast("B nöqtəsi silindi")
    }

    /**
     * A selected fixed location stays ONE entry in the saved list. When its address (coordinates)
     * changes, move that entry instead of letting a teleport promote a second "Konum".
     * Returns the label to use, or null when no saved location existed at the old coordinates.
     */
    private fun reconcileFixedAFavorite(
        oldLat: Double,
        oldLon: Double,
        newLat: Double,
        newLon: Double,
        proposedLabel: String
    ): String? {
        val old = prefs.loadFavorites().firstOrNull {
            kotlin.math.abs(it.lat - oldLat) < 0.00002 && kotlin.math.abs(it.lon - oldLon) < 0.00002
        }
        if (kotlin.math.abs(oldLat - newLat) < 0.00002 && kotlin.math.abs(oldLon - newLon) < 0.00002) {
            // Same address: a typed name renames the existing entry in place, a generated
            // label (map pick / coordinate fallback) keeps its name.
            val generated = proposedLabel.startsWith("Sabit A: ") ||
                proposedLabel.matches(Regex("^-?\\d+\\.\\d+, -?\\d+\\.\\d+$"))
            if (!generated && old != null && old.name != proposedLabel) {
                prefs.renameFavorite(old.lat, old.lon, proposedLabel)
                host.reloadSavedLocations()
            }
            return proposedLabel
        }
        val moved = old ?: return null
        // Coordinate-only picks (map tap / marker drag) get a generated "Sabit A: ..." label;
        // keep the location's own name when moving it.
        val label = if (proposedLabel.startsWith("Sabit A: ") && moved.name.isNotBlank()) moved.name else proposedLabel
        prefs.deleteFavorite(moved.lat, moved.lon)
        prefs.addOrPromoteFavorite(SimState.GeoPoint(newLat, newLon, host.simAltitude, 0, label, ""))
        host.reloadSavedLocations()
        return label
    }

    private fun selectedFixedACoords(): Pair<Double, Double> =
        if (prefs.hasNavPointA()) prefs.getNavPointALat() to prefs.getNavPointALon()
        else Double.NaN to Double.NaN

    private fun setPointA(lat: Double, lon: Double, label: String, forceAnchor: Boolean = plan.holdAtA) {
        val cleanLbl = label.ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        val (oldLat, oldLon) = selectedFixedACoords()
        val finalLbl = reconcileFixedAFavorite(oldLat, oldLon, lat, lon, cleanLbl) ?: cleanLbl
        plan.pointA = RouteWaypoint(lat, lon, finalLbl)
        prefs.setNavPointA(lat, lon, finalLbl)
        plan.pickTarget = if (plan.pointB == null) MapPickTarget.PICK_B else MapPickTarget.NONE
        if (forceAnchor) {
            // The favorite was already moved above; promoting again would add a new Konum.
            host.startPointSimulation(lat, lon, finalLbl, promoteFavorite = false)
        }
        if (plan.pointB != null) {
            fetchCandidates()
        } else {
            host.renderDock()
            host.syncOverlays()
            if (!forceAnchor) {
                host.showToast("Sabit A təyin edildi — indi hədəf B ünvanını seçin")
            }
        }
    }

    private fun setPointB(lat: Double, lon: Double, label: String) {
        val cleanLbl = label.ifBlank { "Hədəf B: %.5f, %.5f".format(Locale.US, lat, lon) }
        if (plan.pointA == null) {
            val a = currentPointA()
                ?: RouteWaypoint(host.map.centerLat, host.map.centerLon, "Başlanğıc A")
            plan.pointA = a
            prefs.setNavPointA(a.latitude, a.longitude, a.name)
        }
        plan.pointB = RouteWaypoint(lat, lon, cleanLbl)
        plan.pickTarget = MapPickTarget.NONE
        fetchCandidates()
    }

    private fun swapEndpoints() {
        val a = plan.pointA ?: return
        val b = plan.pointB ?: return
        plan.pointA = b
        plan.pointB = a
        prefs.setNavPointA(b.latitude, b.longitude, b.name)
        if (plan.holdAtA && !(host.simStatus.active && host.simStatus.routePlaying)) {
            host.startPointSimulation(b.latitude, b.longitude, b.name)
        }
        fetchCandidates()
    }

    private fun fetchCandidates() {
        val a = plan.pointA ?: return
        val b = plan.pointB ?: return
        val prof = plan.profile
        if (prof == TransportProfile.STRAIGHT) {
            candidatesTask.cancel()
            val d = RouteGeometry.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            plan.loading = false
            plan.candidates = listOf(
                RouteCandidate("Birbaşa xətt", prof.labelAz, d, d / 10.0, listOf(a, b))
            )
            plan.selectedIdx = 0
            host.renderDock()
            host.syncOverlays()
            host.postOnMap { host.fitCamera() }
            return
        }
        plan.loading = true
        plan.candidates = emptyList()
        host.renderDock()
        host.syncOverlays()

        val googleKey = host.state.ui.googleRoutesKey
        val engine = host.state.ui.routeEngine
        candidatesTask.launch({
            NetworkEngines.computeOptimalCandidates(
                waypoints = listOf(a, b),
                profile = prof,
                strategy = RouteStrategy.FASTEST,
                googleKey = googleKey,
                routeEngine = engine
            )
        }, recover = { emptyList() }) { cands ->
            if (host.dock != DockMode.NavPlanner) return@launch
            val resolved = if (cands.isNotEmpty()) cands else {
                val d = RouteGeometry.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
                listOf(RouteCandidate("Birbaşa yol", prof.labelAz, d, d / 10.0, listOf(a, b)))
            }
            plan.loading = false
            plan.candidates = resolved
            plan.selectedIdx = 0
            host.renderDock()
            host.syncOverlays()
            host.postOnMap { host.fitCamera() }
        }
    }

    // ---------------------------------------------------------------------
    // Playing and saving the plan
    // ---------------------------------------------------------------------

    private fun startPlayback() {
        val a = plan.pointA
        val b = plan.pointB
        if (a == null || b == null) {
            host.showToast("Əvvəlcə A və B nöqtələrini təyin edin", isError = true)
            return
        }
        val chosen = plan.candidates.getOrNull(plan.selectedIdx)
        val coords = if (chosen != null && chosen.coords.size >= 2) chosen.coords else listOf(a, b)
        startPlaybackWithCoords(a, b, coords)
    }

    private fun startPlaybackWithCoords(a: RouteWaypoint, b: RouteWaypoint, coords: List<RouteWaypoint>) {
        val aLbl = a.name.ifBlank { "Sabit A" }
        val bLbl = b.name.ifBlank { "%.4f, %.4f".format(Locale.US, b.latitude, b.longitude) }
        host.startNavRoute(a, b, coords, aLbl, bLbl, plan.stayAtB)
    }

    private fun completeSimplePickA(
        lat: Double,
        lon: Double,
        label: String,
        startNowOverride: Boolean = plan.holdAtA
    ) {
        val cleanLbl = label.trim().ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        val (oldLat, oldLon) = selectedFixedACoords()
        // Editing the address of the selected fixed location moves its existing saved entry;
        // only a brand-new point (nothing selected at the old coordinates) is added.
        val finalLbl = reconcileFixedAFavorite(oldLat, oldLon, lat, lon, cleanLbl) ?: run {
            prefs.addOrPromoteFavorite(SimState.GeoPoint(lat, lon, host.simAltitude, 0, cleanLbl, ""))
            host.reloadSavedLocations()
            cleanLbl
        }
        plan.pointA = RouteWaypoint(lat, lon, finalLbl)
        prefs.setNavPointA(lat, lon, finalLbl)
        leave()
        onMapClosed()
        if (host.mapOpen) host.closeMap()
        if (startNowOverride) {
            host.startPointSimulation(lat, lon, finalLbl)
        } else {
            host.refreshStatusAndWorkspace()
            host.showToast("Sabit A yeniləndi: $finalLbl")
        }
    }

    private fun moveAToB(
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
        plan.pointA = wpA
        plan.pointB = wpB
        plan.profile = profile
        plan.holdAtA = true
        plan.stayAtB = true
        prefs.setNavPointA(aLat, aLon, aLabel)
        prefs.addOrPromoteFavorite(SimState.GeoPoint(aLat, aLon, host.simAltitude, 0, aLabel, ""))
        host.reloadSavedLocations()

        if (profile == TransportProfile.STRAIGHT) {
            moveTask.cancel()
            startPlaybackWithCoords(wpA, wpB, listOf(wpA, wpB))
            return
        }
        host.showToast("Yol hesablanır: $aLabel → $bLabel...")
        val googleKey = host.state.ui.googleRoutesKey
        val engine = host.state.ui.routeEngine
        moveTask.launch({
            NetworkEngines.computeQuickRoute(
                waypoints = listOf(wpA, wpB),
                profile = profile,
                googleKey = googleKey,
                routeEngine = engine
            )
        }, recover = { emptyList() }) { coords ->
            val resolved = if (coords.size >= 2) coords else listOf(wpA, wpB)
            startPlaybackWithCoords(wpA, wpB, resolved)
        }
    }

    private fun saveAsRoute() {
        val a = plan.pointA
        val b = plan.pointB
        if (a == null || b == null) {
            host.showToast("Yadda saxlamaq üçün A və B təyin olunmalıdır", isError = true)
            return
        }
        val chosen = plan.candidates.getOrNull(plan.selectedIdx)
        val coords = if (chosen != null && chosen.coords.size >= 2) chosen.coords else listOf(a, b)
        val aLbl = a.name.ifBlank { "Başlanğıc A" }
        val bLbl = b.name.ifBlank { "Ünvan B" }
        val pts = coords.mapIndexed { i, c ->
            RoutePoint(c.latitude, c.longitude, id = RouteOps.generateId(i), name = c.name)
        }
        val prof = WorkspaceOps.activeProfile(host.state)
        val newRoute = RouteOps.createEmptyRoute("$aLbl → $bLbl", pts)
        newRoute.waypoints = mutableListOf(a.copy(), b.copy())
        RouteOps.syncRouteEndpoints(newRoute)
        prof.routes.add(0, newRoute)
        prof.selectedRouteId = newRoute.id
        if (prof.activeRouteId == null) prof.activeRouteId = newRoute.id
        leave()
        stopPicking()
        host.refreshWorkspaceAndMap()
        host.showToast("Marşrut siyahıya saxlanıldı")
    }

    // ---------------------------------------------------------------------
    // Konum tab actions
    // ---------------------------------------------------------------------

    fun openAddPointA() {
        val s = host.simStatus
        val initLat = if (s.active) s.lat else s.fixedALat
        val initLon = if (s.active) s.lon else s.fixedALon
        SimEngineDialogs.showAddPointADialog(
            ctx,
            host.palette,
            initLat,
            initLon,
            onSavePointA = { lat, lon, label, startNow ->
                plan.holdAtA = startNow
                completeSimplePickA(lat, lon, label, startNow)
            },
            onPickFromMap = { prefillLabel, startNow ->
                host.clearSearchPin()
                host.mapOpenedDirectlyForNav = !host.mapOpen
                host.dock = DockMode.NavPlanner
                plan.holdAtA = startNow
                plan.pickTarget = MapPickTarget.SIMPLE_ADD_A
                plan.pendingAddPoint = null
                plan.pendingAddLabel = prefillLabel
                plan.pendingAddStartNow = startNow
                host.openMap()
                animateMapTo(initLat, initLon, 15.2)
            }
        )
    }

    fun selectSavedPointA(lat: Double, lon: Double, label: String) {
        val cleanLbl = label.ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        plan.pointA = RouteWaypoint(lat, lon, cleanLbl)
        prefs.setNavPointA(lat, lon, cleanLbl)
        host.refreshStatusAndWorkspace()
        host.showToast("Seçildi: $cleanLbl · Başlamaq üçün 'Başlat' vurun")
    }

    fun startPointA(lat: Double, lon: Double, label: String) {
        val cleanLbl = label.ifBlank { "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon) }
        plan.pointA = RouteWaypoint(lat, lon, cleanLbl)
        prefs.setNavPointA(lat, lon, cleanLbl)
        host.startPointSimulation(lat, lon, cleanLbl, promoteFavorite = false)
    }

    fun openGoToB(aLat: Double, aLon: Double, aLabel: String) {
        val cleanA = aLabel.ifBlank { "Sabit A" }
        plan.pointA = RouteWaypoint(aLat, aLon, cleanA)
        prefs.setNavPointA(aLat, aLon, cleanA)
        SimEngineDialogs.showGoToDestinationBDialog(
            ctx,
            host.palette,
            prefs,
            aLat, aLon, cleanA,
            onStartMoveToB = { bLat, bLon, bLabel, profile ->
                moveAToB(aLat, aLon, cleanA, bLat, bLon, bLabel, profile)
            },
            onPickBFromMap = { profile ->
                host.clearSearchPin()
                host.mapOpenedDirectlyForNav = !host.mapOpen
                host.dock = DockMode.NavPlanner
                plan.pointA = RouteWaypoint(aLat, aLon, cleanA)
                plan.pointB = null
                plan.profile = profile
                plan.stayAtB = true
                plan.pickTarget = MapPickTarget.SIMPLE_PICK_B
                host.openMap()
                animateMapTo(aLat, aLon, 14.8)
            }
        )
    }

    fun editSavedPointA(lat: Double, lon: Double, curName: String) {
        SimEngineDialogs.showAddPointADialog(
            ctx,
            host.palette,
            lat,
            lon,
            onSavePointA = { nLat, nLon, nLabel, startNow ->
                val entered = nLabel.trim()
                // The dialog fills "lat, lon" when no name is typed; keep the old name then.
                val generated = entered.matches(Regex("^-?\\d+\\.\\d+, -?\\d+\\.\\d+$"))
                val label = if (entered.isBlank() || generated) curName else entered
                val finalLbl = reconcileFixedAFavorite(lat, lon, nLat, nLon, label) ?: label
                plan.pointA = RouteWaypoint(nLat, nLon, finalLbl)
                prefs.setNavPointA(nLat, nLon, finalLbl)
                host.refreshStatusAndWorkspace()
                if (startNow) {
                    startPointA(nLat, nLon, finalLbl)
                } else {
                    host.showToast("Konum yeniləndi: $finalLbl")
                }
            },
            onPickFromMap = { prefillLabel, startNow ->
                val label = prefillLabel.trim().ifBlank { curName }
                // Make this saved location the selected fixed A, so a map pick moves it
                // in place instead of creating another Konum.
                plan.pointA = RouteWaypoint(lat, lon, label)
                prefs.setNavPointA(lat, lon, label)
                plan.holdAtA = startNow
                plan.pickTarget = MapPickTarget.PICK_A
                host.dock = DockMode.NavPlanner
                host.openMap()
                animateMapTo(lat, lon, 15.2)
            }
        )
    }

    fun pickSavedPointAOnMap(lat: Double, lon: Double, label: String) {
        host.clearSearchPin()
        host.mapOpenedDirectlyForNav = !host.mapOpen
        host.dock = DockMode.NavPlanner
        plan.pointA = RouteWaypoint(lat, lon, label)
        if (SimForegroundService.sActiveRouteId != NAV_ROUTE_ID) {
            plan.pointB = null
            plan.candidates = emptyList()
            plan.selectedIdx = 0
        }
        plan.pickTarget = MapPickTarget.NONE
        host.openMap()
        animateMapTo(lat, lon, 15.4)
    }

    // ---------------------------------------------------------------------
    // Map gestures and search while the planner shows
    // ---------------------------------------------------------------------

    fun onMapTap(lat: Double, lon: Double) {
        when (plan.pickTarget) {
            MapPickTarget.SIMPLE_ADD_A -> {
                plan.pendingAddPoint = RouteWaypoint(lat, lon, plan.pendingAddLabel)
                host.renderDock()
                host.syncOverlays()
            }
            MapPickTarget.PICK_A -> setPointA(lat, lon, "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon))
            MapPickTarget.PICK_B, MapPickTarget.SIMPLE_PICK_B -> setPointB(lat, lon, "Hədəf B: %.5f, %.5f".format(Locale.US, lat, lon))
            MapPickTarget.NONE -> Unit
        }
    }

    /** Taps on the A and B markers; the screen handles the shared pin and badge markers. */
    fun onMarkerTap(marker: MapMarker) {
        when (marker.kind) {
            MapMarkerKind.START_A -> {
                if (plan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
                    host.showToast("Pini sürüşdürün və ya altda 'Sabit A Saxla' vurun")
                    return
                }
                val a = plan.pointA ?: return
                SimEngineDialogs.showNavEndpointActionDialog(
                    ctx, host.palette,
                    isEndpointB = false, label = a.name, lat = a.latitude, lon = a.longitude,
                    onRepositionOnMap = {
                        plan.pickTarget = MapPickTarget.PICK_A
                        host.renderDock()
                        host.syncOverlays()
                        host.showToast("Sabit A üçün xəritəyə toxunun")
                    },
                    onTeleportAsFixedA = { host.startPointSimulation(a.latitude, a.longitude, a.name) },
                    onDeletePoint = null
                )
            }
            MapMarkerKind.END_B -> {
                val b = plan.pointB ?: return
                SimEngineDialogs.showNavEndpointActionDialog(
                    ctx, host.palette,
                    isEndpointB = true, label = b.name, lat = b.latitude, lon = b.longitude,
                    onRepositionOnMap = {
                        plan.pickTarget = MapPickTarget.PICK_B
                        host.renderDock()
                        host.syncOverlays()
                        host.showToast("Hədəf B üçün xəritəyə toxunun")
                    },
                    onTeleportAsFixedA = {
                        clearPointB()
                        enterWithA(b.latitude, b.longitude, b.name)
                    },
                    onDeletePoint = { clearPointB() }
                )
            }
            else -> Unit
        }
    }

    fun onMarkerDragMove(marker: MapMarker, lat: Double, lon: Double) {
        if (plan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
            if (marker.kind == MapMarkerKind.START_A) {
                plan.pendingAddPoint = RouteWaypoint(lat, lon, plan.pendingAddLabel)
                host.syncOverlays()
            }
            return
        }
        if (marker.kind == MapMarkerKind.START_A) {
            plan.pointA = RouteWaypoint(lat, lon, plan.pointA?.name ?: "Sabit A")
            host.syncOverlays()
        } else if (marker.kind == MapMarkerKind.END_B) {
            plan.pointB = RouteWaypoint(lat, lon, plan.pointB?.name ?: "Hədəf B")
            host.syncOverlays()
        }
    }

    fun onMarkerDragEnd(marker: MapMarker, lat: Double, lon: Double) {
        if (plan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
            if (marker.kind == MapMarkerKind.START_A) {
                plan.pendingAddPoint = RouteWaypoint(lat, lon, plan.pendingAddLabel)
                host.renderDock()
                host.syncOverlays()
            }
            return
        }
        if (marker.kind == MapMarkerKind.START_A) {
            setPointA(lat, lon, "Sabit A: %.5f, %.5f".format(Locale.US, lat, lon))
        } else if (marker.kind == MapMarkerKind.END_B) {
            setPointB(lat, lon, "Hədəf B: %.5f, %.5f".format(Locale.US, lat, lon))
        }
    }

    fun selectCandidate(candidateIndex: Int) {
        if (candidateIndex in plan.candidates.indices) {
            plan.selectedIdx = candidateIndex
            host.renderDock()
            host.syncOverlays()
        }
    }

    /** A place search result while the planner shows: it fills whichever point is being picked. */
    fun onSearchResult(item: SearchResultItem) {
        val map = host.map
        when (plan.pickTarget) {
            MapPickTarget.SIMPLE_ADD_A -> {
                plan.pendingAddLabel = item.shortName
                plan.pendingAddPoint = RouteWaypoint(item.latitude, item.longitude, item.shortName)
                map.animateTo(item.latitude, item.longitude, maxOf(map.zoom, 15.6))
                host.renderDock()
                host.syncOverlays()
            }
            MapPickTarget.PICK_A -> {
                setPointA(item.latitude, item.longitude, item.shortName)
                map.animateTo(item.latitude, item.longitude, maxOf(map.zoom, 15.2))
            }
            else -> {
                setPointB(item.latitude, item.longitude, item.shortName)
                map.animateTo(item.latitude, item.longitude, maxOf(map.zoom, 15.2))
            }
        }
    }

    // ---------------------------------------------------------------------
    // Dock content
    // ---------------------------------------------------------------------

    fun buildDock(box: LinearLayout, palette: ThemePalette) {
        if (plan.pickTarget == MapPickTarget.SIMPLE_ADD_A) {
            buildSimpleAddPointADock(box, palette)
            return
        }
        val kit = host.kit
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            isClickable = true
            setOnClickListener {
                host.cardCollapsed = !host.cardCollapsed
                host.state.ui.cardCollapsed = host.cardCollapsed
                host.renderDock()
            }
        }
        val collapsed = host.cardCollapsed
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            addView(UiKit.makeText(ctx, "Sabit A → B Ünvana Get", TextSize.LARGE, palette.text, bold = true))
            if (collapsed) {
                val bTxt = plan.pointB?.name?.ifBlank { "B" } ?: "B seçilməyib"
                addView(UiKit.makeText(ctx, "${plan.pointA?.name ?: "A"} → $bTxt", TextSize.CAPTION, palette.textMuted, maxLines = 1))
            }
        }
        hdr.addView(titleCol)
        if (plan.pointA != null && plan.pointB != null) {
            hdr.addView(
                kit.chip("A↔B", AppIcon.REVERSE, DockBtn.SECONDARY) { swapEndpoints() },
                LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    marginEnd = dp(5f)
                }
            )
        }
        hdr.addView(
            ImageView(ctx).apply {
                setImageDrawable(VectorIconDrawable(if (collapsed) AppIcon.CHEVRON_UP else AppIcon.CHEVRON_DOWN, palette.textMuted, 2.2f))
            },
            LinearLayout.LayoutParams(dp(20f), dp(20f)).apply { marginEnd = dp(6f) }
        )
        hdr.addView(kit.chip("Çıx", AppIcon.CLOSE, DockBtn.SECONDARY) { exit() })
        box.addView(hdr)

        if (collapsed) return

        if (isNavRoutePlaying()) {
            box.addView(host.buildLiveSimBanner(palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(7f)
            })
        }

        if (plan.pickTarget != MapPickTarget.NONE) {
            val isSimpleAdd = plan.pickTarget == MapPickTarget.SIMPLE_ADD_A
            val isA = isSimpleAdd || plan.pickTarget == MapPickTarget.PICK_A
            val targetName = if (isA) "Sabit A nöqtəsi" else "Hədəf B ünvanı"
            val pickClr = if (isA) palette.accent else palette.danger
            val bannerRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = UiKit.roundBox(ctx, if (isA) palette.accentSoft else palette.dangerSoft, 10f)
                setPadding(dp(10f), dp(5f), dp(6f), dp(5f))
            }
            bannerRow.addView(UiKit.makeText(ctx, "$targetName üçün xəritəyə toxun və ya axtar", TextSize.CAPTION, pickClr, bold = true, maxLines = 1).apply {
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (!isSimpleAdd) {
                bannerRow.addView(UiKit.makeChipButton(ctx, palette, "Hazır", null, palette.surface, pickClr, pickClr, 8f, 8f, 3f, 11f) {
                    plan.pickTarget = MapPickTarget.NONE
                    host.renderDock()
                    host.syncOverlays()
                })
            }
            box.addView(bannerRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                topMargin = dp(6f)
            })
            if (isSimpleAdd) return
        }

        box.addView(buildPointARow(palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(7f)
        })
        box.addView(buildPointBRow(palette), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(5f)
        })

        // Transport, then what happens at B on its own row (it used to hide among the transport chips).
        kit.addChipStrip(box, 7f, kit.transportChips(plan.profile) { p ->
            plan.profile = p
            if (plan.pointA != null && plan.pointB != null) fetchCandidates() else host.renderDock()
        })
        val endRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(6f), 0, dp(2f))
        }
        endRow.addView(UiKit.makeText(ctx, "Sonda:", TextSize.CAPTION, palette.textMuted, bold = true), LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(8f) })
        for ((stay, label) in listOf(true to "B-də sabit qal", false to "Dövr (sonsuz)")) {
            endRow.addView(UiKit.makeFilterChip(ctx, palette, label, if (stay) AppIcon.PIN else AppIcon.REVERSE, plan.stayAtB == stay) {
                if (plan.stayAtB != stay) {
                    plan.stayAtB = stay
                    prefs.setNavStayAtB(stay)
                    host.renderDock()
                }
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = dp(6f) })
        }
        box.addView(endRow)

        val a = plan.pointA
        if (a != null && plan.pointB == null) {
            kit.addButtonRow(box, 6f, kit.button("Bu A nöqtəsində sabit başlat", AppIcon.SHIELD, DockBtn.PRIMARY) {
                host.startPointSimulation(a.latitude, a.longitude, a.name)
            } to 1f)
            return
        }

        // Route candidates when A and B are set
        if (plan.pointA != null && plan.pointB != null) {
            if (plan.loading) {
                box.addView(UiKit.makeText(ctx, "A → B yolu hesablanır...", TextSize.CAPTION, palette.info).apply {
                    setPadding(0, dp(3f), 0, dp(5f))
                })
            } else if (plan.candidates.isNotEmpty()) {
                val speedMs = (WorkspaceOps.activeProfile(host.state).settings.workingSpeed / 3.6).coerceAtLeast(3.0)
                kit.addChipStrip(box, 2f, plan.candidates.mapIndexed { idx, cand ->
                    val durS = cand.distanceMeters / speedMs
                    UiKit.makeFilterChip(ctx, palette,
                        "${cand.label} · ${RouteFormat.formatDistance(cand.distanceMeters)} · ~${RouteFormat.formatDuration(durS)}",
                        null, idx == plan.selectedIdx
                    ) {
                        selectCandidate(idx)
                    }
                })
            }

            val save = kit.button("Marşrut kimi saxla", AppIcon.SAVE, DockBtn.SECONDARY) { saveAsRoute() }
            if (isNavRoutePlaying()) {
                val paused = host.simStatus.routePaused
                kit.addButtonRow(box, 6f,
                    kit.button(if (paused) "Davam" else "Pauza", if (paused) AppIcon.PLAY else AppIcon.PAUSE,
                        DockBtn.WARNING) { host.pauseResumeSimulation() } to 1f,
                    kit.button("Dayandır", AppIcon.STOP, DockBtn.DANGER) { host.stopSimulation() } to 1f,
                    save to 1f)
            } else {
                kit.addButtonRow(box, 6f,
                    kit.button("B-yə get · Başlat", AppIcon.PLAY, DockBtn.PRIMARY) { startPlayback() } to 1.45f,
                    save to 1f)
            }
        }
    }

    /** Point A in one line: tap for the A dialog, "Sabit qal" to hold there, GPS icon to tap the map. */
    private fun buildPointARow(palette: ThemePalette): LinearLayout {
        val picking = plan.pickTarget == MapPickTarget.PICK_A
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.cardElevated, palette.ripple, 11f, if (picking) palette.accent else palette.border, 1f)
            setPadding(dp(9f), dp(7f), dp(6f), dp(7f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                SimEngineDialogs.showAddPointADialog(
                    ctx,
                    palette,
                    plan.pointA?.latitude ?: host.simStatus.fixedALat,
                    plan.pointA?.longitude ?: host.simStatus.fixedALon,
                    onSavePointA = { lat, lon, label, startNow ->
                        plan.holdAtA = startNow
                        prefs.setNavHoldAtA(startNow)
                        setPointA(lat, lon, label, forceAnchor = startNow)
                    },
                    onPickFromMap = { _, startNow ->
                        plan.holdAtA = startNow
                        prefs.setNavHoldAtA(startNow)
                        plan.pickTarget = MapPickTarget.PICK_A
                        host.renderDock()
                        host.syncOverlays()
                    }
                )
            }
        }
        row.addView(UiKit.makeBadge(ctx, "A", palette.accent, UiKit.WHITE, 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8f)
        })
        val a = plan.pointA
        row.addView(pointText(
            palette,
            if (a != null) "${a.name.ifBlank { "Sabit A" }} · %.4f, %.4f".format(Locale.US, a.latitude, a.longitude) else "Sabit A nöqtəsini seçin...",
            isSet = a != null,
            endMarginDp = 6f
        ))
        row.addView(UiKit.makeFilterChip(ctx, palette, "Sabit qal", null, plan.holdAtA) {
            plan.holdAtA = !plan.holdAtA
            prefs.setNavHoldAtA(plan.holdAtA)
            val pt = plan.pointA
            if (plan.holdAtA && pt != null && !(host.simStatus.active && host.simStatus.routePlaying)) {
                host.startPointSimulation(pt.latitude, pt.longitude, pt.name)
            }
            host.renderDock()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(5f)
        })
        row.addView(UiKit.makeCircleIconButton(
            ctx, palette, AppIcon.GPS, 30f,
            if (picking) palette.accent else palette.surface,
            if (picking) UiKit.WHITE else palette.accent,
            if (picking) 0 else palette.border
        ) {
            plan.pickTarget = if (plan.pickTarget == MapPickTarget.PICK_A) MapPickTarget.NONE else MapPickTarget.PICK_A
            host.renderDock()
            host.syncOverlays()
        })
        return row
    }

    /** Destination B in one line: tap for the B dialog (search / saved), X clears B, GPS icon to tap the map. */
    private fun buildPointBRow(palette: ThemePalette): LinearLayout {
        val picking = plan.pickTarget == MapPickTarget.PICK_B
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.rippleBox(ctx, palette.cardElevated, palette.ripple, 11f, if (picking) palette.danger else palette.border, 1f)
            setPadding(dp(9f), dp(7f), dp(6f), dp(7f))
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val curA = plan.pointA ?: currentPointA()
                    ?: RouteWaypoint(host.map.centerLat, host.map.centerLon, "Sabit A")
                SimEngineDialogs.showGoToDestinationBDialog(
                    ctx,
                    palette,
                    prefs,
                    curA.latitude, curA.longitude, curA.name,
                    onStartMoveToB = { bLat, bLon, bLbl, prof ->
                        plan.profile = prof
                        plan.pointA = curA
                        setPointB(bLat, bLon, bLbl)
                    },
                    onPickBFromMap = { prof ->
                        plan.profile = prof
                        plan.pickTarget = MapPickTarget.PICK_B
                        host.renderDock()
                        host.syncOverlays()
                    }
                )
            }
        }
        row.addView(UiKit.makeBadge(ctx, "B", palette.danger, UiKit.WHITE, 99f), LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginEnd = dp(8f)
        })
        val b = plan.pointB
        row.addView(pointText(
            palette,
            if (b != null) "${b.name.ifBlank { "Hədəf B" }} · %.4f, %.4f".format(Locale.US, b.latitude, b.longitude) else "Ünvan axtarın və ya xəritədən B seçin...",
            isSet = b != null,
            endMarginDp = 5f
        ))
        if (b != null) {
            row.addView(UiKit.makeCircleIconButton(
                ctx, palette, AppIcon.CLOSE, 30f,
                palette.dangerSoft, palette.danger, palette.danger
            ) {
                clearPointB()
            }, LinearLayout.LayoutParams(dp(30f), dp(30f)).apply {
                marginEnd = dp(5f)
            })
        }
        row.addView(UiKit.makeCircleIconButton(
            ctx, palette, AppIcon.GPS, 30f,
            if (picking) palette.danger else palette.surface,
            if (picking) UiKit.WHITE else palette.danger,
            if (picking) 0 else palette.border
        ) {
            plan.pickTarget = if (plan.pickTarget == MapPickTarget.PICK_B) MapPickTarget.NONE else MapPickTarget.PICK_B
            host.renderDock()
            host.syncOverlays()
        })
        return row
    }

    /** The one-line label of a point row: the point, or a muted prompt while it is not set. */
    private fun pointText(palette: ThemePalette, value: String, isSet: Boolean, endMarginDp: Float): TextView =
        TextView(ctx).apply {
            text = value
            setTextColor(if (isSet) palette.text else palette.textMuted)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.CAPTION.sp)
            typeface = UiKit.font(Typeface.BOLD)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(endMarginDp)
            }
        }

    /** The "new fixed A" form: pick a spot on the map or by search, name it, save it. */
    private fun buildSimpleAddPointADock(box: LinearLayout, palette: ThemePalette) {
        val kit = host.kit
        val hdr = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val titleCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(8f)
            }
            addView(UiKit.makeText(ctx, "Yeni Sabit A Nöqtəsi", TextSize.LARGE, palette.text, bold = true))
            addView(UiKit.makeText(ctx, "Xəritəyə toxunun, pini sürüşdürün və ya ünvan axtarın", TextSize.CAPTION, palette.textMuted, maxLines = 1))
        }
        hdr.addView(titleCol)
        hdr.addView(kit.chip("Ləğv et", AppIcon.CLOSE, DockBtn.SECONDARY) { exit() })
        box.addView(hdr)

        val picked = plan.pendingAddPoint
        val statusRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            background = UiKit.roundBox(ctx, if (picked != null) palette.accentSoft else palette.cardElevated, 11f, if (picked != null) palette.accent else palette.border, 0.9f)
            setPadding(dp(10f), dp(7f), dp(8f), dp(7f))
        }
        statusRow.addView(UiKit.makeText(ctx, TextSize.CAPTION, if (picked != null) palette.accent else palette.textMuted, bold = true, maxLines = 1).apply {
            text = if (picked != null) {
                "Seçilmiş: %.5f, %.5f".format(Locale.US, picked.latitude, picked.longitude)
            } else {
                "Məkan seçilməyib — xəritəyə toxunun"
            }
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6f)
            }
        })
        statusRow.addView(kit.chip("Mərkəzi seç", AppIcon.GPS, DockBtn.SECONDARY) {
            plan.pendingAddPoint = RouteWaypoint(host.map.centerLat, host.map.centerLon, plan.pendingAddLabel)
            host.renderDock()
            host.syncOverlays()
        })
        box.addView(statusRow, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8f)
        })

        val etName = UiKit.makeEditText(ctx, palette, "Məkan adı (məs: Ev, İş, Metro)", plan.pendingAddLabel).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, TextSize.SMALL.sp)
            setPadding(dp(12f), dp(8f), dp(12f), dp(8f))
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    plan.pendingAddLabel = s?.toString() ?: ""
                }
            })
        }
        box.addView(etName, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(7f)
        })

        // An option (checkbox-like chip), then the one primary action: they used to sit side by side
        // as two look-alike buttons.
        box.addView(UiKit.makeFilterChip(ctx, palette, "Saxlayan kimi başlat", AppIcon.PLAY, plan.pendingAddStartNow) {
            plan.pendingAddStartNow = !plan.pendingAddStartNow
            host.renderDock()
        }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            topMargin = dp(8f)
        })
        kit.addButtonRow(box, 8f, kit.button("Sabit A saxla", AppIcon.CHECK, DockBtn.PRIMARY, enabled = picked != null) {
            val pt = plan.pendingAddPoint
            if (pt == null) {
                host.showToast("Əvvəlcə xəritədən nöqtə seçin", isError = true)
            } else {
                completeSimplePickA(pt.latitude, pt.longitude, plan.pendingAddLabel, plan.pendingAddStartNow)
            }
        } to 1f)
    }

    companion object {
        /** Route id the engine plays the planner's A → B route under. */
        const val NAV_ROUTE_ID = "__nav_ab__"
    }
}
