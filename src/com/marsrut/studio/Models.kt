package com.marsrut.studio

import org.json.JSONObject

/** Coordinate vertex stored inside a Fake Location route. */
data class RoutePoint(
    var latitude: Double,
    var longitude: Double,
    var altitude: Double = 0.0,
    var city: String = "",
    var from: Int = 0,
    var id: String = "",
    var stability: Int = 0,
    var stickTime: Int = 0,
    var name: String = "",
    var address: String = "",
    var country: String = ""
) {
    fun copyPoint(newId: String = id): RoutePoint = copy(id = newId)
}

/** High-level stop / shaping handle derived from or attached to a route. */
data class RouteWaypoint(
    var latitude: Double,
    var longitude: Double,
    var name: String = "",
    var stickTime: Int = 0
)

/** Original Fake Location .bak header metadata preserved across saves. */
data class RouteHeader(
    var appPackageName: String = "com.lerist.fakelocation",
    var appVersionCode: String = "1702",
    var appVersionName: String = "1.5.2",
    var language: String = "ru",
    var version: String = "1.1"
)

/** Per-profile Fake Location simulation settings inside .bak. */
data class FakeLocationSettings(
    var workingSpeed: Double = 30.0,
    var mockStrideFrequency: Double = 2.5,
    var mockFloatingSpeed: Boolean = true,
    var isMockStep: Boolean = false,
    var mockRepeatCount: Int = -1,
    var mockRepeatInterval: Int = 0
)

/** Full editable route model matching Fake Location JSON schema. */
data class RouteModel(
    var id: String,
    var name: String,
    var stability: Int = 0,
    var stickTime: Int = 0,
    var startPoint: RoutePoint,
    var endPoint: RoutePoint,
    var points: MutableList<RoutePoint> = mutableListOf(),
    var waypoints: MutableList<RouteWaypoint>? = null
)

/** Profile workspace owning an isolated route list, settings, and .bak metadata. */
data class ProfileWorkspace(
    var id: String,
    var name: String = "Əsas Profil",
    var header: RouteHeader = RouteHeader(),
    var settings: FakeLocationSettings = FakeLocationSettings(),
    var extraData: MutableMap<String, Any> = mutableMapOf(),
    var extraRouteKeys: MutableMap<String, Any> = mutableMapOf(),
    var routes: MutableList<RouteModel> = mutableListOf(),
    var activeRouteId: String? = null,
    var selectedRouteId: String? = null,
    var lastBakName: String = "data.bak",
    var lastBakUri: String = ""
)

/** Persisted user interface, map layer, and API configuration. */
data class UiConfig(
    var theme: String = "dark",
    var provider: String = "google",
    var layer: String = "dark",
    var layerVersion: Int = 5,
    var cardCollapsed: Boolean = false,
    var geminiKey: String = "",
    var geminiModel: String = "auto",
    var routeEngine: String = "auto",
    var googleRoutesKey: String = ""
)

/** Top-level persisted application workspace (version 2 multi-profile schema). */
data class AppState(
    var version: Int = 2,
    var activeProfileId: String,
    var profiles: MutableList<ProfileWorkspace>,
    var ui: UiConfig = UiConfig()
)

/** Routing engine candidate displayed for Optimal / Alternative comparison. */
data class RouteCandidate(
    val label: String,
    val sourceName: String,
    val distanceMeters: Double,
    val durationSec: Double,
    val coords: List<RouteWaypoint>,
    val waypoints: List<RouteWaypoint>? = null
)

/** Result returned after importing a .bak, GPX, or GeoJSON file. */
data class ImportedBundle(
    val kind: String, // "bak" | "routes"
    val fileName: String,
    val uriStr: String,
    val routes: MutableList<RouteModel>,
    val header: RouteHeader = RouteHeader(),
    val settings: FakeLocationSettings = FakeLocationSettings(),
    val extraData: MutableMap<String, Any> = mutableMapOf(),
    val extraRouteKeys: MutableMap<String, Any> = mutableMapOf(),
    val activeRouteId: String? = null
)

/** Entry queued for per-route Undo history. */
data class UndoEntry(
    val routeId: String,
    val snapshot: RouteModel
)

/** Interactive search / geocode result item. */
data class SearchResultItem(
    val title: String,
    val shortName: String,
    val latitude: Double,
    val longitude: Double
)

/** Active editor tool mode. */
enum class EditMode { ROUTE, VERTEX, SHORTCUT }

/** Active sub-tab inside the Shortcut ("Qısalt / Alt") editor. */
enum class ShortcutSubMode { PICK, DRAW, ALT }

/** Supported routing transport profiles. */
enum class TransportProfile(val id: String, val labelAz: String) {
    CAR("car", "Maşın"),
    FOOT("foot", "Piyada"),
    BIKE("bike", "Velosiped"),
    STRAIGHT("straight", "Düz xətt");

    companion object {
        fun fromId(id: String?): TransportProfile = values().firstOrNull { it.id == id } ?: CAR
    }
}

/** Supported routing optimization strategies. */
enum class RouteStrategy(val id: String, val labelAz: String) {
    FASTEST("fastest", "Ən sürətli"),
    SHORTEST("shortest", "Ən qısa"),
    NO_HIGHWAYS("no_highways", "Magistralsız"),
    OPTIMIZE_ORDER("optimize_order", "Dayancaqları sırala");
}

/** Tile basemap layer modes and provider pairings. */
enum class TileLayerId(val id: String, val attribution: String) {
    GOOGLE_STREET("prov-google-street", "© Google Maps"),
    GOOGLE_SAT("prov-google-sat", "© Google Maps"),
    CARTO_STREET("prov-carto-street", "© CARTO / OSM"),
    OSM_STREET("prov-osm-street", "© OpenStreetMap"),
    ESRI_SAT("prov-esri-sat", "© Esri World Imagery"),
    CARTO_DARK("prov-dark", "© CARTO / OSM");

    companion object {
        fun resolve(provider: String, layerMode: String): TileLayerId {
            if (layerMode == "dark") return CARTO_DARK
            if (layerMode == "sat") return if (provider == "google") GOOGLE_SAT else ESRI_SAT
            return when (provider) {
                "carto" -> CARTO_STREET
                "osm" -> OSM_STREET
                else -> GOOGLE_STREET
            }
        }
    }
}

/** Mutable session state for the Qısalt / Alt segment editor. */
data class ShortcutState(
    var routeId: String? = null,
    var sub: ShortcutSubMode = ShortcutSubMode.PICK,
    var activeHandle: Int = 1,
    var startIdx: Int = 0,
    var endIdx: Int = 0,
    var viaPoints: MutableList<RouteWaypoint> = mutableListOf(),
    var viaUndoStack: MutableList<List<RouteWaypoint>> = mutableListOf(),
    var profile: TransportProfile = TransportProfile.CAR,
    var strategy: RouteStrategy = RouteStrategy.SHORTEST,
    var candidates: List<RouteCandidate> = emptyList(),
    var selectedIdx: Int = 0,
    var computedSpanKey: String = "",
    var loading: Boolean = false,
    var reqSeq: Int = 0
)

/** Mutable session state for whole-route Optimal / Alternative route preview. */
data class OptPreviewState(
    var active: Boolean = false,
    var routeId: String? = null,
    var strategy: RouteStrategy = RouteStrategy.FASTEST,
    var waypoints: List<RouteWaypoint> = emptyList(),
    var candidates: List<RouteCandidate> = emptyList(),
    var selectedIdx: Int = 0,
    var loading: Boolean = false,
    var reqSeq: Int = 0
)
