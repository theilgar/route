package com.marsrut.studio

import org.json.JSONArray
import org.json.JSONObject

/**
 * Fake Location .bak codec: routes, header and simulation settings as JSON.
 * The route/header mappers are shared with [AppStateJson], which stores profiles in the same shape.
 */
object BakCodec {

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

    fun jsonToRoute(o: JSONObject?, indexHint: Int): RouteModel? {
        if (o == null) return null
        val rid = o.optString("id", "").ifBlank { RouteOps.generateId(indexHint) }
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
            waypoints = wps,
            color = o.optInt("_color", 0)
        )
    }

    fun routeToBakJson(route: RouteModel, includeInternalWaypoints: Boolean = false): JSONObject {
        RouteOps.syncRouteEndpoints(route)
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
        if (includeInternalWaypoints && route.color != 0) out.put("_color", route.color)
        return out
    }

    fun headerFromJson(h: JSONObject?): RouteHeader {
        if (h == null) return RouteHeader()
        return RouteHeader(
            appPackageName = h.optString("AppPackageName", "com.marsrut.studio"),
            appVersionCode = h.optString("AppVersionCode", "25"),
            appVersionName = h.optString("AppVersionName", "2.3.0"),
            language = h.optString("Language", "az"),
            version = h.optString("Version", "1.1")
        )
    }

    fun headerToJson(h: RouteHeader): JSONObject = JSONObject().apply {
        put("AppPackageName", h.appPackageName)
        put("AppVersionCode", h.appVersionCode)
        put("AppVersionName", h.appVersionName)
        put("Language", h.language)
        put("Version", h.version)
    }

    fun settingsFromJson(rb: JSONObject?): SimProfileSettings {
        if (rb == null) return SimProfileSettings()
        val flt = rb.optBoolean("mock_floating_speed", true)
        val prof = rb.optString("speed_profile", if (flt) "city" else "fixed")
            .let { if (it in listOf("city", "dynamic", "walk", "fixed")) it else "city" }
        val defCorner = prof != "fixed"
        val defCornerPct = when (prof) { "dynamic" -> 65; "walk" -> 30; "fixed" -> 0; else -> 55 }
        val defBoostPct = when (prof) { "dynamic" -> 25; "walk" -> 8; "fixed" -> 0; else -> 15 }
        val defWavePct = when (prof) { "dynamic" -> 14; "walk" -> 12; "fixed" -> 0; else -> 10 }
        val launchRamp = rb.optString("launch_ramp", "normal")
            .let { if (it in listOf("soft", "normal", "sport", "off")) it else "normal" }
        return SimProfileSettings(
            workingSpeed = rb.optDouble("working_speed", 30.0).takeIf { it.isFinite() } ?: 30.0,
            mockStrideFrequency = rb.optDouble("mock_stride_frequency", 2.5).takeIf { it.isFinite() } ?: 2.5,
            mockFloatingSpeed = flt,
            isMockStep = rb.optBoolean("is_mock_step", true),
            mockRepeatCount = rb.optInt("mock_repeat_count", -1),
            mockRepeatInterval = rb.optInt("mock_repeat_interval", 0),
            speedProfile = prof,
            cornerSlowdown = rb.optBoolean("corner_slowdown", defCorner),
            cornerSlowdownPct = rb.optInt("corner_slowdown_pct", defCornerPct).coerceIn(0, 80),
            straightBoost = rb.optBoolean("straight_boost", defCorner),
            straightBoostPct = rb.optInt("straight_boost_pct", defBoostPct).coerceIn(0, 40),
            naturalWavePct = rb.optInt("natural_wave_pct", defWavePct).coerceIn(0, 30),
            launchRamp = launchRamp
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
            "is_mock_step", "mock_repeat_count", "mock_repeat_interval",
            "speed_profile", "corner_slowdown", "corner_slowdown_pct", "straight_boost",
            "straight_boost_pct", "natural_wave_pct", "launch_ramp"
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
                if (byId.containsKey(r.id)) r.id = RouteOps.generateId(i + 100)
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
        routeBlock.put("launch_ramp", workspace.settings.launchRamp)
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

    // Old names still used by SimEngineDialogs.kt, which this split leaves untouched.
    @Deprecated("Use InputParsers.parseCoordInput", ReplaceWith("InputParsers.parseCoordInput(raw)"))
    fun parseCoordInput(raw: String?): RouteWaypoint? = InputParsers.parseCoordInput(raw)

    @Deprecated("Use RouteGeometry.haversineMeters", ReplaceWith("RouteGeometry.haversineMeters(lat1, lon1, lat2, lon2)"))
    fun haversineMeters(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double =
        RouteGeometry.haversineMeters(lat1, lon1, lat2, lon2)

    @Deprecated("Use RouteFormat.formatDistance", ReplaceWith("RouteFormat.formatDistance(meters)"))
    fun formatDistance(meters: Double): String = RouteFormat.formatDistance(meters)
}
