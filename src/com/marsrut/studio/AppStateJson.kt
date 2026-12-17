package com.marsrut.studio

import org.json.JSONArray
import org.json.JSONObject

/** The app's saved workspace (profiles, routes, UI prefs) as JSON; reads v1.x / v1.6.x files too. */
object AppStateJson {

    private fun parseProfileFromJson(p: JSONObject, idx: Int): ProfileWorkspace {
        val rawName = p.optString("name", "Əsas Profil").trim().ifBlank { "Əsas Profil" }
        val defBak = if (rawName == "Əsas Profil") "data.bak" else BakCodec.suggestedBakFilename(rawName)
        val routes = mutableListOf<RouteModel>()
        val rArr = p.optJSONArray("routes")
        if (rArr != null) {
            for (i in 0 until rArr.length()) BakCodec.jsonToRoute(rArr.optJSONObject(i), i)?.let { routes.add(it) }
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
            id = p.optString("id", "").ifBlank { RouteOps.generateId(idx + 1) },
            name = rawName,
            header = BakCodec.headerFromJson(p.optJSONObject("header")),
            settings = BakCodec.settingsFromJson(p.optJSONObject("settings")),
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
        for (r in p.routes) routesArr.put(BakCodec.routeToBakJson(r, true))
        val edObj = JSONObject().apply { for ((k, v) in p.extraData) put(k, v) }
        val erObj = JSONObject().apply { for ((k, v) in p.extraRouteKeys) put(k, v) }
        return JSONObject().apply {
            put("id", p.id)
            put("name", p.name)
            put("header", BakCodec.headerToJson(p.header))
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
                put("launch_ramp", p.settings.launchRamp)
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
            followSystem = u.optBoolean("followSystem", false),
            dynamicColor = u.optBoolean("dynamicColor", false),
            amoled = u.optBoolean("amoled", false),
            tipsSeen = u.optString("tipsSeen", "").split(',').filter { it.isNotBlank() }.toMutableSet(),
            routeSort = u.optString("routeSort", "manual").let { if (it in listOf("manual", "name", "distance", "points")) it else "manual" },
            geminiKey = InputParsers.sanitizeApiKey(u.optString("geminiKey", "")),
            geminiModel = gm,
            routeEngine = eng,
            googleRoutesKey = InputParsers.sanitizeApiKey(u.optString("googleRoutesKey", ""))
        )
    }

    fun loadAppStateJson(jsonStr: String?): AppState {
        val defaultProf = ProfileWorkspace(id = RouteOps.generateId(1), name = "Əsas Profil", lastBakName = "data.bak")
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
                put("followSystem", state.ui.followSystem)
                put("dynamicColor", state.ui.dynamicColor)
                put("amoled", state.ui.amoled)
                put("routeSort", state.ui.routeSort)
                put("tipsSeen", state.ui.tipsSeen.joinToString(","))
                put("geminiKey", state.ui.geminiKey)
                put("geminiModel", state.ui.geminiModel)
                put("routeEngine", state.ui.routeEngine)
                put("googleRoutesKey", state.ui.googleRoutesKey)
            })
        }.toString()
    }
}
