package com.marsrut.studio.hook;

import android.location.Location;
import android.os.Binder;
import android.os.Build;
import android.os.Parcel;
import android.os.SystemClock;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.Random;

/**
 * FL-style payload that runs inside system_server. Hook/backup/copy methods are real Java
 * methods; the native engine only borrows original code entry points for the copy methods,
 * so ART method tables stay valid (no method_index mismatch aborts).
 */
public final class RootPayload {
    private static final String TAG = "MarsrutRoot";
    private static final String PREFS =
            "/data/data/com.marsrut.studio/shared_prefs/marsrut_sim_config.xml";
    private static final String KEY = "state_json";

    /** In-house ART method hooks are disabled: they crash system_server on Android 16.
     *  SystemLocationModule (LSPosed) installs the same location hooks safely. */
    private static final boolean ENABLE_NATIVE_ART_HOOKS = false;

    private RootPayload() {}

    // --- backup containers: native engine borrows the original code into these ---
    public static Location getLastLocation2Copy(Object thiz, Object a, Object b) { return null; }
    public static Location getLastLocation3Copy(Object thiz, Object a, Object b, Object c) { return null; }
    public static Location getLastLocation4Copy(Object thiz, Object a, Object b, Object c, Object d) { return null; }
    public static void callLocationChangedCopy(Object thiz, Object location) {}
    public static void requestUpdates4Copy(Object thiz, Object a, Object b, Object c, Object d) {}
    public static void requestUpdates5Copy(Object thiz, Object a, Object b, Object c, Object d, Object e) {}
    public static void removeUpdatesCopy(Object thiz, Object listener) {}

    private static final StringBuilder REPORT = new StringBuilder();

    private static void diag(String s) {
        REPORT.append(s).append('\n');
        try {
            java.io.File f = new java.io.File("/data/user/0/com.marsrut.studio/files/root_hook_report.txt");
            java.io.FileOutputStream o = new java.io.FileOutputStream(f);
            o.write(REPORT.toString().getBytes(StandardCharsets.UTF_8));
            o.close();
        } catch (Throwable ignored) {}
    }

    public static void install() {
        REPORT.setLength(0);
        diag("install pid=" + android.os.Process.myPid());
        if (!ENABLE_NATIVE_ART_HOOKS) {
            diag("DISABLED: native ART method hooks crash system_server on Android 16; "
                    + "SystemLocationModule (LSPosed) is the active backend");
            HookApi.log(TAG + ": native ART hooks disabled (LSPosed backend)");
            return;
        }
        try {
            try {
                java.io.File marker = new java.io.File("/data/local/tmp/marsrut_rt/payload_installed.txt");
                java.io.FileOutputStream markerOut = new java.io.FileOutputStream(marker);
                markerOut.write(("pid=" + android.os.Process.myPid() + " time=" + System.currentTimeMillis()).getBytes(StandardCharsets.UTF_8));
                markerOut.close();
            } catch (Throwable ignored) {
                // system_server may be denied writing to shell-owned /data/local/tmp;
                // diagnostics only, hooks must still install.
            }
            Class<?> lms = Class.forName("com.android.server.location.LocationManagerService");
            hook(lms, "getLastLocation", 2, "getLastLocation2Copy", false);
            hook(lms, "getLastLocation", 3, "getLastLocation3Copy", false);
            hook(lms, "getLastLocation", 4, "getLastLocation4Copy", false);
            hook(lms, "requestLocationUpdatesLocked", 4, "requestUpdates4Copy", true);
            hook(lms, "requestLocationUpdatesLocked", 5, "requestUpdates5Copy", true);
            hook(lms, "removeUpdatesLocked", 1, "removeUpdatesCopy", true);

            for (String cn : new String[]{
                    "com.android.server.location.provider.LocationProviderManager$LocationRegistration",
                    "com.android.server.location.provider.LocationProviderManager$GetCurrentLocationListenerRegistration"}) {
                try {
                    Class<?> reg = Class.forName(cn);
                    hook(reg, "callLocationChangedLocked", 1, "callLocationChangedCopy", true);
                } catch (Throwable ignored) {}
            }
            diag("DONE");
            HookApi.log(TAG + ": FL-style root hooks installed");
        } catch (Throwable t) {
            diag("FAILED " + t);
            HookApi.log(TAG + ": install failed");
            HookApi.log(t);
        }
    }

    private static void hook(Class<?> cls, String name, int paramCount, String copyName, boolean before) {
        Method copy = null;
        for (Method m : RootPayload.class.getDeclaredMethods()) {
            if (m.getName().equals(copyName)) { copy = m; break; }
        }
        if (copy == null) { diag("copy missing " + copyName); return; }
        boolean found = false;
        for (Method target : cls.getDeclaredMethods()) {
            if (!target.getName().equals(name)) continue;
            Class<?>[] pts = target.getParameterTypes();
            if (pts.length != paramCount) continue;
            if (name.equals("getLastLocation") && target.getReturnType() != Location.class) continue;
            HookApi.MethodHook cb = new HookApi.MethodHook() {
                @Override
                protected void afterHookedMethod(HookApi.MethodHookParam param) {
                    State st = readState();
                    if (st == null) return;
                    if (param.getResult() instanceof Location) {
                        param.setResult(spoof((Location) param.getResult(), st));
                    }
                }
                @Override
                protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                    if (!before) return;
                    State st = readState();
                    if (st == null) return;
                    if (name.equals("callLocationChangedLocked") && param.args.length > 0
                            && param.args[0] instanceof Location) {
                        param.args[0] = spoof((Location) param.args[0], st);
                    }
                }
            };
            int[] slot = new int[]{-1};
            boolean ok = HookApi.hookMethodWithCopy(target, copy, cb, slot);
            diag((ok ? "HOOKED " : "FAILED ") + cls.getSimpleName() + "." + name
                    + "/" + paramCount + " slot=" + slot[0] + " sig=" + java.util.Arrays.toString(pts));
            found = true;
            break;
        }
        if (!found) diag("NOT_FOUND " + cls.getName() + "." + name + "/" + paramCount);
    }

    private static Location spoof(Location template, State st) {
        String provider = template != null && template.getProvider() != null
                ? template.getProvider() : "gps";
        Location loc = new Location(provider);
        Random rnd = new Random();
        double drift = Math.min(2.5, st.accuracy) * 0.1;
        loc.setLatitude(st.lat + (rnd.nextDouble() - 0.5) * drift / 111000.0);
        loc.setLongitude(st.lon + (rnd.nextDouble() - 0.5) * drift / 70000.0);
        loc.setAltitude(st.alt);
        loc.setAccuracy(st.accuracy);
        loc.setSpeed(st.speed);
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
            String key = "name=\"" + KEY + "\">";
            int i = xml.indexOf(key);
            if (i < 0) return null;
            i += key.length();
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
            s.accuracy = (float) o.optDouble("accuracy", 4.5);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class State {
        double lat, lon, alt;
        float speed, accuracy;
    }
}
