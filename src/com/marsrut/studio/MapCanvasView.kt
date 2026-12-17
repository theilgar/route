package com.marsrut.studio

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.*
import android.util.LruCache
import android.view.HapticFeedbackConstants
import android.view.MotionEvent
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
import java.util.concurrent.atomic.AtomicBoolean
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

/** Live position color before the theme sets one (the dark-theme default accent). */
private const val DEFAULT_LIVE_COLOR = 0xFF10B981.toInt()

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

    // Smooth 60fps animated live GPS cursor
    private var liveCursorActive = false
    private var liveCurFromLat = 0.0
    private var liveCurFromLon = 0.0
    private var liveCurFromBearing = 0f
    private var liveCurTargetLat = 0.0
    private var liveCurTargetLon = 0.0
    private var liveCurTargetBearing = 0f
    private var liveCurSpeedMs = 0f
    private var liveCurDisplayLat = 0.0
    private var liveCurDisplayLon = 0.0
    private var liveCurDisplayBearing = 0f
    private var liveCurAnimStartMs = 0L
    private val liveCurAnimDurMs = 115L
    private val headingConeRect = RectF()
    private val headingConePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = UiKit.withAlpha(DEFAULT_LIVE_COLOR, 0x55)
    }

    // Viewport tracking for LIFO cancellation
    @Volatile private var vpLayer: TileLayerId = TileLayerId.CARTO_DARK
    @Volatile private var vpZoom: Int = 13
    @Volatile private var vpMinTx: Int = 0
    @Volatile private var vpMaxTx: Int = 0
    @Volatile private var vpMinTy: Int = 0
    @Volatile private var vpMaxTy: Int = 0
    @Volatile private var vpTilesCount: Int = 1 shl 13

    // Tile memory cache, locked overview cache, disk cache & LIFO executor
    private val cacheRootDir = File(ctx.cacheDir, "map_tiles")
    private val memCache = object : LruCache<String, Bitmap>(minOf(80 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 4).toInt().coerceAtLeast(32 * 1024))) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val overviewCache = object : LruCache<String, Bitmap>(minOf(20 * 1024, (Runtime.getRuntime().maxMemory() / 1024 / 12).toInt().coerceAtLeast(8 * 1024))) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount / 1024
    }
    private val inFlightKeys = Collections.synchronizedSet(mutableSetOf<String>())
    private val failedCooldownUntil = ConcurrentHashMap<String, Long>()
    private val tileRefreshScheduled = AtomicBoolean(false)
    private val lifoQueue = object : LinkedBlockingDeque<Runnable>() {
        override fun offer(e: Runnable): Boolean = offerFirst(e)
    }
    private val tileExecutor = ThreadPoolExecutor(4, 4, 15L, TimeUnit.SECONDS, lifoQueue)

    // Reusable drawing primitives (zero allocation during pan/pinch onDraw)
    private val tilePaint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val reusablePath = Path()
    private val reusableSrcRect = Rect()
    private val reusableDstRect = RectF()
    private val reusableChildDstRect = RectF()
    private val reusableBadgeRect = RectF()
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
        style = Paint.Style.FILL
        color = 0xF2FFFFFF.toInt()
    }
    private val arrowOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.ROUND
        color = 0xFF065F46.toInt()
        strokeWidth = 1.2f * density
    }
    private val arrowPath = Path()
    // Soft dark halo under the route so it reads on street, satellite and dark tiles alike.
    private val routeShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        color = 0x40000000
        strokeWidth = 14f * density
        maskFilter = BlurMaskFilter(3f * density, BlurMaskFilter.Blur.NORMAL)
    }
    private var routeStartColor = 0xFF34D399.toInt()
    private var routeEndColor = 0xFF0D9488.toInt()

    /** Tints the main route line; 0 restores the default emerald gradient. */
    fun setMainRouteColor(color: Int) {
        val (start, end, casing) = if (color == 0) Triple(0xFF34D399.toInt(), 0xFF0D9488.toInt(), 0xFF064E3B.toInt())
            else Triple(UiKit.shade(color, 0.25f), UiKit.shade(color, -0.12f), UiKit.shade(color, -0.6f))
        if (start == routeStartColor && end == routeEndColor) return
        routeStartColor = start
        routeEndColor = end
        routeCasingPaint.color = casing
        arrowOutlinePaint.color = UiKit.shade(end, -0.45f)
        invalidate()
    }
    private val selRingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = 0xFFF59E0B.toInt()
        strokeWidth = 2f * density
    }
    private val pinHighlightPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val markerFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val markerStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = UiKit.WHITE
    }
    private val markerShadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = 0x55000000
    }
    private val markerTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = UiKit.WHITE
        textAlign = Paint.Align.CENTER
        typeface = UiKit.font(Typeface.BOLD)
    }

    private val scaleBarPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    private val scaleTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = 11f * density
        typeface = UiKit.font(Typeface.BOLD)
    }
    private val scalePath = Path()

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

    // 2-finger combined pinch + pan anchor
    private var pinchPtrId0 = MotionEvent.INVALID_POINTER_ID
    private var pinchPtrId1 = MotionEvent.INVALID_POINTER_ID
    private var pinchPrevFx = 0f
    private var pinchPrevFy = 0f
    private var pinchPrevSpan = 0f

    init {
        isClickable = true
        isFocusable = true
        pruneDiskCacheIfOversized()
    }

    // ---------------------------------------------------------------------
    // Public API for Map Controller / Activity
    // ---------------------------------------------------------------------

    /** AMOLED: show pure black (instead of navy) behind tiles that are still loading. */
    /** Live position color: dot, halo and heading cone (set from ThemePalette.mapAccent). */
    private var liveColor = DEFAULT_LIVE_COLOR

    fun setLiveColor(color: Int) {
        if (color == liveColor) return
        liveColor = color
        headingConePaint.color = UiKit.withAlpha(color, 0x55)
        invalidate()
    }

    var pureBlackBackground = false
        set(v) { if (field != v) { field = v; invalidate() } }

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

    fun setLiveCursorTarget(active: Boolean, lat: Double, lon: Double, bearingDeg: Float, speedMs: Float) {
        if (!active) {
            if (liveCursorActive) {
                liveCursorActive = false
                invalidate()
            }
            return
        }
        val normBearing = ((bearingDeg % 360f) + 360f) % 360f
        liveCurSpeedMs = speedMs
        val jumpSq = (lat - liveCurTargetLat).let { it * it } + (lon - liveCurTargetLon).let { it * it }
        if (!liveCursorActive || jumpSq > 1.5e-6) { // snap immediately on activation or > ~120m teleport
            liveCursorActive = true
            liveCurFromLat = lat
            liveCurFromLon = lon
            liveCurFromBearing = normBearing
            liveCurTargetLat = lat
            liveCurTargetLon = lon
            liveCurTargetBearing = normBearing
            liveCurDisplayLat = lat
            liveCurDisplayLon = lon
            liveCurDisplayBearing = normBearing
            liveCurAnimStartMs = android.os.SystemClock.uptimeMillis() - liveCurAnimDurMs
            invalidate()
            return
        }
        if (abs(lat - liveCurTargetLat) < 1e-8 && abs(lon - liveCurTargetLon) < 1e-8 && abs(normBearing - liveCurTargetBearing) < 0.2f) {
            return
        }
        liveCurFromLat = liveCurDisplayLat
        liveCurFromLon = liveCurDisplayLon
        liveCurFromBearing = liveCurDisplayBearing
        liveCurTargetLat = lat
        liveCurTargetLon = lon
        liveCurTargetBearing = normBearing
        liveCurAnimStartMs = android.os.SystemClock.uptimeMillis()
        postInvalidateOnAnimation()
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

    private fun panByPixels(dx: Double, dy: Double, triggerInvalidate: Boolean = true) {
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws + dx
        val centerWy = (latToNormY(centerLat) * ws + dy).coerceIn(ws * 0.04, ws * 0.96)
        centerLon = normalizeLon((centerWx / ws) * 360.0 - 180.0)
        centerLat = normYToLat(centerWy / ws).coerceIn(-84.5, 84.5)
        if (triggerInvalidate) invalidate()
        listener?.onViewportChanged(zoom, centerLat, centerLon)
    }

    private fun zoomAroundScreenPoint(targetZoom: Double, focusX: Float, focusY: Float) {
        transformCameraByPinch(focusX, focusY, focusX, focusY, targetZoom - zoom)
    }

    private fun transformCameraByPinch(prevFx: Float, prevFy: Float, curFx: Float, curFy: Float, deltaZoom: Double) {
        val oldWs = tileDrawPx * 2.0.pow(zoom)
        val focusWxOld = lonToNormX(centerLon) * oldWs + (prevFx - width * 0.5)
        val focusWyOld = (latToNormY(centerLat) * oldWs + (prevFy - height * 0.5)).coerceIn(0.0, oldWs)
        val focusNormX = focusWxOld / oldWs
        val focusNormY = focusWyOld / oldWs

        if (deltaZoom != 0.0 && deltaZoom.isFinite()) {
            zoom = (zoom + deltaZoom).coerceIn(minZoom, maxZoom)
        }
        val newWs = tileDrawPx * 2.0.pow(zoom)
        val newCenterWx = focusNormX * newWs - (curFx - width * 0.5)
        val newCenterWy = (focusNormY * newWs - (curFy - height * 0.5)).coerceIn(newWs * 0.04, newWs * 0.96)
        centerLon = normalizeLon((newCenterWx / newWs) * 360.0 - 180.0)
        centerLat = normYToLat(newCenterWy / newWs).coerceIn(-84.5, 84.5)
        invalidate()
        listener?.onViewportChanged(zoom, centerLat, centerLon)
    }

    private fun projScreenX(lon: Double, ws: Double, centerWx: Double, halfW: Double): Float {
        var dx = lonToNormX(lon) * ws - centerWx
        if (dx > ws * 0.5) dx -= ws
        if (dx < -ws * 0.5) dx += ws
        return (halfW + dx).toFloat()
    }

    private fun projScreenY(lat: Double, ws: Double, centerWy: Double, halfH: Double): Float {
        return (halfH + (latToNormY(lat) * ws - centerWy)).toFloat()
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

    private fun getCachedTile(key: String): Bitmap? {
        return memCache.get(key) ?: overviewCache.get(key)
    }

    private fun putCachedTile(key: String, z: Int, bmp: Bitmap) {
        memCache.put(key, bmp)
        if (z <= 13) {
            overviewCache.put(key, bmp)
        }
    }

    private fun scheduleTileRefresh() {
        if (tileRefreshScheduled.compareAndSet(false, true)) {
            postInvalidateOnAnimation()
        }
    }

    private fun warmDiskTileOnly(layer: TileLayerId, z: Int, x: Int, y: Int) {
        if (z < 2) return
        val key = tileKey(layer, z, x, y)
        if (getCachedTile(key) != null || inFlightKeys.contains(key)) return
        val file = File(File(cacheRootDir, layer.name), "${z}_${x}_${y}.png")
        if (!file.exists() || file.length() <= 64) return
        inFlightKeys.add(key)
        tileExecutor.execute {
            try {
                readDiskTileOnly(layer, z, x, y)?.let { bmp ->
                    putCachedTile(key, z, bmp)
                    scheduleTileRefresh()
                }
            } finally {
                inFlightKeys.remove(key)
            }
        }
    }

    private fun getTileBitmapOrQueue(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        val key = tileKey(layer, z, x, y)
        getCachedTile(key)?.let { return it }

        val now = System.currentTimeMillis()
        val failUntil = failedCooldownUntil[key]
        if (failUntil != null && now < failUntil) return null

        if (!inFlightKeys.contains(key)) {
            inFlightKeys.add(key)
            tileExecutor.execute {
                try {
                    if (!isTileStillRelevant(layer, z, x, y)) {
                        val local = readDiskTileOnly(layer, z, x, y)
                        if (local != null) {
                            putCachedTile(key, z, local)
                            scheduleTileRefresh()
                        }
                        return@execute
                    }
                    val bmp = loadFromDiskOrNetwork(layer, z, x, y)
                    if (bmp != null) {
                        failedCooldownUntil.remove(key)
                        putCachedTile(key, z, bmp)
                        scheduleTileRefresh()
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

    private fun decodeTileOptions(layer: TileLayerId): BitmapFactory.Options {
        return BitmapFactory.Options().apply {
            inPreferredConfig = if (layer == TileLayerId.GOOGLE_SAT || layer == TileLayerId.ESRI_SAT) {
                Bitmap.Config.RGB_565
            } else {
                Bitmap.Config.ARGB_8888
            }
        }
    }

    private fun readDiskTileOnly(layer: TileLayerId, z: Int, x: Int, y: Int): Bitmap? {
        val file = File(File(cacheRootDir, layer.name), "${z}_${x}_${y}.png")
        if (file.exists() && file.length() > 64) {
            try {
                return BitmapFactory.decodeFile(file.absolutePath, decodeTileOptions(layer))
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
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MarsrutStudiyasi/2.3")
            }
            if (conn.responseCode in 200..299) {
                val bytes = conn.inputStream.readBytes()
                val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, decodeTileOptions(layer))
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
                panByPixels(dx.toDouble(), dy.toDouble(), triggerInvalidate = false)
            }
            postInvalidateOnAnimation()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        tileRefreshScheduled.set(false)
        if (width <= 0 || height <= 0) return

        bgPaint.color = when {
            darkBackground && pureBlackBackground -> 0xFF000000.toInt()
            darkBackground -> 0xFF0B1220.toInt()
            else -> 0xFFE8EEF5.toInt()
        }
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), bgPaint)

        drawTiles(canvas)
        drawRoutePolylines(canvas)
        drawMarkers(canvas)
        drawLiveCursor(canvas)

        attributionPaint.color = if (darkBackground) 0x99CBD5E1.toInt() else 0x99334155.toInt()
        val attrY = (height - attributionBottomOffsetPx - 10f * density).coerceIn(28f * density, height - 10f * density)
        canvas.drawText(tileLayer.attribution, 12f * density, attrY, attributionPaint)
        drawScaleBar(canvas, attrY - 14f * density)
    }

    /**
     * Bottom-left distance scale: picks the largest 1/2/5 x 10^n length that fits in ~96dp
     * at the current zoom and latitude, drawn as a haloed bracket with its label above.
     */
    private fun drawScaleBar(canvas: Canvas, baseY: Float) {
        val ws = tileDrawPx * 2.0.pow(zoom)
        val metersPerPx = 40075016.686 * cos(Math.toRadians(centerLat)) / ws
        if (!metersPerPx.isFinite() || metersPerPx <= 0.0) return
        val maxM = metersPerPx * 96.0 * density
        var nice = 1.0
        while (nice * 10 <= maxM) nice *= 10
        nice = when {
            nice * 5 <= maxM -> nice * 5
            nice * 2 <= maxM -> nice * 2
            else -> nice
        }
        val lenPx = (nice / metersPerPx).toFloat()
        val label = if (nice >= 1000) "${(nice / 1000).let { if (it % 1.0 == 0.0) it.toInt().toString() else it.toString() }} km" else "${nice.toInt()} m"

        val x0 = 12f * density
        val tick = 5f * density
        scalePath.reset()
        scalePath.moveTo(x0, baseY - tick)
        scalePath.lineTo(x0, baseY)
        scalePath.lineTo(x0 + lenPx, baseY)
        scalePath.lineTo(x0 + lenPx, baseY - tick)

        val ink = if (darkBackground) 0xFFE2E8F0.toInt() else 0xFF1E293B.toInt()
        val halo = if (darkBackground) 0xCC0B1220.toInt() else 0xCCFFFFFF.toInt()
        scaleBarPaint.color = halo
        scaleBarPaint.strokeWidth = 4.5f * density
        canvas.drawPath(scalePath, scaleBarPaint)
        scaleBarPaint.color = ink
        scaleBarPaint.strokeWidth = 1.8f * density
        canvas.drawPath(scalePath, scaleBarPaint)

        scaleTextPaint.style = Paint.Style.STROKE
        scaleTextPaint.strokeWidth = 3f * density
        scaleTextPaint.color = halo
        canvas.drawText(label, x0 + 3f * density, baseY - tick - 3f * density, scaleTextPaint)
        scaleTextPaint.style = Paint.Style.FILL
        scaleTextPaint.color = ink
        canvas.drawText(label, x0 + 3f * density, baseY - tick - 3f * density, scaleTextPaint)
    }

    private fun drawTiles(canvas: Canvas) {
        val tileZ = floor(zoom + 0.35).toInt().coerceIn(2, maxNativeZoomFor(tileLayer))
        val tilesCount = 1 shl tileZ
        val totalWorldPx = tileDrawPx * 2.0.pow(zoom)
        val tileScreenSize = totalWorldPx / tilesCount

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

        val srcRect = reusableSrcRect
        val dstRect = reusableDstRect
        val childDstRect = reusableChildDstRect
        gridPaint.color = if (darkBackground) 0xFF182235.toInt() else 0xFFD0D9E6.toInt()

        for (ty in startTileY..endTileY) {
            val topF = (ty.toDouble() * tileScreenSize - topLeftWy).toFloat()
            val bottomF = max(topF + 1f, ((ty + 1).toDouble() * tileScreenSize - topLeftWy).toFloat() + 0.5f)
            for (txRaw in startTileX..endTileX) {
                val tx = ((txRaw % tilesCount) + tilesCount) % tilesCount
                val leftF = (txRaw.toDouble() * tileScreenSize - topLeftWx).toFloat()
                val rightF = max(leftF + 1f, ((txRaw + 1).toDouble() * tileScreenSize - topLeftWx).toFloat() + 0.5f)
                dstRect.set(leftF, topF, rightF, bottomF)

                val bmp = getTileBitmapOrQueue(tileLayer, tileZ, tx, ty)
                if (bmp != null) {
                    canvas.drawBitmap(bmp, null, dstRect, tilePaint)
                } else {
                    var drawnFallback = false
                    // Fallback A: parent / overview tiles when zooming in (dz = 1..6)
                    for (dz in 1..6) {
                        val pz = tileZ - dz
                        if (pz < 2) break
                        val factor = 1 shl dz
                        val ptx = tx ushr dz
                        val pty = ty ushr dz
                        val parentBmp = getCachedTile(tileKey(tileLayer, pz, ptx, pty))
                        if (parentBmp != null) {
                            val subW = parentBmp.width / factor
                            val subH = parentBmp.height / factor
                            if (subW >= 1 && subH >= 1) {
                                val sx = (tx and (factor - 1)) * subW
                                val sy = (ty and (factor - 1)) * subH
                                srcRect.set(sx, sy, sx + subW, sy + subH)
                                canvas.drawBitmap(parentBmp, srcRect, dstRect, tilePaint)
                                drawnFallback = true
                                break
                            }
                        }
                    }

                    // Fallback B: child tiles when zooming out quickly
                    if (!drawnFallback && tileZ < maxNativeZoomFor(tileLayer)) {
                        val cz = tileZ + 1
                        val tileW = rightF - leftF
                        val tileH = bottomF - topF
                        val halfW = tileW * 0.5f
                        val halfH = tileH * 0.5f
                        var anyChild = false
                        for (oy in 0..1) {
                            for (ox in 0..1) {
                                val childBmp = getCachedTile(tileKey(tileLayer, cz, tx * 2 + ox, ty * 2 + oy))
                                if (childBmp != null) {
                                    childDstRect.set(
                                        leftF + ox * halfW,
                                        topF + oy * halfH,
                                        leftF + (ox + 1) * halfW + 0.5f,
                                        topF + (oy + 1) * halfH + 0.5f
                                    )
                                    canvas.drawBitmap(childBmp, null, childDstRect, tilePaint)
                                    anyChild = true
                                }
                            }
                        }
                        if (anyChild) drawnFallback = true
                    }

                    if (!drawnFallback) {
                        warmDiskTileOnly(tileLayer, tileZ - 1, tx ushr 1, ty ushr 1)
                        warmDiskTileOnly(tileLayer, tileZ - 2, tx ushr 2, ty ushr 2)
                        canvas.drawRect(dstRect, gridPaint)
                    }
                }
            }
        }
    }

    private fun buildPathFromCoords(coords: List<RouteWaypoint>): Path? {
        if (coords.size < 2) return null
        val path = reusablePath
        path.reset()
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws
        val centerWy = latToNormY(centerLat) * ws
        val halfW = width * 0.5
        val halfH = height * 0.5
        val c0 = coords[0]
        path.moveTo(projScreenX(c0.longitude, ws, centerWx, halfW), projScreenY(c0.latitude, ws, centerWy, halfH))
        for (i in 1 until coords.size) {
            val c = coords[i]
            path.lineTo(projScreenX(c.longitude, ws, centerWx, halfW), projScreenY(c.latitude, ws, centerWy, halfH))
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
            if (zoom >= 11.0) canvas.drawPath(mainPath, routeShadowPaint)
            canvas.drawPath(mainPath, routeCasingPaint)
            // Light-to-deep emerald gradient from start (A) to end (B) shows travel direction at a glance.
            val ws = tileDrawPx * 2.0.pow(zoom)
            val cwx = lonToNormX(centerLon) * ws
            val cwy = latToNormY(centerLat) * ws
            val a = mainRouteCoords.first()
            val b = mainRouteCoords.last()
            val ax = projScreenX(a.longitude, ws, cwx, width * 0.5)
            val ay = projScreenY(a.latitude, ws, cwy, height * 0.5)
            val bx = projScreenX(b.longitude, ws, cwx, width * 0.5)
            val by = projScreenY(b.latitude, ws, cwy, height * 0.5)
            routeMainPaint.shader = if (hypot(bx - ax, by - ay) > 24f * density)
                LinearGradient(ax, ay, bx, by, routeStartColor, routeEndColor, Shader.TileMode.CLAMP) else null
            canvas.drawPath(mainPath, routeMainPaint)
            routeMainPaint.shader = null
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
        val headSize = 4.6f * density
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws
        val centerWy = latToNormY(centerLat) * ws
        val halfW = width * 0.5
        val halfH = height * 0.5

        for (i in 0 until coords.lastIndex) {
            val ca = coords[i]
            val cb = coords[i + 1]
            val ax = projScreenX(ca.longitude, ws, centerWx, halfW)
            val ay = projScreenY(ca.latitude, ws, centerWy, halfH)
            val bx = projScreenX(cb.longitude, ws, centerWx, halfW)
            val by = projScreenY(cb.latitude, ws, centerWy, halfH)
            val segLen = hypot((bx - ax).toDouble(), (by - ay).toDouble())
            if (segLen < 26.0 * density) continue

            val mx = (ax + bx) * 0.5f
            val my = (ay + by) * 0.5f
            if (mx < 0 || mx > width || my < 0 || my > height) continue
            if (hypot(mx - lastArrowX, my - lastArrowY) < minSpacing) continue

            val angle = atan2((by - ay).toDouble(), (bx - ax).toDouble())
            // Chevron: tip ahead of the midpoint, two wings behind, notched back.
            val tipX = mx + (headSize * 0.9 * cos(angle)).toFloat()
            val tipY = my + (headSize * 0.9 * sin(angle)).toFloat()
            val p1x = tipX - (headSize * 1.6 * cos(angle - 0.62)).toFloat()
            val p1y = tipY - (headSize * 1.6 * sin(angle - 0.62)).toFloat()
            val p2x = tipX - (headSize * 1.6 * cos(angle + 0.62)).toFloat()
            val p2y = tipY - (headSize * 1.6 * sin(angle + 0.62)).toFloat()
            val nx = mx - (headSize * 0.15 * cos(angle)).toFloat()
            val ny = my - (headSize * 0.15 * sin(angle)).toFloat()
            arrowPath.reset()
            arrowPath.moveTo(tipX, tipY)
            arrowPath.lineTo(p1x, p1y)
            arrowPath.lineTo(nx, ny)
            arrowPath.lineTo(p2x, p2y)
            arrowPath.close()
            canvas.drawPath(arrowPath, arrowPaint)
            canvas.drawPath(arrowPath, arrowOutlinePaint)
            lastArrowX = mx.toDouble()
            lastArrowY = my.toDouble()
        }
    }

    private fun drawMarkers(canvas: Canvas) {
        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws
        val centerWy = latToNormY(centerLat) * ws
        val halfW = width * 0.5
        val halfH = height * 0.5

        if (zoom >= 14.2) {
            for (m in midpointMarkers) {
                val px = projScreenX(m.longitude, ws, centerWx, halfW)
                val py = projScreenY(m.latitude, ws, centerWy, halfH)
                if (px < -30 || px > width + 30 || py < -30 || py > height + 30) continue
                val r = 9f * density
                markerFillPaint.color = 0xCC0EA5E9.toInt()
                markerStrokePaint.strokeWidth = 1.6f * density
                canvas.drawCircle(px, py, r, markerFillPaint)
                canvas.drawCircle(px, py, r, markerStrokePaint)
                markerTextPaint.textSize = 11f * density
                canvas.drawText("+", px, py + 3.8f * density, markerTextPaint)
            }
        }

        for (m in markers) {
            val px = projScreenX(m.longitude, ws, centerWx, halfW)
            val py = projScreenY(m.latitude, ws, centerWy, halfH)
            if (px < -60 || px > width + 60 || py < -60 || py > height + 60) continue
            val isActivelyDragged = (draggingMarker?.id == m.id && wasDragged)

            when (m.kind) {
                MapMarkerKind.VERTEX -> {
                    val isSel = m.index == activeRoutePointIndex || m.selected || isActivelyDragged
                    if (isSel) {
                        val r = 9f * density
                        markerFillPaint.color = 0x33F59E0B
                        canvas.drawCircle(px, py, r + 10f * density, markerFillPaint)
                        selRingPaint.alpha = 0x99
                        canvas.drawCircle(px, py, r + 10f * density, selRingPaint)
                        canvas.drawCircle(px, py + 1.5f * density, r + 1f * density, markerShadowPaint)
                        markerFillPaint.color = 0xFFF59E0B.toInt()
                        markerStrokePaint.strokeWidth = 2.8f * density
                        canvas.drawCircle(px, py, r, markerFillPaint)
                        canvas.drawCircle(px, py, r, markerStrokePaint)
                        markerFillPaint.color = UiKit.WHITE
                        canvas.drawCircle(px, py, 3f * density, markerFillPaint)
                    } else {
                        val r = 5.6f * density
                        markerFillPaint.color = UiKit.WHITE
                        canvas.drawCircle(px, py, r, markerFillPaint)
                        val prev = markerStrokePaint.color
                        markerStrokePaint.color = 0xFF047857.toInt()
                        markerStrokePaint.strokeWidth = 2.2f * density
                        canvas.drawCircle(px, py, r, markerStrokePaint)
                        markerStrokePaint.color = prev
                    }
                }
                MapMarkerKind.RESHAPE_PLUS -> {
                    val r = (if (isActivelyDragged) 13.5f else 11f) * density
                    canvas.drawCircle(px, py + 1.5f * density, r, markerShadowPaint)
                    markerFillPaint.color = UiKit.WHITE
                    markerStrokePaint.strokeWidth = 2f * density
                    val savedColor = markerStrokePaint.color
                    markerStrokePaint.color = 0xFF6366F1.toInt()
                    canvas.drawCircle(px, py, r, markerFillPaint)
                    canvas.drawCircle(px, py, r, markerStrokePaint)
                    markerStrokePaint.color = savedColor
                    val prevColor = markerTextPaint.color
                    markerTextPaint.color = 0xFF4F46E5.toInt()
                    markerTextPaint.textSize = 14f * density
                    canvas.drawText("+", px, py + 4.8f * density, markerTextPaint)
                    markerTextPaint.color = prevColor
                }
                MapMarkerKind.MY_LOCATION -> {
                    markerFillPaint.color = 0x333B82F6
                    canvas.drawCircle(px, py, 18f * density, markerFillPaint)
                    markerFillPaint.color = 0xFF3B82F6.toInt()
                    markerStrokePaint.strokeWidth = 2.5f * density
                    canvas.drawCircle(px, py, 8f * density, markerFillPaint)
                    canvas.drawCircle(px, py, 8f * density, markerStrokePaint)
                }
                MapMarkerKind.LIVE_SIM_CURSOR -> drawLiveDot(canvas, px, py, 1.1f)
                MapMarkerKind.TELEPORT_PIN -> {
                    drawPinBadge(canvas, px, py, 14.5f, 0xFF059669.toInt(), m.label.ifBlank { "TP" }, true)
                }
                MapMarkerKind.ALT_BADGE -> {
                    markerTextPaint.textSize = 11.5f * density
                    val txt = m.label
                    val tw = markerTextPaint.measureText(txt)
                    val bw = tw + 18f * density
                    val bh = 24f * density
                    reusableBadgeRect.set(px - bw * 0.5f, py - bh * 0.5f, px + bw * 0.5f, py + bh * 0.5f)
                    markerFillPaint.color = if (m.selected) 0xFF0284C7.toInt() else 0xEE1E293B.toInt()
                    markerStrokePaint.strokeWidth = 1.6f * density
                    canvas.drawRoundRect(reusableBadgeRect, 99f, 99f, markerFillPaint)
                    canvas.drawRoundRect(reusableBadgeRect, 99f, 99f, markerStrokePaint)
                    canvas.drawText(txt, px, py + 4.2f * density, markerTextPaint)
                }
                MapMarkerKind.SEARCH_PIN -> {
                    drawPinBadge(canvas, px, py, 14.5f, 0xFFF59E0B.toInt(), "?", true)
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
                    drawPinBadge(canvas, px, py, radiusDp, color, m.label, m.selected || isActivelyDragged)
                }
            }
        }
    }

    /** Live position dot: soft halo, accent disc with outline, white core. [scale] 1 = 20dp halo. */
    private fun drawLiveDot(canvas: Canvas, px: Float, py: Float, scale: Float) {
        markerFillPaint.color = UiKit.withAlpha(liveColor, 0x44)
        canvas.drawCircle(px, py, 20f * scale * density, markerFillPaint)
        markerFillPaint.color = liveColor
        markerStrokePaint.strokeWidth = 2.6f * scale * density
        canvas.drawCircle(px, py, 10.5f * scale * density, markerFillPaint)
        canvas.drawCircle(px, py, 10.5f * scale * density, markerStrokePaint)
        markerFillPaint.color = UiKit.WHITE
        canvas.drawCircle(px, py, 4.0f * scale * density, markerFillPaint)
    }

    private fun drawLiveCursor(canvas: Canvas) {
        if (!liveCursorActive) return
        val now = android.os.SystemClock.uptimeMillis()
        val rawT = ((now - liveCurAnimStartMs).toFloat() / liveCurAnimDurMs.toFloat()).coerceIn(0f, 1f)
        liveCurDisplayLat = liveCurFromLat + (liveCurTargetLat - liveCurFromLat) * rawT
        liveCurDisplayLon = liveCurFromLon + (liveCurTargetLon - liveCurFromLon) * rawT
        val bDiff = (((liveCurTargetBearing - liveCurFromBearing) + 540f) % 360f) - 180f
        liveCurDisplayBearing = ((liveCurFromBearing + bDiff * rawT) + 360f) % 360f

        val ws = tileDrawPx * 2.0.pow(zoom)
        val centerWx = lonToNormX(centerLon) * ws
        val centerWy = latToNormY(centerLat) * ws
        val px = projScreenX(liveCurDisplayLon, ws, centerWx, width * 0.5)
        val py = projScreenY(liveCurDisplayLat, ws, centerWy, height * 0.5)

        if (px >= -70 && px <= width + 70 && py >= -70 && py <= height + 70) {
            if (liveCurSpeedMs > 0.25f || abs(liveCurDisplayBearing) > 0.01f) {
                val coneR = 32f * density
                headingConeRect.set(px - coneR, py - coneR, px + coneR, py + coneR)
                val startAng = liveCurDisplayBearing - 90f - 28f
                canvas.drawArc(headingConeRect, startAng, 56f, true, headingConePaint)
            }
            drawLiveDot(canvas, px, py, 1f)
        }

        if (rawT < 1f) {
            postInvalidateOnAnimation()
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
        canvas.drawCircle(cx, cy + 2.6f * density, r + 1.5f * density, markerShadowPaint)
        if (selected) {
            markerFillPaint.color = 0x40F59E0B
            canvas.drawCircle(cx, cy, r + 8f * density, markerFillPaint)
            selRingPaint.alpha = 0xCC
            canvas.drawCircle(cx, cy, r + 8f * density, selRingPaint)
        }
        markerFillPaint.color = fillColor
        markerStrokePaint.strokeWidth = 3f * density
        canvas.drawCircle(cx, cy, r, markerFillPaint)
        // Top-left glossy highlight gives the pin some depth.
        pinHighlightPaint.shader = RadialGradient(cx - r * 0.35f, cy - r * 0.45f, r * 1.1f,
            0x59FFFFFF, 0x00FFFFFF, Shader.TileMode.CLAMP)
        canvas.drawCircle(cx, cy, r, pinHighlightPaint)
        pinHighlightPaint.shader = null
        canvas.drawCircle(cx, cy, r, markerStrokePaint)
        if (label.isNotEmpty()) {
            markerTextPaint.textSize = (if (label.length > 2) 10.5f else 12.5f) * density
            canvas.drawText(label, cx, cy + 4.3f * density, markerTextPaint)
        }
    }

    // ---------------------------------------------------------------------
    // Jump-Free Touch State Machine (Pan, Kinetic Fling, Pinch & 1-Finger Double-Tap-Drag Zoom)
    // ---------------------------------------------------------------------

    private fun capturePinchAnchor(event: MotionEvent, skipIdx: Int = -1): Boolean {
        var i0 = -1
        var i1 = -1
        for (i in 0 until event.pointerCount) {
            if (i == skipIdx) continue
            if (i0 < 0) i0 = i else { i1 = i; break }
        }
        if (i0 < 0 || i1 < 0) return false
        pinchPtrId0 = event.getPointerId(i0)
        pinchPtrId1 = event.getPointerId(i1)
        val x0 = event.getX(i0)
        val y0 = event.getY(i0)
        val x1 = event.getX(i1)
        val y1 = event.getY(i1)
        pinchPrevFx = (x0 + x1) * 0.5f
        pinchPrevFy = (y0 + y1) * 0.5f
        pinchPrevSpan = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked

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
                capturePinchAnchor(event)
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
                        val i0 = event.findPointerIndex(pinchPtrId0)
                        val i1 = event.findPointerIndex(pinchPtrId1)
                        if (i0 < 0 || i1 < 0) {
                            if (event.pointerCount >= 2) capturePinchAnchor(event)
                            return true
                        }
                        val x0 = event.getX(i0)
                        val y0 = event.getY(i0)
                        val x1 = event.getX(i1)
                        val y1 = event.getY(i1)
                        val curFx = (x0 + x1) * 0.5f
                        val curFy = (y0 + y1) * 0.5f
                        val curSpan = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()

                        val deltaZoom = if (pinchPrevSpan > 14f && curSpan > 14f) {
                            val factor = (curSpan / pinchPrevSpan).toDouble()
                            pinchPrevSpan = curSpan
                            if (factor.isFinite() && factor > 0.0) ln(factor) / ln(2.0) else 0.0
                        } else {
                            if (curSpan > 14f && pinchPrevSpan <= 14f) pinchPrevSpan = curSpan
                            0.0
                        }
                        transformCameraByPinch(pinchPrevFx, pinchPrevFy, curFx, curFy, deltaZoom)
                        pinchPrevFx = curFx
                        pinchPrevFy = curFy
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
                val liftedIdx = event.actionIndex
                if (touchMode == TouchMode.PINCH) {
                    if (event.pointerCount - 1 >= 2) {
                        capturePinchAnchor(event, skipIdx = liftedIdx)
                    } else {
                        val remainingIdx = if (liftedIdx == 0) 1 else 0
                        if (remainingIdx < event.pointerCount) {
                            activePointerId = event.getPointerId(remainingIdx)
                            prevPanX = event.getX(remainingIdx)
                            prevPanY = event.getY(remainingIdx)
                            panMoved = true
                            touchMode = TouchMode.PAN
                            velocityTracker?.clear()
                        }
                    }
                } else if (touchMode == TouchMode.PAN) {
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
