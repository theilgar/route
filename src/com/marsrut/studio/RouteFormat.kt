package com.marsrut.studio

import java.util.Locale
import kotlin.math.roundToInt

/** Display text for distances and durations. */
object RouteFormat {

    fun formatDistance(meters: Double): String {
        if (!meters.isFinite() || meters < 1.0) return "0 m"
        if (meters < 1000.0) return "${meters.roundToInt()} m"
        return String.format(Locale.US, "%.2f km", meters / 1000.0)
    }

    fun formatDuration(seconds: Double): String {
        if (!seconds.isFinite() || seconds <= 0.0) return "0 dəq"
        val mins = (seconds / 60.0).roundToInt()
        if (mins < 60) return "$mins dəq"
        val h = mins / 60
        val m = mins % 60
        return if (m > 0) "$h s $m dəq" else "$h saat"
    }

    /** Route length formatted for display ("2.4 km", "850 m"). */
    fun routeDistanceText(route: RouteModel): String = formatDistance(RouteGeometry.routeDistanceMeters(route))
}
