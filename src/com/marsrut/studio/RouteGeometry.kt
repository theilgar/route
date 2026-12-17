package com.marsrut.studio

import java.util.Random
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/** Distances and polyline geometry on route points: measure, snap, splice, densify, simplify, decode. */
object RouteGeometry {

    private val rng = Random()

    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val toRad = Math.PI / 180.0
        val dLat = (lat2 - lat1) * toRad
        val dLon = (lon2 - lon1) * toRad
        val a = sin(dLat / 2.0).pow(2) +
            cos(lat1 * toRad) * cos(lat2 * toRad) * sin(dLon / 2.0).pow(2)
        return 2.0 * r * atan2(sqrt(a), sqrt(max(0.0, 1.0 - a)))
    }

    fun routeDistanceMeters(route: RouteModel): Double = routeDistanceMeters(route.points)

    fun routeDistanceMeters(points: List<RoutePoint>): Double {
        if (points.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until points.size - 1) {
            total += haversineMeters(
                points[i].latitude, points[i].longitude,
                points[i + 1].latitude, points[i + 1].longitude
            )
        }
        return total
    }

    fun coordsDistanceMeters(coords: List<RouteWaypoint>): Double {
        if (coords.size < 2) return 0.0
        var total = 0.0
        for (i in 0 until coords.size - 1) {
            total += haversineMeters(
                coords[i].latitude, coords[i].longitude,
                coords[i + 1].latitude, coords[i + 1].longitude
            )
        }
        return total
    }

    fun minDistToCoordsMeters(coords: List<RouteWaypoint>, lat: Double, lon: Double): Double {
        if (coords.isEmpty()) return Double.POSITIVE_INFINITY
        val step = max(1, coords.size / 80)
        var best = Double.POSITIVE_INFINITY
        var i = 0
        while (i < coords.size) {
            val d = haversineMeters(lat, lon, coords[i].latitude, coords[i].longitude)
            if (d < best) best = d
            i += step
        }
        val last = coords.last()
        return min(best, haversineMeters(lat, lon, last.latitude, last.longitude))
    }

    fun nearestIndexInRange(points: List<RoutePoint>, lat: Double, lon: Double, minIdx: Int, maxIdx: Int): Int {
        if (points.isEmpty()) return 0
        val lo = minIdx.coerceIn(0, points.size - 1)
        val hi = maxIdx.coerceIn(lo, points.size - 1)
        val cosLat = cos(lat * (Math.PI / 180.0))
        var bestIdx = lo
        var bestD2 = Double.POSITIVE_INFINITY
        for (i in lo..hi) {
            val dy = points[i].latitude - lat
            val dx = (points[i].longitude - lon) * cosLat
            val d2 = dy * dy + dx * dx
            if (d2 < bestD2) {
                bestD2 = d2
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun buildStitchedPoints(
        rawCoords: List<RouteWaypoint>,
        startRef: RoutePoint?,
        endRef: RoutePoint?,
        segIdProvider: (Int) -> String
    ): MutableList<RoutePoint> {
        val pts = rawCoords.mapIndexed { idx, c ->
            RouteOps.normalizePoint(
                RoutePoint(
                    latitude = c.latitude,
                    longitude = c.longitude,
                    id = segIdProvider(idx)
                ),
                segIdProvider(idx)
            )
        }.toMutableList()
        if (pts.isEmpty()) return pts

        if (startRef != null && startRef.latitude.isFinite() && startRef.longitude.isFinite()) {
            val dStart = haversineMeters(startRef.latitude, startRef.longitude, pts[0].latitude, pts[0].longitude)
            if (dStart > 4.0 && dStart < 5000.0) {
                pts.add(
                    0,
                    RouteOps.normalizePoint(
                        RoutePoint(
                            latitude = startRef.latitude,
                            longitude = startRef.longitude,
                            altitude = startRef.altitude,
                            from = startRef.from,
                            stability = startRef.stability,
                            stickTime = startRef.stickTime,
                            name = startRef.name,
                            id = pts[0].id
                        ),
                        pts[0].id
                    )
                )
            } else {
                if (dStart <= 4.0) {
                    pts[0].latitude = startRef.latitude
                    pts[0].longitude = startRef.longitude
                }
                if (startRef.name.isNotBlank()) pts[0].name = startRef.name
                if (startRef.stickTime > 0) pts[0].stickTime = startRef.stickTime
            }
        }

        if (endRef != null && endRef.latitude.isFinite() && endRef.longitude.isFinite()) {
            val last = pts.last()
            val dEnd = haversineMeters(endRef.latitude, endRef.longitude, last.latitude, last.longitude)
            if (dEnd > 4.0 && dEnd < 5000.0) {
                pts.add(
                    RouteOps.normalizePoint(
                        RoutePoint(
                            latitude = endRef.latitude,
                            longitude = endRef.longitude,
                            altitude = endRef.altitude,
                            from = endRef.from,
                            stability = endRef.stability,
                            stickTime = endRef.stickTime,
                            name = endRef.name,
                            id = last.id
                        ),
                        last.id
                    )
                )
            } else {
                if (dEnd <= 4.0) {
                    last.latitude = endRef.latitude
                    last.longitude = endRef.longitude
                }
                if (endRef.name.isNotBlank()) last.name = endRef.name
                if (endRef.stickTime > 0) last.stickTime = endRef.stickTime
            }
        }
        return pts
    }

    /** Replaces points[startIdx..endIdx] with stitched points from [newSpanCoords], preserving outer route segments. */
    fun spliceRouteSpan(
        route: RouteModel,
        startIdx: Int,
        endIdx: Int,
        newSpanCoords: List<RouteWaypoint>
    ): MutableList<RoutePoint> {
        val pts = route.points
        if (pts.isEmpty()) return mutableListOf()
        val s = startIdx.coerceIn(0, pts.lastIndex)
        val e = endIdx.coerceIn(s, pts.lastIndex)
        val prefix = pts.subList(0, s).map { it.copy() }
        val suffix = pts.subList(e + 1, pts.size).map { it.copy() }
        val builtSpan = buildStitchedPoints(newSpanCoords, pts[s], pts[e]) { _ -> RouteOps.generateId() }

        val out = mutableListOf<RoutePoint>()
        out.addAll(prefix)
        for (sp in builtSpan) {
            val last = out.lastOrNull()
            if (last == null || haversineMeters(last.latitude, last.longitude, sp.latitude, sp.longitude) > 0.8) {
                out.add(sp)
            }
        }
        for (sf in suffix) {
            val last = out.lastOrNull()
            if (last == null || haversineMeters(last.latitude, last.longitude, sf.latitude, sf.longitude) > 0.8) {
                out.add(sf)
            }
        }
        return out
    }

    fun densifyPoints(points: List<RoutePoint>, stepMeters: Double = 15.0): MutableList<RoutePoint> {
        if (points.size < 2) return points.map { it.copy() }.toMutableList()
        val out = mutableListOf<RoutePoint>()
        for (i in 0 until points.size - 1) {
            val a = points[i]
            val b = points[i + 1]
            out.add(a.copy())
            val d = haversineMeters(a.latitude, a.longitude, b.latitude, b.longitude)
            if (d > stepMeters) {
                val n = max(1, (d / stepMeters).toInt())
                for (k in 1 until n) {
                    val f = k.toDouble() / n.toDouble()
                    out.add(
                        RoutePoint(
                            latitude = a.latitude + (b.latitude - a.latitude) * f,
                            longitude = a.longitude + (b.longitude - a.longitude) * f,
                            altitude = a.altitude + (b.altitude - a.altitude) * f,
                            id = a.id
                        )
                    )
                }
            }
        }
        out.add(points.last().copy())
        return out
    }

    private fun perpDistMeters(p: RoutePoint, a: RoutePoint, b: RoutePoint): Double {
        val cosLat = cos(p.latitude * (Math.PI / 180.0))
        val mPerDeg = 111320.0
        val px = (p.longitude - a.longitude) * cosLat * mPerDeg
        val py = (p.latitude - a.latitude) * mPerDeg
        val bx = (b.longitude - a.longitude) * cosLat * mPerDeg
        val by = (b.latitude - a.latitude) * mPerDeg
        val l2 = bx * bx + by * by
        if (l2 < 1e-6) return sqrt(px * px + py * py)
        val t = ((px * bx + py * by) / l2).coerceIn(0.0, 1.0)
        val dx = px - t * bx
        val dy = py - t * by
        return sqrt(dx * dx + dy * dy)
    }

    fun simplifyPoints(points: List<RoutePoint>, toleranceMeters: Double = 8.0): MutableList<RoutePoint> {
        if (points.size <= 2) return points.map { it.copy() }.toMutableList()
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        for (i in 1 until points.size - 1) {
            if (points[i].name.isNotBlank() || points[i].stickTime > 0) keep[i] = true
        }

        fun dp(start: Int, end: Int) {
            if (end - start <= 1) return
            var maxDist = -1.0
            var maxIdx = -1
            for (i in start + 1 until end) {
                val d = perpDistMeters(points[i], points[start], points[end])
                if (d > maxDist) {
                    maxDist = d
                    maxIdx = i
                }
            }
            if (maxDist > toleranceMeters && maxIdx != -1) {
                keep[maxIdx] = true
                dp(start, maxIdx)
                dp(maxIdx, end)
            }
        }

        var prev = 0
        for (i in 1 until points.size) {
            if (keep[i]) {
                dp(prev, i)
                prev = i
            }
        }
        val res = mutableListOf<RoutePoint>()
        for (i in points.indices) {
            if (keep[i]) res.add(points[i].copy())
        }
        return res
    }

    fun deriveWaypointsFromRoute(route: RouteModel, maxHandles: Int = 12): MutableList<RouteWaypoint> {
        val existing = route.waypoints
        if (existing != null && existing.size >= 2) {
            return existing.map { it.copy() }.toMutableList()
        }
        val pts = route.points
        if (pts.isEmpty()) return mutableListOf()
        if (pts.size == 1) {
            return mutableListOf(RouteWaypoint(pts[0].latitude, pts[0].longitude, pts[0].name, pts[0].stickTime))
        }

        val idChanges = mutableListOf(0)
        for (i in 1 until pts.size) {
            if (pts[i].id != pts[i - 1].id) idChanges.add(i)
        }
        if (idChanges.last() != pts.size - 1) idChanges.add(pts.size - 1)

        if (idChanges.size in 2..maxHandles) {
            return idChanges.map { idx ->
                val p = pts[idx]
                RouteWaypoint(p.latitude, p.longitude, p.name, p.stickTime)
            }.toMutableList()
        }

        val simplified = simplifyPoints(pts, 45.0)
        if (simplified.size <= maxHandles) {
            return simplified.map { RouteWaypoint(it.latitude, it.longitude, it.name, it.stickTime) }.toMutableList()
        }
        val out = mutableListOf<RouteWaypoint>()
        for (k in 0 until maxHandles) {
            val idx = ((k.toDouble() / (maxHandles - 1).toDouble()) * (simplified.size - 1)).roundToInt()
            val p = simplified[idx.coerceIn(0, simplified.size - 1)]
            out.add(RouteWaypoint(p.latitude, p.longitude, p.name, p.stickTime))
        }
        return out
    }

    fun applyGpsJitter(points: List<RoutePoint>, maxMeters: Double = 2.5): MutableList<RoutePoint> {
        if (points.size <= 2) return points.map { it.copy() }.toMutableList()
        val amp = maxMeters.coerceIn(0.5, 25.0)
        val out = points.map { it.copy() }.toMutableList()
        var driftLat = 0.0
        var driftLon = 0.0
        for (i in 1 until out.size - 1) {
            val p = out[i]
            if (p.stickTime > 0 || p.name.isNotBlank()) {
                driftLat *= 0.4
                driftLon *= 0.4
                continue
            }
            driftLat = 0.6 * driftLat + 0.4 * ((rng.nextDouble() * 2.0 - 1.0) * amp)
            driftLon = 0.6 * driftLon + 0.4 * ((rng.nextDouble() * 2.0 - 1.0) * amp)
            val cosLat = max(0.2, cos(p.latitude * (Math.PI / 180.0)))
            p.latitude = Math.round((p.latitude + driftLat / 111320.0) * 1e7) / 1e7
            p.longitude = Math.round((p.longitude + driftLon / (111320.0 * cosLat)) * 1e7) / 1e7
        }
        return out
    }

    fun decodePolyline(encoded: String, precision: Double = 1e6): List<RouteWaypoint> {
        if (encoded.isBlank()) return emptyList()
        val coords = mutableListOf<RouteWaypoint>()
        var idx = 0
        var lat = 0
        var lon = 0
        val len = encoded.length
        while (idx < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                if (idx >= len) break
                b = encoded[idx++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20)
            lat += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            shift = 0
            result = 0
            do {
                if (idx >= len) break
                b = encoded[idx++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20)
            lon += if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)

            coords.add(RouteWaypoint(lat / precision, lon / precision))
        }
        return coords
    }
}
