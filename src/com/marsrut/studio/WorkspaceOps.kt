package com.marsrut.studio

/**
 * Lookups and edits on the workspace data ([AppState]): which profile and route are current, the
 * first-launch workspace, and imported files. Saving is [WorkspaceStore]'s job; the caller saves and
 * redraws afterwards.
 */
object WorkspaceOps {
    fun activeProfile(state: AppState): ProfileWorkspace =
        state.profiles.firstOrNull { it.id == state.activeProfileId } ?: state.profiles.first()

    /** The route the editor and map show: the selected one, else the active one, else the first. */
    fun selectedRoute(prof: ProfileWorkspace): RouteModel? =
        prof.routes.firstOrNull { it.id == prof.selectedRouteId }
            ?: prof.routes.firstOrNull { it.id == prof.activeRouteId }
            ?: prof.routes.firstOrNull()

    fun findRoute(prof: ProfileWorkspace, routeId: String): RouteModel? = prof.routes.firstOrNull { it.id == routeId }

    /** The workspace on first launch, before anything is saved: one profile with a short Baku route. */
    fun starterState(): AppState {
        val starterRoute = RouteOps.createEmptyRoute("Bakı Şəhər Mərkəzi").apply {
            val pts = listOf(
                RoutePoint(40.3798, 49.8482, id = RouteOps.generateId(1), name = "28 May"),
                RoutePoint(40.4005, 49.8528, id = RouteOps.generateId(2), name = "Gənclik"),
                RoutePoint(40.4126, 49.8551, id = RouteOps.generateId(3), name = "Nərimanov")
            )
            points = pts.toMutableList()
            waypoints = pts.map { RouteWaypoint(it.latitude, it.longitude, it.name) }.toMutableList()
            RouteOps.syncRouteEndpoints(this)
        }
        val defaultProf = ProfileWorkspace(
            id = RouteOps.generateId(),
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

    // ---------------------------------------------------------------------
    // Import: parse an opened file, then put its routes into the workspace
    // ---------------------------------------------------------------------

    /** Parses an opened file as GPX, GeoJSON or .bak, judged by its name and then its content. */
    fun parseRouteFile(text: String, name: String, uriStr: String): ImportedBundle = when {
        name.endsWith(".gpx", true) || text.trimStart().startsWith("<") ->
            ImportedBundle("routes", name, uriStr, GpxGeoJsonCodec.parseGpxText(text, name))
        name.endsWith(".geojson", true) || text.contains("\"FeatureCollection\"") ->
            ImportedBundle("routes", name, uriStr, GpxGeoJsonCodec.parseGeoJsonText(text, name))
        else -> BakCodec.parseBakText(text, name, uriStr)
    }

    /**
     * Adds the routes of [bundle] as [mode] says. A .bak file that makes a new profile or replaces
     * the current one also brings its header and settings, and becomes the file that profile saves to.
     */
    fun applyImport(state: AppState, bundle: ImportedBundle, mode: ImportMode) {
        when (mode) {
            ImportMode.NEW_PROFILE -> {
                val baseTitle = bundle.fileName.substringBeforeLast('.').ifBlank { "İdxal Profili" }
                val np = ProfileWorkspace(
                    id = RouteOps.generateId(),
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
                val prof = activeProfile(state)
                for (r in bundle.routes) prof.routes.add(r)
                prof.selectedRouteId = bundle.routes.firstOrNull()?.id
                if (prof.activeRouteId == null) prof.activeRouteId = prof.selectedRouteId
            }
            ImportMode.REPLACE_CURRENT -> {
                val prof = activeProfile(state)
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
            }
        }
    }
}
