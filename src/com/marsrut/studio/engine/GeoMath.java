package com.marsrut.studio.engine;

import android.location.Location;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import com.marsrut.studio.model.SimState;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Geodesy helpers, realistic Android Location synthesis, and NMEA sentence formatting.
 */
public final class GeoMath {
    private static final double EARTH_RADIUS_M = 6371000.0;
    private static long sLastElapsedNs = 0L;

    private GeoMath() {}

    public static double distanceMeters(double lat1, double lon1, double lat2, double lon2) {
        double dLat = Math.toRadians(lat2 - lat1);
        double dLon = Math.toRadians(lon2 - lon1);
        double a = Math.sin(dLat / 2.0) * Math.sin(dLat / 2.0)
                + Math.cos(Math.toRadians(lat1)) * Math.cos(Math.toRadians(lat2))
                * Math.sin(dLon / 2.0) * Math.sin(dLon / 2.0);
        return EARTH_RADIUS_M * 2.0 * Math.atan2(Math.sqrt(a), Math.sqrt(1.0 - a));
    }

    public static float bearingDegrees(double lat1, double lon1, double lat2, double lon2) {
        double phi1 = Math.toRadians(lat1);
        double phi2 = Math.toRadians(lat2);
        double dLon = Math.toRadians(lon2 - lon1);
        double y = Math.sin(dLon) * Math.cos(phi2);
        double x = Math.cos(phi1) * Math.sin(phi2) - Math.sin(phi1) * Math.cos(phi2) * Math.cos(dLon);
        double deg = Math.toDegrees(Math.atan2(y, x));
        return (float) ((deg + 360.0) % 360.0);
    }

    public static double[] moveByMeters(double lat, double lon, double dxEast, double dyNorth) {
        double dLat = dyNorth / EARTH_RADIUS_M;
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(lat)));
        double dLon = dxEast / (EARTH_RADIUS_M * cosLat);
        double newLat = Math.max(-89.9999, Math.min(89.9999, lat + Math.toDegrees(dLat)));
        double newLon = lon + Math.toDegrees(dLon);
        if (newLon > 180.0) newLon -= 360.0;
        if (newLon < -180.0) newLon += 360.0;
        return new double[]{newLat, newLon};
    }

    public static synchronized long nextMonotonicElapsedNs() {
        long now = SystemClock.elapsedRealtimeNanos();
        if (now <= sLastElapsedNs) {
            now = sLastElapsedNs + 1_000_000L;
        }
        sLastElapsedNs = now;
        return now;
    }

    public static Location buildSpoofedLocation(String provider, SimState s, Location template) {
        String prov = (provider != null && !provider.isEmpty()) ? provider
                : (template != null && template.getProvider() != null ? template.getProvider() : "gps");
        Location loc = new Location(prov);

        double outLat = s.lat;
        double outLon = s.lon;
        float outAcc = Math.max(1.5f, s.accuracy);
        double outAlt = s.alt;

        if (s.jitterEnabled && s.jitterRadiusMeters > 0.05f) {
            ThreadLocalRandom rnd = ThreadLocalRandom.current();
            double angle = rnd.nextDouble(0.0, Math.PI * 2.0);
            double r = Math.sqrt(rnd.nextDouble()) * s.jitterRadiusMeters;
            double[] moved = moveByMeters(outLat, outLon, r * Math.cos(angle), r * Math.sin(angle));
            outLat = moved[0];
            outLon = moved[1];
            outAcc = Math.max(2.0f, s.accuracy + (float) rnd.nextDouble(-0.8, 1.4));
            outAlt += rnd.nextDouble(-0.4, 0.4);
        }

        loc.setLatitude(outLat);
        loc.setLongitude(outLon);
        loc.setAltitude(outAlt);
        loc.setAccuracy(outAcc);
        loc.setSpeed(Math.max(0.0f, s.speed));
        if (s.speed > 0.05f || s.bearing != 0.0f) {
            loc.setBearing(((s.bearing % 360.0f) + 360.0f) % 360.0f);
        }

        if (Build.VERSION.SDK_INT >= 26) {
            loc.setVerticalAccuracyMeters(Math.max(2.0f, outAcc * 1.4f));
            loc.setSpeedAccuracyMetersPerSecond(0.4f);
            loc.setBearingAccuracyDegrees(8.0f);
        }
        if (Build.VERSION.SDK_INT >= 34) {
            loc.setMslAltitudeMeters(outAlt - 23.5);
            loc.setMslAltitudeAccuracyMeters(Math.max(2.5f, outAcc * 1.5f));
        }

        loc.setTime(System.currentTimeMillis());
        loc.setElapsedRealtimeNanos(nextMonotonicElapsedNs());
        clearMockFlag(loc);

        Bundle extras = new Bundle();
        extras.putInt("satellites", 12);
        loc.setExtras(extras);
        return loc;
    }

    public static void clearMockFlag(Location loc) {
        if (loc == null) return;
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                loc.setMock(false);
            }
        } catch (Throwable ignored) {}
        try {
            loc.setIsFromMockProvider(false);
        } catch (Throwable ignored) {}
    }

    public static String buildGpgga(double lat, double lon, double alt, long utcMs) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(utcMs);
        String timeStr = String.format(Locale.US, "%02d%02d%02d.%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
                cal.get(Calendar.SECOND), cal.get(Calendar.MILLISECOND) / 10);
        String latNmea = toNmeaCoord(Math.abs(lat), true);
        String ns = lat >= 0 ? "N" : "S";
        String lonNmea = toNmeaCoord(Math.abs(lon), false);
        String ew = lon >= 0 ? "E" : "W";
        String body = String.format(Locale.US,
                "GPGGA,%s,%s,%s,%s,%s,1,12,0.8,%.1f,M,-23.5,M,,",
                timeStr, latNmea, ns, lonNmea, ew, alt);
        return wrapNmea(body);
    }

    public static String buildGprmc(double lat, double lon, float speedMs, float bearingDeg, long utcMs) {
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.setTimeInMillis(utcMs);
        String timeStr = String.format(Locale.US, "%02d%02d%02d.%02d",
                cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
                cal.get(Calendar.SECOND), cal.get(Calendar.MILLISECOND) / 10);
        String dateStr = String.format(Locale.US, "%02d%02d%02d",
                cal.get(Calendar.DAY_OF_MONTH), cal.get(Calendar.MONTH) + 1,
                cal.get(Calendar.YEAR) % 100);
        String latNmea = toNmeaCoord(Math.abs(lat), true);
        String ns = lat >= 0 ? "N" : "S";
        String lonNmea = toNmeaCoord(Math.abs(lon), false);
        String ew = lon >= 0 ? "E" : "W";
        double knots = Math.max(0.0, speedMs) * 1.943844;
        String body = String.format(Locale.US,
                "GPRMC,%s,A,%s,%s,%s,%s,%.2f,%.1f,%s,,,A",
                timeStr, latNmea, ns, lonNmea, ew, knots, ((bearingDeg % 360.0f) + 360.0f) % 360.0f, dateStr);
        return wrapNmea(body);
    }

    private static String toNmeaCoord(double absDeg, boolean isLat) {
        int deg = (int) Math.floor(absDeg);
        double min = (absDeg - deg) * 60.0;
        if (isLat) {
            return String.format(Locale.US, "%02d%07.4f", deg, min);
        }
        return String.format(Locale.US, "%03d%07.4f", deg, min);
    }

    private static String wrapNmea(String body) {
        int csum = 0;
        for (int i = 0; i < body.length(); i++) {
            csum ^= body.charAt(i);
        }
        return String.format(Locale.US, "$%s*%02X\r\n", body, csum);
    }
}
