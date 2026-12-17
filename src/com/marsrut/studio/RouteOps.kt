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
}
