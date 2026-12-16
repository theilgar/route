package com.marsrut.studio

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.util.Locale
import java.util.Random
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Codec and spatial utility library compatible with Fake Location (.bak), GPX, GeoJSON,
 * Google Maps links, Polyline5/6 geometry, and persisted AppState v1/v2 JSON.
 */
object BakCodec {

    private var lastGenId: Long = 0L
    private val rng = Random()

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
            waypoints = wps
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

    fun suggestedBakFilename(profileName: String): String {
        val mapAz = mapOf(
            'ə' to 'e', 'Ə' to 'E', 'ö' to 'o', 'Ö' to 'O',
            'ü' to 'u', 'Ü' to 'U', 'ğ' to 'g', 'Ğ' to 'G',
            'ç' to 'c', 'Ç' to 'C', 'ş' to 's', 'Ş' to 'S',
            'ı' to 'i', 'İ' to 'I'
        )
        val mapped = buildString {
            for (ch in profileName.trim()) append(mapAz[ch] ?: ch)
        }
        val clean = mapped
            .replace(Regex("[^a-zA-Z0-9._-]+"), "_")
            .trim('_')
            .replace(Regex("\\.bak$", RegexOption.IGNORE_CASE), "")
        return (clean.ifBlank { "data" }) + ".bak"
    }

    fun sanitizeApiKey(raw: String?): String {
        var s = (raw ?: "")
            .replace(Regex("[\u200B-\u200F\u202A-\u202E\uFEFF]"), "")
            .trim()
            .trim('"', '\'', '`')
            .trim()
        val aiMatch = Regex("AIza[0-9A-Za-z_-]{20,}").find(s)
        if (aiMatch != null) return aiMatch.value
        s = s.replace(Regex("^(?:bearer|x-goog-api-key)\\s*[:=]?\\s*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("^(?:key|api_key)\\s*=\\s*", RegexOption.IGNORE_CASE), "")
        return s.replace(Regex("\\s+"), "")
    }

    // --- Distance & Geometry ---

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

    fun formatDistance(meters: Double): String {
        if (!meters.isFinite() || meters < 1.0) return "0 m"
        if (meters < 1000.0) return "${meters.roundToInt()} m"
        return String.format(Locale.US, "%.2f km", meters / 1000.0)
    }

    fun formatDuration(seconds: Double): String {
        if (!seconds.isFinite() || seconds <= 0.0) return "0 dəq"
        val mins = (seconds / 60.0).roundToInt()
        if (mins < 60) return "$mins dəq"
        val h = mins / 60
        val m = mins % 60
        return if (m > 0) "$h s $m dəq" else "$h saat"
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

    fun nearestWaypointIndexInRange(coords: List<RouteWaypoint>, lat: Double, lon: Double, minIdx: Int, maxIdx: Int): Int {
        if (coords.isEmpty()) return 0
        val lo = minIdx.coerceIn(0, coords.size - 1)
        val hi = maxIdx.coerceIn(lo, coords.size - 1)
        val cosLat = cos(lat * (Math.PI / 180.0))
        var bestIdx = lo
        var bestD2 = Double.POSITIVE_INFINITY
        for (i in lo..hi) {
            val dy = coords[i].latitude - lat
            val dx = (coords[i].longitude - lon) * cosLat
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
            normalizePoint(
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
                    normalizePoint(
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
                    normalizePoint(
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
        val builtSpan = buildStitchedPoints(newSpanCoords, pts[s], pts[e]) { _ -> generateId() }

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

    fun reverseRoute(route: RouteModel): RouteModel {
        val copy = cloneRoute(route)
        copy.points.reverse()
        copy.waypoints?.reverse()
        val oldStart = copy.startPoint.copy()
        copy.startPoint = copy.points.firstOrNull()?.copy() ?: copy.endPoint.copy()
        copy.endPoint = copy.points.lastOrNull()?.copy() ?: oldStart
        return syncRouteEndpoints(copy)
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

    fun buildCumulativeDistances(points: List<RoutePoint>): DoubleArray {
        val cum = DoubleArray(max(1, points.size))
        cum[0] = 0.0
        for (i in 1 until points.size) {
            cum[i] = cum[i - 1] + haversineMeters(
                points[i - 1].latitude, points[i - 1].longitude,
                points[i].latitude, points[i].longitude
            )
        }
        return cum
    }

    fun sampleAtDistance(points: List<RoutePoint>, cumDists: DoubleArray, targetMeters: Double): Pair<Double, Double>? {
        if (points.isEmpty()) return null
        if (points.size == 1 || targetMeters <= 0.0) return Pair(points[0].latitude, points[0].longitude)
        val total = cumDists.last()
        if (targetMeters >= total) return Pair(points.last().latitude, points.last().longitude)
        var lo = 0
        var hi = cumDists.size - 1
        while (lo < hi - 1) {
            val mid = (lo + hi) shr 1
            if (cumDists[mid] <= targetMeters) lo = mid else hi = mid
        }
        val d0 = cumDists[lo]
        val d1 = cumDists[hi]
        val frac = if (d1 > d0) (targetMeters - d0) / (d1 - d0) else 0.0
        val lat = points[lo].latitude + (points[hi].latitude - points[lo].latitude) * frac
        val lon = points[lo].longitude + (points[hi].longitude - points[lo].longitude) * frac
        return Pair(lat, lon)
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

    fun parseCoordInput(raw: String?): RouteWaypoint? {
        val s = raw?.trim() ?: return null
        val patterns = listOf(
            Regex("@(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)"),
            Regex("!3d(-?\\d+(?:\\.\\d+)?)!4d(-?\\d+(?:\\.\\d+)?)"),
            Regex("[?&](?:q|ll|query|destination|origin)=(-?\\d+(?:\\.\\d+)?)\\s*(?:,|%2C)\\s*(-?\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE),
            Regex("^(-?\\d+(?:\\.\\d+)?)\\s*[,;\\s]+\\s*(-?\\d+(?:\\.\\d+)?)$")
        )
        for (rx in patterns) {
            val m = rx.find(s) ?: continue
            val lat = m.groupValues[1].toDoubleOrNull()
            val lon = m.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && kotlin.math.abs(lat) <= 90.0 && kotlin.math.abs(lon) <= 180.0) {
                return RouteWaypoint(lat, lon)
            }
        }
        return null
    }

    // --- Fake Location .bak Codec ---

    private fun jsonToPoint(o: JSONObject?, fallbackId: String): RoutePoint {
        if (o == null) return RoutePoint(latitude = 0.0, longitude = 0.0, id = fallbackId)
        return RoutePoint(
            altitude = o.optDouble("altitude", 0.0).takeIf { it.isFinite() } ?: 0.0,
            city = o.optString("city", ""),
            from = o.optInt("from", 0),
            id = o.optString("id", "").ifBlank { fallbackId },
            latitude = o.optDouble("latitude", 0.0).takeIf { it.isFinite() } ?: 0.0,
            longitude = o.optDouble("longitude", 0.0).takeIf { it.isFinite() } ?: 0.0,
            stability = o.optInt("stability", 0),
            stickTime = o.optInt("stickTime", 0),
            name = o.optString("name", ""),
            address = o.optString("address", ""),
            country = o.optString("country", "")
        )
    }

    private fun pointToJson(p: RoutePoint, fallbackId: String): JSONObject {
        val o = JSONObject()
        o.put("altitude", if (p.altitude.isFinite()) p.altitude else 0.0)
        o.put("city", p.city)
        o.put("from", p.from)
        o.put("id", p.id.ifBlank { fallbackId })
        o.put("latitude", p.latitude)
        o.put("longitude", p.longitude)
        o.put("stability", p.stability)
        o.put("stickTime", p.stickTime)
        if (p.name.isNotEmpty()) o.put("name", p.name)
        if (p.address.isNotEmpty()) o.put("address", p.address)
        if (p.country.isNotEmpty()) o.put("country", p.country)
        return o
    }

    private fun jsonToRoute(o: JSONObject?, indexHint: Int): RouteModel? {
        if (o == null) return null
        val rid = o.optString("id", "").ifBlank { generateId(indexHint) }
        val pts = mutableListOf<RoutePoint>()
        val rawPts = o.optJSONArray("points")
        if (rawPts != null) {
            for (i in 0 until rawPts.length()) {
                val po = rawPts.optJSONObject(i) ?: continue
                val lat = po.optDouble("latitude", Double.NaN)
                val lon = po.optDouble("longitude", Double.NaN)
                if (lat.isFinite() && lon.isFinite()) {
                    pts.add(jsonToPoint(po, rid))
                }
            }
        }
        val rawStart = o.optJSONObject("startPoint")
        val rawEnd = o.optJSONObject("endPoint")
        if (pts.isEmpty() && rawStart != null && rawStart.optDouble("latitude", Double.NaN).isFinite()) {
            pts.add(jsonToPoint(rawStart, rid))
        }
        if (pts.size == 1 && rawEnd != null && rawEnd.optDouble("latitude", Double.NaN).isFinite()) {
            val ep = jsonToPoint(rawEnd, rid)
            if (ep.latitude != pts[0].latitude || ep.longitude != pts[0].longitude) pts.add(ep)
        }
        val startPoint = if (rawStart != null && rawStart.optDouble("latitude", Double.NaN).isFinite()) {
            jsonToPoint(rawStart, rid)
        } else {
            pts.firstOrNull()?.copyPoint(rid) ?: RoutePoint(latitude = 40.4093, longitude = 49.8671, id = rid)
        }
        val endPoint = if (rawEnd != null && rawEnd.optDouble("latitude", Double.NaN).isFinite()) {
            jsonToPoint(rawEnd, rid)
        } else {
            pts.lastOrNull()?.copyPoint(rid) ?: startPoint.copyPoint(rid)
        }
        if (pts.isNotEmpty()) {
            if (pts[0].name.isBlank() && startPoint.name.isNotBlank()) pts[0].name = startPoint.name
            if (pts.last().name.isBlank() && endPoint.name.isNotBlank()) pts.last().name = endPoint.name
        }
        val wpsJson = o.optJSONArray("_waypoints")
        val wps = if (wpsJson != null) {
            val list = mutableListOf<RouteWaypoint>()
            for (i in 0 until wpsJson.length()) {
                val wo = wpsJson.optJSONObject(i) ?: continue
                val lat = wo.optDouble("latitude", Double.NaN)
                val lon = wo.optDouble("longitude", Double.NaN)
                if (lat.isFinite() && lon.isFinite()) {
                    list.add(RouteWaypoint(lat, lon, wo.optString("name", ""), wo.optInt("stickTime", 0)))
                }
            }
            list.takeIf { it.size >= 2 }
        } else null

        return RouteModel(
            id = rid,
            name = o.optString("name", "").trim().ifBlank { "Adsız Marşrut" },
            stability = o.optInt("stability", 0),
            stickTime = o.optInt("stickTime", 0),
            startPoint = startPoint,
            endPoint = endPoint,
            points = pts,
            waypoints = wps
        )
    }

    private fun routeToBakJson(route: RouteModel, includeInternalWaypoints: Boolean = false): JSONObject {
        syncRouteEndpoints(route)
        val ptsArr = JSONArray()
        for (p in route.points) ptsArr.put(pointToJson(p, route.id))
        val out = JSONObject()
        out.put("endPoint", pointToJson(route.endPoint, route.id))
        out.put("id", route.id)
        out.put("name", route.name.ifBlank { "Marşrut" })
        out.put("points", ptsArr)
        out.put("stability", route.stability)
        out.put("startPoint", pointToJson(route.startPoint, route.id))
        out.put("stickTime", route.stickTime)
        if (includeInternalWaypoints && route.waypoints != null) {
            val wpsArr = JSONArray()
            for (w in route.waypoints!!) {
                wpsArr.put(JSONObject().apply {
                    put("latitude", w.latitude)
                    put("longitude", w.longitude)
                    put("name", w.name)
                    put("stickTime", w.stickTime)
                })
            }
            out.put("_waypoints", wpsArr)
        }
        return out
    }

    private fun headerFromJson(h: JSONObject?): RouteHeader {
        if (h == null) return RouteHeader()
        return RouteHeader(
            appPackageName = h.optString("AppPackageName", "com.marsrut.studio"),
            appVersionCode = h.optString("AppVersionCode", "25"),
            appVersionName = h.optString("AppVersionName", "2.3.0"),
            language = h.optString("Language", "az"),
            version = h.optString("Version", "1.1")
        )
    }

    private fun headerToJson(h: RouteHeader): JSONObject = JSONObject().apply {
        put("AppPackageName", h.appPackageName)
        put("AppVersionCode", h.appVersionCode)
        put("AppVersionName", h.appVersionName)
        put("Language", h.language)
        put("Version", h.version)
    }

    private fun settingsFromJson(rb: JSONObject?): SimProfileSettings {
        if (rb == null) return SimProfileSettings()
        val flt = rb.optBoolean("mock_floating_speed", true)
        val prof = rb.optString("speed_profile", if (flt) "city" else "fixed")
            .let { if (it in listOf("city", "dynamic", "walk", "fixed")) it else "city" }
        val defCorner = prof != "fixed"
        val defCornerPct = when (prof) { "dynamic" -> 65; "walk" -> 30; "fixed" -> 0; else -> 55 }
        val defBoostPct = when (prof) { "dynamic" -> 25; "walk" -> 8; "fixed" -> 0; else -> 15 }
        val defWavePct = when (prof) { "dynamic" -> 14; "walk" -> 12; "fixed" -> 0; else -> 10 }
        return SimProfileSettings(
            workingSpeed = rb.optDouble("working_speed", 30.0).takeIf { it.isFinite() } ?: 30.0,
            mockStrideFrequency = rb.optDouble("mock_stride_frequency", 2.5).takeIf { it.isFinite() } ?: 2.5,
            mockFloatingSpeed = flt,
            isMockStep = rb.optBoolean("is_mock_step", false),
            mockRepeatCount = rb.optInt("mock_repeat_count", -1),
            mockRepeatInterval = rb.optInt("mock_repeat_interval", 0),
            speedProfile = prof,
            cornerSlowdown = rb.optBoolean("corner_slowdown", defCorner),
            cornerSlowdownPct = rb.optInt("corner_slowdown_pct", defCornerPct).coerceIn(0, 80),
            straightBoost = rb.optBoolean("straight_boost", defCorner),
            straightBoostPct = rb.optInt("straight_boost_pct", defBoostPct).coerceIn(0, 40),
            naturalWavePct = rb.optInt("natural_wave_pct", defWavePct).coerceIn(0, 30)
        )
    }

    fun parseBakText(text: String, fileName: String = "data.bak", uriStr: String = ""): ImportedBundle {
        val parsed = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("JSON oxuna bilmədi: fayl etibarlı .bak deyil.")
        }
        val dataObj = parsed.optJSONObject("data")
        val routeBlock = dataObj?.optJSONObject("route")
            ?: throw IllegalArgumentException("Bu faylda marşrut strukturu (data.route) tapılmadı.")

        val header = headerFromJson(parsed.optJSONObject("header"))
        val settings = settingsFromJson(routeBlock)

        val extraData = mutableMapOf<String, Any>()
        val dataKeys = dataObj.keys()
        while (dataKeys.hasNext()) {
            val k = dataKeys.next()
            if (k != "route") extraData[k] = dataObj.get(k)
        }

        val knownRouteKeys = setOf(
            "history_route", "current_route",
            "working_speed", "mock_stride_frequency", "mock_floating_speed",
            "is_mock_step", "mock_repeat_count", "mock_repeat_interval"
        )
        val extraRouteKeys = mutableMapOf<String, Any>()
        val rbKeys = routeBlock.keys()
        while (rbKeys.hasNext()) {
            val k = rbKeys.next()
            if (k !in knownRouteKeys) extraRouteKeys[k] = routeBlock.get(k)
        }

        val routes = mutableListOf<RouteModel>()
        val byId = linkedMapOf<String, RouteModel>()
        val historyList = routeBlock.optJSONArray("history_route")
        if (historyList != null) {
            for (i in 0 until historyList.length()) {
                val r = jsonToRoute(historyList.optJSONObject(i), i) ?: continue
                if (byId.containsKey(r.id)) r.id = generateId(i + 100)
                byId[r.id] = r
                routes.add(r)
            }
        }

        var activeRouteId: String? = null
        val curObj = routeBlock.optJSONObject("current_route")
        if (curObj != null) {
            val cr = jsonToRoute(curObj, routes.size + 1)
            if (cr != null) {
                val existing = byId[cr.id]
                if (existing != null) {
                    if (cr.points.size >= existing.points.size) {
                        val idx = routes.indexOf(existing)
                        if (idx != -1) routes[idx] = cr
                        byId[cr.id] = cr
                    }
                    activeRouteId = cr.id
                } else {
                    byId[cr.id] = cr
                    routes.add(0, cr)
                    activeRouteId = cr.id
                }
            }
        }
        if (activeRouteId == null && routes.isNotEmpty()) activeRouteId = routes[0].id

        return ImportedBundle(
            kind = "bak",
            fileName = fileName,
            uriStr = uriStr,
            routes = routes,
            header = header,
            settings = settings,
            extraData = extraData,
            extraRouteKeys = extraRouteKeys,
            activeRouteId = activeRouteId
        )
    }

    fun parseFlexibleRouteJson(text: String, fileName: String = "route.json"): ImportedBundle {
        val trimmed = text.trim()
        val wrappedJson = when {
            trimmed.startsWith("[") -> {
                val arr = JSONArray(trimmed)
                JSONObject().put("data", JSONObject().put("route", JSONObject().put("history_route", arr))).toString()
            }
            trimmed.startsWith("{") -> {
                val obj = JSONObject(trimmed)
                val hasDataRoute = obj.optJSONObject("data")?.optJSONObject("route") != null
                when {
                    hasDataRoute -> trimmed
                    obj.has("history_route") || obj.has("current_route") || obj.has("working_speed") ->
                        JSONObject().put("data", JSONObject().put("route", obj)).toString()
                    obj.has("points") ->
                        JSONObject().put("data", JSONObject().put("route", JSONObject().put("history_route", JSONArray().put(obj)))).toString()
                    else -> trimmed
                }
            }
            else -> throw IllegalArgumentException("Marşrut məlumatı etibarlı JSON deyil.")
        }
        return parseBakText(wrappedJson, fileName = fileName, uriStr = "")
    }

    fun buildBakText(workspace: ProfileWorkspace, customRoutes: List<RouteModel>? = null, customActiveId: String? = null): String {
        val list = customRoutes ?: workspace.routes
        val exportedHistory = JSONArray()
        for (r in list) exportedHistory.put(routeToBakJson(r, false))

        val aid = customActiveId ?: workspace.activeRouteId ?: workspace.selectedRouteId
        val activeObj = list.firstOrNull { it.id == aid } ?: list.firstOrNull()
        val routeBlock = JSONObject()
        for ((k, v) in workspace.extraRouteKeys) routeBlock.put(k, v)
        routeBlock.put("history_route", exportedHistory)
        routeBlock.put("mock_stride_frequency", workspace.settings.mockStrideFrequency)
        routeBlock.put("working_speed", workspace.settings.workingSpeed)
        routeBlock.put("mock_floating_speed", workspace.settings.mockFloatingSpeed)
        routeBlock.put("is_mock_step", workspace.settings.isMockStep)
        routeBlock.put("mock_repeat_count", workspace.settings.mockRepeatCount)
        routeBlock.put("mock_repeat_interval", workspace.settings.mockRepeatInterval)
        routeBlock.put("speed_profile", workspace.settings.speedProfile)
        routeBlock.put("corner_slowdown", workspace.settings.cornerSlowdown)
        routeBlock.put("corner_slowdown_pct", workspace.settings.cornerSlowdownPct)
        routeBlock.put("straight_boost", workspace.settings.straightBoost)
        routeBlock.put("straight_boost_pct", workspace.settings.straightBoostPct)
        routeBlock.put("natural_wave_pct", workspace.settings.naturalWavePct)
        if (activeObj != null) {
            routeBlock.put("current_route", routeToBakJson(activeObj, false))
        }

        val dataObj = JSONObject()
        for ((k, v) in workspace.extraData) dataObj.put(k, v)
        dataObj.put("route", routeBlock)

        return JSONObject().apply {
            put("header", headerToJson(workspace.header))
            put("data", dataObj)
        }.toString()
    }

    // --- GPX / GeoJSON Codecs ---

    private fun escapeXml(str: String): String = str
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    fun buildGpxText(routes: List<RouteModel>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"MarsrutStudiyasi\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (r in routes) {
            if (r.points.isEmpty()) continue
            sb.append("  <trk>\n")
            sb.append("    <name>${escapeXml(r.name)}</name>\n")
            sb.append("    <trkseg>\n")
            for (p in r.points) {
                sb.append("      <trkpt lat=\"${p.latitude}\" lon=\"${p.longitude}\"><ele>${p.altitude}</ele></trkpt>\n")
            }
            sb.append("    </trkseg>\n")
            sb.append("  </trk>\n")
        }
        sb.append("</gpx>")
        return sb.toString()
    }

    fun parseGpxText(xmlText: String, fallbackName: String = "GPX"): MutableList<RouteModel> {
        val factory = DocumentBuilderFactory.newInstance()
        factory.isNamespaceAware = false
        val doc = try {
            factory.newDocumentBuilder().parse(InputSource(StringReader(xmlText)))
        } catch (e: Exception) {
            throw IllegalArgumentException("GPX faylı oxuna bilmədi.")
        }
        val routes = mutableListOf<RouteModel>()

        val trks = doc.getElementsByTagName("trk")
        for (i in 0 until trks.length) {
            val trk = trks.item(i) as? Element ?: continue
            val nameEl = trk.getElementsByTagName("name").item(0)
            val name = nameEl?.textContent?.trim()?.takeIf { it.isNotEmpty() }
                ?: "${fallbackName.ifBlank { "GPX Marşrut" }} ${i + 1}"
            val trkpts = trk.getElementsByTagName("trkpt")
            val pts = mutableListOf<RoutePoint>()
            for (j in 0 until trkpts.length) {
                val pt = trkpts.item(j) as? Element ?: continue
                val lat = pt.getAttribute("lat").toDoubleOrNull()
                val lon = pt.getAttribute("lon").toDoubleOrNull()
                if (lat != null && lon != null && lat.isFinite() && lon.isFinite()) {
                    val ele = pt.getElementsByTagName("ele").item(0)?.textContent?.toDoubleOrNull() ?: 0.0
                    pts.add(RoutePoint(latitude = lat, longitude = lon, altitude = ele, id = generateId(i * 1000 + j)))
                }
            }
            if (pts.isNotEmpty()) routes.add(createEmptyRoute(name, pts, idOffset = i))
        }

        if (routes.isEmpty()) {
            val rtes = doc.getElementsByTagName("rte")
            for (i in 0 until rtes.length) {
                val rte = rtes.item(i) as? Element ?: continue
                val name = rte.getElementsByTagName("name").item(0)?.textContent?.trim()?.takeIf { it.isNotEmpty() }
                    ?: "${fallbackName.ifBlank { "GPX Marşrut" }} ${i + 1}"
                val rtepts = rte.getElementsByTagName("rtept")
                val pts = mutableListOf<RoutePoint>()
                for (j in 0 until rtepts.length) {
                    val pt = rtepts.item(j) as? Element ?: continue
                    val lat = pt.getAttribute("lat").toDoubleOrNull()
                    val lon = pt.getAttribute("lon").toDoubleOrNull()
                    if (lat != null && lon != null) {
                        pts.add(RoutePoint(latitude = lat, longitude = lon, id = generateId(i * 1000 + j)))
                    }
                }
                if (pts.isNotEmpty()) routes.add(createEmptyRoute(name, pts, idOffset = i))
            }
        }

        if (routes.isEmpty()) {
            val wpts = doc.getElementsByTagName("wpt")
            val pts = mutableListOf<RoutePoint>()
            for (j in 0 until wpts.length) {
                val pt = wpts.item(j) as? Element ?: continue
                val lat = pt.getAttribute("lat").toDoubleOrNull()
                val lon = pt.getAttribute("lon").toDoubleOrNull()
                val nm = pt.getElementsByTagName("name").item(0)?.textContent?.trim() ?: ""
                if (lat != null && lon != null) pts.add(RoutePoint(latitude = lat, longitude = lon, name = nm, id = generateId(j)))
            }
            if (pts.isNotEmpty()) routes.add(createEmptyRoute(fallbackName.ifBlank { "GPX Marşrut" }, pts))
        }

        if (routes.isEmpty()) throw IllegalArgumentException("GPX faylında marşrut nöqtələri tapılmadı.")
        return routes
    }

    fun buildGeoJsonText(routes: List<RouteModel>): String {
        val features = JSONArray()
        for (r in routes) {
            if (r.points.isEmpty()) continue
            val coords = JSONArray()
            for (p in r.points) coords.put(JSONArray().put(p.longitude).put(p.latitude))
            features.put(JSONObject().apply {
                put("type", "Feature")
                put("properties", JSONObject().apply {
                    put("id", r.id)
                    put("name", r.name)
                    put("pointCount", r.points.size)
                    put("distanceMeters", routeDistanceMeters(r.points).roundToInt())
                })
                put("geometry", JSONObject().apply {
                    put("type", "LineString")
                    put("coordinates", coords)
                })
            })
        }
        return JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }.toString(2)
    }

    fun parseGeoJsonText(text: String, fallbackName: String = "GeoJSON"): MutableList<RouteModel> {
        val gj = try {
            JSONObject(text)
        } catch (e: Exception) {
            throw IllegalArgumentException("GeoJSON oxuna bilmədi.")
        }
        val featuresList = mutableListOf<JSONObject>()
        when (gj.optString("type")) {
            "FeatureCollection" -> {
                val arr = gj.optJSONArray("features")
                if (arr != null) for (i in 0 until arr.length()) arr.optJSONObject(i)?.let { featuresList.add(it) }
            }
            "Feature" -> featuresList.add(gj)
            else -> featuresList.add(JSONObject().put("type", "Feature").put("geometry", gj))
        }

        val routes = mutableListOf<RouteModel>()
        featuresList.forEachIndexed { idx, f ->
            val g = f.optJSONObject("geometry") ?: return@forEachIndexed
            val baseName = f.optJSONObject("properties")?.optString("name", "")?.takeIf { it.isNotBlank() }
                ?: "${fallbackName.ifBlank { "GeoJSON" }} ${idx + 1}"

            fun extractLine(arr: JSONArray?, suffix: String = "") {
                if (arr == null) return
                val pts = mutableListOf<RoutePoint>()
                for (i in 0 until arr.length()) {
                    val pair = arr.optJSONArray(i) ?: continue
                    val lon = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    val alt = if (pair.length() > 2) pair.optDouble(2, 0.0) else 0.0
                    if (lat.isFinite() && lon.isFinite()) {
                        pts.add(RoutePoint(latitude = lat, longitude = lon, altitude = alt, id = generateId(idx * 1000 + i)))
                    }
                }
                if (pts.isNotEmpty()) {
                    routes.add(createEmptyRoute(if (suffix.isNotEmpty()) "$baseName ($suffix)" else baseName, pts, idOffset = idx))
                }
            }

            when (g.optString("type")) {
                "LineString" -> extractLine(g.optJSONArray("coordinates"))
                "MultiLineString" -> {
                    val lines = g.optJSONArray("coordinates")
                    if (lines != null) {
                        for (li in 0 until lines.length()) extractLine(lines.optJSONArray(li), "${li + 1}")
                    }
                }
            }
        }
        if (routes.isEmpty()) throw IllegalArgumentException("GeoJSON daxilində LineString marşrut tapılmadı.")
        return routes
    }

    // --- AppState Workspace Persistence (Backward compatible with v1.x/v1.6.x JSON) ---

    private fun parseProfileFromJson(p: JSONObject, idx: Int): ProfileWorkspace {
        val rawName = p.optString("name", "Əsas Profil").trim().ifBlank { "Əsas Profil" }
        val defBak = if (rawName == "Əsas Profil") "data.bak" else suggestedBakFilename(rawName)
        val routes = mutableListOf<RouteModel>()
        val rArr = p.optJSONArray("routes")
        if (rArr != null) {
            for (i in 0 until rArr.length()) jsonToRoute(rArr.optJSONObject(i), i)?.let { routes.add(it) }
        }
        val extraData = mutableMapOf<String, Any>()
        p.optJSONObject("extraData")?.let { ed ->
            val ks = ed.keys()
            while (ks.hasNext()) { val k = ks.next(); extraData[k] = ed.get(k) }
        }
        val extraRouteKeys = mutableMapOf<String, Any>()
        p.optJSONObject("extraRouteKeys")?.let { er ->
            val ks = er.keys()
            while (ks.hasNext()) { val k = ks.next(); extraRouteKeys[k] = er.get(k) }
        }
        return ProfileWorkspace(
            id = p.optString("id", "").ifBlank { generateId(idx + 1) },
            name = rawName,
            header = headerFromJson(p.optJSONObject("header")),
            settings = settingsFromJson(p.optJSONObject("settings")),
            extraData = extraData,
            extraRouteKeys = extraRouteKeys,
            routes = routes,
            activeRouteId = p.optString("activeRouteId", "").ifBlank { null },
            selectedRouteId = p.optString("selectedRouteId", "").ifBlank { null },
            lastBakName = p.optString("lastBakName", defBak).ifBlank { defBak },
            lastBakUri = p.optString("lastBakUri", "")
        )
    }

    private fun profileToJson(p: ProfileWorkspace): JSONObject {
        val routesArr = JSONArray()
        for (r in p.routes) routesArr.put(routeToBakJson(r, true))
        val edObj = JSONObject().apply { for ((k, v) in p.extraData) put(k, v) }
        val erObj = JSONObject().apply { for ((k, v) in p.extraRouteKeys) put(k, v) }
        return JSONObject().apply {
            put("id", p.id)
            put("name", p.name)
            put("header", headerToJson(p.header))
            put("settings", JSONObject().apply {
                put("working_speed", p.settings.workingSpeed)
                put("mock_stride_frequency", p.settings.mockStrideFrequency)
                put("mock_floating_speed", p.settings.mockFloatingSpeed)
                put("is_mock_step", p.settings.isMockStep)
                put("mock_repeat_count", p.settings.mockRepeatCount)
                put("mock_repeat_interval", p.settings.mockRepeatInterval)
                put("speed_profile", p.settings.speedProfile)
                put("corner_slowdown", p.settings.cornerSlowdown)
                put("corner_slowdown_pct", p.settings.cornerSlowdownPct)
                put("straight_boost", p.settings.straightBoost)
                put("straight_boost_pct", p.settings.straightBoostPct)
                put("natural_wave_pct", p.settings.naturalWavePct)
            })
            put("extraData", edObj)
            put("extraRouteKeys", erObj)
            put("routes", routesArr)
            put("activeRouteId", p.activeRouteId ?: JSONObject.NULL)
            put("selectedRouteId", p.selectedRouteId ?: JSONObject.NULL)
            put("lastBakName", p.lastBakName)
            put("lastBakUri", p.lastBakUri)
        }
    }

    private fun uiFromJson(u: JSONObject?): UiConfig {
        if (u == null) return UiConfig()
        val theme = if (u.optString("theme", "dark") == "light") "light" else "dark"
        val prov = u.optString("provider", "google").let { if (it in listOf("google", "carto", "osm")) it else "google" }
        var layer = u.optString("layer", "dark")
        var lv = u.optInt("layerVersion", 5)
        if (lv != 5) {
            if (layer != "sat") layer = if (theme == "dark") "dark" else "street"
            lv = 5
        }
        if (layer !in listOf("street", "sat", "dark")) layer = if (theme == "dark") "dark" else "street"
        var gm = u.optString("geminiModel", "auto")
        if (gm.isBlank() || gm == "gemini-2.0-flash") gm = "auto"
        val eng = u.optString("routeEngine", "auto").let { if (it in listOf("auto", "osrm", "valhalla", "google")) it else "auto" }
        return UiConfig(
            theme = theme,
            provider = prov,
            layer = layer,
            layerVersion = lv,
            cardCollapsed = u.optBoolean("cardCollapsed", false),
            geminiKey = sanitizeApiKey(u.optString("geminiKey", "")),
            geminiModel = gm,
            routeEngine = eng,
            googleRoutesKey = sanitizeApiKey(u.optString("googleRoutesKey", ""))
        )
    }

    fun loadAppStateJson(jsonStr: String?): AppState {
        val defaultProf = ProfileWorkspace(id = generateId(1), name = "Əsas Profil", lastBakName = "data.bak")
        if (jsonStr.isNullOrBlank()) {
            return AppState(version = 2, activeProfileId = defaultProf.id, profiles = mutableListOf(defaultProf))
        }
        return try {
            val parsed = JSONObject(jsonStr)
            val ui = uiFromJson(parsed.optJSONObject("ui"))
            val profiles = mutableListOf<ProfileWorkspace>()
            val pArr = parsed.optJSONArray("profiles")
            if (parsed.optInt("version", 1) == 2 && pArr != null && pArr.length() > 0) {
                for (i in 0 until pArr.length()) {
                    pArr.optJSONObject(i)?.let { profiles.add(parseProfileFromJson(it, i)) }
                }
            } else if (parsed.has("routes")) {
                val legacyName = parsed.optString("lastBakName", "").replace(Regex("\\.bak$", RegexOption.IGNORE_CASE), "").trim().ifBlank { "Əsas Profil" }
                parsed.put("name", legacyName)
                profiles.add(parseProfileFromJson(parsed, 0))
            }
            if (profiles.isEmpty()) profiles.add(defaultProf)
            val reqAct = parsed.optString("activeProfileId", "")
            val actId = profiles.firstOrNull { it.id == reqAct }?.id ?: profiles[0].id
            AppState(version = 2, activeProfileId = actId, profiles = profiles, ui = ui)
        } catch (e: Exception) {
            AppState(version = 2, activeProfileId = defaultProf.id, profiles = mutableListOf(defaultProf))
        }
    }

    fun serializeAppStateJson(state: AppState): String {
        val arr = JSONArray()
        for (p in state.profiles) arr.put(profileToJson(p))
        return JSONObject().apply {
            put("version", 2)
            put("activeProfileId", state.activeProfileId)
            put("profiles", arr)
            put("ui", JSONObject().apply {
                put("theme", state.ui.theme)
                put("provider", state.ui.provider)
                put("layer", state.ui.layer)
                put("layerVersion", state.ui.layerVersion)
                put("cardCollapsed", state.ui.cardCollapsed)
                put("geminiKey", state.ui.geminiKey)
                put("geminiModel", state.ui.geminiModel)
                put("routeEngine", state.ui.routeEngine)
                put("googleRoutesKey", state.ui.googleRoutesKey)
            })
        }.toString()
    }
}
