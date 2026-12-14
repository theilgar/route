package com.marsrut.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.animation.DecelerateInterpolator
import android.widget.OverScroller
import java.io.File
import java.io.FileOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.Collections
import java.util.concurrent.Executors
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
    PLAYBACK_CURSOR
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
    fun onMarkerTap(marker: MapMarker)
    fun onMarkerDragMove(marker: MapMarker, lat: Double, lon: Double)
    fun onMarkerDragEnd(marker: MapMarker, lat: Double, lon: Double)
    fun onAlternativeLineTap(candidateIndex: Int)
    fun onViewportChanged(zoom: Double, centerLat: Double, centerLon: Double)
}

/**
 * Pure Kotlin hardware-accelerated 2D Web Mercator tile and vector polyline map component.
 * Features RAM LruCache + disk tile cache, parent/child zoom tile fallback, pinch-to-zoom,
 * kinetic fling scrolling, smooth camera animation, and interactive vector handles.
 */
class MapCanvasView(ctx: Context) : View(ctx) {

    var listener: MapCanvasListener? = null

    private val density = ctx.resources.displayMetrics.density
    private val tileDrawPx = 256.0 * max(1.5, density * 0.72)

    // Camera state (Baku default)
    var centerLat: Double = 40.4093
        private set
    var centerLon: Double = 49.8671
        private set
    var zoom: Double = 12.8
        private set
    private val minZoom = 2.5
    private val maxZoom = 20.0

    private var tileLayer: TileLayerId = TileLayerId.CARTO_DARK
    private var darkBackground = true

    // Vector overlays
    private var mainRouteCoords: List<RouteWaypoint> = emptyList()
    private var pickSpanCoords: List<RouteWaypoint> = emptyList()
    private var redOldSpanCoords: List<RouteWaypoint> = emptyList()
    private var altPolylines: List<PolylineOverlay> = emptyList()
    private var markers: List<MapMarker> = emptyList()
    private var midpointMarkers: List<MapMarker> = emptyList()
    private var activeRoutePointIndex: Int = -1

    // Tile memory & disk cache
    private val cacheRootDir = File(ctx.cacheDir, "map_tiles")
    private val memCache = object : LruCache<String, Bitmap>(minOf(32 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 8).toInt())) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val inFlightKeys = Collections.synchronizedSet(mutableSetOf<String>())
    private val tileExecutor = Executors.newFixedThreadPool(4)

    // Reusable paints
    private val tilePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val bgPaint = Paint().apply { style = Paint.Style.FILL }
    private val gridPaint = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 1f }

    private val routeCasingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF064E3B.toInt()
        strokeWidth = 9.5f * density
    }
    private val routeMainPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0xFF10B981.toInt()
        strokeWidth = 5.2f * density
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
        strokeWidth = 6.2f * density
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
        strokeWidth = 2.0f * density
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

    // Touch / drag / fling state
    private val scroller = OverScroller(ctx)
    private var cameraAnimator: ValueAnimator? = null
    private var draggingMarker: MapMarker? = null
    private var dragStartX = 0f
    private var dragStartY = 0f
    private var wasDragged = false
    private val touchSlopPx = 8f * density
    private val hitRadiusPx = 28f * density
    private var isScaling = false
    private var lastTouchX = 0f
    private var lastTouchY = 0f

    private val scaleDetector = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
            isScaling = true
            cameraAnimator?.cancel()
            scroller.forceFinished(true)
            return true
        }

        override fun onScale(detector: ScaleGestureDetector): Boolean {
            val factor = detector.scaleFactor.toDouble()
            if (factor <= 0.0) return false
            val deltaZoom = ln(factor) / ln(2.0)
            zoomAroundScreenPoint(zoom + deltaZoom, detector.focusX, detector.focusY)
            return true
        }

        override fun onScaleEnd(detector: ScaleGestureDetector) {
            isScaling = false
        }
    })

    private val gestureDetector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            scroller.forceFinished(true)
            cameraAnimator?.cancel()
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
            if (draggingMarker != null || isScaling) return false
            panByPixels(distanceX.toDouble(), distanceY.toDouble())
            return true
        }

        override fun onFling(e1: MotionEvent?, e2: MotionEvent, velocityX: Float, velocityY: Float): Boolean {
            if (draggingMarker != null || isScaling) return false
            lastTouchX = 0f
            lastTouchY = 0f
            scroller.fling(0, 0, velocityX.toInt(), velocityY.toInt(), -6000, 6000, -6000, 6000)
            postInvalidateOnAnimation()
            return true
        }

        override fun onDoubleTap(e: MotionEvent): Boolean {
            val targetZ = (zoom + 1.2).coerceAtMost(maxZoom)
            val (tapLat, tapLon) = screenToLatLon(e.x, e.y)
            animateTo((centerLat + tapLat) * 0.5, (centerLon + tapLon) * 0.5, targetZ)
            return true
        }

        override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
            handleSingleTap(e.x, e.y)
            return true
        }
    })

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
        invalidate()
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
            duration = 320L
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

        val viewW = max(width, 720).toDouble()
        val viewH = max(height, 1280).toDouble()
        val padX = 52.0 * density
        val availW = max(180.0, viewW - padX * 2)
        val availH = max(180.0, viewH - topReservePx - bottomReservePx - 48.0 * density)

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
        val targetZ = min(zoomX, zoomY).coerceIn(4.0, 17.8)

        // Shift center slightly south when bottom sheet is taller than top bar so route sits cleanly visible!
        val offsetCenterY = (bottomReservePx - topReservePx) * 0.42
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
            if (pScreen.y < 80f * density || pScreen.y > height - 180f * density) continue

            if (hypot((pScreen.x - lastX).toDouble(), (pScreen.y - lastY).toDouble()) < spacingPx) continue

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

        // Handle anti-meridian wrap seamlessly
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
    // Tile Caching, Hierarchy Fallback, and Async Fetching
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

    private fun getTileBitmapOrQueue(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        val key = tileKey(layer, z, x, y)
        memCache.get(key)?.let { return it }

        if (!inFlightKeys.contains(key)) {
            inFlightKeys.add(key)
            tileExecutor.execute {
                try {
                    val bmp = loadFromDiskOrNetwork(layer, z, x, y)
                    if (bmp != null) {
                        memCache.put(key, bmp)
                        postInvalidate()
                    }
                } finally {
                    inFlightKeys.remove(key)
                }
            }
        }
        return null
    }

    private fun loadFromDiskOrNetwork(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        val layerDir = File(cacheRootDir, layer.name)
        val file = File(layerDir, "${z}_${x}_${y}.png")
        if (file.exists() && file.length() > 64) {
            try {
                BitmapFactory.decodeFile(file.absolutePath)?.let { return it }
            } catch (_: Exception) {
            }
        }

        var conn: HttpURLConnection? = null
        return try {
            val url = URL(buildTileUrl(layer, z, x, y))
            conn = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 7000
                readTimeout = 9000
                setRequestProperty("User-Agent", "MarsrutStudiyasi/2.0 (Android)")
            }
            if (conn.responseCode in 200..299) {
                val bytes = conn.inputStream.readBytes()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                if (bmp != null) {
                    if (!layerDir.exists()) layerDir.mkdirs()
                    FileOutputStream(file).use { it.write(bytes) }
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
                if (files.size > 1400) {
                    files.sortedBy { it.lastModified() }.take(files.size - 1000).forEach { it.delete() }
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
            val dx = lastTouchX - currX
            val dy = lastTouchY - currY
            lastTouchX = currX
            lastTouchY = currY
            if (abs(dx) < 250f && abs(dy) < 250f) {
                panByPixels(dx.toDouble(), dy.toDouble())
            }
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (width <= 0 || height <= 0) return

        // Background + subtle vector grid while waiting for tiles
        bgPaint.color = if (darkBackground) 0xFF0F172A.toInt() else 0xFFE2E8F0.toInt()
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        drawTiles(canvas)
        drawRoutePolylines(canvas)
        drawMarkers(canvas)

        // Subtle attribution bottom-left (above bottom card area? draw top/subtle bottom-left)
        attributionPaint.color = if (darkBackground) 0x88CBD5E1.toInt() else 0x88334155.toInt()
        canvas.drawText(tileLayer.attribution, 12f * density, 22f * density, attributionPaint)
    }

    private fun drawTiles(canvas: Canvas) {
        val tileZ = zoom.roundToInt().coerceIn(2, maxNativeZoomFor(tileLayer))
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

        val srcRect = Rect()
        val dstRect = RectF()
        gridPaint.color = if (darkBackground) 0xFF1E293B.toInt() else 0xFFCBD5E1.toInt()

        for (ty in startTileY..endTileY) {
            for (txRaw in startTileX..endTileX) {
                val tx = ((txRaw % tilesCount) + tilesCount) % tilesCount
                val left = (txRaw * tileScreenSize - topLeftWx).toFloat()
                val top = (ty * tileScreenSize - topLeftWy).toFloat()
                dstRect.set(left, top, left + tileScreenSize + 0.7f, top + tileScreenSize + 0.7f)

                val bmp = getTileBitmapOrQueue(tileLayer, tileZ, tx, ty)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, dstRect, tilePaint)
                } else {
                    // Parent-tile smooth zoom fallback so zero blank tiles flash during pinch/pan
                    var drawnFallback = false
                    for (dz in 1..3) {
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
        // 1. Unselected alternatives underneath
        for (poly in altPolylines) {
            if (poly.isSelected) continue
            val path = buildPathFromCoords(poly.coords) ?: continue
            altPaint.color = poly.color
            altPaint.strokeWidth = poly.widthDp * density
            altPaint.pathEffect = if (poly.dashed) DashPathEffect(floatArrayOf(11f * density, 7f * density), 0f) else null
            canvas.drawPath(path, altPaint)
        }

        // 2. Main Route Casing + Green Line + Direction Chevrons
        buildPathFromCoords(mainRouteCoords)?.let { mainPath ->
            canvas.drawPath(mainPath, routeCasingPaint)
            canvas.drawPath(mainPath, routeMainPaint)
            drawDirectionArrows(canvas, mainRouteCoords)
        }

        // 3. Red Dashed Replaced Span (above green!)
        buildPathFromCoords(redOldSpanCoords)?.let { redPath ->
            canvas.drawPath(redPath, redDashPaint)
        }

        // 4. Amber Glowing Shortcut Pick Span (above green!)
        buildPathFromCoords(pickSpanCoords)?.let { pickPath ->
            canvas.drawPath(pickPath, pickGlowPaint)
            canvas.drawPath(pickPath, pickMainPaint)
        }

        // 5. Selected Alternative / Preview Candidate ON TOP!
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
            if (hypot((mx - lastArrowX).toDouble(), (my - lastArrowY).toDouble()) < minSpacing) continue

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

            when (m.kind) {
                MapMarkerKind.VERTEX -> {
                    val isSel = m.index == activeRoutePointIndex || m.selected
                    val r = (if (isSel) 9.5f else 6.2f) * density
                    markerFillPaint.color = if (isSel) 0xFFF59E0B.toInt() else 0xFFEF4444.toInt()
                    markerStrokePaint.strokeWidth = (if (isSel) 2.6f else 1.8f) * density
                    canvas.drawCircle(p.x, p.y, r, markerFillPaint)
                    canvas.drawCircle(p.x, p.y, r, markerStrokePaint)
                }
                MapMarkerKind.RESHAPE_PLUS -> {
                    val r = 11f * density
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
                    drawPinBadge(canvas, p.x, p.y, radiusDp, color, m.label, m.selected)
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
            canvas.drawCircle(cx, cy, r + 6f * density, markerFillPaint)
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
    // Touch Handling, Hit Testing, and Diverging Polyline Selection
    // ---------------------------------------------------------------------

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            draggingMarker = null
            wasDragged = false
            dragStartX = event.x
            dragStartY = event.y

            if (event.pointerCount == 1) {
                val hit = findHitMarker(event.x, event.y, draggableOnly = true)
                if (hit != null) {
                    draggingMarker = hit
                    parent?.requestDisallowInterceptTouchEvent(true)
                    return true
                }
            }
        }

        if (draggingMarker != null) {
            val dm = draggingMarker!!
            when (action) {
                MotionEvent.ACTION_POINTER_DOWN -> {
                    // Cancel single-marker drag smoothly if user starts pinching
                    draggingMarker = null
                }
                MotionEvent.ACTION_MOVE -> {
                    val moved = hypot((event.x - dragStartX).toDouble(), (event.y - dragStartY).toDouble())
                    if (!wasDragged && moved > touchSlopPx) {
                        wasDragged = true
                    }
                    if (wasDragged) {
                        val (lat, lon) = screenToLatLon(event.x, event.y)
                        dm.latitude = lat
                        dm.longitude = lon
                        invalidate()
                        listener?.onMarkerDragMove(dm, lat, lon)
                    }
                    return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val finishedDrag = wasDragged
                    val (lat, lon) = screenToLatLon(event.x, event.y)
                    draggingMarker = null
                    wasDragged = false
                    parent?.requestDisallowInterceptTouchEvent(false)
                    if (finishedDrag) {
                        dm.latitude = lat
                        dm.longitude = lon
                        invalidate()
                        listener?.onMarkerDragEnd(dm, lat, lon)
                    } else {
                        listener?.onMarkerTap(dm)
                    }
                    return true
                }
            }
        }

        val scaleHandled = scaleDetector.onTouchEvent(event)
        val gestHandled = gestureDetector.onTouchEvent(event)
        return scaleHandled || gestHandled || super.onTouchEvent(event)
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

    private fun handleSingleTap(sx: Float, sy: Float) {
        // 1. Topmost marker tap
        findHitMarker(sx, sy, draggableOnly = false)?.let { m ->
            listener?.onMarkerTap(m)
            return
        }

        // 2. Midpoint '+' handle in VERTEX mode
        findHitMidpoint(sx, sy)?.let { m ->
            listener?.onMarkerTap(m)
            return
        }

        // 3. Alternative dashed polyline tap (prioritizing diverging lines over shared trunk!)
        val hitSelectable = findBestSelectableAltLine(sx, sy)
        if (hitSelectable >= 0) {
            listener?.onAlternativeLineTap(hitSelectable)
            return
        }

        // 4. Plain map coordinate tap
        val (lat, lon) = screenToLatLon(sx, sy)
        listener?.onMapTap(lat, lon)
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

        // If user clicked a diverging segment away from the main trunk or where not all overlap, pick closest non-selected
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
