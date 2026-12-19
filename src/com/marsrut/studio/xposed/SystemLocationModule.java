package com.marsrut.studio.xposed;

import android.location.Location;
import android.os.Build;
import android.os.Parcel;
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
import java.util.Random;

/**
 * LSPosed module that spoofs locations inside system_server at the same layer as Fake Location:
 * LocationManagerService + LocationProviderManager$LocationRegistration. Hooked method names are
 * taken from Fake Location's payload (LHooker.m7 calls), adapted to LSPosed's stable hooking so
 * no relocated ArtMethods are used.
 *
 * Enable for "System Server" in LSPosed and reboot. Disable Fake Location's module at the same
 * time: two location payloads in system_server hook the same chain.
 */
public final class SystemLocationModule implements IXposedHookLoadPackage {

    private static final String TAG = "MarsrutXposed";
    private static final String PREFS =
            "/data/data/com.marsrut.studio/shared_prefs/marsrut_sim_config.xml";
    private static final String STATE_KEY = "state_json";
    private static final String LMS = "com.android.server.location.LocationManagerService";
    private static final String LPM_REG =
            "com.android.server.location.provider.LocationProviderManager$LocationRegistration";
    private static final String LPM_CUR =
            "com.android.server.location.provider.LocationProviderManager$GetCurrentLocationListenerRegistration";
    private static final String LPM =
            "com.android.server.location.provider.LocationProviderManager";

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        if (lpparam == null || !"android".equals(lpparam.packageName)) return;
        ClassLoader cl = lpparam.classLoader;

        Class<?> lms = XposedHelpers.findClassIfExists(LMS, cl);
        if (lms == null) {
            XposedBridge.log(TAG + ": " + LMS + " not found");
            return;
        }

        // getLastLocation(LocationRequest, String[, String]) - Fake Location hooks exactly this.
        XposedBridge.hookAllMethods(lms, "getLastLocation", new XC_MethodHook() {
            @Override
            protected void afterHookedMethod(MethodHookParam param) {
                State st = readState();
                if (st == null) return;
                if (param.getResult() instanceof Location) {
                    param.setResult(spoof((Location) param.getResult(), st));
                }
            }
        });

        // FL: requestLocationUpdatesLocked(...) / removeUpdatesLocked(ILocationListener).
        XposedBridge.hookAllMethods(lms, "requestLocationUpdatesLocked", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                State st = readState();
                if (st == null) return;
                // The listener registration object is passed to callLocationChangedLocked later.
                // Nothing to replace here; FL only observes/registers. Keep the hook as a marker
                // so LSPosed resolves the class at the right load stage.
            }
        });
        XposedBridge.hookAllMethods(lms, "removeUpdatesLocked", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                // Delivery hook below is self-cleaning; no state kept here.
            }
        });

        // Delivery to app listeners: FL hooks callLocationChangedLocked(Location) on the
        // registration class and swaps the Location argument. This is the key path that
        // makes every app see the spoofed fix without a mock flag.
        hookDelivery(cl, LPM_REG);
        hookDelivery(cl, LPM_CUR);
        hookDelivery(cl, LPM);

        installIpcChannel(lms);
        XposedBridge.log(TAG + ": hooks installed (FL-compatible LMS/LPM layer)");
    }

    /**
     * Answers SystemBridge's private transactions on the location Binder so the app sees an
     * active XPOSED backend and pushState() succeeds. State itself is read from the app's
     * world-readable prefs in readState(), so no state needs to be mirrored here.
     */
    private static void installIpcChannel(Class<?> lms) {
        final int TX_PING = 0x4D525350;        // 'MRSP'
        final int TX_PUSH_STATE = 0x4D525342;  // 'MRSB'
        final int TX_QUERY_STATE = 0x4D525343; // 'MRSC'
        final int PING_OK = 0x4D52534B;        // 'MRSK'
        final int HOOK_MODE_XPOSED = 1;

        Class<?> target = lms;
        try {
            target.getDeclaredMethod("onTransact", int.class, Parcel.class, Parcel.class, int.class);
        } catch (NoSuchMethodException e) {
            Class<?> sup = lms.getSuperclass();
            if (sup != null && sup != Object.class) target = sup;
        }
        try {
            XposedHelpers.findAndHookMethod(target, "onTransact",
                    int.class, Parcel.class, Parcel.class, int.class,
                    new XC_MethodHook() {
                        @Override
                        protected void beforeHookedMethod(MethodHookParam param) {
                            int code = (Integer) param.args[0];
                            if (code != TX_PING && code != TX_PUSH_STATE && code != TX_QUERY_STATE) return;
                            Parcel data = (Parcel) param.args[1];
                            Parcel reply = (Parcel) param.args[2];
                            if (data == null || reply == null) return;
                            int pos = data.dataPosition();
                            String magic = data.readString();
                            if (!"MARSRUT_IPC_V1".equals(magic)) {
                                data.setDataPosition(pos);
                                return;
                            }
                            if (code == TX_PING) {
                                reply.writeInt(PING_OK);
                                reply.writeInt(HOOK_MODE_XPOSED);
                                reply.writeInt(2);
                            } else if (code == TX_PUSH_STATE) {
                                // The module reads the state prefs on every hook callback.
                                reply.writeInt(1);
                            } else {
                                reply.writeInt(0);
                            }
                            param.setResult(true);
                        }
                    });
            XposedBridge.log(TAG + ": IPC channel active (XPOSED mode)");
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": IPC channel failed: " + t);
        }
    }

    private static void hookDelivery(ClassLoader cl, String className) {
        Class<?> cls = XposedHelpers.findClassIfExists(className, cl);
        if (cls == null) return;
        XposedBridge.hookAllMethods(cls, "callLocationChangedLocked", new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam param) {
                State st = readState();
                if (st == null) return;
                for (int i = 0; i < param.args.length; i++) {
                    if (param.args[i] instanceof Location) {
                        param.args[i] = spoof((Location) param.args[i], st);
                    }
                }
            }
        });
    }

    private static Location spoof(Location template, State st) {
        String prov = template != null && template.getProvider() != null
                ? template.getProvider() : "gps";
        Location loc = new Location(prov);
        Random rnd = new Random();
        // Small coherent jitter so the fix looks like a real GPS reading.
        double drift = st.accuracy > 0.5 ? Math.min(st.accuracy, 2.5) * 0.12 : 0;
        if (drift > 0) {
            loc.setLatitude(st.lat + (rnd.nextDouble() - 0.5) * drift / 111000.0);
            loc.setLongitude(st.lon + (rnd.nextDouble() - 0.5) * drift / 70000.0);
        } else {
            loc.setLatitude(st.lat);
            loc.setLongitude(st.lon);
        }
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
            String key = "name=\"" + STATE_KEY + "\">";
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
            s.bearing = (float) o.optDouble("bearing", 0.0);
            s.accuracy = (float) o.optDouble("accuracy", 4.5);
            return s;
        } catch (Throwable t) {
            return null;
        }
    }

    private static final class State {
        double lat, lon, alt;
        float speed, bearing, accuracy;
    }
}
