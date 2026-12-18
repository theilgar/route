package com.marsrut.studio.ipc;

import android.content.Context;
import android.content.SharedPreferences;
import com.marsrut.studio.model.SimState;
import java.util.ArrayList;
import java.util.List;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Shared simulation preferences (world-readable for the native hook engine)
 * storing live engine settings, active route queue, Wi-Fi/Cell/Step presets, and Rocker preferences.
 */
public final class PrefsStore {
    public static final String PREF_NAME = "marsrut_sim_config";
    private static final String KEY_STATE_JSON = "state_json";
    private static final String KEY_ACTIVE_ROUTE_JSON = "active_route_json";
    private static final String KEY_FAVORITES_JSON = "favorites_json";
    private static final String KEY_WORKING_SPEED = "working_speed_kmh";
    private static final String KEY_FLOATING_SPEED = "floating_speed";
    private static final String KEY_REPEAT_COUNT = "repeat_count";
    private static final String KEY_REPEAT_INTERVAL = "repeat_interval_sec";
    private static final String KEY_LAST_LAT = "last_lat";
    private static final String KEY_LAST_LON = "last_lon";

    private static final String KEY_THEME_DARK = "theme_dark";
    private static final String KEY_RUN_MODE = "run_mode";
    private static final String KEY_UPDATE_INTERVAL_MS = "update_interval_ms";
    private static final String KEY_MOCK_GPS_SIGNAL = "mock_gps_signal";
    private static final String KEY_MOCK_SIM = "mock_sim_enable";
    private static final String KEY_EXTERNAL_API = "external_api_enabled";
    private static final String KEY_ROCKER_SPEED_MS = "rocker_speed_ms";
    private static final String KEY_ROCKER_DIR_MODE = "rocker_dir_mode";
    private static final String KEY_ROCKER_FIXED = "rocker_fixed";
    private static final String KEY_SELINUX_WAS_ENFORCING = "selinux_was_enforcing";
    private static final String KEY_SPEED_PROFILE = "speed_profile";
    private static final String KEY_CORNER_SLOWDOWN = "corner_slowdown";
    private static final String KEY_CORNER_PCT = "corner_slowdown_pct";
    private static final String KEY_STRAIGHT_BOOST = "straight_boost";
    private static final String KEY_STRAIGHT_PCT = "straight_boost_pct";
    private static final String KEY_WAVE_PCT = "natural_wave_pct";
    private static final String KEY_LAUNCH_RAMP = "launch_ramp";
    private static final String KEY_COMPLETE_ALERT = "route_complete_alert";
    private static final String KEY_COMPLETE_SOUND_URI = "route_complete_sound_uri";
    private static final String KEY_COMPLETE_SOUND_TITLE = "route_complete_sound_title";
    private static final String KEY_COMPLETE_VOLUME_PCT = "route_complete_volume_pct";
    private static final String KEY_COMPLETE_VIBRATE = "route_complete_vibrate";
    private static final String KEY_NAV_A_HAS = "nav_a_has";
    private static final String KEY_NAV_A_LAT = "nav_a_lat";
    private static final String KEY_NAV_A_LON = "nav_a_lon";
    private static final String KEY_NAV_A_LABEL = "nav_a_label";
    private static final String KEY_NAV_HOLD_A = "nav_hold_a";
    private static final String KEY_NAV_STAY_B = "nav_stay_b";
    private static final String KEY_BG_PROMPTED = "bg_perm_prompted";

    private final SharedPreferences prefs;

    @SuppressWarnings("deprecation")
    public PrefsStore(Context ctx) {
        SharedPreferences sp;
        try {
            sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_WORLD_READABLE);
        } catch (SecurityException e) {
            sp = ctx.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE);
        }
        this.prefs = sp;
    }

    public SimState loadState() {
        SimState s = new SimState();
        String raw = prefs.getString(KEY_STATE_JSON, null);
        if (raw == null || raw.isEmpty()) {
            s.lat = Double.longBitsToDouble(prefs.getLong(KEY_LAST_LAT, Double.doubleToRawLongBits(40.409264)));
            s.lon = Double.longBitsToDouble(prefs.getLong(KEY_LAST_LON, Double.doubleToRawLongBits(49.867092)));
            s.updateIntervalMs = getUpdateIntervalMs();
            return s;
        }
        return fromJsonString(raw);
    }

    /** Parses the world-readable state JSON; used by injected GMS hooks instead of Binder IPC. */
    public static SimState fromJsonString(String raw) {
        SimState s = new SimState();
        if (raw == null || raw.isEmpty()) return s;
        try {
            JSONObject o = new JSONObject(raw);
            s.active = o.optBoolean("active", false);
            s.lat = o.optDouble("lat", 40.409264);
            s.lon = o.optDouble("lon", 49.867092);
            s.alt = o.optDouble("alt", 28.0);
            s.speed = (float) o.optDouble("speed", 0.0);
            s.bearing = (float) o.optDouble("bearing", 0.0);
            s.accuracy = (float) o.optDouble("accuracy", 4.5);
            s.jitterEnabled = o.optBoolean("jitterEnabled", true);
            s.jitterRadiusMeters = (float) o.optDouble("jitterRadiusMeters", 1.2);
            s.globalMode = o.optBoolean("globalMode", true);
            JSONArray arr = o.optJSONArray("targetPackages");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    String p = arr.optString(i, "");
                    if (!p.isEmpty()) s.targetPackages.add(p);
                }
            }
            s.wifiEnabled = o.optBoolean("wifiEnabled", false);
            s.wifiSsid = o.optString("wifiSsid", "CityFree_WiFi");
            s.wifiBssid = o.optString("wifiBssid", "a4:2b:8c:19:4e:10");
            s.wifiRssi = o.optInt("wifiRssi", -54);
            s.wifiFreq = o.optInt("wifiFreq", 5180);
            s.cellEnabled = o.optBoolean("cellEnabled", false);
            s.cellMcc = o.optInt("cellMcc", 400);
            s.cellMnc = o.optInt("cellMnc", 1);
            s.cellLac = o.optInt("cellLac", 10421);
            s.cellCi = o.optInt("cellCi", 28491021);
            s.cellPci = o.optInt("cellPci", 142);
            s.cellDbm = o.optInt("cellDbm", -87);
            s.stepEnabled = o.optBoolean("stepEnabled", true);
            s.stepTotal = o.optLong("stepTotal", 0L);
            s.stepStrideHz = (float) o.optDouble("stepStrideHz", 2.5);
            s.mockSimEnabled = o.optBoolean("mockSimEnabled", false);
            s.updateIntervalMs = o.optLong("updateIntervalMs", 250L);
        } catch (Throwable ignored) {}
        return s;
    }

    public static String toJsonString(SimState s) {
        try {
            JSONObject o = new JSONObject();
            o.put("active", s.active);
            o.put("lat", s.lat);
            o.put("lon", s.lon);
            o.put("alt", s.alt);
            o.put("speed", s.speed);
            o.put("bearing", s.bearing);
            o.put("accuracy", s.accuracy);
            o.put("jitterEnabled", s.jitterEnabled);
            o.put("jitterRadiusMeters", s.jitterRadiusMeters);
            o.put("globalMode", s.globalMode);
            JSONArray arr = new JSONArray();
            for (String p : s.targetPackages) arr.put(p);
            o.put("targetPackages", arr);
            o.put("wifiEnabled", s.wifiEnabled);
            o.put("wifiSsid", s.wifiSsid);
            o.put("wifiBssid", s.wifiBssid);
            o.put("wifiRssi", s.wifiRssi);
            o.put("wifiFreq", s.wifiFreq);
            o.put("cellEnabled", s.cellEnabled);
            o.put("cellMcc", s.cellMcc);
            o.put("cellMnc", s.cellMnc);
            o.put("cellLac", s.cellLac);
            o.put("cellCi", s.cellCi);
            o.put("cellPci", s.cellPci);
            o.put("cellDbm", s.cellDbm);
            o.put("stepEnabled", s.stepEnabled);
            o.put("stepTotal", s.stepTotal);
            o.put("stepStrideHz", s.stepStrideHz);
            o.put("mockSimEnabled", s.mockSimEnabled);
            o.put("updateIntervalMs", s.updateIntervalMs);
            return o.toString();
        } catch (Throwable ignored) {
            return "{}";
        }
    }

    public void saveState(SimState s) {
        try {
            prefs.edit()
                    .putString(KEY_STATE_JSON, toJsonString(s))
                    .putLong(KEY_LAST_LAT, Double.doubleToRawLongBits(s.lat))
                    .putLong(KEY_LAST_LON, Double.doubleToRawLongBits(s.lon))
                    .apply();
        } catch (Throwable ignored) {}
    }

    public float getWorkingSpeedKmh() { return prefs.getFloat(KEY_WORKING_SPEED, 30.0f); }
    public void setWorkingSpeedKmh(float v) { prefs.edit().putFloat(KEY_WORKING_SPEED, Math.max(1.0f, v)).apply(); }
    public boolean isFloatingSpeed() { return prefs.getBoolean(KEY_FLOATING_SPEED, true); }
    public void setFloatingSpeed(boolean v) { prefs.edit().putBoolean(KEY_FLOATING_SPEED, v).apply(); }
    public int getRepeatCount() { return prefs.getInt(KEY_REPEAT_COUNT, -1); }
    public void setRepeatCount(int v) { prefs.edit().putInt(KEY_REPEAT_COUNT, v).apply(); }
    public int getRepeatIntervalSec() { return prefs.getInt(KEY_REPEAT_INTERVAL, 0); }
    public void setRepeatIntervalSec(int v) { prefs.edit().putInt(KEY_REPEAT_INTERVAL, Math.max(0, v)).apply(); }

    public boolean isThemeDark() { return prefs.getBoolean(KEY_THEME_DARK, true); }
    public void setThemeDark(boolean v) { prefs.edit().putBoolean(KEY_THEME_DARK, v).apply(); }
    public String getRunMode() {
        String mode = prefs.getString(KEY_RUN_MODE, "auto");
        return "noroot".equals(mode) ? "auto" : mode;
    }
    public void setRunMode(String v) {
        String norm = "noroot".equals(v) ? "auto" : v;
        prefs.edit().putString(KEY_RUN_MODE, norm).apply();
    }
    public long getUpdateIntervalMs() { return prefs.getLong(KEY_UPDATE_INTERVAL_MS, 250L); }
    public void setUpdateIntervalMs(long v) { prefs.edit().putLong(KEY_UPDATE_INTERVAL_MS, Math.max(20L, Math.min(5000L, v))).apply(); }
    public boolean isMockGpsSignal() { return prefs.getBoolean(KEY_MOCK_GPS_SIGNAL, true); }
    public void setMockGpsSignal(boolean v) { prefs.edit().putBoolean(KEY_MOCK_GPS_SIGNAL, v).apply(); }
    public boolean isMockSimEnabled() { return prefs.getBoolean(KEY_MOCK_SIM, false); }
    public void setMockSimEnabled(boolean v) { prefs.edit().putBoolean(KEY_MOCK_SIM, v).apply(); }
    public boolean isExternalApiEnabled() { return prefs.getBoolean(KEY_EXTERNAL_API, false); }
    public void setExternalApiEnabled(boolean v) { prefs.edit().putBoolean(KEY_EXTERNAL_API, v).apply(); }

    public float getRockerSpeedMs() { return prefs.getFloat(KEY_ROCKER_SPEED_MS, 10.0f); }
    public void setRockerSpeedMs(float v) { prefs.edit().putFloat(KEY_ROCKER_SPEED_MS, Math.max(0.5f, v)).apply(); }
    public int getRockerDirMode() { return prefs.getInt(KEY_ROCKER_DIR_MODE, 0); }
    public void setRockerDirMode(int v) { prefs.edit().putInt(KEY_ROCKER_DIR_MODE, v).apply(); }
    public boolean isRockerFixed() { return prefs.getBoolean(KEY_ROCKER_FIXED, false); }
    public void setRockerFixed(boolean v) { prefs.edit().putBoolean(KEY_ROCKER_FIXED, v).apply(); }
    public boolean wasSelinuxEnforcing() { return prefs.getBoolean(KEY_SELINUX_WAS_ENFORCING, false); }
    public void setSelinuxWasEnforcing(boolean v) { prefs.edit().putBoolean(KEY_SELINUX_WAS_ENFORCING, v).apply(); }
    public String getSpeedProfile() { return prefs.getString(KEY_SPEED_PROFILE, "city"); }
    public void setSpeedProfile(String v) { prefs.edit().putString(KEY_SPEED_PROFILE, v != null ? v : "city").apply(); }
    public boolean isCornerSlowdown() { return prefs.getBoolean(KEY_CORNER_SLOWDOWN, true); }
    public void setCornerSlowdown(boolean v) { prefs.edit().putBoolean(KEY_CORNER_SLOWDOWN, v).apply(); }
    public int getCornerSlowdownPct() { return prefs.getInt(KEY_CORNER_PCT, 55); }
    public void setCornerSlowdownPct(int v) { prefs.edit().putInt(KEY_CORNER_PCT, Math.max(0, Math.min(80, v))).apply(); }
    public boolean isStraightBoost() { return prefs.getBoolean(KEY_STRAIGHT_BOOST, true); }
    public void setStraightBoost(boolean v) { prefs.edit().putBoolean(KEY_STRAIGHT_BOOST, v).apply(); }
    public int getStraightBoostPct() { return prefs.getInt(KEY_STRAIGHT_PCT, 15); }
    public void setStraightBoostPct(int v) { prefs.edit().putInt(KEY_STRAIGHT_PCT, Math.max(0, Math.min(40, v))).apply(); }
    public int getNaturalWavePct() { return prefs.getInt(KEY_WAVE_PCT, isFloatingSpeed() ? 10 : 0); }
    public void setNaturalWavePct(int v) { prefs.edit().putInt(KEY_WAVE_PCT, Math.max(0, Math.min(30, v))).apply(); }
    public String getLaunchRamp() {
        String v = prefs.getString(KEY_LAUNCH_RAMP, "normal");
        if ("soft".equals(v) || "sport".equals(v) || "off".equals(v)) return v;
        return "normal";
    }
    public void setLaunchRamp(String v) {
        String norm = ("soft".equals(v) || "sport".equals(v) || "off".equals(v)) ? v : "normal";
        prefs.edit().putString(KEY_LAUNCH_RAMP, norm).apply();
    }
    public boolean isRouteCompleteAlertEnabled() { return prefs.getBoolean(KEY_COMPLETE_ALERT, true); }
    public void setRouteCompleteAlertEnabled(boolean v) { prefs.edit().putBoolean(KEY_COMPLETE_ALERT, v).apply(); }
    public String getRouteCompleteSoundUri() {
        String v = prefs.getString(KEY_COMPLETE_SOUND_URI, "");
        return v != null ? v : "";
    }
    public void setRouteCompleteSoundUri(String v) {
        prefs.edit().putString(KEY_COMPLETE_SOUND_URI, v != null ? v : "").apply();
    }
    public String getRouteCompleteSoundTitle() {
        String v = prefs.getString(KEY_COMPLETE_SOUND_TITLE, "");
        return v != null ? v : "";
    }
    public void setRouteCompleteSoundTitle(String v) {
        prefs.edit().putString(KEY_COMPLETE_SOUND_TITLE, v != null ? v : "").apply();
    }
    public int getRouteCompleteVolumePct() {
        return Math.max(10, Math.min(100, prefs.getInt(KEY_COMPLETE_VOLUME_PCT, 100)));
    }
    public void setRouteCompleteVolumePct(int pct) {
        prefs.edit().putInt(KEY_COMPLETE_VOLUME_PCT, Math.max(10, Math.min(100, pct))).apply();
    }
    public boolean isRouteCompleteVibrateEnabled() { return prefs.getBoolean(KEY_COMPLETE_VIBRATE, true); }
    public void setRouteCompleteVibrateEnabled(boolean v) { prefs.edit().putBoolean(KEY_COMPLETE_VIBRATE, v).apply(); }
    public boolean hasNavPointA() { return prefs.getBoolean(KEY_NAV_A_HAS, false); }
    public double getNavPointALat() { return Double.longBitsToDouble(prefs.getLong(KEY_NAV_A_LAT, Double.doubleToRawLongBits(40.409264))); }
    public double getNavPointALon() { return Double.longBitsToDouble(prefs.getLong(KEY_NAV_A_LON, Double.doubleToRawLongBits(49.867092))); }
    public String getNavPointALabel() {
        String v = prefs.getString(KEY_NAV_A_LABEL, "Sabit A");
        return v != null ? v : "Sabit A";
    }
    public void setNavPointA(double lat, double lon, String label) {
        prefs.edit()
                .putBoolean(KEY_NAV_A_HAS, true)
                .putLong(KEY_NAV_A_LAT, Double.doubleToRawLongBits(lat))
                .putLong(KEY_NAV_A_LON, Double.doubleToRawLongBits(lon))
                .putString(KEY_NAV_A_LABEL, (label != null && !label.isEmpty()) ? label : "Sabit A")
                .apply();
    }
    public boolean isBgPermissionPrompted() { return prefs.getBoolean(KEY_BG_PROMPTED, false); }
    public void setBgPermissionPrompted(boolean v) { prefs.edit().putBoolean(KEY_BG_PROMPTED, v).apply(); }

    public boolean isNavHoldAtA() { return prefs.getBoolean(KEY_NAV_HOLD_A, true); }
    public void setNavHoldAtA(boolean v) { prefs.edit().putBoolean(KEY_NAV_HOLD_A, v).apply(); }
    public boolean isNavStayAtB() { return prefs.getBoolean(KEY_NAV_STAY_B, true); }
    public void setNavStayAtB(boolean v) { prefs.edit().putBoolean(KEY_NAV_STAY_B, v).apply(); }

    public void saveActiveRoute(String routeId, String routeName, List<SimState.GeoPoint> pts) {
        try {
            JSONObject o = new JSONObject();
            o.put("id", routeId != null ? routeId : "");
            o.put("name", routeName != null ? routeName : "Marşrut");
            JSONArray arr = new JSONArray();
            if (pts != null) {
                for (SimState.GeoPoint gp : pts) {
                    arr.put(toPointJson(gp));
                }
            }
            o.put("points", arr);
            prefs.edit().putString(KEY_ACTIVE_ROUTE_JSON, o.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public SimState.RouteItem loadActiveRoute() {
        String raw = prefs.getString(KEY_ACTIVE_ROUTE_JSON, null);
        if (raw == null || raw.isEmpty()) return null;
        try {
            JSONObject o = new JSONObject(raw);
            SimState.RouteItem r = new SimState.RouteItem();
            r.id = o.optString("id", "");
            r.name = o.optString("name", "Marşrut");
            JSONArray pts = o.optJSONArray("points");
            if (pts != null) {
                for (int i = 0; i < pts.length(); i++) {
                    SimState.GeoPoint gp = parsePoint(pts.optJSONObject(i));
                    if (gp != null) r.points.add(gp);
                }
            }
            return r.points.isEmpty() ? null : r;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public List<SimState.GeoPoint> loadFavorites() {
        List<SimState.GeoPoint> list = new ArrayList<>();
        String raw = prefs.getString(KEY_FAVORITES_JSON, null);
        if (raw == null || raw.isEmpty()) return list;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                SimState.GeoPoint gp = parsePoint(arr.getJSONObject(i));
                if (gp != null) list.add(gp);
            }
        } catch (Throwable ignored) {}
        return list;
    }

    public void saveFavorites(List<SimState.GeoPoint> list) {
        try {
            JSONArray arr = new JSONArray();
            for (int i = 0; i < list.size() && i < 60; i++) {
                arr.put(toPointJson(list.get(i)));
            }
            prefs.edit().putString(KEY_FAVORITES_JSON, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    public void addOrPromoteFavorite(SimState.GeoPoint gp) {
        if (gp == null) return;
        List<SimState.GeoPoint> list = loadFavorites();
        String existingName = "";
        for (int i = list.size() - 1; i >= 0; i--) {
            SimState.GeoPoint ex = list.get(i);
            if (Math.abs(ex.lat - gp.lat) < 0.00001 && Math.abs(ex.lon - gp.lon) < 0.00001) {
                if (existingName.isEmpty() && ex.name != null && !ex.name.isEmpty()) existingName = ex.name;
                list.remove(i);
            }
        }
        String finalName = (gp.name != null && !gp.name.isEmpty()) ? gp.name : existingName;
        SimState.GeoPoint copy = new SimState.GeoPoint(gp.lat, gp.lon, gp.alt, gp.stickTimeSec, finalName, gp.address);
        copy.id = (gp.id != null && !gp.id.isEmpty()) ? gp.id : String.valueOf(System.currentTimeMillis());
        list.add(0, copy);
        saveFavorites(list);
    }

    public void renameFavorite(double lat, double lon, String newName) {
        if (newName == null || newName.trim().isEmpty()) return;
        List<SimState.GeoPoint> list = loadFavorites();
        for (SimState.GeoPoint ex : list) {
            if (Math.abs(ex.lat - lat) < 0.00002 && Math.abs(ex.lon - lon) < 0.00002) {
                ex.name = newName.trim();
                break;
            }
        }
        saveFavorites(list);
    }

    public void deleteFavorite(double lat, double lon) {
        List<SimState.GeoPoint> list = loadFavorites();
        for (int i = list.size() - 1; i >= 0; i--) {
            SimState.GeoPoint ex = list.get(i);
            if (Math.abs(ex.lat - lat) < 0.00002 && Math.abs(ex.lon - lon) < 0.00002) {
                list.remove(i);
            }
        }
        saveFavorites(list);
    }

    /** Batch-deletes saved locations matching any [lat, lon] pair in {@code coords}. */
    public void deleteFavoritesBatch(List<double[]> coords) {
        if (coords == null || coords.isEmpty()) return;
        List<SimState.GeoPoint> list = loadFavorites();
        boolean changed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            SimState.GeoPoint ex = list.get(i);
            for (double[] c : coords) {
                if (c != null && c.length >= 2
                        && Math.abs(ex.lat - c[0]) < 0.00002
                        && Math.abs(ex.lon - c[1]) < 0.00002) {
                    list.remove(i);
                    changed = true;
                    break;
                }
            }
        }
        if (changed) saveFavorites(list);
    }

    public static SimState.GeoPoint parsePoint(JSONObject o) {
        if (o == null) return null;
        SimState.GeoPoint gp = new SimState.GeoPoint();
        gp.id = o.optString("id", "");
        gp.name = o.optString("name", "");
        gp.address = o.optString("address", "");
        gp.lat = o.optDouble("latitude", o.optDouble("lat", 0.0));
        gp.lon = o.optDouble("longitude", o.optDouble("lon", 0.0));
        gp.alt = o.optDouble("altitude", o.optDouble("alt", 0.0));
        gp.stickTimeSec = o.optInt("stickTime", o.optInt("stickTimeSec", 0));
        return gp;
    }

    public static JSONObject toPointJson(SimState.GeoPoint gp) throws Exception {
        JSONObject o = new JSONObject();
        o.put("id", gp.id);
        o.put("name", gp.name);
        o.put("address", gp.address);
        o.put("latitude", gp.lat);
        o.put("longitude", gp.lon);
        o.put("altitude", gp.alt);
        o.put("stickTime", gp.stickTimeSec);
        return o;
    }
}
