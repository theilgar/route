package com.marsrut.studio

import org.json.JSONArray
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.StandardCharsets
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/** Structured HTTP response wrapper used across routing, search, and Gemini clients. */
data class HttpResult(
    val statusCode: Int,
    val body: String,
    val error: String = ""
) {
    val isSuccess: Boolean get() = statusCode in 200..299
}

/** Exception raised when an external API rejects credentials, quota, or payload. */
class ApiServiceException(message: String, val isAuthError: Boolean = false) : RuntimeException(message)

/** Parsed Gemini API failure details. */
data class GeminiApiError(
    val statusCode: Int,
    val messageAz: String,
    val rawMessage: String,
    val isKeyError: Boolean,
    val isQuotaError: Boolean,
    val isModelNotFound: Boolean
)

/** Result of live Gemini API key verification. */
data class GeminiVerifyResult(
    val ok: Boolean,
    val messageAz: String,
    val models: List<String> = emptyList(),
    val recommendedModel: String = ""
)

/** Result returned from AI multi-route planner. */
data class AiPlanResult(
    val summary: String,
    val usedModel: String,
    val routes: List<RouteModel>
)

/**
 * Pure Kotlin HTTP routing, geocoding, and Gemini AI planning engine.
 * Designed for background execution off the Android main thread.
 */
object NetworkEngines {
    private const val USER_AGENT = "MarsrutStudiyasi/2.0 (Android Native)"
    private const val CONNECT_TIMEOUT_MS = 12_000
    private const val READ_TIMEOUT_MS = 18_000

    private val routingPool = Executors.newFixedThreadPool(4)

    fun httpGet(urlStr: String, headers: Map<String, String> = emptyMap(), timeoutMs: Int = READ_TIMEOUT_MS): HttpResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Accept", "application/json")
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            readHttpResponse(conn)
        } catch (e: Exception) {
            HttpResult(0, "", e.message ?: "Şəbəkə xətası")
        } finally {
            conn?.disconnect()
        }
    }

    fun httpPostJson(
        urlStr: String,
        jsonBody: String,
        headers: Map<String, String> = emptyMap(),
        timeoutMs: Int = READ_TIMEOUT_MS
    ): HttpResult {
        var conn: HttpURLConnection? = null
        return try {
            val url = URL(urlStr)
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                doOutput = true
                connectTimeout = CONNECT_TIMEOUT_MS
                readTimeout = timeoutMs
                setRequestProperty("User-Agent", USER_AGENT)
                setRequestProperty("Content-Type", "application/json; charset=UTF-8")
                setRequestProperty("Accept", "application/json")
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            OutputStreamWriter(conn.outputStream, StandardCharsets.UTF_8).use { writer ->
                writer.write(jsonBody)
                writer.flush()
            }
            readHttpResponse(conn)
        } catch (e: Exception) {
            HttpResult(0, "", e.message ?: "Şəbəkə xətası")
        } finally {
            conn?.disconnect()
        }
    }

    private fun readHttpResponse(conn: HttpURLConnection): HttpResult {
        val code = conn.responseCode
        val stream = if (code in 200..299) conn.inputStream else conn.errorStream
        val body = if (stream != null) {
            BufferedReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { it.readText() }
        } else {
            ""
        }
        return HttpResult(code, body)
    }

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, StandardCharsets.UTF_8.name())

    private fun sampleSubWaypoints(waypoints: List<RouteWaypoint>, maxPoints: Int = 25): List<RouteWaypoint> {
        if (waypoints.size <= maxPoints) return waypoints
        val result = mutableListOf(waypoints.first())
        val step = (waypoints.size - 1).toDouble() / (maxPoints - 1)
        for (i in 1 until (maxPoints - 1)) {
            val idx = (i * step).roundToInt().coerceIn(1, waypoints.size - 2)
            result.add(waypoints[idx])
        }
        result.add(waypoints.last())
        return result
    }

    // ---------------------------------------------------------------------
    // OSRM Routing
    // ---------------------------------------------------------------------

    fun fetchOsrmCandidates(
        waypoints: List<RouteWaypoint>,
        profile: TransportProfile,
        wantAlternatives: Boolean = true
    ): List<RouteCandidate> {
        if (waypoints.size < 2 || profile == TransportProfile.STRAIGHT) return emptyList()
        val sampled = sampleSubWaypoints(waypoints, 25)
        val coordStr = sampled.joinToString(";") { "${it.longitude},${it.latitude}" }
        val altParam = if (wantAlternatives && sampled.size <= 4) "true" else "false"
        val baseUrls = when (profile) {
            TransportProfile.FOOT -> listOf("https://routing.openstreetmap.de/routed-foot/route/v1/driving")
            TransportProfile.BIKE -> listOf("https://routing.openstreetmap.de/routed-bike/route/v1/driving")
            TransportProfile.CAR -> listOf(
                "https://router.project-osrm.org/route/v1/driving",
                "https://routing.openstreetmap.de/routed-car/route/v1/driving"
            )
            TransportProfile.STRAIGHT -> emptyList()
        }

        for (base in baseUrls) {
            val url = "$base/$coordStr?overview=full&geometries=geojson&alternatives=$altParam"
            val res = httpGet(url)
            if (!res.isSuccess || res.body.isBlank()) continue
            val parsed = parseOsrmRoutesJson(res.body, profile)
            if (parsed.isNotEmpty()) return parsed
        }
        return emptyList()
    }

    internal fun parseOsrmRoutesJson(rawJson: String, profile: TransportProfile): List<RouteCandidate> {
        return try {
            val root = JSONObject(rawJson)
            if (root.optString("code") != "Ok") return emptyList()
            val arr = root.optJSONArray("routes") ?: return emptyList()
            val out = mutableListOf<RouteCandidate>()
            val modeTag = if (profile == TransportProfile.CAR) "OSRM" else "OSRM ${profile.labelAz}"
            for (i in 0 until arr.length()) {
                val r = arr.optJSONObject(i) ?: continue
                val geom = r.optJSONObject("geometry") ?: continue
                val coordsArr = geom.optJSONArray("coordinates") ?: continue
                val pts = mutableListOf<RouteWaypoint>()
                for (j in 0 until coordsArr.length()) {
                    val pair = coordsArr.optJSONArray(j) ?: continue
                    if (pair.length() < 2) continue
                    val lon = pair.optDouble(0, Double.NaN)
                    val lat = pair.optDouble(1, Double.NaN)
                    if (!lat.isNaN() && !lon.isNaN()) {
                        pts.add(RouteWaypoint(lat, lon))
                    }
                }
                if (pts.size < 2) continue
                val dist = r.optDouble("distance", RouteGeometry.coordsDistanceMeters(pts))
                val dur = r.optDouble("duration", 0.0)
                val label = if (i == 0) "$modeTag Əsas" else "$modeTag Alt $i"
                out.add(RouteCandidate(label = label, sourceName = "OSRM", distanceMeters = dist, durationSec = dur, coords = pts))
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    fun fetchOsrmTrip(waypoints: List<RouteWaypoint>, profile: TransportProfile): RouteCandidate? {
        if (waypoints.size < 3 || profile == TransportProfile.STRAIGHT) return null
        val sampled = sampleSubWaypoints(waypoints, 15)
        val coordStr = sampled.joinToString(";") { "${it.longitude},${it.latitude}" }
        val baseUrl = when (profile) {
            TransportProfile.FOOT -> "https://routing.openstreetmap.de/routed-foot/trip/v1/driving"
            TransportProfile.BIKE -> "https://routing.openstreetmap.de/routed-bike/trip/v1/driving"
            else -> "https://router.project-osrm.org/trip/v1/driving"
        }
        val url = "$baseUrl/$coordStr?source=first&destination=last&roundtrip=false&overview=full&geometries=geojson"
        val res = httpGet(url)
        if (!res.isSuccess || res.body.isBlank()) return null
        return try {
            val root = JSONObject(res.body)
            if (root.optString("code") != "Ok") return null
            val trips = root.optJSONArray("trips") ?: return null
            val trip = trips.optJSONObject(0) ?: return null
            val coordsArr = trip.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return null
            val pts = mutableListOf<RouteWaypoint>()
            for (i in 0 until coordsArr.length()) {
                val pair = coordsArr.optJSONArray(i) ?: continue
                if (pair.length() < 2) continue
                val lon = pair.optDouble(0, Double.NaN)
                val lat = pair.optDouble(1, Double.NaN)
                if (!lat.isNaN() && !lon.isNaN()) pts.add(RouteWaypoint(lat, lon))
            }
            if (pts.size < 2) return null

            val wpArray = root.optJSONArray("waypoints")
            val reorderedWps = if (wpArray != null && wpArray.length() == sampled.size) {
                val indexed = mutableListOf<Pair<Int, RouteWaypoint>>()
                for (i in 0 until sampled.size) {
                    val order = wpArray.optJSONObject(i)?.optInt("waypoint_index", i) ?: i
                    indexed.add(order to sampled[i])
                }
                indexed.sortedBy { it.first }.map { it.second }
            } else {
                sampled
            }

            RouteCandidate(
                label = "Sıralı Dayancaq",
                sourceName = "OSRM Trip",
                distanceMeters = trip.optDouble("distance", RouteGeometry.coordsDistanceMeters(pts)),
                durationSec = trip.optDouble("duration", 0.0),
                coords = pts,
                waypoints = reorderedWps
            )
        } catch (_: Exception) {
            null
        }
    }

    // ---------------------------------------------------------------------
    // Valhalla Routing (Shortest / Avoid Highways / Alternates)
    // ---------------------------------------------------------------------

    fun fetchValhallaCandidates(
        waypoints: List<RouteWaypoint>,
        profile: TransportProfile,
        strategy: RouteStrategy,
        wantAlternatives: Boolean = true
    ): List<RouteCandidate> {
        if (waypoints.size < 2 || profile == TransportProfile.STRAIGHT) return emptyList()
        val sampled = sampleSubWaypoints(waypoints, 20)
        val costing = when (profile) {
            TransportProfile.FOOT -> "pedestrian"
            TransportProfile.BIKE -> "bicycle"
            else -> "auto"
        }

        val locationsJson = JSONArray()
        for ((idx, wp) in sampled.withIndex()) {
            locationsJson.put(JSONObject().apply {
                put("lat", wp.latitude)
                put("lon", wp.longitude)
                put("type", if (idx == 0 || idx == sampled.lastIndex) "break" else "through")
            })
        }

        val body = JSONObject().apply {
            put("locations", locationsJson)
            put("costing", costing)
            put("directions_options", JSONObject().put("units", "km"))
            val costCfg = JSONObject()
            if (strategy == RouteStrategy.SHORTEST) costCfg.put("shortest", true)
            if (strategy == RouteStrategy.NO_HIGHWAYS && costing == "auto") costCfg.put("use_highways", 0.05)
            if (costCfg.length() > 0) {
                put("costing_options", JSONObject().put(costing, costCfg))
            }
            if (wantAlternatives && sampled.size <= 4) {
                put("alternates", 2)
            }
        }

        val res = httpPostJson("https://valhalla1.openstreetmap.de/route", body.toString())
        if (!res.isSuccess || res.body.isBlank()) return emptyList()
        return parseValhallaJson(res.body, strategy)
    }

    internal fun parseValhallaJson(rawJson: String, strategy: RouteStrategy): List<RouteCandidate> {
        return try {
            val root = JSONObject(rawJson)
            val results = mutableListOf<RouteCandidate>()
            val mainTrip = root.optJSONObject("trip")
            if (mainTrip != null) {
                decodeValhallaTrip(mainTrip)?.let { (pts, distM, durS) ->
                    val label = when (strategy) {
                        RouteStrategy.SHORTEST -> "Valhalla Qısa"
                        RouteStrategy.NO_HIGHWAYS -> "Magistralsız"
                        else -> "Valhalla Əsas"
                    }
                    results.add(RouteCandidate(label = label, sourceName = "Valhalla", distanceMeters = distM, durationSec = durS, coords = pts))
                }
            }
            val alts = root.optJSONArray("alternates")
            if (alts != null) {
                for (i in 0 until alts.length()) {
                    val altTrip = alts.optJSONObject(i)?.optJSONObject("trip") ?: continue
                    decodeValhallaTrip(altTrip)?.let { (pts, distM, durS) ->
                        results.add(
                            RouteCandidate(
                                label = "Valhalla Alt ${i + 1}",
                                sourceName = "Valhalla",
                                distanceMeters = distM,
                                durationSec = durS,
                                coords = pts
                            )
                        )
                    }
                }
            }
            results
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun decodeValhallaTrip(trip: JSONObject): Triple<List<RouteWaypoint>, Double, Double>? {
        val legs = trip.optJSONArray("legs") ?: return null
        val combined = mutableListOf<RouteWaypoint>()
        for (i in 0 until legs.length()) {
            val shape = legs.optJSONObject(i)?.optString("shape", "") ?: ""
            if (shape.isBlank()) continue
            val legPts = RouteGeometry.decodePolyline(shape, precision = 1e6)
            for (pt in legPts) {
                val last = combined.lastOrNull()
                if (last == null || abs(last.latitude - pt.latitude) > 1e-6 || abs(last.longitude - pt.longitude) > 1e-6) {
                    combined.add(pt)
                }
            }
        }
        if (combined.size < 2) return null
        val summary = trip.optJSONObject("summary")
        val distKm = summary?.optDouble("length", -1.0) ?: -1.0
        val distM = if (distKm > 0.0) distKm * 1000.0 else RouteGeometry.coordsDistanceMeters(combined)
        val durS = summary?.optDouble("time", 0.0) ?: 0.0
        return Triple(combined, distM, durS)
    }

    // ---------------------------------------------------------------------
    // Google Routes API v2
    // ---------------------------------------------------------------------

    fun fetchGoogleRoutesCandidates(
        apiKey: String,
        waypoints: List<RouteWaypoint>,
        profile: TransportProfile,
        strategy: RouteStrategy,
        wantAlternatives: Boolean = true
    ): List<RouteCandidate> {
        val cleanKey = InputParsers.sanitizeApiKey(apiKey)
        if (cleanKey.isBlank()) throw ApiServiceException("Google Routes API açarı boşdur", isAuthError = true)
        if (waypoints.size < 2 || profile == TransportProfile.STRAIGHT) return emptyList()

        val sampled = sampleSubWaypoints(waypoints, 25)
        val travelMode = when (profile) {
            TransportProfile.FOOT -> "WALK"
            TransportProfile.BIKE -> "BICYCLE"
            else -> "DRIVE"
        }

        fun makeWaypointObj(wp: RouteWaypoint): JSONObject = JSONObject().put(
            "location",
            JSONObject().put("latLng", JSONObject().put("latitude", wp.latitude).put("longitude", wp.longitude))
        )

        val body = JSONObject().apply {
            put("origin", makeWaypointObj(sampled.first()))
            put("destination", makeWaypointObj(sampled.last()))
            if (sampled.size > 2) {
                val inter = JSONArray()
                for (i in 1 until sampled.lastIndex) inter.put(makeWaypointObj(sampled[i]))
                put("intermediates", inter)
            }
            put("travelMode", travelMode)
            if (travelMode == "DRIVE") {
                put(
                    "routingPreference",
                    if (strategy == RouteStrategy.FASTEST) "TRAFFIC_AWARE" else "ROUTING_PREFERENCE_UNSPECIFIED"
                )
            }
            if (strategy == RouteStrategy.NO_HIGHWAYS && travelMode == "DRIVE") {
                put("routeModifiers", JSONObject().put("avoidHighways", true))
            }
            if (strategy == RouteStrategy.OPTIMIZE_ORDER && sampled.size >= 4) {
                put("optimizeWaypointOrder", true)
            } else if (wantAlternatives && sampled.size <= 5 && travelMode != "BICYCLE") {
                put("computeAlternativeRoutes", true)
            }
            put("polylineQuality", "HIGH_QUALITY")
            put("polylineEncoding", "ENCODED_POLYLINE")
        }

        val headers = mapOf(
            "X-Goog-Api-Key" to cleanKey,
            "X-Goog-FieldMask" to "routes.distanceMeters,routes.duration,routes.polyline.encodedPolyline,routes.optimizedIntermediateWaypointIndex"
        )
        val res = httpPostJson("https://routes.googleapis.com/directions/v2:computeRoutes", body.toString(), headers)
        if (!res.isSuccess) {
            val errMsg = try {
                JSONObject(res.body).optJSONObject("error")?.optString("message", "") ?: res.body
            } catch (_: Exception) {
                res.error.ifBlank { "HTTP ${res.statusCode}" }
            }
            val authErr = res.statusCode == 401 || res.statusCode == 403
            throw ApiServiceException("Google Routes xətası: $errMsg", isAuthError = authErr)
        }

        return parseGoogleRoutesJson(res.body, sampled)
    }

    internal fun parseGoogleRoutesJson(rawJson: String, sampled: List<RouteWaypoint>): List<RouteCandidate> {
        return try {
            val root = JSONObject(rawJson)
            val routesArr = root.optJSONArray("routes") ?: return emptyList()
            val out = mutableListOf<RouteCandidate>()
            for (i in 0 until routesArr.length()) {
                val r = routesArr.optJSONObject(i) ?: continue
                val encoded = r.optJSONObject("polyline")?.optString("encodedPolyline", "") ?: ""
                if (encoded.isBlank()) continue
                val pts = RouteGeometry.decodePolyline(encoded, precision = 1e5)
                if (pts.size < 2) continue
                val dist = r.optDouble("distanceMeters", RouteGeometry.coordsDistanceMeters(pts))
                val durStr = r.optString("duration", "0s").trimEnd('s')
                val durS = durStr.toDoubleOrNull() ?: 0.0

                val optIdxArr = r.optJSONArray("optimizedIntermediateWaypointIndex")
                val reorderedWps = if (optIdxArr != null && sampled.size > 2 && optIdxArr.length() == sampled.size - 2) {
                    val ordered = mutableListOf(sampled.first())
                    for (k in 0 until optIdxArr.length()) {
                        val origIdx = optIdxArr.optInt(k, k) + 1
                        if (origIdx in 1 until sampled.lastIndex) ordered.add(sampled[origIdx])
                    }
                    ordered.add(sampled.last())
                    ordered
                } else {
                    null
                }

                val label = if (i == 0) "Google Routes" else "Google Alt $i"
                out.add(
                    RouteCandidate(
                        label = label,
                        sourceName = "Google",
                        distanceMeters = dist,
                        durationSec = durS,
                        coords = pts,
                        waypoints = reorderedWps
                    )
                )
            }
            out
        } catch (_: Exception) {
            emptyList()
        }
    }

    // ---------------------------------------------------------------------
    // Unified Quick Routing + Multi-Engine Optimal Candidate Merger
    // ---------------------------------------------------------------------

    fun computeQuickRoute(
        waypoints: List<RouteWaypoint>,
        profile: TransportProfile,
        googleKey: String = "",
        routeEngine: String = "auto"
    ): List<RouteWaypoint> {
        if (waypoints.size < 2) return waypoints
        if (profile == TransportProfile.STRAIGHT) return waypoints

        val cleanGoogle = InputParsers.sanitizeApiKey(googleKey)
        if (routeEngine == "google" && cleanGoogle.isNotBlank()) {
            try {
                val google = fetchGoogleRoutesCandidates(cleanGoogle, waypoints, profile, RouteStrategy.FASTEST, wantAlternatives = false)
                if (google.isNotEmpty()) return google.first().coords
            } catch (_: Exception) {
                // Fallback cleanly to OSRM/Valhalla
            }
        }

        if (routeEngine == "valhalla") {
            val vh = fetchValhallaCandidates(waypoints, profile, RouteStrategy.FASTEST, wantAlternatives = false)
            if (vh.isNotEmpty()) return vh.first().coords
        }

        val osrm = fetchOsrmCandidates(waypoints, profile, wantAlternatives = false)
        if (osrm.isNotEmpty()) return osrm.first().coords

        val valhalla = fetchValhallaCandidates(waypoints, profile, RouteStrategy.FASTEST, wantAlternatives = false)
        if (valhalla.isNotEmpty()) return valhalla.first().coords

        return waypoints
    }

    fun mergeDistinctCandidates(candidateLists: List<List<RouteCandidate>>, maxCount: Int = 5): List<RouteCandidate> {
        val flattened = candidateLists.flatten().filter { it.coords.size >= 2 }
        if (flattened.isEmpty()) return emptyList()

        val unique = mutableListOf<RouteCandidate>()
        for (cand in flattened) {
            val isDuplicate = unique.any { existing -> areCandidatesSimilar(existing, cand) }
            if (!isDuplicate) {
                unique.add(cand)
                if (unique.size >= maxCount) break
            }
        }
        return unique
    }

    private fun areCandidatesSimilar(a: RouteCandidate, b: RouteCandidate): Boolean {
        val lenDiffRatio = abs(a.distanceMeters - b.distanceMeters) / max(1.0, max(a.distanceMeters, b.distanceMeters))
        if (lenDiffRatio > 0.045) return false

        val checkFractions = doubleArrayOf(0.25, 0.5, 0.75)
        var maxSepMeters = 0.0
        for (frac in checkFractions) {
            val idxA = ((a.coords.size - 1) * frac).roundToInt().coerceIn(0, a.coords.lastIndex)
            val pa = a.coords[idxA]
            val nearDist = RouteGeometry.minDistToCoordsMeters(b.coords, pa.latitude, pa.longitude)
            if (nearDist > maxSepMeters) maxSepMeters = nearDist
        }
        return maxSepMeters < 45.0
    }

    fun computeOptimalCandidates(
        waypoints: List<RouteWaypoint>,
        profile: TransportProfile,
        strategy: RouteStrategy,
        googleKey: String = "",
        routeEngine: String = "auto"
    ): List<RouteCandidate> {
        if (waypoints.size < 2) return emptyList()
        if (profile == TransportProfile.STRAIGHT) {
            val d = RouteGeometry.coordsDistanceMeters(waypoints)
            return listOf(RouteCandidate("Düz xətt", "Straight", d, d / 8.0, waypoints))
        }

        val cleanGoogle = InputParsers.sanitizeApiKey(googleKey)
        val wantGoogle = cleanGoogle.isNotBlank() && (routeEngine == "google" || routeEngine == "auto")
        val wantOsrm = routeEngine != "valhalla" && routeEngine != "google"
        val wantValhalla = routeEngine != "osrm" && routeEngine != "google"

        val tasks = mutableListOf<Callable<List<RouteCandidate>>>()
        if (strategy == RouteStrategy.OPTIMIZE_ORDER && waypoints.size >= 3) {
            tasks.add(Callable { listOfNotNull(fetchOsrmTrip(waypoints, profile)) })
            if (wantGoogle) {
                tasks.add(Callable {
                    try {
                        fetchGoogleRoutesCandidates(cleanGoogle, waypoints, profile, RouteStrategy.OPTIMIZE_ORDER, false)
                    } catch (_: Exception) {
                        emptyList()
                    }
                })
            }
        } else {
            if (wantGoogle) {
                tasks.add(Callable {
                    try {
                        fetchGoogleRoutesCandidates(cleanGoogle, waypoints, profile, strategy, wantAlternatives = true)
                    } catch (_: Exception) {
                        emptyList()
                    }
                })
            }
            if (wantValhalla || routeEngine == "google") {
                tasks.add(Callable { fetchValhallaCandidates(waypoints, profile, strategy, wantAlternatives = true) })
            }
            if (wantOsrm || routeEngine == "google") {
                tasks.add(Callable { fetchOsrmCandidates(waypoints, profile, wantAlternatives = true) })
            }
        }

        val futures = tasks.map { routingPool.submit(it) }
        val collected = mutableListOf<List<RouteCandidate>>()
        for (f in futures) {
            try {
                val res = f.get(22, TimeUnit.SECONDS)
                if (res.isNotEmpty()) collected.add(res)
            } catch (_: Exception) {
                // Keep resilient to single-provider timeout
            }
        }

        var merged = mergeDistinctCandidates(collected, maxCount = 5)
        if (strategy == RouteStrategy.SHORTEST) {
            merged = merged.sortedBy { it.distanceMeters }
        }
        return merged
    }

    // ---------------------------------------------------------------------
    // Search & Geocoding (Direct coords, Google Maps links, Nominatim)
    // ---------------------------------------------------------------------

    fun searchPlaces(query: String, limit: Int = 6): List<SearchResultItem> {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return emptyList()

        val out = mutableListOf<SearchResultItem>()
        InputParsers.parseCoordInput(trimmed)?.let { (lat, lon) ->
            // Locale.US: in the Azerbaijani locale %f writes a decimal comma, which reads as a separator here.
            val label = "Koordinat: %.5f, %.5f".format(java.util.Locale.US, lat, lon)
            out.add(SearchResultItem(title = label, shortName = "Koordinat", latitude = lat, longitude = lon))
        }

        val enc = urlEncode(trimmed)
        val url = "https://nominatim.openstreetmap.org/search?format=json&limit=$limit&accept-language=az,ru,en&q=$enc"
        val res = httpGet(url)
        if (res.isSuccess && res.body.isNotBlank()) {
            try {
                val arr = JSONArray(res.body)
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val lat = obj.optString("lat").toDoubleOrNull() ?: continue
                    val lon = obj.optString("lon").toDoubleOrNull() ?: continue
                    val disp = obj.optString("display_name", "").trim()
                    if (disp.isBlank()) continue
                    val short = disp.split(",").firstOrNull()?.trim()?.ifBlank { disp } ?: disp
                    out.add(SearchResultItem(title = disp, shortName = short, latitude = lat, longitude = lon))
                }
            } catch (_: Exception) {
            }
        }
        return out
    }

    fun geocodeAiWaypoint(query: String, nearLat: Double? = null, nearLon: Double? = null): RouteWaypoint? {
        val trimmed = query.trim()
        if (trimmed.isBlank()) return null
        InputParsers.parseCoordInput(trimmed)?.let { (lat, lon) ->
            return RouteWaypoint(lat, lon, trimmed)
        }
        val enc = urlEncode(trimmed)
        var url = "https://nominatim.openstreetmap.org/search?format=json&limit=3&accept-language=az,ru,en&q=$enc"
        if (nearLat != null && nearLon != null && abs(nearLat) > 0.01) {
            val viewbox = "${nearLon - 0.5},${nearLat + 0.5},${nearLon + 0.5},${nearLat - 0.5}"
            url += "&viewbox=${urlEncode(viewbox)}"
        }
        val res = httpGet(url)
        if (!res.isSuccess || res.body.isBlank()) return null
        return try {
            val arr = JSONArray(res.body)
            val first = arr.optJSONObject(0) ?: return null
            val lat = first.optString("lat").toDoubleOrNull() ?: return null
            val lon = first.optString("lon").toDoubleOrNull() ?: return null
            val disp = first.optString("display_name", trimmed).split(",").firstOrNull()?.trim() ?: trimmed
            RouteWaypoint(lat, lon, disp)
        } catch (_: Exception) {
            null
        }
    }
}

/**
 * Google Gemini Developer API client for route verification, model discovery, and multi-route planning.
 */
object GeminiClient {
    private val NON_CHAT_PREFIXES = listOf("embedding", "text-embedding", "aqa", "imagen", "veo", "lyria")
    private val DEFAULT_FALLBACK_MODELS = listOf("gemini-2.5-flash", "gemini-2.5-flash-lite", "gemini-2.0-flash")

    fun stripModelPrefix(name: String): String = name.removePrefix("models/").trim()

    fun isUsableChatModel(modelId: String): Boolean {
        val clean = stripModelPrefix(modelId).lowercase()
        if (!clean.startsWith("gemini")) return false
        if (NON_CHAT_PREFIXES.any { clean.contains(it) }) return false
        if (clean.contains("tts") || clean.contains("native-audio") || clean.contains("robotics")) return false
        return true
    }

    fun rankGeminiModel(modelId: String): Int {
        val m = stripModelPrefix(modelId).lowercase()
        var penalty = if (m.contains("-exp") || m.contains("experimental") || m.contains("thinking") || m.contains("learnlm")) {
            200
        } else {
            0
        }
        val base = when {
            m == "gemini-2.5-flash" -> 1
            m.startsWith("gemini-2.5-flash") -> 2
            m == "gemini-2.5-flash-lite" || m.startsWith("gemini-2.5-flash-lite") -> 3
            m.startsWith("gemini-3") && m.contains("flash") && !m.contains("lite") -> 4
            m.startsWith("gemini-3") && m.contains("flash-lite") -> 5
            m.startsWith("gemini-2.0-flash") && !m.contains("lite") -> 6
            m.startsWith("gemini-2.0-flash-lite") -> 7
            m.startsWith("gemini-2.5-pro") -> 10
            m.startsWith("gemini-1.5-flash") -> 14
            m.startsWith("gemini-1.5-pro") -> 16
            else -> 30
        }
        return base + penalty
    }

    fun parseGeminiApiError(statusCode: Int, rawBody: String): GeminiApiError {
        val rawMsg = try {
            val obj = JSONObject(rawBody)
            obj.optJSONObject("error")?.optString("message", "")?.ifBlank { rawBody } ?: rawBody
        } catch (_: Exception) {
            rawBody
        }.trim()

        val lower = rawMsg.lowercase()
        val isLeakedOrRevoked = lower.contains("leaked") || lower.contains("revoked") || lower.contains("reported as leaked")
        val isInvalidKey = lower.contains("api key not valid") || lower.contains("api_key_invalid") ||
            lower.contains("invalid api key") || statusCode == 401
        val isSuspended = lower.contains("suspended") || lower.contains("permission_denied") ||
            (statusCode == 403 && !lower.contains("quota"))
        val isQuota = statusCode == 429 || lower.contains("quota") || lower.contains("rate limit") || lower.contains("resource_exhausted")
        val isNotFound = statusCode == 404 || lower.contains("is not found for api version") || lower.contains("not supported for generatecontent")

        val isKeyError = isLeakedOrRevoked || isInvalidKey || isSuspended
        val messageAz = when {
            isLeakedOrRevoked -> "Gemini açarı Google tərəfindən sızmış/deaktiv kimi bloklanıb. Google AI Studio-da yeni açar yaradın."
            isInvalidKey -> "Gemini API açarı yanlışdır (API_KEY_INVALID). Zəhmət olmasa yenidən yoxlayın."
            isSuspended -> "Gemini API açarının icazəsi bloklanıb (403 Forbidden)."
            isQuota -> "Gemini sorğu limiti dolub (429). Bir az sonra və ya başqa model/açarla yoxlayın."
            isNotFound -> "Seçilən Gemini modeli mövcud deyil (404)."
            rawMsg.isNotBlank() -> "Gemini xətası ($statusCode): $rawMsg"
            else -> "Gemini serveri ilə əlaqə xətası ($statusCode)."
        }

        return GeminiApiError(
            statusCode = statusCode,
            messageAz = messageAz,
            rawMessage = rawMsg,
            isKeyError = isKeyError,
            isQuotaError = isQuota,
            isModelNotFound = isNotFound
        )
    }

    fun extractJsonObject(text: String): JSONObject? {
        var cleaned = text.trim()
        if (cleaned.startsWith("```")) {
            cleaned = cleaned.replace(Regex("^```(?:json)?\\s*", RegexOption.IGNORE_CASE), "")
            cleaned = cleaned.replace(Regex("\\s*```$"), "").trim()
        }
        try {
            return JSONObject(cleaned)
        } catch (_: Exception) {
        }
        val firstBrace = cleaned.indexOf('{')
        val lastBrace = cleaned.lastIndexOf('}')
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            return try {
                JSONObject(cleaned.substring(firstBrace, lastBrace + 1))
            } catch (_: Exception) {
                null
            }
        }
        return null
    }

    fun discoverGeminiModels(apiKey: String): List<String> {
        val cleanKey = InputParsers.sanitizeApiKey(apiKey)
        if (cleanKey.isBlank()) throw ApiServiceException("Gemini API açarı boşdur", isAuthError = true)

        val encKey = URLEncoder.encode(cleanKey, StandardCharsets.UTF_8.name())
        val url = "https://generativelanguage.googleapis.com/v1beta/models?key=$encKey&pageSize=100"
        val res = NetworkEngines.httpGet(url)
        if (!res.isSuccess) {
            if (res.statusCode == 0) {
                throw ApiServiceException("İnternet bağlantısı yoxdur: ${res.error}", isAuthError = false)
            }
            val parsedErr = parseGeminiApiError(res.statusCode, res.body)
            throw ApiServiceException(parsedErr.messageAz, isAuthError = parsedErr.isKeyError)
        }

        val modelsArr = try {
            JSONObject(res.body).optJSONArray("models") ?: JSONArray()
        } catch (_: Exception) {
            JSONArray()
        }

        val usable = mutableListOf<String>()
        for (i in 0 until modelsArr.length()) {
            val m = modelsArr.optJSONObject(i) ?: continue
            val name = stripModelPrefix(m.optString("name", ""))
            if (!isUsableChatModel(name)) continue
            val methods = m.optJSONArray("supportedGenerationMethods")
            var supportsGen = methods == null
            if (methods != null) {
                for (j in 0 until methods.length()) {
                    if (methods.optString(j) == "generateContent") {
                        supportsGen = true
                        break
                    }
                }
            }
            if (supportsGen) usable.add(name)
        }

        val sorted = usable.distinct().sortedBy { rankGeminiModel(it) }
        return if (sorted.isNotEmpty()) sorted else DEFAULT_FALLBACK_MODELS
    }

    fun verifyGeminiKey(apiKey: String): GeminiVerifyResult {
        val cleanKey = InputParsers.sanitizeApiKey(apiKey)
        if (cleanKey.isBlank()) {
            return GeminiVerifyResult(ok = false, messageAz = "Gemini API açarı daxil edilməyib.")
        }
        return try {
            val models = discoverGeminiModels(cleanKey)
            val best = models.firstOrNull() ?: DEFAULT_FALLBACK_MODELS.first()
            GeminiVerifyResult(
                ok = true,
                messageAz = "Açar işləkdir! ${models.size} model tapıldı (tövsiyə: $best).",
                models = models,
                recommendedModel = best
            )
        } catch (e: ApiServiceException) {
            GeminiVerifyResult(ok = false, messageAz = e.message ?: "Gemini açarı yoxlanıla bilmədi.")
        }
    }

    private fun buildAiResponseSchema(): JSONObject {
        val wpProps = JSONObject()
            .put("name", JSONObject().put("type", "STRING"))
            .put("query", JSONObject().put("type", "STRING"))
            .put("lat", JSONObject().put("type", "NUMBER"))
            .put("lon", JSONObject().put("type", "NUMBER"))
            .put("stickTimeSec", JSONObject().put("type", "INTEGER"))

        val wpItem = JSONObject()
            .put("type", "OBJECT")
            .put("properties", wpProps)
            .put("required", JSONArray().put("name").put("query"))

        val routeProps = JSONObject()
            .put("name", JSONObject().put("type", "STRING"))
            .put("mode", JSONObject().put("type", "STRING"))
            .put("waypoints", JSONObject().put("type", "ARRAY").put("items", wpItem))

        val routeItem = JSONObject()
            .put("type", "OBJECT")
            .put("properties", routeProps)
            .put("required", JSONArray().put("name").put("mode").put("waypoints"))

        return JSONObject()
            .put("type", "OBJECT")
            .put(
                "properties",
                JSONObject()
                    .put("summary", JSONObject().put("type", "STRING"))
                    .put("routes", JSONObject().put("type", "ARRAY").put("items", routeItem))
            )
            .put("required", JSONArray().put("summary").put("routes"))
    }

    fun planRoutesWithGemini(
        apiKey: String,
        preferredModel: String,
        userPrompt: String,
        routeCount: Int,
        baseLat: Double,
        baseLon: Double
    ): AiPlanResult {
        val cleanKey = InputParsers.sanitizeApiKey(apiKey)
        if (cleanKey.isBlank()) throw ApiServiceException("Gemini API açarı boşdur.", isAuthError = true)
        if (userPrompt.isBlank()) throw ApiServiceException("Sorğu mətni boş ola bilməz.")

        val discovered = discoverGeminiModels(cleanKey)
        val candidateModels = mutableListOf<String>()
        val cleanPref = stripModelPrefix(preferredModel)
        if (cleanPref.isNotBlank() && cleanPref != "auto") {
            candidateModels.add(cleanPref)
        }
        for (m in discovered) {
            if (!candidateModels.contains(m)) candidateModels.add(m)
        }

        val count = routeCount.coerceIn(1, 5)
        val systemPrompt = buildString {
            appendLine("Sən GPS marşrut planlayıcısı AI-san. Yalnız valid JSON obyekti qaytar.")
            appendLine("İstifadəçinin istəyinə uyğun tam $count ədəd fərqli marşrut hazırla.")
            appendLine("Hazırkı xəritə mərkəzi koordinatı: $baseLat, $baseLon.")
            appendLine("Hər marşrutda: name (Azərbaycan dilində qısa başlıq), mode (car|foot|bike|straight), waypoints (ən az 2 dayancaq: name, query, mümkün olduqda real lat/lon, stickTimeSec).")
            appendLine("Cavab formatı: {\"summary\":\"...\",\"routes\":[{\"name\":\"...\",\"mode\":\"car\",\"waypoints\":[{\"name\":\"...\",\"query\":\"Bakı, ...\",\"lat\":40.4,\"lon\":49.8,\"stickTimeSec\":0}]}]}")
        }

        var lastErrorMsg = "Gemini cavab vermədi"
        var chosenModel = ""
        var parsedJson: JSONObject? = null

        outer@ for (model in candidateModels.take(6)) {
            for (useSchema in listOf(true, false)) {
                val url = "https://generativelanguage.googleapis.com/v1beta/models/${stripModelPrefix(model)}:generateContent"
                val genCfg = JSONObject().put("temperature", 0.35)
                if (useSchema) {
                    genCfg.put("responseMimeType", "application/json")
                    genCfg.put("responseSchema", buildAiResponseSchema())
                }

                val payload = JSONObject().apply {
                    put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", systemPrompt))))
                    put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray().put(JSONObject().put("text", userPrompt)))))
                    put("generationConfig", genCfg)
                }

                val res = NetworkEngines.httpPostJson(
                    urlStr = url,
                    jsonBody = payload.toString(),
                    headers = mapOf("x-goog-api-key" to cleanKey),
                    timeoutMs = 28_000
                )

                if (!res.isSuccess) {
                    if (res.statusCode == 0) {
                        lastErrorMsg = "Şəbəkə xətası: ${res.error}"
                        break
                    }
                    val gErr = parseGeminiApiError(res.statusCode, res.body)
                    lastErrorMsg = gErr.messageAz
                    if (gErr.isKeyError) throw ApiServiceException(gErr.messageAz, isAuthError = true)
                    // Non-key 400 with strict schema -> immediately retry same model without schema
                    if (res.statusCode == 400 && useSchema) continue
                    // 404 / 429 / other -> try next model
                    break
                }

                val rawText = try {
                    val respObj = JSONObject(res.body)
                    val cands = respObj.optJSONArray("candidates")
                    val parts = cands?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                    parts?.optJSONObject(0)?.optString("text", "") ?: ""
                } catch (_: Exception) {
                    ""
                }

                val obj = extractJsonObject(rawText)
                if (obj != null && obj.optJSONArray("routes") != null) {
                    parsedJson = obj
                    chosenModel = model
                    break@outer
                }
                lastErrorMsg = "Gemini JSON formatı anlaşılmadı ($model)"
                if (!useSchema) break
            }
        }

        val root = parsedJson ?: throw ApiServiceException(lastErrorMsg)
        val summary = root.optString("summary", "AI marşrutlar hazırlandı")
        val rawRoutes = root.optJSONArray("routes") ?: JSONArray()
        val builtRoutes = mutableListOf<RouteModel>()

        for (i in 0 until rawRoutes.length()) {
            val rObj = rawRoutes.optJSONObject(i) ?: continue
            val rName = rObj.optString("name", "AI Marşrut ${i + 1}").trim().ifBlank { "AI Marşrut ${i + 1}" }
            val mode = TransportProfile.fromId(rObj.optString("mode", "car"))
            val wpArr = rObj.optJSONArray("waypoints") ?: continue
            val resolvedWps = mutableListOf<RouteWaypoint>()

            for (j in 0 until wpArr.length()) {
                val wpObj = wpArr.optJSONObject(j) ?: continue
                val wpName = wpObj.optString("name", "Dayancaq ${j + 1}").trim()
                val wpQuery = wpObj.optString("query", wpName).trim()
                val stickSec = wpObj.optInt("stickTimeSec", 0).coerceAtLeast(0)

                val aiLat = wpObj.optDouble("lat", Double.NaN)
                val aiLon = wpObj.optDouble("lon", Double.NaN)
                val validAiCoords = !aiLat.isNaN() && !aiLon.isNaN() &&
                    aiLat in -89.9..89.9 && aiLon in -179.9..179.9 &&
                    (abs(aiLat) > 0.05 || abs(aiLon) > 0.05)

                val geo = if (wpQuery.isNotBlank()) NetworkEngines.geocodeAiWaypoint(wpQuery, baseLat, baseLon) else null
                val finalWp = when {
                    geo != null -> RouteWaypoint(geo.latitude, geo.longitude, wpName.ifBlank { geo.name }, stickSec)
                    validAiCoords -> RouteWaypoint(aiLat, aiLon, wpName, stickSec)
                    else -> null
                }
                if (finalWp != null) resolvedWps.add(finalWp)
            }

            if (resolvedWps.size < 2) continue
            val snappedCoords = NetworkEngines.computeQuickRoute(resolvedWps, mode)
            val routePoints = snappedCoords.mapIndexed { idx, c ->
                RoutePoint(
                    latitude = c.latitude,
                    longitude = c.longitude,
                    id = RouteOps.generateId(idx),
                    name = if (idx == 0) resolvedWps.first().name else if (idx == snappedCoords.lastIndex) resolvedWps.last().name else ""
                )
            }
            val model = RouteOps.createEmptyRoute(rName, routePoints, idOffset = i * 10)
            model.waypoints = resolvedWps.toMutableList()
            RouteOps.syncRouteEndpoints(model)
            builtRoutes.add(model)
        }

        if (builtRoutes.isEmpty()) {
            throw ApiServiceException("AI tərəfindən yaradılan dayanacaqlar xəritədə tapılmadı.")
        }

        return AiPlanResult(summary = summary, usedModel = chosenModel, routes = builtRoutes)
    }
}
