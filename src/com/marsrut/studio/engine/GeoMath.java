package com.marsrut.studio.engine;

import android.location.GnssClock;
import android.location.GnssMeasurement;
import android.location.GnssMeasurementsEvent;
import android.location.GnssStatus;
import android.location.Location;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import com.marsrut.studio.model.SimState;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Geodesy helpers, realistic Android Location synthesis, dynamic GNSS constellation/measurement
 * generation, and NMEA sentence formatting.
 */
public final class GeoMath {
    private static final double EARTH_RADIUS_M = 6371000.0;
    private static final long GPS_UNIX_EPOCH_DIFF_MS = 315_964_800_000L;
    private static final long GPS_WEEK_NANOS = 7L * 24L * 3600L * 1_000_000_000L;
    private static final long GPS_DAY_NANOS = 24L * 3600L * 1_000_000_000L;
    private static final int[][] SAT_POOL = {
        {1, 3, 28, 35, 1575420000},
        {1, 7, 54, 112, 1575420000},
        {1, 11, 42, 198, 1176450000},
        {1, 18, 67, 275, 1575420000},
        {1, 24, 21, 326, 1575420000},
        {1, 30, 49, 64, 1176450000},
        {3, 2, 36, 48, 1602000000},
        {3, 9, 61, 162, 1602000000},
        {3, 15, 29, 250, 1602000000},
        {3, 21, 44, 305, 1602000000},
        {6, 4, 52, 82, 1575420000},
        {6, 19, 39, 214, 1176450000},
        {6, 26, 24, 341, 1575420000},
        {5, 12, 47, 134, 1561098000},
        {5, 22, 63, 289, 1176450000},
        {5, 29, 31, 15, 1561098000}
    };
    private static long sLastElapsedNs = 0L;
    private static volatile int sLastSatCount = 11;
    private static volatile float sLastHdop = 0.9f;
    private static final Object DRIFT_LOCK = new Object();
    private static long sDriftLastMs = 0L;
    private static long sDriftNextGoalMs = 0L;
    private static double sDriftEastM = 0.0;
    private static double sDriftNorthM = 0.0;
    private static double sDriftGoalEastM = 0.0;
    private static double sDriftGoalNorthM = 0.0;
    private static double sDriftAltM = 0.0;
    private static float sDriftAccOffset = 0.0f;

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
        // 1 ns is enough to stay strictly monotonic; adding 1 ms per call made
        // simulated fixes drift ahead of the real clock during long sessions.
        if (now <= sLastElapsedNs) {
            now = sLastElapsedNs + 1L;
        }
        sLastElapsedNs = now;
        return now;
    }

    private static void updateCoherentDrift(SimState s, double[] outOffset) {
        long now = SystemClock.elapsedRealtime();
        synchronized (DRIFT_LOCK) {
            if (sDriftLastMs == 0L) {
                sDriftLastMs = now;
                sDriftNextGoalMs = now + 3500L;
            }
            long dtMs = now - sDriftLastMs;
            if (dtMs >= 120L) {
                double dtSec = Math.min(1.0, dtMs / 1000.0);
                sDriftLastMs = now;
                boolean moving = s.speed > 0.35f;
                if (moving || !s.jitterEnabled || s.jitterRadiusMeters <= 0.05f) {
                    double decay = Math.exp(-dtSec * 4.5);
                    sDriftEastM *= decay;
                    sDriftNorthM *= decay;
                    sDriftAltM *= decay;
                    sDriftAccOffset *= (float) decay;
                } else {
                    ThreadLocalRandom rnd = ThreadLocalRandom.current();
                    double wanderCap = Math.min(s.jitterRadiusMeters, Math.max(0.20, s.jitterRadiusMeters * 0.45));
                    if (now >= sDriftNextGoalMs) {
                        sDriftNextGoalMs = now + 3200L + rnd.nextLong(2200L);
                        double a = rnd.nextDouble(0.0, Math.PI * 2.0);
                        double r = Math.sqrt(rnd.nextDouble()) * wanderCap;
                        sDriftGoalEastM = r * Math.cos(a);
                        sDriftGoalNorthM = r * Math.sin(a);
                    }
                    double de = sDriftGoalEastM - sDriftEastM;
                    double dn = sDriftGoalNorthM - sDriftNorthM;
                    double dist = Math.hypot(de, dn);
                    double maxStep = 0.16 * dtSec; // <= 0.16 m/s ultra-smooth stationary breath
                    if (dist > 1e-4) {
                        double step = Math.min(dist, maxStep);
                        sDriftEastM += (de / dist) * step;
                        sDriftNorthM += (dn / dist) * step;
                    }
                    sDriftAltM = sDriftAltM * 0.92 + rnd.nextDouble(-0.22, 0.22) * 0.08;
                    sDriftAccOffset = (float) (sDriftAccOffset * 0.90 + rnd.nextDouble(-0.35, 0.55) * 0.10);
                }
            }
            outOffset[0] = sDriftEastM;
            outOffset[1] = sDriftNorthM;
            outOffset[2] = sDriftAltM;
            outOffset[3] = sDriftAccOffset;
        }
    }

    public static Location buildSpoofedLocation(String provider, SimState s, Location template) {
        String prov = (provider != null && !provider.isEmpty()) ? provider
                : (template != null && template.getProvider() != null ? template.getProvider() : "gps");
        Location loc = new Location(prov);

        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        double[] drift = new double[4];
        updateCoherentDrift(s, drift);

        double outLat = s.lat;
        double outLon = s.lon;
        if (Math.abs(drift[0]) > 1e-4 || Math.abs(drift[1]) > 1e-4) {
            double[] moved = moveByMeters(outLat, outLon, drift[0], drift[1]);
            outLat = moved[0];
            outLon = moved[1];
        }
        float outAcc = Math.max(1.5f, s.accuracy + (float) drift[3]);
        if ("network".equals(prov)) {
            outAcc = Math.max(12.0f, outAcc * 2.4f);
        }
        double outAlt = s.alt + drift[2];

        loc.setLatitude(outLat);
        loc.setLongitude(outLon);
        loc.setAltitude(outAlt);
        loc.setAccuracy(outAcc);
        loc.setSpeed(Math.max(0.0f, s.speed));
        if (s.speed > 0.05f || s.bearing != 0.0f) {
            loc.setBearing(((s.bearing % 360.0f) + 360.0f) % 360.0f);
        }

        int satCount = currentDynamicSatCount();
        sLastSatCount = satCount;
        sLastHdop = (float) Math.max(0.65, Math.min(1.55, 11.2 / satCount + rnd.nextDouble(-0.12, 0.14)));

        if (Build.VERSION.SDK_INT >= 26) {
            loc.setVerticalAccuracyMeters(Math.max(2.0f, outAcc * (float) rnd.nextDouble(1.18, 1.72)));
            float baseSpdAcc = (s.speed > 0.2f) ? (float) rnd.nextDouble(0.32, 0.92) : (float) rnd.nextDouble(0.18, 0.48);
            loc.setSpeedAccuracyMetersPerSecond(baseSpdAcc);
            float baseBearAcc = (s.speed > 0.4f) ? (float) rnd.nextDouble(3.5, 12.5) : (float) rnd.nextDouble(9.0, 22.0);
            loc.setBearingAccuracyDegrees(baseBearAcc);
        }
        if (Build.VERSION.SDK_INT >= 34) {
            double geoidSep = 20.5 + 4.5 * Math.sin(Math.toRadians(outLat * 2.1 + outLon * 1.3));
            loc.setMslAltitudeMeters(outAlt - geoidSep);
            loc.setMslAltitudeAccuracyMeters(Math.max(2.4f, outAcc * (float) rnd.nextDouble(1.25, 1.75)));
        }

        loc.setTime(System.currentTimeMillis());
        loc.setElapsedRealtimeNanos(nextMonotonicElapsedNs());
        clearMockFlag(loc);

        // Real network/fused/passive fixes do not carry a satellite count.
        // Adding it to every spoofed provider is a trivial detection signal.
        if ("gps".equals(prov)) {
            Bundle extras = new Bundle();
            extras.putInt("satellites", satCount);
            loc.setExtras(extras);
        }
        return loc;
    }

    private static int currentDynamicSatCount() {
        long bucket = SystemClock.elapsedRealtime() / 7000L;
        int wave = (int) Math.abs((bucket * 1103515245L + 12345L) >> 16) % 6; // 0..5 -> 9..14 sats
        return 9 + wave;
    }

    /** Builds a slowly drifting dynamic GnssStatus matching the active simulated location. */
    public static GnssStatus buildSyntheticGnssStatus(SimState s) {
        if (Build.VERSION.SDK_INT < 30) return null;
        int count = currentDynamicSatCount();
        sLastSatCount = count;
        long elapsedMs = SystemClock.elapsedRealtime();
        double phaseSec = elapsedMs / 1000.0;
        ThreadLocalRandom rnd = ThreadLocalRandom.current();
        int rotIdx = (int) ((elapsedMs / 17000L) % SAT_POOL.length);

        GnssStatus.Builder b = new GnssStatus.Builder();
        for (int i = 0; i < count; i++) {
            int[] sat = SAT_POOL[(i + rotIdx) % SAT_POOL.length];
            int constell = sat[0];
            int svid = sat[1];
            float elev = (float) Math.max(12.0, Math.min(84.0,
                    sat[2] + 5.5 * Math.sin(phaseSec * 0.04 + i * 0.7)));
            float az = (float) (((sat[3] + phaseSec * 0.35 + i * 3.0) % 360.0 + 360.0) % 360.0);
            float cn0 = (float) (27.5 + (i % 6) * 2.1 + 1.8 * Math.sin(phaseSec * 0.25 + i) + rnd.nextDouble(-1.2, 1.3));
            float baseCn0 = Math.max(21.0f, cn0 - (float) rnd.nextDouble(1.8, 3.6));
            boolean used = (i < count - 2) || (cn0 >= 30.0f);
            b.addSatellite(constell, svid, cn0, elev, az, true, true, used, true, (float) sat[4], true, baseCn0);
        }
        return b.build();
    }

    /** Builds coherent raw GnssClock + GnssMeasurement observations matching active speed/heading. */
    public static GnssMeasurementsEvent buildSyntheticGnssMeasurements(SimState s) {
        if (Build.VERSION.SDK_INT < 31 || s == null) return null;
        long nowElNs = nextMonotonicElapsedNs();
        long utcMs = System.currentTimeMillis();
        long gpsMs = Math.max(1_000_000L, utcMs - GPS_UNIX_EPOCH_DIFF_MS) + 18_000L;
        long gpsTimeNs = gpsMs * 1_000_000L;
        long fullBiasNs = -(gpsTimeNs - nowElNs);
        ThreadLocalRandom rnd = ThreadLocalRandom.current();

        GnssClock clock = new GnssClock();
        clock.setTimeNanos(nowElNs);
        clock.setFullBiasNanos(fullBiasNs);
        clock.setBiasNanos(rnd.nextDouble(-25.0, 25.0));
        clock.setBiasUncertaintyNanos(rnd.nextDouble(18.0, 62.0));
        clock.setDriftNanosPerSecond(rnd.nextDouble(-8.0, 8.0));
        clock.setDriftUncertaintyNanosPerSecond(rnd.nextDouble(0.8, 3.2));
        clock.setHardwareClockDiscontinuityCount(1);
        clock.setLeapSecond(18);
        clock.setElapsedRealtimeNanos(nowElNs);

        int count = currentDynamicSatCount();
        double phaseSec = SystemClock.elapsedRealtime() / 1000.0;
        double bearRad = Math.toRadians(s.bearing);
        int rotIdx = (int) ((SystemClock.elapsedRealtime() / 17000L) % SAT_POOL.length);
        List<GnssMeasurement> list = new ArrayList<>(count);

        for (int i = 0; i < count; i++) {
            int[] sat = SAT_POOL[(i + rotIdx) % SAT_POOL.length];
            int constell = sat[0];
            double elRad = Math.toRadians(Math.max(14.0, Math.min(82.0, sat[2] + 4.0 * Math.sin(phaseSec * 0.04 + i))));
            double azRad = Math.toRadians((sat[3] + phaseSec * 0.35 + i * 3.0) % 360.0);
            double cn0 = 28.0 + (i % 6) * 2.0 + 1.5 * Math.sin(phaseSec * 0.25 + i) + rnd.nextDouble(-1.0, 1.0);

            // Geometric signal travel time (~68..78ms in nanoseconds) with constellation-accurate epochs
            long travelNs = (long) ((74.5 - 6.0 * Math.sin(elRad)) * 1_000_000L) + i * 11_000L;
            long svTimeNs;
            if (constell == GnssStatus.CONSTELLATION_GLONASS) {
                long utcDayMs = (utcMs + 3L * 3600_000L) % 86_400_000L;
                svTimeNs = (utcDayMs * 1_000_000L - travelNs) % GPS_DAY_NANOS;
                if (svTimeNs < 0) svTimeNs += GPS_DAY_NANOS;
            } else {
                long bdsShiftNs = (constell == GnssStatus.CONSTELLATION_BEIDOU) ? 14_000_000_000L : 0L;
                svTimeNs = (gpsTimeNs - bdsShiftNs - travelNs) % GPS_WEEK_NANOS;
                if (svTimeNs < 0) svTimeNs += GPS_WEEK_NANOS;
            }

            double losOrbitalRate = 120.0 * Math.cos(azRad + phaseSec * 0.01) * Math.cos(elRad);
            double userMotionRate = -s.speed * Math.cos(elRad) * Math.cos(azRad - bearRad);
            double rangeRate = losOrbitalRate + userMotionRate + rnd.nextDouble(-0.08, 0.08);

            GnssMeasurement m = new GnssMeasurement();
            m.setConstellationType(constell);
            m.setSvid(sat[1]);
            m.setTimeOffsetNanos(0.0);
            int stateFlags = (constell == GnssStatus.CONSTELLATION_GLONASS)
                    ? (GnssMeasurement.STATE_CODE_LOCK
                            | GnssMeasurement.STATE_SYMBOL_SYNC
                            | GnssMeasurement.STATE_GLO_STRING_SYNC
                            | GnssMeasurement.STATE_GLO_TOD_DECODED)
                    : (GnssMeasurement.STATE_CODE_LOCK
                            | GnssMeasurement.STATE_BIT_SYNC
                            | GnssMeasurement.STATE_SUBFRAME_SYNC
                            | GnssMeasurement.STATE_TOW_DECODED);
            m.setState(stateFlags);
            m.setReceivedSvTimeNanos(svTimeNs);
            m.setReceivedSvTimeUncertaintyNanos(Math.max(12L, (long) (48.0 - cn0)));
            m.setCn0DbHz(cn0);
            m.setBasebandCn0DbHz(Math.max(20.0, cn0 - 2.6));
            m.setPseudorangeRateMetersPerSecond(rangeRate);
            m.setPseudorangeRateUncertaintyMetersPerSecond(rnd.nextDouble(0.04, 0.19));
            m.setAccumulatedDeltaRangeState(GnssMeasurement.ADR_STATE_VALID);
            m.setAccumulatedDeltaRangeMeters(0.0);
            m.setAccumulatedDeltaRangeUncertaintyMeters(0.02);
            m.setCarrierFrequencyHz((float) sat[4]);
            m.setMultipathIndicator(GnssMeasurement.MULTIPATH_INDICATOR_NOT_DETECTED);
            list.add(m);
        }

        return new GnssMeasurementsEvent.Builder()
                .setClock(clock)
                .setMeasurements(list)
                .setIsFullTracking(true)
                .build();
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
        int sats = Math.max(6, Math.min(14, sLastSatCount));
        float hdop = Math.max(0.6f, Math.min(1.6f, sLastHdop));
        double geoidSep = 20.5 + 4.5 * Math.sin(Math.toRadians(lat * 2.1 + lon * 1.3));
        String body = String.format(Locale.US,
                "GPGGA,%s,%s,%s,%s,%s,1,%02d,%.1f,%.1f,M,%.1f,M,,",
                timeStr, latNmea, ns, lonNmea, ew, sats, hdop, alt, -geoidSep);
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
