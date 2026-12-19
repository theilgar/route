package com.marsrut.studio

/** Cleans up what the user types or pastes: coordinates and map links, API keys. */
object InputParsers {

    fun sanitizeApiKey(raw: String?): String {
        var s = (raw ?: "")
            .replace(Regex("[\u200B-\u200F\u202A-\u202E\uFEFF]"), "")
            .trim()
            .trim('"', '\'', '`')
            .trim()
        val aiMatch = Regex("AIza[0-9A-Za-z_-]{20,}").find(s)
        if (aiMatch != null) return aiMatch.value
        s = s.replace(Regex("^(?:bearer|x-goog-api-key)\\s*[:=]?\\s*", RegexOption.IGNORE_CASE), "")
        s = s.replace(Regex("^(?:key|api_key)\\s*=\\s*", RegexOption.IGNORE_CASE), "")
        return s.replace(Regex("\\s+"), "")
    }

    fun parseCoordInput(raw: String?): RouteWaypoint? {
        val s = raw?.trim() ?: return null
        // A place link carries both the place's pin (!3d…!4d…) and the viewport centre (@lat,lon);
        // the pin comes first because the centre can sit hundreds of metres away from the place.
        val patterns = listOf(
            Regex("!3d(-?\\d+(?:\\.\\d+)?)!4d(-?\\d+(?:\\.\\d+)?)"),
            Regex("@(-?\\d+(?:\\.\\d+)?)\\s*,\\s*(-?\\d+(?:\\.\\d+)?)"),
            Regex("[?&](?:q|ll|query|destination|origin)=(-?\\d+(?:\\.\\d+)?)\\s*(?:,|%2C)\\s*(-?\\d+(?:\\.\\d+)?)", RegexOption.IGNORE_CASE),
            Regex("^(-?\\d+(?:\\.\\d+)?)\\s*[,;\\s]+\\s*(-?\\d+(?:\\.\\d+)?)$")
        )
        for (rx in patterns) {
            val m = rx.find(s) ?: continue
            val lat = m.groupValues[1].toDoubleOrNull()
            val lon = m.groupValues[2].toDoubleOrNull()
            if (lat != null && lon != null && kotlin.math.abs(lat) <= 90.0 && kotlin.math.abs(lon) <= 180.0) {
                return RouteWaypoint(lat, lon)
            }
        }
        return null
    }
}
