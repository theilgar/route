package com.marsrut.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.VelocityTracker
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.LinkedBlockingDeque
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlin.math.*

/** Kind of interactive pin or badge drawn on the native map canvas. */
enum class MapMarkerKind {
    START_A,
    END_B,
    WAYPOINT,
    VERTEX,
    MIDPOINT_ADD,
    RESHAPE_PLUS,
    SHORTCUT_1,
    SHORTCUT_2,
    SHORTCUT_VIA,
    ALT_BADGE,
    SEARCH_PIN,
    MY_LOCATION,
    PLAYBACK_CURSOR,
    LIVE_SIM_CURSOR,
    TELEPORT_PIN
}

/** Interactive marker/handle rendered natively on [MapCanvasView]. */
data class MapMarker(
    val id: String,
    val kind: MapMarkerKind,
    var latitude: Double,
    var longitude: Double,
    val label: String = "",
    val index: Int = -1,
    val draggable: Boolean = false,
    val selected: Boolean = false,
    val tagInt: Int = 0
)

/** Optional polyline overlay drawn above or below the primary route. */
data class PolylineOverlay(
    val id: String,
    val coords: List<RouteWaypoint>,
    val color: Int,
    val widthDp: Float,
    val dashed: Boolean = false,
    val selectableIndex: Int = -1,
    val isSelected: Boolean = false
)

/** Callbacks fired by [MapCanvasView] for clicks, drags, zoom changes, and route taps. */
interface MapCanvasListener {
    fun onMapTap(lat: Double, lon: Double)
    fun onMapLongPress(lat: Double, lon: Double)
    fun onMarkerTap(marker: MapMarker)
    fun onMarkerDragMove(marker: MapMarker, lat: Double, lon: Double)
    fun onMarkerDragEnd(marker: MapMarker, lat: Double, lon: Double)
    fun onAlternativeLineTap(candidateIndex: Int)
    fun onViewportChanged(zoom: Double, centerLat: Double, centerLon: Double)
}

/**
 * Pure Kotlin hardware-accelerated 2D Web Mercator tile and vector polyline map component.
 * Provides jump-free manual pointer pan + VelocityTracker kinetic fling, focal pinch-to-zoom,
 * Google Maps-style 1-finger double-tap+slide zoom, LIFO viewport-priority tile loading,
 * parent + child zoom tile fallbacks, RAM + disk tile caching, and draggable vector handles.
 */
class MapCanvasView(ctx: Context) : View(ctx) {

    private enum class TouchMode { NONE, MARKER_DRAG, PAN, PINCH, DOUBLE_TAP_ZOOM }

    var listener: MapCanvasListener? = null

    private val density = ctx.resources.displayMetrics.density
    // Standard ~236-256dp logical tile size so Google/CARTO @2x labels are crisp and legible
    private val tileDrawPx = 256.0 * max(1.3, density * 0.92)

    // Camera state (Baku default)
    var centerLat: Double = 40.4093
        private set
    var centerLon: Double = 49.8671
        private set
    var zoom: Double = 13.0
        private set
    private val minZoom = 2.5
    private val maxZoom = 20.0

    private var tileLayer: TileLayerId = TileLayerId.CARTO_DARK
    private var darkBackground = true
    private var attributionBottomOffsetPx = 0

    // Vector overlays
    private var mainRouteCoords: List<RouteWaypoint> = emptyList()
    private var pickSpanCoords: List<RouteWaypoint> = emptyList()
    private var redOldSpanCoords: List<RouteWaypoint> = emptyList()
    private var altPolylines: List<PolylineOverlay> = emptyList()
    private var markers: List<MapMarker> = emptyList()
    private var midpointMarkers: List<MapMarker> = emptyList()
    private var activeRoutePointIndex: Int = -1

    // Viewport tracking for LIFO cancellation
    @Volatile private var vpLayer: TileLayerId = TileLayerId.CARTO_DARK
    @Volatile private var vpZoom: Int = 13
    @Volatile private var vpMinTx: Int = 0
    @Volatile private var vpMaxTx: Int = 0
    @Volatile private var vpMinTy: Int = 0
    @Volatile private var vpMaxTy: Int = 0
    @Volatile private var vpTilesCount: Int = 1 shl 13

    // Tile memory cache, disk cache & LIFO executor
    private val cacheRootDir = File(ctx.cacheDir, "map_tiles")
    private val memCache = object : LruCache<String, Bitmap>(minOf(36 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 7).toInt())) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val inFlightKeys = Collections.synchronizedSet(mutableSetOf<String>())
    private val failedCooldownUntil = ConcurrentHashMap<String, Long>()
    private val lifoQueue = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable): Boolean = offerFirst(e)
    }
    private val tileExecutor = ThreadPoolExecutor(4, 4, 15L, TimeUnit.SECONDS, lifoQueue)

    // Reusable paints
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint().apply { style = Paint.Style.FILL }
    private val gridPaint = Paint().apply {
        style = Paint.Style.STROKE
        strokeWidth = maxOf(1f, 0.7f * density)
    }

    private val routeCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF064E3B.toInt()
        strokeWidth = 9.2f * density
    }
    private val routeMainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF10B981.toInt()
        strokeWidth = 5.0f * density
    }
    private val pickGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0x55F59E0B
        strokeWidth = 13f * density
    }
    private val pickMainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFF59E0B.toInt()
        strokeWidth = 6.0f * density
    }
    private val redDashPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFFEF4444.toInt()
        strokeWidth = 5.0f * density
        pathEffect = DashPathEffect(floatArrayOf(10f * density, 7f * density), 0f)
    }
    private val altPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xCCFFFFFF.toInt()
        strokeWidth = 1.9f * density
    }

    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFFFFFFF.toInt()
    }
    private val markerShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x55000000
    }
    private val markerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFFFFFFFF.toInt()
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
    }

    private val attributionPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 10f * density
        textAlign = Paint.Align.LEFT
    }

    // Touch / drag / fling state machine
    private var touchMode = TouchMode.NONE
    private val scroller = OverScroller(ctx)
    private var cameraAnimator: ValueAnimator? = null
    private var velocityTracker: VelocityTracker? = null
    private var activePointerId = MotionEvent.INVALID_POINTER_ID

    private var draggingMarker: MapMarker? = null
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var wasDragged = false

    private var prevPanX = 0f
    private var prevPanY = 0f
    private var panTotalDist = 0.0
    private var panMoved = false

    private var doubleTapStartX = 0f
    private var doubleTapStartY = 0f
    private var doubleTapStartZoom = 13.0
    private var doubleTapSlid = false

    private var lastTapUpTimeMs = 0L
    private var lastTapUpX = 0f
    private var lastTapUpY = 0f
    private var pendingSingleTapX = 0f
    private var pendingSingleTapY = 0f
    private val pendingSingleTapRunnable = Runnable {
        listener?.let {
            val (lat, lon) = screenToLatLon(pendingSingleTapX, pendingSingleTapY)
            it.onMapTap(lat, lon)
        }
    }
    private var pendingLongPressX = 0f
    private var pendingLongPressY = 0f
    private val pendingLongPressRunnable = Runnable {
        if (touchMode == TouchMode.PAN && !panMoved) {
            removeCallbacks(pendingSingleTapRunnable)
            touchMode = TouchMode.NONE
            performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
            listener?.let {
                val (lat, lon) = screenToLatLon(pendingLongPressX, pendingLongPressY)
                it.onMapLongPress(lat, lon)
            }
        }
    }

    private var lastFlingX = 0f
    private var lastFlingY = 0f
    private val touchSlopPx = 8f * density
    private val hitRadiusPx = 28f * density
    private val doubleTapWindowMs = 260L

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            cameraAnimator?.cancel()
            scroller.forceFinished(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = detector.scaleFactor.toDouble()
            if (factor <= 0.0 || !factor.isFinite()) return false
            val deltaZoom = ln(factor) / ln(2.0)
            zoomAroundScreenPoint(zoom + deltaZoom, detector.focusX, detector.focusY)
            return true
        }
    }).apply {
        isQuickScaleEnabled = false
    }

    init {
        isClickable = true
        isFocusable = true
        pruneDiskCacheIfOversized()
    }

    // ---------------------------------------------------------------------
    // Public API for Map Controller / Activity
    // ---------------------------------------------------------------------

    fun setTileLayer(layer: TileLayerId, isDarkUi: Boolean) {
        tileLayer = layer
        darkBackground = isDarkUi || layer == TileLayerId.CARTO_DARK || layer == TileLayerId.GOOGLE_SAT || layer == TileLayerId.ESRI_SAT
        failedCooldownUntil.clear()
        invalidate()
    }

    fun setAttributionBottomOffset(px: Int) {
        if (attributionBottomOffsetPx != px) {
            attributionBottomOffsetPx = px
            invalidate()
        }
    }

    fun setCameraImmediate(lat: Double, lon: Double, z: Double) {
        cameraAnimator?.cancel()
        scroller.forceFinished(true)
        centerLat = lat.coerceIn(-84.5, 84.5)
        centerLon = normalizeLon(lon)
        zoom = z.coerceIn(minZoom, maxZoom)
        invalidate()
        listener?.onViewportChanged(zoom, centerLat, centerLon)
    }

    fun animateTo(lat: Double, lon: Double, targetZoom: Double = zoom) {
        cameraAnimator?.cancel()
        scroller.forceFinished(true)
        val startLat = centerLat
        val startLon = centerLon
        val startZ = zoom
        val endLat = lat.coerceIn(-84.5, 84.5)
        val endLon = normalizeLon(lon)
        val endZ = targetZoom.coerceIn(minZoom, maxZoom)

        cameraAnimator = ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 300L
            interpolator = DecelerateInterpolator()
            addUpdateListener { anim ->
                val t = anim.animatedValue as Float
                centerLat = startLat + (endLat - startLat) * t
                centerLon = startLon + (endLon - startLon) * t
                zoom = startZ + (endZ - startZ) * t
                invalidate()
            }
            start()
        }
        listener?.onViewportChanged(endZ, endLat, endLon)
    }

    fun adjustZoomBy(delta: Double) {
        animateTo(centerLat, centerLon, zoom + delta)
    }

    fun fitBounds(coords: List<RouteWaypoint>, topReservePx: Int = 140, bottomReservePx: Int = 260, animate: Boolean = true) {
        if (coords.isEmpty()) return
        if (coords.size == 1) {
            if (animate) animateTo(coords[0].latitude, coords[0].longitude, 15.5)
            else setCameraImmediate(coords[0].latitude, coords[0].longitude, 15.5)
            return
        }

        val viewW = max(width, resources.displayMetrics.widthPixels).toDouble()
        val viewH = max(height, resources.displayMetrics.heightPixels).toDouble()
        val padX = 48.0 * density
        val availW = max(180.0, viewW - padX * 2)
        val availH = max(180.0, viewH - topReservePx - bottomReservePx - 40.0 * density)

        var minLat = Double.MAX_VALUE
        var maxLat = -Double.MAX_VALUE
        var minLon = Double.MAX_VALUE
        var maxLon = -Double.MAX_VALUE
        for (c in coords) {
            if (c.latitude < minLat) minLat = c.latitude
            if (c.latitude > maxLat) maxLat = c.latitude
            if (c.longitude < minLon) minLon = c.longitude
            if (c.longitude > maxLon) maxLon = c.longitude
        }

        val midLat = (minLat + maxLat) * 0.5
        val midLon = (minLon + maxLon) * 0.5

        val normSpanX = max(1e-7, (maxLon - minLon) / 360.0)
        val normSpanY = max(1e-7, abs(latToNormY(minLat) - latToNormY(maxLat)))

        val zoomX = ln(availW / (normSpanX * tileDrawPx)) / ln(2.0)
        val zoomY = ln(availH / (normSpanY * tileDrawPx)) / ln(2.0)
        val targetZ = min(zoomX, zoomY).coerceIn(4.0, 17.6)

        val offsetCenterY = (bottomReservePx - topReservePx) * 0.45
        val ws = tileDrawPx * 2.0.pow(targetZ)
        val centerNormY = latToNormY(midLat) + (offsetCenterY / ws)
        val shiftedLat = normYToLat(centerNormY)

        if (animate) animateTo(shiftedLat, midLon, targetZ)
        else setCameraImmediate(shiftedLat, midLon, targetZ)
    }

    fun setRouteOverlays(
        mainCoords: List<RouteWaypoint>,
        pickSpan: List<RouteWaypoint> = emptyList(),
        redSpan: List<RouteWaypoint> = emptyList(),
        altLines: List<PolylineOverlay> = emptyList(),
        markerList: List<MapMarker> = emptyList(),
        midpoints: List<MapMarker> = emptyList(),
        highlightIdx: Int = -1
    ) {
        mainRouteCoords = mainCoords
        pickSpanCoords = pickSpan
        redOldSpanCoords = redSpan
        altPolylines = altLines
        markers = markerList
        midpointMarkers = midpoints
        activeRoutePointIndex = highlightIdx
        invalidate()
    }

    /** Builds evenly spaced viewport-aware '+' reshape pins along the visible portion of the main route. */
    fun computeVisibleReshapeHandles(
        points: List<RoutePoint>,
        existingWaypoints: List<RouteWaypoint>,
        maxHandles: Int = 5
    ): List<MapMarker> {
        if (points.size < 4 || width <= 0 || height <= 0) return emptyList()
        val spacingPx = 150.0 * density
        val wpClearancePx = 56.0 * density
        val handles = mutableListOf<MapMarker>()
        var lastX = -1e9
        var lastY = -1e9

        for (i in 1 until points.lastIndex) {
            val pt = points[i]
            val pScreen = latLonToScreen(pt.latitude, pt.longitude)
            if (pScreen.x < 24f * density || pScreen.x > width - 24f * density) continue
            if (pScreen.y < 80f * density || pScreen.y > height - max(180f * density, attributionBottomOffsetPx + 36f * density)) continue

            if (hypot(pScreen.x - lastX, pScreen.y - lastY) < spacingPx) continue

            val nearExisting = existingWaypoints.any { wp ->
                val ws = latLonToScreen(wp.latitude, wp.longitude)
                hypot((pScreen.x - ws.x).toDouble(), (pScreen.y - ws.y).toDouble()) < wpClearancePx
            }
            if (nearExisting) continue

            handles.add(
                MapMarker(
                    id = "reshape_$i",
                    kind = MapMarkerKind.RESHAPE_PLUS,
                    latitude = pt.latitude,
                    longitude = pt.longitude,
                    label = "+",
                    index = i,
                    draggable = true
                )
            )
            lastX = pScreen.x.toDouble()
            lastY = pScreen.y.toDouble()
            if (handles.size >= maxHandles) break
        }
        return handles
    }

    // ---------------------------------------------------------------------
    // Web Mercator Projection Math
    // ---------------------------------------------------------------------

    private fun normalizeLon(lon: Double): Double {
        var l = lon
        while (l < -180.0) l += 360.0
        while (l > 180.0) l -= 360.0
        return l
    }

    private fun latToNormY(lat: Double): Double {
        val clamped = lat.coerceIn(-85.051128, 85.051128)
        val sinLat = sin(Math.toRadians(clamped))
        return 0.5 - ln((1.0 + sinLat) / (1.0 - sinLat)) / (4.0 * PI)
    }

    private fun normYToLat(y: Double): Double {
        val n = PI - 2.0 * PI * y.coerceIn(0.0, 1.0)
        return Math.toDegrees(atan(sinh(n)))
    }

    private fun lonToNormX(lon: Double): Double = (normalizeLon(lon) + 180.0) / 360.0

    private fun latLonToScreen(lat: Double, lon: Double): PointF {
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws
        val centerWy = latToNormY(centerLat) * ws
        val ptWx = lonToNormX(lon) * ws
        val ptWy = latToNormY(lat) * ws

        var dx = ptWx - centerWx
        if (dx > ws * 0.5) dx -= ws
        if (dx < -ws * 0.5) dx += ws

        return PointF(
            (width * 0.5 + dx).toFloat(),
            (height * 0.5 + (ptWy - centerWy)).toFloat()
        )
    }

    fun screenToLatLon(sx: Float, sy: Float): Pair<Double, Double> {
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws
        val centerWy = latToNormY(centerLat) * ws
        val wx = centerWx + (sx - width * 0.5)
        val wy = (centerWy + (sy - height * 0.5)).coerceIn(0.0, ws)
        val lon = normalizeLon((wx / ws) * 360.0 - 180.0)
        val lat = normYToLat(wy / ws)
        return lat to lon
    }

    private fun panByPixels(dx: Double, dy: Double) {
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws + dx
        val centerWy = (latToNormY(centerLat) * ws + dy).coerceIn(ws * 0.04, ws * 0.96)
        centerLon = normalizeLon((centerWx / ws) * 360.0 - 180.0)
        centerLat = normYToLat(centerWy / ws).coerceIn(-84.5, 84.5)
        invalidate()
        listener?.onViewportChanged(zoom, centerLat, centerLon)
    }

    private fun zoomAroundScreenPoint(targetZoom: Double, focusX: Float, focusY: Float) {
        val (focusLat, focusLon) = screenToLatLon(focusX, focusY)
        zoom = targetZoom.coerceIn(minZoom, maxZoom)
        val ws = tileDrawPx * 2.0.pow(zoom)
        val focusWx = lonToNormX(focusLon) * ws
        val focusWy = latToNormY(focusLat) * ws
        val newCenterWx = focusWx - (focusX - width * 0.5)
        val newCenterWy = (focusWy - (focusY - height * 0.5)).coerceIn(ws * 0.04, ws * 0.96)
        centerLon = normalizeLon((newCenterWx / ws) * 360.0 - 180.0)
        centerLat = normYToLat(newCenterWy / ws).coerceIn(-84.5, 84.5)
        invalidate()
        listener?.onViewportChanged(zoom, centerLat, centerLon)
    }

    // ---------------------------------------------------------------------
    // Tile Caching, Bidirectional Fallbacks & LIFO Priority Fetching
    // ---------------------------------------------------------------------

    private fun maxNativeZoomFor(layer: TileLayerId): Int = when (layer) {
        TileLayerId.OSM_STREET, TileLayerId.ESRI_SAT -> 19
        else -> 20
    }

    private fun buildTileUrl(layer: TileLayerId, z: Int, x: Int, y: Int): String {
        val hostIdx3 = (x + y).mod(3)
        val hostIdx4 = (x + y) and 3
        val sub = "abc"[hostIdx3]
        return when (layer) {
            TileLayerId.GOOGLE_STREET -> "https://mt$hostIdx4.google.com/vt/lyrs=m&hl=az&scale=2&x=$x&y=$y&z=$z"
            TileLayerId.GOOGLE_SAT -> "https://mt$hostIdx4.google.com/vt/lyrs=y&hl=az&scale=2&x=$x&y=$y&z=$z"
            TileLayerId.CARTO_STREET -> "https://$sub.basemaps.cartocdn.com/rastertiles/voyager/$z/$x/$y@2x.png"
            TileLayerId.OSM_STREET -> "https://tile.openstreetmap.org/$z/$x/$y.png"
            TileLayerId.ESRI_SAT -> "https://server.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/$z/$y/$x"
            TileLayerId.CARTO_DARK -> "https://$sub.basemaps.cartocdn.com/dark_all/$z/$x/$y@2x.png"
        }
    }

    private fun tileKey(layer: TileLayerId, z: Int, x: Int, y: Int): String = "${layer.name}_${z}_${x}_${y}"

    private fun isTileStillRelevant(layer: TileLayerId, z: Int, tx: Int, ty: Int): Boolean {
        if (layer != vpLayer || abs(z - vpZoom) > 1) return false
        if (ty < vpMinTy - 1 || ty > vpMaxTy + 1) return false
        val c = vpTilesCount
        for (rawX in (vpMinTx - 1)..(vpMaxTx + 1)) {
            if (((rawX % c) + c) % c == tx) return true
        }
        return false
    }

    private fun getTileBitmapOrQueue(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        val key = tileKey(layer, z, x, y)
        memCache.get(key)?.let { return it }

        val now = System.currentTimeMillis()
        val failUntil = failedCooldownUntil[key]
        if (failUntil != null && now < failUntil) return null

        if (!inFlightKeys.contains(key)) {
            inFlightKeys.add(key)
            tileExecutor.execute {
                try {
                    if (!isTileStillRelevant(layer, z, x, y)) {
                        // Still try local disk cache cheaply without network
                        val local = readDiskTileOnly(layer, z, x, y)
                        if (local != null) {
                            memCache.put(key, local)
                            postInvalidate()
                        }
                        return@execute
                    }
                    val bmp = loadFromDiskOrNetwork(layer, z, x, y)
                    if (bmp != null) {
                        failedCooldownUntil.remove(key)
                        memCache.put(key, bmp)
                        postInvalidate()
                    } else {
                        failedCooldownUntil[key] = System.currentTimeMillis() + 8_000L
                    }
                } finally {
                    inFlightKeys.remove(key)
                }
            }
        }
        return null
    }

    private fun readDiskTileOnly(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        val file = File(File(cacheRootDir, layer.name), "${z}_${x}_${y}.png")
        if (file.exists() && file.length() > 64) {
            try {
                return BitmapFactory.decodeFile(file.absolutePath)
            } catch (_: Exception) {
            }
        }
        return null
    }

    private fun loadFromDiskOrNetwork(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        readDiskTileOnly(layer, z, x, y)?.let { return it }

        var conn: HttpURLConnection? = null
        return try {
            val url = URL(buildTileUrl(layer, z, x, y))
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 6000
                readTimeout = 8000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MarsrutStudiyasi/2.1")
            }
            if (conn.responseCode in 200..299) {
                val bytes = conn.inputStream.readBytes()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    val layerDir = File(cacheRootDir, layer.name)
                    if (!layerDir.exists()) layerDir.mkdirs()
                    FileOutputStream(File(layerDir, "${z}_${x}_${y}.png")).use { it.write(bytes) }
                }
                bmp
            } else {
                null
            }
        } catch (_: Exception) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun pruneDiskCacheIfOversized() {
        tileExecutor.execute {
            try {
                if (!cacheRootDir.exists()) return@execute
                val files = cacheRootDir.walkTopDown().filter { it.isFile }.toList()
                if (files.size > 1600) {
                    files.sortedBy { it.lastModified() }.take(files.size - 1100).forEach { it.delete() }
                }
            } catch (_: Exception) {
            }
        }
    }

    // ---------------------------------------------------------------------
    // Canvas Rendering
    // ---------------------------------------------------------------------

    override fun computeScroll() {
        if (scroller.computeScrollOffset()) {
            val currX = scroller.currX.toFloat()
            val currY = scroller.currY.toFloat()
            val dx = lastFlingX - currX
            val dy = lastFlingY - currY
            lastFlingX = currX
            lastFlingY = currY
            if (abs(dx) < 280f && abs(dy) < 280f) {
                panByPixels(dx.toDouble(), dy.toDouble())
            }
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        bgPaint.color = if (darkBackground) 0xFF0B1220.toInt() else 0xFFE8EEF5.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        drawTiles(canvas)
        drawRoutePolylines(canvas)
        drawMarkers(canvas)

        attributionPaint.color = if (darkBackground) 0x99CBD5E1.toInt() else 0x99334155.toInt()
        val attrY = (height - attributionBottomOffsetPx - 10f * density).coerceIn(28f * density, height - 10f * density)
        canvas.drawText(tileLayer.attribution, 12f * density, attrY, attributionPaint)
    }

    private fun drawTiles(canvas: Canvas) {
        val tileZ = floor(zoom + 0.35).toInt().coerceIn(2, maxNativeZoomFor(tileLayer))
        val tilesCount = 1 shl tileZ
        val totalWorldPx = tileDrawPx * 2.0.pow(zoom)
        val tileScreenSize = (totalWorldPx / tilesCount).toFloat()

        val centerWx = lonToNormX(centerLon) * totalWorldPx
        val centerWy = latToNormY(centerLat) * totalWorldPx
        val topLeftWx = centerWx - width * 0.5
        val topLeftWy = centerWy - height * 0.5

        val startTileX = floor(topLeftWx / tileScreenSize).toInt()
        val endTileX = floor((topLeftWx + width) / tileScreenSize).toInt()
        val startTileY = floor(topLeftWy / tileScreenSize).toInt().coerceIn(0, tilesCount - 1)
        val endTileY = floor((topLeftWy + height) / tileScreenSize).toInt().coerceIn(0, tilesCount - 1)

        // Publish current viewport coordinates for LIFO relevancy filter
        vpLayer = tileLayer
        vpZoom = tileZ
        vpTilesCount = tilesCount
        vpMinTx = startTileX
        vpMaxTx = endTileX
        vpMinTy = startTileY
        vpMaxTy = endTileY

        val srcRect = Rect()
        val dstRect = RectF()
        val childDstRect = RectF()
        gridPaint.color = if (darkBackground) 0xFF182235.toInt() else 0xFFD0D9E6.toInt()

        for (ty in startTileY..endTileY) {
            for (txRaw in startTileX..endTileX) {
                val tx = ((txRaw % tilesCount) + tilesCount) % tilesCount
                val left = (txRaw * tileScreenSize - topLeftWx).toFloat()
                val top = (ty * tileScreenSize - topLeftWy).toFloat()
                dstRect.set(left, top, left + tileScreenSize + 0.6f, top + tileScreenSize + 0.6f)

                val bmp = getTileBitmapOrQueue(tileLayer, tileZ, tx, ty)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, dstRect, tilePaint)
                } else {
                    var drawnFallback = false
                    // Fallback A: parent tiles when zooming in (dz = 1..4)
                    for (dz in 1..4) {
                        val pz = tileZ - dz
                        if (pz < 2) break
                        val factor = 1 shl dz
                        val ptx = tx / factor
                        val pty = ty / factor
                        val parentBmp = memCache.get(tileKey(tileLayer, pz, ptx, pty))
                        if (parentBmp != null) {
                            val subW = parentBmp.width / factor
                            val subH = parentBmp.height / factor
                            val sx = (tx % factor) * subW
                            val sy = (ty % factor) * subH
                            srcRect.set(sx, sy, sx + subW, sy + subH)
                            canvas.drawBitmap(parentBmp, srcRect, dstRect, tilePaint)
                            drawnFallback = true
                            break
                        }
                    }

                    // Fallback B: child tiles when zooming out quickly
                    if (!drawnFallback && tileZ < maxNativeZoomFor(tileLayer)) {
                        val cz = tileZ + 1
                        val half = tileScreenSize * 0.5f
                        var anyChild = false
                        for (oy in 0..1) {
                            for (ox in 0..1) {
                                val childBmp = memCache.get(tileKey(tileLayer, cz, tx * 2 + ox, ty * 2 + oy))
                                if (childBmp != null) {
                                    childDstRect.set(
                                        left + ox * half,
                                        top + oy * half,
                                        left + (ox + 1) * half + 0.5f,
                                        top + (oy + 1) * half + 0.5f
                                    )
                                    canvas.drawBitmap(childBmp, null, childDstRect, tilePaint)
                                    anyChild = true
                                }
                            }
                        }
                        if (anyChild) drawnFallback = true
                    }

                    if (!drawnFallback) {
                        canvas.drawRect(dstRect, gridPaint)
                    }
                }
            }
        }
    }

    private fun buildPathFromCoords(coords: List<RouteWaypoint>): Path? {
        if (coords.size < 2) return null
        val path = Path()
        val p0 = latLonToScreen(coords[0].latitude, coords[0].longitude)
        path.moveTo(p0.x, p0.y)
        for (i in 1 until coords.size) {
            val pt = latLonToScreen(coords[i].latitude, coords[i].longitude)
            path.lineTo(pt.x, pt.y)
        }
        return path
    }

    private fun drawRoutePolylines(canvas: Canvas) {
        for (poly in altPolylines) {
            if (poly.isSelected) continue
            val path = buildPathFromCoords(poly.coords) ?: continue
            altPaint.color = poly.color
            altPaint.strokeWidth = poly.widthDp * density
            altPaint.pathEffect = if (poly.dashed) DashPathEffect(floatArrayOf(11f * density, 7f * density), 0f) else null
            canvas.drawPath(path, altPaint)
        }

        buildPathFromCoords(mainRouteCoords)?.let { mainPath ->
            canvas.drawPath(mainPath, routeCasingPaint)
            canvas.drawPath(mainPath, routeMainPaint)
            drawDirectionArrows(canvas, mainRouteCoords)
        }

        buildPathFromCoords(redOldSpanCoords)?.let { redPath ->
            canvas.drawPath(redPath, redDashPaint)
        }

        buildPathFromCoords(pickSpanCoords)?.let { pickPath ->
            canvas.drawPath(pickPath, pickGlowPaint)
            canvas.drawPath(pickPath, pickMainPaint)
        }

        for (poly in altPolylines) {
            if (!poly.isSelected) continue
            val path = buildPathFromCoords(poly.coords) ?: continue
            altPaint.color = 0x55FFFFFF
            altPaint.strokeWidth = (poly.widthDp + 4.5f) * density
            altPaint.pathEffect = null
            canvas.drawPath(path, altPaint)

            altPaint.color = poly.color
            altPaint.strokeWidth = poly.widthDp * density
            altPaint.pathEffect = if (poly.dashed) DashPathEffect(floatArrayOf(14f * density, 6f * density), 0f) else null
            canvas.drawPath(path, altPaint)
        }
    }

    private fun drawDirectionArrows(canvas: Canvas, coords: List<RouteWaypoint>) {
        if (coords.size < 2) return
        var lastArrowX = -1e9
        var lastArrowY = -1e9
        val minSpacing = 120.0 * density
        val headSize = 5.5f * density

        for (i in 0 until coords.lastIndex) {
            val a = latLonToScreen(coords[i].latitude, coords[i].longitude)
            val b = latLonToScreen(coords[i + 1].latitude, coords[i + 1].longitude)
            val segLen = hypot((b.x - a.x).toDouble(), (b.y - a.y).toDouble())
            if (segLen < 26.0 * density) continue

            val mx = (a.x + b.x) * 0.5f
            val my = (a.y + b.y) * 0.5f
            if (mx < 0 || mx > width || my < 0 || my > height) continue
            if (hypot(mx - lastArrowX, my - lastArrowY) < minSpacing) continue

            val angle = atan2((b.y - a.y).toDouble(), (b.x - a.x).toDouble())
            val p1x = mx - (headSize * cos(angle - 0.55)).toFloat()
            val p1y = my - (headSize * sin(angle - 0.55)).toFloat()
            val p2x = mx - (headSize * cos(angle + 0.55)).toFloat()
            val p2y = my - (headSize * sin(angle + 0.55)).toFloat()

            canvas.drawLine(p1x, p1y, mx, my, arrowPaint)
            canvas.drawLine(p2x, p2y, mx, my, arrowPaint)
            lastArrowX = mx.toDouble()
            lastArrowY = my.toDouble()
        }
    }

    private fun drawMarkers(canvas: Canvas) {
        if (zoom >= 14.2) {
            for (m in midpointMarkers) {
                val p = latLonToScreen(m.latitude, m.longitude)
                if (p.x < -30 || p.x > width + 30 || p.y < -30 || p.y > height + 30) continue
                val r = 9f * density
                markerFillPaint.color = 0xCC0EA5E9.toInt()
                markerStrokePaint.strokeWidth = 1.6f * density
                canvas.drawCircle(p.x, p.y, r, markerFillPaint)
                canvas.drawCircle(p.x, p.y, r, markerStrokePaint)
                markerTextPaint.textSize = 11f * density
                canvas.drawText("+", p.x, p.y + 3.8f * density, markerTextPaint)
            }
        }

        for (m in markers) {
            val p = latLonToScreen(m.latitude, m.longitude)
            if (p.x < -60 || p.x > width + 60 || p.y < -60 || p.y > height + 60) continue
            val isActivelyDragged = (draggingMarker?.id == m.id && wasDragged)

            when (m.kind) {
                MapMarkerKind.VERTEX -> {
                    val isSel = m.index == activeRoutePointIndex || m.selected || isActivelyDragged
                    val r = (if (isSel) 9.5f else 6.2f) * density
                    markerFillPaint.color = if (isSel) 0xFFF59E0B.toInt() else 0xFFEF4444.toInt()
                    markerStrokePaint.strokeWidth = (if (isSel) 2.6f else 1.8f) * density
                    canvas.drawCircle(p.x, p.y, r, markerFillPaint)
                    canvas.drawCircle(p.x, p.y, r, markerStrokePaint)
                }
                MapMarkerKind.RESHAPE_PLUS -> {
                    val r = (if (isActivelyDragged) 13.5f else 11f) * density
                    canvas.drawCircle(p.x, p.y + 1.5f * density, r, markerShadowPaint)
                    markerFillPaint.color = 0xFFFFFFFF.toInt()
                    markerStrokePaint.strokeWidth = 2f * density
                    val savedColor = markerStrokePaint.color
                    markerStrokePaint.color = 0xFF6366F1.toInt()
                    canvas.drawCircle(p.x, p.y, r, markerFillPaint)
                    canvas.drawCircle(p.x, p.y, r, markerStrokePaint)
                    markerStrokePaint.color = savedColor
                    val prevColor = markerTextPaint.color
                    markerTextPaint.color = 0xFF4F46E5.toInt()
                    markerTextPaint.textSize = 14f * density
                    canvas.drawText("+", p.x, p.y + 4.8f * density, markerTextPaint)
                    markerTextPaint.color = prevColor
                }
                MapMarkerKind.MY_LOCATION -> {
                    markerFillPaint.color = 0x333B82F6
                    canvas.drawCircle(p.x, p.y, 18f * density, markerFillPaint)
                    markerFillPaint.color = 0xFF3B82F6.toInt()
                    markerStrokePaint.strokeWidth = 2.5f * density
                    canvas.drawCircle(p.x, p.y, 8f * density, markerFillPaint)
                    canvas.drawCircle(p.x, p.y, 8f * density, markerStrokePaint)
                }
                MapMarkerKind.PLAYBACK_CURSOR -> {
                    markerFillPaint.color = 0x4410B981
                    canvas.drawCircle(p.x, p.y, 20f * density, markerFillPaint)
                    markerFillPaint.color = 0xFF10B981.toInt()
                    markerStrokePaint.strokeWidth = 3f * density
                    canvas.drawCircle(p.x, p.y, 10.5f * density, markerFillPaint)
                    canvas.drawCircle(p.x, p.y, 10.5f * density, markerStrokePaint)
                }
                MapMarkerKind.LIVE_SIM_CURSOR -> {
                    markerFillPaint.color = 0x448B5CF6
                    canvas.drawCircle(p.x, p.y, 22f * density, markerFillPaint)
                    markerFillPaint.color = 0xFF8B5CF6.toInt()
                    markerStrokePaint.strokeWidth = 2.8f * density
                    canvas.drawCircle(p.x, p.y, 11.5f * density, markerFillPaint)
                    canvas.drawCircle(p.x, p.y, 11.5f * density, markerStrokePaint)
                    markerFillPaint.color = 0xFF10B981.toInt()
                    canvas.drawCircle(p.x, p.y, 4.8f * density, markerFillPaint)
                }
                MapMarkerKind.TELEPORT_PIN -> {
                    drawPinBadge(canvas, p.x, p.y, 14.5f, 0xFF8B5CF6.toInt(), m.label.ifBlank { "TP" }, true)
                }
                MapMarkerKind.ALT_BADGE -> {
                    markerTextPaint.textSize = 11.5f * density
                    val txt = m.label
                    val tw = markerTextPaint.measureText(txt)
                    val bw = tw + 18f * density
                    val bh = 24f * density
                    val rect = RectF(p.x - bw * 0.5f, p.y - bh * 0.5f, p.x + bw * 0.5f, p.y + bh * 0.5f)
                    markerFillPaint.color = if (m.selected) 0xFF0284C7.toInt() else 0xEE1E293B.toInt()
                    markerStrokePaint.strokeWidth = 1.6f * density
                    canvas.drawRoundRect(rect, 99f, 99f, markerFillPaint)
                    canvas.drawRoundRect(rect, 99f, 99f, markerStrokePaint)
                    canvas.drawText(txt, p.x, p.y + 4.2f * density, markerTextPaint)
                }
                MapMarkerKind.SEARCH_PIN -> {
                    drawPinBadge(canvas, p.x, p.y, 14.5f, 0xFFF59E0B.toInt(), "?", true)
                }
                else -> {
                    val color = when (m.kind) {
                        MapMarkerKind.START_A -> 0xFF10B981.toInt()
                        MapMarkerKind.END_B -> 0xFFEF4444.toInt()
                        MapMarkerKind.WAYPOINT -> 0xFF2563EB.toInt()
                        MapMarkerKind.SHORTCUT_1 -> 0xFF10B981.toInt()
                        MapMarkerKind.SHORTCUT_2 -> 0xFFEF4444.toInt()
                        MapMarkerKind.SHORTCUT_VIA -> 0xFF8B5CF6.toInt()
                        else -> 0xFF0EA5E9.toInt()
                    }
                    val radiusDp = when (m.kind) {
                        MapMarkerKind.SHORTCUT_1, MapMarkerKind.SHORTCUT_2 -> 15.5f
                        MapMarkerKind.START_A, MapMarkerKind.END_B -> 14.5f
                        else -> 13f
                    }
                    drawPinBadge(canvas, p.x, p.y, radiusDp, color, m.label, m.selected || isActivelyDragged)
                }
            }
        }
    }

    private fun drawPinBadge(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radiusDp: Float,
        fillColor: Int,
        label: String,
        selected: Boolean
    ) {
        val r = radiusDp * density
        canvas.drawCircle(cx, cy + 2.2f * density, r + 1f * density, markerShadowPaint)
        if (selected) {
            markerFillPaint.color = 0x55F59E0B
            canvas.drawCircle(cx, cy, r + 6.5f * density, markerFillPaint)
        }
        markerFillPaint.color = fillColor
        markerStrokePaint.strokeWidth = 2.6f * density
        canvas.drawCircle(cx, cy, r, markerFillPaint)
        canvas.drawCircle(cx, cy, r, markerStrokePaint)
        if (label.isNotEmpty()) {
            markerTextPaint.textSize = (if (label.length > 2) 10.5f else 12.5f) * density
            canvas.drawText(label, cx, cy + 4.3f * density, markerTextPaint)
        }
    }

    // ---------------------------------------------------------------------
    // Jump-Free Touch State Machine (Pan, Kinetic Fling, Pinch & 1-Finger Double-Tap-Drag Zoom)
    // ---------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked

        // Feed ScaleGestureDetector only when multiple fingers or active pinch
        if (touchMode == TouchMode.PINCH || event.pointerCount >= 2) {
            scaleDetector.onTouchEvent(event)
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                removeCallbacks(pendingSingleTapRunnable)
                removeCallbacks(pendingLongPressRunnable)
                scroller.forceFinished(true)
                cameraAnimator?.cancel()
                recycleVelocityTracker()
                velocityTracker = VelocityTracker.obtain().apply { addMovement(event) }

                val now = System.currentTimeMillis()
                val nearLastTap = now - lastTapUpTimeMs <= doubleTapWindowMs &&
                    hypot((event.x - lastTapUpX).toDouble(), (event.y - lastTapUpY).toDouble()) <= 44.0 * density

                if (nearLastTap) {
                    lastTapUpTimeMs = 0L
                    touchMode = TouchMode.DOUBLE_TAP_ZOOM
                    doubleTapStartX = event.x
                    doubleTapStartY = event.y
                    doubleTapStartZoom = zoom
                    doubleTapSlid = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                val hit = findHitMarker(event.x, event.y, draggableOnly = true)
                if (hit != null) {
                    touchMode = TouchMode.MARKER_DRAG
                    draggingMarker = hit
                    dragStartX = event.x
                    dragStartY = event.y
                    wasDragged = false
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }

                touchMode = TouchMode.PAN
                activePointerId = event.getPointerId(0)
                prevPanX = event.x
                prevPanY = event.y
                panTotalDist = 0.0
                panMoved = false
                pendingLongPressX = event.x
                pendingLongPressY = event.y
                postDelayed(pendingLongPressRunnable, 520L)
                parent?.requestDisallowInterceptTouchEvent(true)
                return true
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                removeCallbacks(pendingSingleTapRunnable)
                removeCallbacks(pendingLongPressRunnable)
                scroller.forceFinished(true)
                cameraAnimator?.cancel()
                draggingMarker = null
                wasDragged = false
                touchMode = TouchMode.PINCH
                scaleDetector.onTouchEvent(event)
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                when (touchMode) {
                    TouchMode.MARKER_DRAG -> {
                        val dm = draggingMarker ?: return true
                        val moved = hypot((event.x - dragStartX).toDouble(), (event.y - dragStartY).toDouble())
                        if (!wasDragged && moved > touchSlopPx) wasDragged = true
                        if (wasDragged) {
                            val (lat, lon) = screenToLatLon(event.x, event.y)
                            dm.latitude = lat
                            dm.longitude = lon
                            invalidate()
                            listener?.onMarkerDragMove(dm, lat, lon)
                        }
                    }

                    TouchMode.DOUBLE_TAP_ZOOM -> {
                        val dy = event.y - doubleTapStartY
                        if (!doubleTapSlid && abs(dy) > touchSlopPx) doubleTapSlid = true
                        if (doubleTapSlid) {
                            val targetZoom = doubleTapStartZoom + (dy / (140f * density))
                            zoomAroundScreenPoint(targetZoom, doubleTapStartX, doubleTapStartY)
                        }
                    }

                    TouchMode.PINCH -> {
                        // Already fed to scaleDetector above; keep pan anchor fresh cleanly
                    }

                    TouchMode.PAN -> {
                        val idx = event.findPointerIndex(activePointerId)
                        if (idx < 0) return true
                        velocityTracker?.addMovement(event)
                        val x = event.getX(idx)
                        val y = event.getY(idx)
                        val dx = (prevPanX - x).toDouble()
                        val dy = (prevPanY - y).toDouble()
                        prevPanX = x
                        prevPanY = y
                        panTotalDist += hypot(dx, dy)
                        if (!panMoved && panTotalDist > touchSlopPx) {
                            panMoved = true
                            removeCallbacks(pendingLongPressRunnable)
                        }
                        if (panMoved) {
                            panByPixels(dx, dy)
                        }
                    }

                    TouchMode.NONE -> Unit
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP -> {
                if (touchMode == TouchMode.PINCH) {
                    val liftedIdx = event.actionIndex
                    val remainingIdx = if (liftedIdx == 0) 1 else 0
                    if (remainingIdx < event.pointerCount) {
                        activePointerId = event.getPointerId(remainingIdx)
                        prevPanX = event.getX(remainingIdx)
                        prevPanY = event.getY(remainingIdx)
                        panMoved = true // Prevent accidental single-tap on pinch end
                    }
                    if (event.pointerCount <= 2) {
                        touchMode = TouchMode.PAN
                        velocityTracker?.clear()
                    }
                } else if (touchMode == TouchMode.PAN) {
                    val liftedIdx = event.actionIndex
                    if (event.getPointerId(liftedIdx) == activePointerId) {
                        val newIdx = if (liftedIdx == 0) 1 else 0
                        if (newIdx < event.pointerCount) {
                            activePointerId = event.getPointerId(newIdx)
                            prevPanX = event.getX(newIdx)
                            prevPanY = event.getY(newIdx)
                        }
                    }
                }
                return true
            }

            MotionEvent.ACTION_UP -> {
                removeCallbacks(pendingLongPressRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                when (touchMode) {
                    TouchMode.MARKER_DRAG -> {
                        val dm = draggingMarker
                        val finishedDrag = wasDragged
                        val (lat, lon) = screenToLatLon(event.x, event.y)
                        draggingMarker = null
                        wasDragged = false
                        touchMode = TouchMode.NONE
                        if (dm != null) {
                            if (finishedDrag) {
                                dm.latitude = lat
                                dm.longitude = lon
                                invalidate()
                                listener?.onMarkerDragEnd(dm, lat, lon)
                            } else {
                                listener?.onMarkerTap(dm)
                            }
                        }
                    }

                    TouchMode.DOUBLE_TAP_ZOOM -> {
                        touchMode = TouchMode.NONE
                        if (!doubleTapSlid) {
                            val targetZ = (zoom + 1.2).coerceAtMost(maxZoom)
                            val (tapLat, tapLon) = screenToLatLon(doubleTapStartX, doubleTapStartY)
                            animateTo((centerLat + tapLat) * 0.5, (centerLon + tapLon) * 0.5, targetZ)
                        }
                    }

                    TouchMode.PAN -> {
                        touchMode = TouchMode.NONE
                        if (panMoved) {
                            velocityTracker?.let { vt ->
                                vt.computeCurrentVelocity(1000, 6500f * density)
                                val vx = vt.getXVelocity(activePointerId)
                                val vy = vt.getYVelocity(activePointerId)
                                if (hypot(vx.toDouble(), vy.toDouble()) > 160.0 * density) {
                                    lastFlingX = 0f
                                    lastFlingY = 0f
                                    scroller.fling(0, 0, vx.toInt(), vy.toInt(), -8000, 8000, -8000, 8000)
                                    postInvalidateOnAnimation()
                                }
                            }
                        } else {
                            // Tapping markers / midpoints / alt lines fires immediately!
                            if (!tryHandleDirectOverlayTap(event.x, event.y)) {
                                lastTapUpTimeMs = System.currentTimeMillis()
                                lastTapUpX = event.x
                                lastTapUpY = event.y
                                pendingSingleTapX = event.x
                                pendingSingleTapY = event.y
                                postDelayed(pendingSingleTapRunnable, doubleTapWindowMs)
                            }
                        }
                    }

                    TouchMode.PINCH, TouchMode.NONE -> {
                        touchMode = TouchMode.NONE
                    }
                }
                recycleVelocityTracker()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                removeCallbacks(pendingLongPressRunnable)
                parent?.requestDisallowInterceptTouchEvent(false)
                draggingMarker = null
                wasDragged = false
                touchMode = TouchMode.NONE
                recycleVelocityTracker()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun recycleVelocityTracker() {
        velocityTracker?.recycle()
        velocityTracker = null
    }

    private fun findHitMarker(sx: Float, sy: Float, draggableOnly: Boolean): MapMarker? {
        var best: MapMarker? = null
        var bestDist = hitRadiusPx.toDouble()
        for (m in markers.asReversed()) {
            if (draggableOnly && !m.draggable) continue
            val p = latLonToScreen(m.latitude, m.longitude)
            val d = hypot((p.x - sx).toDouble(), (p.y - sy).toDouble())
            if (d <= bestDist) {
                bestDist = d
                best = m
            }
        }
        return best
    }

    private fun findHitMidpoint(sx: Float, sy: Float): MapMarker? {
        if (zoom < 14.2) return null
        for (m in midpointMarkers) {
            val p = latLonToScreen(m.latitude, m.longitude)
            if (hypot((p.x - sx).toDouble(), (p.y - sy).toDouble()) <= hitRadiusPx * 0.85) return m
        }
        return null
    }

    private fun tryHandleDirectOverlayTap(sx: Float, sy: Float): Boolean {
        findHitMarker(sx, sy, draggableOnly = false)?.let { m ->
            listener?.onMarkerTap(m)
            return true
        }
        findHitMidpoint(sx, sy)?.let { m ->
            listener?.onMarkerTap(m)
            return true
        }
        val hitSelectable = findBestSelectableAltLine(sx, sy)
        if (hitSelectable >= 0) {
            listener?.onAlternativeLineTap(hitSelectable)
            return true
        }
        return false
    }

    private fun findBestSelectableAltLine(sx: Float, sy: Float): Int {
        val selectable = altPolylines.filter { it.selectableIndex >= 0 && it.coords.size >= 2 }
        if (selectable.isEmpty()) return -1

        val maxHitPx = 22.0 * density
        val matches = mutableListOf<Pair<PolylineOverlay, Double>>()
        for (poly in selectable) {
            val dist = minScreenDistanceToPolyline(sx, sy, poly.coords)
            if (dist <= maxHitPx) matches.add(poly to dist)
        }
        if (matches.isEmpty()) return -1
        if (matches.size == 1) return matches[0].first.selectableIndex

        return matches.sortedWith(compareBy<Pair<PolylineOverlay, Double>> { it.first.isSelected }.thenBy { it.second }).first().first.selectableIndex
    }

    private fun minScreenDistanceToPolyline(sx: Float, sy: Float, coords: List<RouteWaypoint>): Double {
        var best = Double.MAX_VALUE
        var prev = latLonToScreen(coords[0].latitude, coords[0].longitude)
        for (i in 1 until coords.size) {
            val curr = latLonToScreen(coords[i].latitude, coords[i].longitude)
            val d = pointToSegmentDistance(sx.toDouble(), sy.toDouble(), prev.x.toDouble(), prev.y.toDouble(), curr.x.toDouble(), curr.y.toDouble())
            if (d < best) best = d
            prev = curr
        }
        return best
    }

    private fun pointToSegmentDistance(px: Double, py: Double, ax: Double, ay: Double, bx: Double, by: Double): Double {
        val dx = bx - ax
        val dy = by - ay
        val lenSq = dx * dx + dy * dy
        if (lenSq <= 1e-6) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / lenSq).coerceIn(0.0, 1.0)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }
}
