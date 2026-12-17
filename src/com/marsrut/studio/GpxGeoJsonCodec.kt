package com.marsrut.studio

import org.json.JSONArray
import org.json.JSONObject
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import javax.xml.parsers.DocumentBuilderFactory

/** Imports routes from GPX (tracks, routes, waypoints) and GeoJSON (LineString / MultiLineString features). */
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
                val lat = pt.getAttribute("lat").toDoubleOrNull()
                val lon = pt.getAttribute("lon").toDoubleOrNull()
                if (lat != null && lon != null && lat.isFinite() && lon.isFinite()) {
                    val ele = pt.getElementsByTagName("ele").item(0)?.textContent?.toDoubleOrNull() ?: 0.0
                    pts.add(RoutePoint(latitude = lat, longitude = lon, altitude = ele, id = RouteOps.generateId(i * 1000 + j)))
                }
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
                    val lat = pt.getAttribute("lat").toDoubleOrNull()
                    val lon = pt.getAttribute("lon").toDoubleOrNull()
                    if (lat != null && lon != null) {
                        pts.add(RoutePoint(latitude = lat, longitude = lon, id = RouteOps.generateId(i * 1000 + j)))
                    }
                }
                if (pts.isNotEmpty()) routes.add(RouteOps.createEmptyRoute(name, pts, idOffset = i))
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
                if (lat != null && lon != null) pts.add(RoutePoint(latitude = lat, longitude = lon, name = nm, id = RouteOps.generateId(j)))
            }
            if (pts.isNotEmpty()) routes.add(RouteOps.createEmptyRoute(fallbackName.ifBlank { "GPX Marşrut" }, pts))
        }

        if (routes.isEmpty()) throw IllegalArgumentException("GPX faylında marşrut nöqtələri tapılmadı.")
        return routes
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
}
