package com.marsrut.studio

import android.location.Location

/** Everything drawn over the map tiles for one screen state, in the shape [MapCanvasView.setRouteOverlays] takes. */
data class MapOverlaySet(
    val mainCoords: List<RouteWaypoint>,
    val pickSpan: List<RouteWaypoint>,
    val redSpan: List<RouteWaypoint>,
    val altLines: List<PolylineOverlay>,
    val markers: List<MapMarker>,
    val midpoints: List<MapMarker>,
    /** Colour of the selected route; 0 = the default green gradient. */
    val mainColor: Int
)

/**
 * Builds the map overlays from the screen state: the selected route or the A→B plan, the editor's
 * handles for the current mode, candidate lines with their distance badges, and the location, teleport
 * and search pins. Marker order is draw order. Reads nothing else, so the result depends only on the
 * arguments.
 */
object MapOverlayBuilder {
    /** [reshapeHandles] gives the "+" reshape pins that fit the current viewport (route editor only). */
    fun build(
        route: RouteModel?,
        dock: DockMode,
        navPlan: NavPlanState,
        routeWaypoints: List<RouteWaypoint>,
        selectedVertexIdx: Int,
        shortcut: ShortcutState,
        optPreview: OptPreviewState,
        myLocation: Location?,
        teleportPin: Triple<Double, Double, String>?,
        searchPin: SearchResultItem?,
        zoom: Double,
        reshapeHandles: (points: List<RoutePoint>, waypoints: List<RouteWaypoint>) -> List<MapMarker>
    ): MapOverlaySet {
        val markers = mutableListOf<MapMarker>()
        val midpoints = mutableListOf<MapMarker>()
        val altLines = mutableListOf<PolylineOverlay>()
        var mainCoords: List<RouteWaypoint> = emptyList()
        var pickSpan: List<RouteWaypoint> = emptyList()
        var redSpan: List<RouteWaypoint> = emptyList()
        val editMode = (dock as? DockMode.Editor)?.mode
        val navActive = dock == DockMode.NavPlanner

        if (navActive) {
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
            markers.add(MapMarker("start_a", MapMarkerKind.START_A, firstPt.latitude, firstPt.longitude, "A", 0, draggable = editMode != null && editMode != EditMode.SHORTCUT))
            if (route.points.size >= 2) {
                markers.add(MapMarker("end_b", MapMarkerKind.END_B, lastPt.latitude, lastPt.longitude, "B", route.points.lastIndex, draggable = editMode != null && editMode != EditMode.SHORTCUT))
            }

            if (editMode != null) {
                when (editMode) {
                    EditMode.ROUTE -> {
                        // Draw intermediate numbered waypoints + viewport-aware '+' reshape pins
                        for (i in 1 until routeWaypoints.lastIndex) {
                            val wp = routeWaypoints[i]
                            markers.add(MapMarker("wp_$i", MapMarkerKind.WAYPOINT, wp.latitude, wp.longitude, "$i", i, draggable = true))
                        }
                        if (route.points.size >= 4) {
                            markers.addAll(reshapeHandles(route.points, routeWaypoints))
                        }
                    }
                    EditMode.VERTEX -> {
                        for (i in 1 until route.points.lastIndex) {
                            val pt = route.points[i]
                            markers.add(MapMarker("vx_$i", MapMarkerKind.VERTEX, pt.latitude, pt.longitude, "", i, draggable = true, selected = i == selectedVertexIdx))
                        }
                        if (zoom >= 14.2) {
                            for (i in 0 until route.points.lastIndex) {
                                val a = route.points[i]
                                val b = route.points[i + 1]
                                if (RouteGeometry.haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude) > 12.0) {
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
            } else if (dock == DockMode.OptimalPreview) {
                buildCandidateOverlays(optPreview.candidates, optPreview.selectedIdx, altLines, markers)
            }
        }

        myLocation?.let { loc ->
            markers.add(MapMarker("my_loc", MapMarkerKind.MY_LOCATION, loc.latitude, loc.longitude))
        }
        if (!(navActive && navPlan.pointA != null)) {
            teleportPin?.let { (tLat, tLon, tLabel) ->
                markers.add(MapMarker("teleport_pin", MapMarkerKind.TELEPORT_PIN, tLat, tLon, "TP"))
            }
        }
        searchPin?.let { pin ->
            markers.add(MapMarker("search_pin", MapMarkerKind.SEARCH_PIN, pin.latitude, pin.longitude, pin.shortName))
        }

        return MapOverlaySet(mainCoords, pickSpan, redSpan, altLines, markers, midpoints, route?.color ?: 0)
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
                    label = RouteFormat.formatDistance(cand.distanceMeters),
                    index = idx,
                    selected = sel
                )
            )
        }
    }
}
