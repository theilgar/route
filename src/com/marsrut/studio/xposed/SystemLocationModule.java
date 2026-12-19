package com.marsrut.studio.xposed;

import android.location.Location;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.SystemClock;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

/**
 * LSPosed module that spoofs locations inside system_server at the Binder/LocationManagerService
 * boundary - the same layer Fake Location uses. Unlike the old native ART hooking engine this
 * relies on LSPosed's mature method hooking and never relocates ArtMethods itself, so it does not
 * corrupt ART's oat method table.
 *
 * Enable this module for "System Server" in LSPosed and reboot. Disable Fake Location's module at
 * the same time: two location payloads in system_server hook the same chain.
 */
public final class SystemLocationModule implements IXposedHookLoadPackage {

    private static final String TAG = "MarsrutXposed";
    private static final String PREFS =
            "/data/data/com.marsrut.studio/shared_prefs/marsrut_sim_config.xml";
    private static final String STATE_KEY = "state_json";

    private static final List<Object> sListeners =
            Collections.synchronizedList(new ArrayList<Object>());
    private static volatile Handler sPushHandler;
    private static volatile boolean sPushRunning;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || !"android".equals(lpparam.packageName)) return;
        Class<?> lms = XposedHelpers.findClassIfExists(
                "com.android.server.location.LocationManagerService", lpparam.classLoader);
        if (lms == null) {
            XposedBridge.log(TAG + ": LocationManagerService not found");
            return;
        }

        XposedBridge.hookAllMethods(lms, "getLastLocation", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                State st = readState();
                if (st == null || !st.active) return;
                if (param.getResult() instanceof Location) {
                    param.setResult(spoof((Location) param.getResult(), st));
                }
            }
        });

        XposedBridge.hookAllMethods(lms, "requestLocationUpdates", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                State st = readState();
                if (st == null || !st.active) return;
                for (Object arg : param.args) {
                    if (arg == null) continue;
                    String name = arg.getClass().getName();
                    if (name.contains("ILocationListener") || name.endsWith("LocationListener")) {
                        if (!sListeners.contains(arg)) sListeners.add(arg);
                    }
                }
                startPusher();
            }
        });

        XposedBridge.hookAllMethods(lms, "removeUpdates", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                for (Object arg : param.args) {
                    if (arg != null) sListeners.remove(arg);
                }
            }
        });

        XposedBridge.log(TAG + ": hooks installed (Binder/LocationManagerService layer)");
    }

    private static void startPusher() {
        if (sPushRunning) return;
        synchronized (SystemLocationModule.class) {
            if (sPushRunning) return;
            HandlerThread ht = new HandlerThread("MarsrutXposedPush");
            ht.start();
            sPushHandler = new Handler(ht.getLooper());
            sPushRunning = true;
            sPushHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    try {
                        State st = readState();
                        if (st != null && st.active) {
                            Location spoofed = spoof(null, st);
                            synchronized (sListeners) {
                                for (Object listener : sListeners) {
                                    try {
                                        XposedHelpers.callMethod(listener, "onLocationChanged", spoofed);
                                    } catch (Throwable ignored) {}
                                }
                            }
                        }
                    } catch (Throwable t) {
                        XposedBridge.log(t);
                    } finally {
                        if (sPushHandler != null) {
                            long interval = Math.max(20L, Math.min(1000L,
                                    readState() != null ? readState().intervalMs : 200L));
                            sPushHandler.postDelayed(this, interval);
                        }
                    }
                }
            }, 300L);
        }
    }

    private static Location spoof(Location template, State st) {
        String prov = template != null && template.getProvider() != null
                ? template.getProvider() : "gps";
        Location loc = new Location(prov);
        Random rnd = new Random();
        double jitter = st.accuracy > 0.5 ? st.accuracy * 0.12 : 0.0;
        loc.setLatitude(st.lat + (jitter > 0 ? (rnd.nextDouble() - 0.5) * jitter / 111000.0 : 0));
        loc.setLongitude(st.lon + (jitter > 0 ? (rnd.nextDouble() - 0.5) * jitter / 111000.0 : 0));
        loc.setAltitude(st.alt);
        loc.setAccuracy(st.accuracy);
        loc.setSpeed(st.speed);
        if (st.bearing != 0f) loc.setBearing(st.bearing);
        loc.setTime(System.currentTimeMillis());
        loc.setElapsedRealtimeNanos(SystemClock.elapsedRealtimeNanos());
        if (Build.VERSION.SDK_INT >= 31) loc.setMock(false);
        loc.setIsFromMockProvider(false);
        return loc;
    }

    private static State readState() {
        try {
            File f = new File(PREFS);
            if (!f.exists()) return null;
            byte[] buf = new byte[(int) Math.min(f.length(), 2_000_000L)];
            FileInputStream in = new FileInputStream(f);
            int n = in.read(buf);
            in.close();
            if (n <= 0) return null;
            String xml = new String(buf, 0, n, StandardCharsets.UTF_8);
            int i = xml.indexOf("name=\"" + STATE_KEY + "\">");
            if (i < 0) return null;
            i += ("name=\"" + STATE_KEY + "\">").length();
            int j = xml.indexOf("</string>", i);
            if (j < 0) return null;
            String raw = xml.substring(i, j)
                    .replace("&quot;", "\"").replace("&amp;", "&")
                    .replace("&lt;", "<").replace("&gt;", ">");
            JSONObject o = new JSONObject(raw);
            if (!o.optBoolean("active", false)) return null;
            State s = new State();
            s.lat = o.optDouble("lat", 40.409264);
            s.lon = o.optDouble("lon", 49.867092);
            s.alt = o.optDouble("alt", 28.0);
            s.speed = (float) o.optDouble("speed", 0.0);
            s.bearing = (float) o.optDouble("bearing", 0.0);
            s.accuracy = (float) o.optDouble("accuracy", 4.5);
            s.intervalMs = o.optLong("updateIntervalMs", 200L);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class State {
        double lat, lon, alt;
        float speed, bearing, accuracy;
        long intervalMs = 200L;
        boolean active = true;
    }
}
