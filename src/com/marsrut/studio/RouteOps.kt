package com.marsrut.studio

/** Route ids and whole-route operations: create, clone, reverse, keep start/end flags in sync. */
object RouteOps {

    private var lastGenId: Long = 0L

    @Synchronized
    fun generateId(offset: Int = 0): String {
        val base = System.currentTimeMillis() + offset.toLong()
        lastGenId = if (base > lastGenId) base else lastGenId + 1L
        return lastGenId.toString()
    }

    fun cloneRoute(r: RouteModel): RouteModel {
        val pts = r.points.map { it.copy() }.toMutableList()
        val wps = r.waypoints?.map { it.copy() }?.toMutableList()
        return RouteModel(
            id = r.id,
            name = r.name,
            stability = r.stability,
            stickTime = r.stickTime,
            startPoint = r.startPoint.copy(),
            endPoint = r.endPoint.copy(),
            points = pts,
            waypoints = wps,
            color = r.color
        )
    }

    fun normalizePoint(pt: RoutePoint, fallbackId: String = generateId()): RoutePoint {
        return pt.copy(
            altitude = if (pt.altitude.isFinite()) pt.altitude else 0.0,
            id = pt.id.ifBlank { fallbackId },
            latitude = if (pt.latitude.isFinite()) pt.latitude else 0.0,
            longitude = if (pt.longitude.isFinite()) pt.longitude else 0.0
        )
    }

    fun createEmptyRoute(name: String, points: List<RoutePoint> = emptyList(), existingId: String? = null, idOffset: Int = 0): RouteModel {
        val rid = existingId?.takeIf { it.isNotBlank() } ?: generateId(idOffset)
        val normPts = points.map { normalizePoint(it, rid) }.toMutableList()
        val startPt = normPts.firstOrNull()?.copyPoint(rid)
            ?: RoutePoint(latitude = 40.4093, longitude = 49.8671, id = rid, name = "Başlanğıc")
        val endPt = normPts.lastOrNull()?.copyPoint(rid) ?: startPt.copyPoint(rid)
        return RouteModel(
            id = rid,
            name = name.trim().ifBlank { "Yeni Marşrut" },
            startPoint = startPt,
            endPoint = endPt,
            points = normPts,
            waypoints = null
        )
    }

    fun syncRouteEndpoints(route: RouteModel): RouteModel {
        if (route.points.isNotEmpty()) {
            val first = route.points.first()
            val last = route.points.last()
            val prevStartName = route.startPoint.name
            val prevEndName = route.endPoint.name
            route.startPoint = normalizePoint(first, route.id)
            if (route.startPoint.name.isBlank() && prevStartName.isNotBlank()) {
                route.startPoint.name = prevStartName
            }
            route.endPoint = normalizePoint(last, route.id)
            if (route.endPoint.name.isBlank() && prevEndName.isNotBlank()) {
                route.endPoint.name = prevEndName
            }
            if (route.endPoint.id.isBlank()) route.endPoint.id = route.id
        }
        return route
    }

    fun reverseRoute(route: RouteModel): RouteModel {
        val copy = cloneRoute(route)
        copy.points.reverse()
        copy.waypoints?.reverse()
        val oldStart = copy.startPoint.copy()
        copy.startPoint = copy.points.firstOrNull()?.copy() ?: copy.endPoint.copy()
        copy.endPoint = copy.points.lastOrNull()?.copy() ?: oldStart
        return syncRouteEndpoints(copy)
    }

    /**
     * Joins routes end-to-end into one new route. [bridges] supplies the connector coordinates
     * between consecutive routes (list index 0 bridges route 0 to route 1, and so on); a missing or
     * empty bridge just joins the two endpoints. Nearby duplicate points are collapsed.
     */
    fun mergeRoutes(
        routes: List<RouteModel>,
        bridges: List<List<RouteWaypoint>> = emptyList(),
        name: String? = null,
        existingId: String? = null
    ): RouteModel {
        require(routes.isNotEmpty()) { "Birləşdirmək üçün marşrut lazımdır." }
        val mergedId = existingId?.takeIf { it.isNotBlank() } ?: generateId()
        val pts = mutableListOf<RoutePoint>()
        fun addUnique(lat: Double, lon: Double, alt: Double = 0.0, name: String = "", stick: Int = 0) {
            if (!lat.isFinite() || !lon.isFinite()) return
            val last = pts.lastOrNull()
            if (last != null && RouteGeometry.haversineMeters(last.latitude, last.longitude, lat, lon) < 0.5) return
            val p = RoutePoint(
                latitude = lat,
                longitude = lon,
                altitude = if (alt.isFinite()) alt else 0.0,
                id = "$mergedId-${pts.size}",
                name = name,
                stickTime = stick
            )
            pts.add(p)
        }
        routes.forEachIndexed { idx, route ->
            if (idx > 0) {
                for (wp in bridges.getOrNull(idx - 1).orEmpty()) {
                    addUnique(wp.latitude, wp.longitude, name = wp.name, stick = wp.stickTime)
                }
            }
            val src = if (route.points.isNotEmpty()) route.points else listOf(route.startPoint)
            for (p in src) addUnique(p.latitude, p.longitude, p.altitude, p.name, p.stickTime)
        }
        val first = routes.first()
        val mergedName = name?.takeIf { it.isNotBlank() }
            ?: routes.joinToString(" + ") { it.name }.take(80)
        val firstPt = pts.firstOrNull() ?: RoutePoint(40.4093, 49.8671, id = mergedId)
        val lastPt = pts.lastOrNull() ?: firstPt
        return RouteModel(
            id = mergedId,
            name = mergedName,
            stability = first.stability,
            stickTime = first.stickTime,
            startPoint = firstPt.copyPoint(mergedId),
            endPoint = lastPt.copyPoint(mergedId),
            points = pts,
            waypoints = null,
            color = first.color
        ).also { syncRouteEndpoints(it) }
    }
}
