package com.marsrut.studio

import android.Manifest
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings

/**
 * Permission and battery-optimization state, and the system screens that change it. Request codes
 * come from the caller, whose onRequestPermissionsResult / onActivityResult handles the answer.
 */
object AppPermissions {
    private fun granted(ctx: Context, permission: String) =
        ctx.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED

    /** Fine or coarse location. */
    fun hasLocation(ctx: Context): Boolean =
        granted(ctx, Manifest.permission.ACCESS_FINE_LOCATION) || granted(ctx, Manifest.permission.ACCESS_COARSE_LOCATION)

    fun isBatteryOptimizationIgnored(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val pm = ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return true
        return runCatching { pm.isIgnoringBatteryOptimizations(ctx.packageName) }.getOrDefault(false)
    }

    fun isBgLocationGranted(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 29) return true
        return granted(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
    }

    fun isNotifPermissionGranted(ctx: Context): Boolean {
        if (Build.VERSION.SDK_INT < 33) return true
        return granted(ctx, Manifest.permission.POST_NOTIFICATIONS)
    }

    /** Asks to exempt the app from battery optimization; opens the app's settings if that dialog is missing. */
    fun requestBatteryOptimizationExempt(activity: Activity, requestCode: Int) {
        if (Build.VERSION.SDK_INT < 23) return
        try {
            val i = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${activity.packageName}"))
            @Suppress("DEPRECATION")
            activity.startActivityForResult(i, requestCode)
        } catch (_: Exception) {
            openAppBatterySettings(activity)
        }
    }

    /** The app's page in system settings, else the battery optimization list. */
    fun openAppBatterySettings(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null)))
        } catch (_: Exception) {
            runCatching { activity.startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)) }
        }
    }

    /**
     * Background location needs fine location first: without it this asks for fine location under
     * [fineRequestCode] and stops there; with it, it asks for background location under [bgRequestCode].
     */
    fun requestBackgroundLocationPermission(activity: Activity, fineRequestCode: Int, bgRequestCode: Int) {
        if (Build.VERSION.SDK_INT < 29) return
        if (!granted(activity, Manifest.permission.ACCESS_FINE_LOCATION)) {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), fineRequestCode)
            return
        }
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), bgRequestCode)
            } catch (_: Exception) {
                openAppBatterySettings(activity)
            }
        } else {
            activity.requestPermissions(arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), bgRequestCode)
        }
    }
}
