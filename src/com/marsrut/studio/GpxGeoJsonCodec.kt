package com.marsrut.studio

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** Imports and exports routes as GPX (tracks) and GeoJSON (LineString features). */
object GpxGeoJsonCodec {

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
                val (lat, lon) = latLonOf(pt) ?: continue
                val ele = pt.getElementsByTagName("ele").item(0)?.textContent?.trim()?.toDoubleOrNull()
                    ?.takeIf { it.isFinite() } ?: 0.0
                pts.add(RoutePoint(latitude = lat, longitude = lon, altitude = ele, name = pointName(pt), id = RouteOps.generateId(i * 1000 + j)))
            }
            if (pts.isNotEmpty()) routes.add(RouteOps.createEmptyRoute(name, pts, idOffset = i))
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
                    val (lat, lon) = latLonOf(pt) ?: continue
                    pts.add(RoutePoint(latitude = lat, longitude = lon, name = pointName(pt), id = RouteOps.generateId(i * 1000 + j)))
                }
                if (pts.isNotEmpty()) routes.add(RouteOps.createEmptyRoute(name, pts, idOffset = i))
            }
        }

        if (routes.isEmpty()) {
            val wpts = doc.getElementsByTagName("wpt")
            val pts = mutableListOf<RoutePoint>()
            for (j in 0 until wpts.length) {
                val pt = wpts.item(j) as? Element ?: continue
                val (lat, lon) = latLonOf(pt) ?: continue
                pts.add(RoutePoint(latitude = lat, longitude = lon, name = pointName(pt), id = RouteOps.generateId(j)))
            }
            if (pts.isNotEmpty()) routes.add(RouteOps.createEmptyRoute(fallbackName.ifBlank { "GPX Marşrut" }, pts))
        }

        if (routes.isEmpty()) throw IllegalArgumentException("GPX faylında marşrut nöqtələri tapılmadı.")
        return routes
    }

    /** The point's coordinates, or null when either is missing, not a number or out of range. */
    private fun latLonOf(pt: Element): Pair<Double, Double>? {
        val lat = pt.getAttribute("lat").trim().toDoubleOrNull() ?: return null
        val lon = pt.getAttribute("lon").trim().toDoubleOrNull() ?: return null
        if (!lat.isFinite() || !lon.isFinite() || kotlin.math.abs(lat) > 90.0 || kotlin.math.abs(lon) > 180.0) return null
        return lat to lon
    }

    /** A point's own <name>, else its <desc> (where [buildGpx] stores point names). */
    private fun pointName(pt: Element): String {
        for (tag in arrayOf("name", "desc")) {
            val nodes = pt.getElementsByTagName(tag)
            for (k in 0 until nodes.length) {
                val el = nodes.item(k) as? Element ?: continue
                if (el.parentNode === pt) return el.textContent?.trim().orEmpty()
            }
        }
        return ""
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
                    val alt = (if (pair.length() > 2) pair.optDouble(2, 0.0) else 0.0).takeIf { it.isFinite() } ?: 0.0
                    if (lat.isFinite() && lon.isFinite() && kotlin.math.abs(lat) <= 90.0 && kotlin.math.abs(lon) <= 180.0) {
                        pts.add(RoutePoint(latitude = lat, longitude = lon, altitude = alt, id = RouteOps.generateId(idx * 1000 + i)))
                    }
                }
                if (pts.isNotEmpty()) {
                    routes.add(RouteOps.createEmptyRoute(if (suffix.isNotEmpty()) "$baseName ($suffix)" else baseName, pts, idOffset = idx))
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

    private fun xmlEscape(raw: String): String = buildString(raw.length) {
        for (ch in raw) {
            when (ch) {
                '&' -> append("&amp;")
                '<' -> append("&lt;")
                '>' -> append("&gt;")
                '"' -> append("&quot;")
                '\'' -> append("&apos;")
                else -> append(ch)
            }
        }
    }

    /** Decimal text without exponent: GPX readers reject "1.0E-4", which Double.toString writes near 0. */
    private fun plain(d: Double): String = java.math.BigDecimal.valueOf(d).toPlainString()

    /** Serializes [routes] as GPX 1.1 tracks; empty routes are skipped. */
    fun buildGpx(routes: List<RouteModel>, creator: String = "Marsrut Studiyasi"): String {
        val usable = routes.filter { it.points.isNotEmpty() }
        require(usable.isNotEmpty()) { "İxrac üçün ən azı bir nöqtəli marşrut lazımdır." }
        return buildString {
            append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
            append("<gpx version=\"1.1\" creator=\"")
            append(xmlEscape(creator))
            append("\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
            usable.forEachIndexed { idx, route ->
                append("  <trk>\n")
                append("    <name>").append(xmlEscape(route.name.ifBlank { "Marşrut ${idx + 1}" })).append("</name>\n")
                append("    <trkseg>\n")
                for (p in route.points) {
                    if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
                    append("      <trkpt lat=\"").append(plain(p.latitude)).append("\" lon=\"").append(plain(p.longitude)).append("\">")
                    if (p.altitude.isFinite()) {
                        append("<ele>").append(plain(p.altitude)).append("</ele>")
                    }
                    if (p.name.isNotBlank()) {
                        append("<desc>").append(xmlEscape(p.name)).append("</desc>")
                    }
                    append("</trkpt>\n")
                }
                append("    </trkseg>\n")
                append("  </trk>\n")
            }
            append("</gpx>\n")
        }
    }

    /** Serializes [routes] as a GeoJSON FeatureCollection of LineString features. */
    fun buildGeoJson(routes: List<RouteModel>): String {
        val usable = routes.filter { it.points.isNotEmpty() }
        require(usable.isNotEmpty()) { "İxrac üçün ən azı bir nöqtəli marşrut lazımdır." }
        val features = JSONArray()
        for (route in usable) {
            val coords = JSONArray()
            for (p in route.points) {
                if (!p.latitude.isFinite() || !p.longitude.isFinite()) continue
                val pair = JSONArray().put(p.longitude).put(p.latitude)
                if (p.altitude.isFinite() && p.altitude != 0.0) pair.put(p.altitude)
                coords.put(pair)
            }
            if (coords.length() < 2) continue
            val props = JSONObject()
                .put("name", route.name)
                .put("points", route.points.size)
                .put("distance_m", RouteGeometry.routeDistanceMeters(route))
            if (route.color != 0) props.put("color", route.color)
            features.put(JSONObject().apply {
                put("type", "Feature")
                put("properties", props)
                put("geometry", JSONObject().apply {
                    put("type", "LineString")
                    put("coordinates", coords)
                })
            })
        }
        require(features.length() > 0) { "İxrac üçün ən azı iki nöqtəli marşrut lazımdır." }
        return JSONObject().apply {
            put("type", "FeatureCollection")
            put("features", features)
        }.toString(2)
    }
}
