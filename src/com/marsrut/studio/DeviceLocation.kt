package com.marsrut.studio

import android.content.Context
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper

/** The phone's own position for the "my location" button, read from the location providers. */
object DeviceLocation {
    /**
     * Calls [onLocation] right away with the newest last-known fix, if there is one, then once more on
     * the main thread with a fresh fix from GPS (the network provider when GPS is off). The caller must
     * hold location permission.
     */
    @Suppress("MissingPermission")
    fun lastThenFresh(ctx: Context, onLocation: (Location) -> Unit) {
        val lm = ctx.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return
        val last = listOfNotNull(
            lm.getLastKnownLocation(LocationManager.GPS_PROVIDER),
            lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        ).maxByOrNull { it.time }

        if (last != null) onLocation(last)

        val provider = when {
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider != null) {
            try {
                @Suppress("DEPRECATION")
                lm.requestSingleUpdate(provider, object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        onLocation(location)
                    }
                    @Deprecated("Deprecated")
                    override fun onStatusChanged(p: String?, s: Int, b: Bundle?) {}
                    override fun onProviderEnabled(p: String) {}
                    override fun onProviderDisabled(p: String) {}
                }, Looper.getMainLooper())
            } catch (_: Exception) {
            }
        }
    }
}
