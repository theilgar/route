package com.marsrut.studio.hook;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ParceledListSlice;
import android.location.GnssMeasurementsEvent;
import android.location.GnssNavigationMessage;
import android.location.GnssStatus;
import android.location.IGnssNmeaListener;
import android.location.Location;
import android.location.LocationResult;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiSsid;
import android.os.Binder;
import android.os.Build;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.telephony.CellIdentity;
import android.telephony.CellInfo;
import android.telephony.ServiceState;
import com.marsrut.studio.engine.GeoMath;
import com.marsrut.studio.ipc.PrefsStore;
import com.marsrut.studio.ipc.SystemBridge;
import com.marsrut.studio.model.SimState;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Hardened system_server hooks for Android 14–17 LocationProviderManager, ProxyLocationProvider,
 * GnssLocationProvider, GnssNmeaProvider, GnssStatusProvider, WifiServiceImpl, and Binder IPC.
 */
public final class SystemServerHooks {
    private static volatile SimState sState = new SimState();
    private static volatile Object sLmsInstance;
    private static volatile Context sContext;
    private static volatile int sMarsrutUid = -1;
    private static volatile int sGmsUid = -1;
    private static volatile Handler sPushHandler;
    private static volatile boolean sTickerRunning = false;
    private static volatile Object sGnssStatusProvider;
    private static volatile Object sGnssMeasProvider;
    private static volatile Object sGnssNavProvider;
    private static volatile Object sGnssNmeaProvider;
    private static volatile long sLastGnssHalReportMs = 0L;
    private static volatile long sLastSyntheticGnssPushMs = 0L;
    private static final ThreadLocal<Boolean> sInSelfPush = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<Boolean> sInSelfGnssPush = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private SystemServerHooks() {}

    public static void init(ClassLoader cl) {
        if (HookApi.findClassIfExists("com.android.server.location.LocationManagerService", cl) == null) {
            IBinder locBinder = SystemBridge.getLocationBinder();
            if (locBinder != null) {
                cl = locBinder.getClass().getClassLoader();
            }
        }
        loadInitialPrefs();
        // Only the private Binder IPC channel is hooked inside system_server. Android 16
        // ART aborts when a relocated backup ArtMethod is stack-walked during GC
        // ("method_index < num_methods_" in boot-framework-location.oat). Framework method
        // hooks (proxy/GNSS/provider/telephony/wifi) are therefore disabled; spoofing is
        // delivered through the GMS fused-provider hooks that courier apps consume.
        // onTransact hook stays disabled (it corrupted normal Binder replies). FL-style
        // hooks use real Java copy-method containers instead of relocated ArtMethods.
        RootPayload.install();
        boolean sensorNative = false;
        if (HookApi.isNativeMode()) {
            sensorNative = NativeHookBridge.initSensorHook();
        }
        HookApi.log("Marsrut[system]: initialized hooks ("
                + "native"
                + ", sensorCxx=" + sensorNative + ")");
    }

    /**
     * LSPosed entry (SystemLocationModule). LSPosed keeps the hooked framework methods intact,
     * so the location hooks the native backend had to leave out are installed here. Each group
     * is installed on its own: a group that does not match this Android build stays inactive
     * without taking the others down.
     */
    public static void initXposed(final ClassLoader cl) {
        loadInitialPrefs();
        installGroup("LocationManagerService", () -> hookLocationManagerService(cl));
        installGroup("LocationProviderManager", () -> hookLocationProviderManager(cl));
        installGroup("GnssLocationProvider", () -> hookGnssLocationProvider(cl));
        installGroup("ProxyLocationProvider", () -> hookProxyLocationProvider(cl));
        installGroup("GnssProviders", () -> hookGnssProviders(cl));
        installGroup("TelephonyRegistry", () -> hookTelephonyRegistry(cl));
        installGroup("WifiServiceImpl", () -> hookWifiService(cl));
        HookApi.log("Marsrut[system]: LSPosed hooks installed (sdk=" + Build.VERSION.SDK_INT + ")");
    }

    private static void installGroup(String name, Runnable install) {
        try {
            install.run();
        } catch (Throwable t) {
            HookApi.log("Marsrut[system]: hook group " + name + " failed: " + t);
        }
    }

    private static void loadInitialPrefs() {
        try {
            String raw = HookApi.readInitialStateJson(HookApi.SELF_PKG, PrefsStore.PREF_NAME);
            if (raw != null && !raw.isEmpty()) {
                SimState s = new SimState();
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
                sState = s;
            }
        } catch (Throwable t) {
            HookApi.log(t);
        }
    }

    private static void hookLocationManagerService(ClassLoader cl) {
        Class<?> lmsClass = HookApi.findClassIfExists("com.android.server.location.LocationManagerService", cl);
        if (lmsClass == null) {
            IBinder locBinder = SystemBridge.getLocationBinder();
            if (locBinder != null) {
                lmsClass = locBinder.getClass();
            }
        }
        if (lmsClass == null) return;

        HookApi.hookAllConstructors(lmsClass, new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                try {
                    sLmsInstance = param.thisObject;
                    resolveGnssProvidersFromLms(param.thisObject);
                    Object ctxObj = HookApi.getObjectField(param.thisObject, "mContext");
                    if (ctxObj instanceof Context) {
                        sContext = (Context) ctxObj;
                    }
                    ensureTickerStarted();
                } catch (Throwable t) {
                    HookApi.log(t);
                }
            }
        });

        Class<?> transactTarget = lmsClass;
        try {
            lmsClass.getDeclaredMethod("onTransact", int.class, Parcel.class, Parcel.class, int.class);
        } catch (NoSuchMethodException e) {
            Class<?> sup = lmsClass.getSuperclass();
            if (sup != null && sup != Object.class) {
                transactTarget = sup;
            }
        }

        HookApi.findAndHookMethod(
                transactTarget,
                "onTransact",
                int.class,
                Parcel.class,
                Parcel.class,
                int.class,
                new HookApi.MethodHook() {
                    @Override
                    protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                        if (sLmsInstance != null && param.thisObject != sLmsInstance) {
                            return;
                        }
                        int code = (int) param.args[0];
                        if (code != SystemBridge.TX_PING
                                && code != SystemBridge.TX_PUSH_STATE
                                && code != SystemBridge.TX_QUERY_STATE) {
                            return;
                        }
                        Parcel data = (Parcel) param.args[1];
                        Parcel reply = (Parcel) param.args[2];
                        if (data == null || reply == null) return;

                        int origPos = data.dataPosition();
                        try {
                            String magic = data.readString();
                            if (!SystemBridge.MAGIC_TOKEN.equals(magic)) {
                                data.setDataPosition(origPos);
                                return;
                            }

                            if (code == SystemBridge.TX_PING) {
                                reply.writeInt(SystemBridge.PING_OK);
                                reply.writeInt(HookApi.isNativeMode()
                                        ? SystemBridge.HOOK_MODE_NATIVE
                                        : SystemBridge.HOOK_MODE_XPOSED);
                                reply.writeInt(SystemBridge.NATIVE_ENGINE_VERSION);
                                param.setResult(true);
                                return;
                            }

                            int callingUid = Binder.getCallingUid();
                            if (code == SystemBridge.TX_PUSH_STATE) {
                                if (!isMarsrutUid(callingUid)) {
                                    reply.writeInt(0);
                                    param.setResult(true);
                                    return;
                                }
                                SimState next = SimState.readFromParcel(data);
                                boolean wasActive = sState.active;
                                sState = next;
                                if (HookApi.isNativeMode()) {
                                    NativeHookBridge.pushSensorStep(
                                            next.active, next.stepEnabled, next.stepTotal, next.stepStrideHz, next.speed);
                                }
                                reply.writeInt(1);
                                param.setResult(true);
                                // The app pushes every tick; the ticker paces deliveries. Only the
                                // switch to active delivers at once so apps see the spoof without
                                // waiting for the next tick.
                                if (next.active && !wasActive && sPushHandler != null) {
                                    sPushHandler.removeCallbacks(sImmediatePushTask);
                                    sPushHandler.post(sImmediatePushTask);
                                }
                                return;
                            }

                            if (code == SystemBridge.TX_QUERY_STATE) {
                                String requestedPkg = data.readString();
                                SimState cur = sState;
                                boolean allowed = false;
                                if (cur.active) {
                                    if (requestedPkg != null && !requestedPkg.isEmpty() && isPrivilegedQuerier(callingUid)) {
                                        allowed = cur.isPackageTargeted(requestedPkg);
                                    } else {
                                        allowed = isCallerUidTargeted(callingUid, cur);
                                    }
                                }
                                if (allowed) {
                                    reply.writeInt(1);
                                    cur.writeToParcel(reply);
                                } else {
                                    reply.writeInt(0);
                                }
                                param.setResult(true);
                            }
                        } catch (Throwable t) {
                            data.setDataPosition(origPos);
                            HookApi.log(t);
                        }
                    }
                });

        if (sLmsInstance == null) {
            IBinder existingLoc = SystemBridge.getLocationBinder();
            if (existingLoc != null && lmsClass.isInstance(existingLoc)) {
                sLmsInstance = existingLoc;
                resolveGnssProvidersFromLms(existingLoc);
                if (sContext == null) {
                    Object ctxObj = HookApi.getObjectField(existingLoc, "mContext");
                    if (ctxObj instanceof Context) {
                        sContext = (Context) ctxObj;
                    }
                }
                if (sContext == null) {
                    try {
                        Class<?> atCls = Class.forName("android.app.ActivityThread");
                        Object at = atCls.getDeclaredMethod("currentActivityThread").invoke(null);
                        if (at != null) {
                            Object sc = atCls.getDeclaredMethod("getSystemContext").invoke(at);
                            if (sc instanceof Context) {
                                sContext = (Context) sc;
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                ensureTickerStarted();
                if (sState.active && sPushHandler != null) {
                    sPushHandler.post(() -> pushToMatchingRegistrations());
                }
            }
        }
    }

    /**
     * Global mode hardening for Android 15-17 ProxyLocationProvider (GMS Fused & Network providers).
     */
    private static void hookProxyLocationProvider(ClassLoader cl) {
        Class<?> proxyClass = HookApi.findClassIfExists(
                "com.android.server.location.provider.proxy.ProxyLocationProvider$Proxy", cl);
        if (proxyClass == null) return;

        HookApi.hookAllMethods(proxyClass, "onReportLocation", new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState cur = sState;
                if (!cur.active || !cur.globalMode) return;
                if (param.args.length >= 1 && param.args[0] instanceof Location) {
                    String prov = getProxyName(param.thisObject);
                    param.args[0] = GeoMath.buildSpoofedLocation(prov, cur, (Location) param.args[0]);
                }
            }
        });

        HookApi.hookAllMethods(proxyClass, "onReportLocations", new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState cur = sState;
                if (!cur.active || !cur.globalMode) return;
                if (param.args.length < 1 || !(param.args[0] instanceof List)) return;
                List<?> orig = (List<?>) param.args[0];
                if (orig.isEmpty()) return;
                String prov = getProxyName(param.thisObject);
                List<Location> out = new ArrayList<>(orig.size());
                for (Object item : orig) {
                    Location tpl = (item instanceof Location) ? (Location) item : null;
                    out.add(GeoMath.buildSpoofedLocation(prov, cur, tpl));
                }
                param.args[0] = out;
            }
        });
    }

    private static String getProxyName(Object proxyObj) {
        try {
            Object outer = HookApi.getObjectField(proxyObj, "this$0");
            if (outer != null) {
                Object name = HookApi.getObjectField(outer, "mName");
                if (name instanceof String) return (String) name;
            }
        } catch (Throwable ignored) {}
        return "network";
    }

    /**
     * Global mode hardening at the native GNSS HAL boundary before LPM processes hardware fixes.
     * Hooks both reportLocation (AOSP GNSS HAL) and onReportLocation (OEM wrappers).
     */
    private static void hookGnssLocationProvider(ClassLoader cl) {
        Class<?> gnssClass = HookApi.findClassIfExists(
                "com.android.server.location.gnss.GnssLocationProvider", cl);
        if (gnssClass == null) return;

        HookApi.MethodHook singleGnssHook = new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState cur = sState;
                if (!cur.active || !cur.globalMode) return;
                for (int i = 0; i < param.args.length; i++) {
                    if (param.args[i] instanceof Location) {
                        param.args[i] = GeoMath.buildSpoofedLocation("gps", cur, (Location) param.args[i]);
                    } else if (param.args[i] instanceof Location[]) {
                        Location[] arr = (Location[]) param.args[i];
                        if (arr.length > 0) {
                            Location[] out = new Location[arr.length];
                            for (int j = 0; j < arr.length; j++) {
                                out[j] = GeoMath.buildSpoofedLocation("gps", cur, arr[j]);
                            }
                            param.args[i] = out;
                        }
                    }
                }
            }
        };

        HookApi.hookAllMethods(gnssClass, "onReportLocation", singleGnssHook);
        HookApi.hookAllMethods(gnssClass, "reportLocation", singleGnssHook);
        HookApi.hookAllMethods(gnssClass, "onReportLocations", singleGnssHook);
        HookApi.hookAllMethods(gnssClass, "reportLocations", singleGnssHook);
    }

    private static final Runnable sImmediatePushTask = () -> {
        try {
            if (sState.active) {
                pushToMatchingRegistrations();
            }
        } catch (Throwable t) {
            HookApi.log(t);
        }
    };

    private static void ensureTickerStarted() {
        if (sTickerRunning) return;
        synchronized (SystemServerHooks.class) {
            if (sTickerRunning) return;
            HandlerThread ht = new HandlerThread("MarsrutLocTicker");
            ht.start();
            sPushHandler = new Handler(ht.getLooper());
            sTickerRunning = true;
            sPushHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    boolean isAct = sState.active;
                    try {
                        if (isAct) {
                            pushToMatchingRegistrations();
                            pushSyntheticGnssIfSilent(sState);
                        }
                    } catch (Throwable t) {
                        HookApi.log(t);
                    } finally {
                        if (sPushHandler != null) {
                            // Follow the user's GPS update interval; each registration still
                            // drops deliveries faster than its own requested interval.
                            long nextDelay = isAct
                                    ? Math.max(MIN_TICK_MS, Math.min(1000L, sState.updateIntervalMs))
                                    : 800L;
                            sPushHandler.postDelayed(this, nextDelay);
                        }
                    }
                }
            }, 150L);
        }
    }

    private static void pushToMatchingRegistrations() {
        SimState cur = sState;
        if (HookApi.isNativeMode()) {
            // The native backend has no LocationProviderManager hooks (they crashed
            // system_server on Android 16), so it only drives the step sensor.
            NativeHookBridge.pushSensorStep(
                    cur.active, cur.stepEnabled, cur.stepTotal, cur.stepStrideHz, cur.speed);
            return;
        }
        if (cur.active) deliverSyntheticLocations(cur);
    }

    /** A provider that reported a real fix this recently is left to the delivery hooks. */
    private static final long REAL_REPORT_GRACE_MS = 1500L;
    private static final long MIN_TICK_MS = 50L;
    /** Elapsed-realtime ms of each provider manager's last real report, by provider name. */
    private static final ConcurrentHashMap<String, Long> sLastRealReportMs = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, Method> sMethodCache = new ConcurrentHashMap<>();
    private static volatile Method sDeliverToListeners;
    private static volatile int sDeliveryErrorsLogged = 0;

    /**
     * Without a real fix (indoors, GPS off) LocationProviderManager never calls
     * acceptLocationChange, so targeted apps would hear nothing. Each tick hands every quiet
     * provider's targeted registrations a spoofed fix through the manager's own
     * deliverToListeners(): the multiplexer lock, active-registration check, per-request
     * interval filter, coarse fudging, app-op note and wakelock all run as for a real fix.
     * Non-targeted registrations are skipped, and the provider's cached last location is
     * never written.
     */
    private static void deliverSyntheticLocations(final SimState cur) {
        Object lms = sLmsInstance;
        Object managers = lms != null ? HookApi.getObjectField(lms, "mProviderManagers") : null;
        if (!(managers instanceof Iterable)) return;
        long now = SystemClock.elapsedRealtime();
        for (Object lpm : (Iterable<?>) managers) {
            Object nameObj = HookApi.getObjectField(lpm, "mName");
            if (!(nameObj instanceof String)) continue;
            String name = (String) nameObj;
            Long lastReal = sLastRealReportMs.get(name);
            if (lastReal != null && now - lastReal < REAL_REPORT_GRACE_MS) continue;

            Location spoofed = GeoMath.buildSpoofedLocation(spoofProviderName(name, null), cur, null);
            final LocationResult result = LocationResult.create(spoofed);
            Function<Object, Object> accept = reg -> {
                if (!cur.isPackageTargeted(registrationPackage(reg))) return null;
                return call(reg, "acceptLocationChange", result);
            };
            sInSelfPush.set(Boolean.TRUE);
            try {
                Method deliver = sDeliverToListeners;
                if (deliver == null) {
                    deliver = findMethodByTypes(lpm.getClass(), "deliverToListeners", Function.class);
                    if (deliver == null) return;
                    sDeliverToListeners = deliver;
                }
                deliver.invoke(lpm, accept);
            } catch (Throwable t) {
                logDeliveryError(name, t);
            } finally {
                sInSelfPush.set(Boolean.FALSE);
            }
        }
    }

    /**
     * Provider name a spoofed fix carries. Passive registrations receive other providers'
     * fixes, and gps_hardware stands in for gps on some builds.
     */
    private static String spoofProviderName(String managerName, Location template) {
        if ("passive".equals(managerName)) {
            String p = template != null ? template.getProvider() : null;
            return p != null && !p.isEmpty() && !"passive".equals(p) ? p : "gps";
        }
        if ("gps_hardware".equals(managerName)) return "gps";
        return managerName != null ? managerName : "gps";
    }

    private static String registrationPackage(Object reg) {
        Object identity = call(reg, "getIdentity");
        Object pkg = identity != null ? call(identity, "getPackageName") : null;
        return pkg instanceof String ? (String) pkg : null;
    }

    /** Reflective call with the Method cached per class, for the per-tick delivery path. */
    private static Object call(Object target, String name, Object... args) {
        if (target == null) return null;
        String key = target.getClass().getName() + '#' + name + '/' + args.length;
        Method m = sMethodCache.get(key);
        if (m == null) {
            for (Class<?> c = target.getClass(); c != null && m == null; c = c.getSuperclass()) {
                for (Method dm : c.getDeclaredMethods()) {
                    if (dm.getName().equals(name) && dm.getParameterTypes().length == args.length) {
                        m = dm;
                        break;
                    }
                }
            }
            if (m == null) return null;
            m.setAccessible(true);
            sMethodCache.put(key, m);
        }
        try {
            return m.invoke(target, args);
        } catch (Throwable t) {
            logDeliveryError(name, t);
            return null;
        }
    }

    private static Method findMethodByTypes(Class<?> cls, String name, Class<?>... types) {
        for (Class<?> c = cls; c != null && c != Object.class; c = c.getSuperclass()) {
            try {
                Method m = c.getDeclaredMethod(name, types);
                m.setAccessible(true);
                return m;
            } catch (NoSuchMethodException ignored) {
            }
        }
        return null;
    }

    /** The ticker runs several times a second: log only the first few failures. */
    private static void logDeliveryError(String where, Throwable t) {
        if (sDeliveryErrorsLogged >= 5) return;
        sDeliveryErrorsLogged++;
        Throwable cause = t instanceof java.lang.reflect.InvocationTargetException && t.getCause() != null
                ? t.getCause() : t;
        HookApi.log("Marsrut[system]: synthetic delivery failed in " + where + ": " + cause);
    }

    private static void hookLocationProviderManager(ClassLoader cl) {
        Class<?> lpmClass = HookApi.findClassIfExists("com.android.server.location.provider.LocationProviderManager", cl);
        Class<?> locRegClass = HookApi.findClassIfExists("com.android.server.location.provider.LocationProviderManager$LocationRegistration", cl);
        Class<?> curRegClass = HookApi.findClassIfExists("com.android.server.location.provider.LocationProviderManager$GetCurrentLocationListenerRegistration", cl);

        // NOTE: onReportLocation()/setLastLocation() are deliberately not hooked.
        // Replacing their arguments writes the spoofed fix into the provider's
        // real cached location, which then survives after the simulation stops.
        // Spoofing is applied only when delivering to targeted registrations and
        // in getLastLocation() below.

        HookApi.MethodHook acceptHook = new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                // Synthetic deliveries already carry a spoofed fix for a targeted registration.
                if (Boolean.TRUE.equals(sInSelfPush.get())) return;
                try {
                    SimState cur = sState;
                    if (!cur.active || param.args.length < 1 || param.args[0] == null) return;
                    if (!cur.isPackageTargeted(registrationPackage(param.thisObject))) return;

                    Object outer = HookApi.getObjectField(param.thisObject, "this$0");
                    Object name = outer != null ? HookApi.getObjectField(outer, "mName") : null;
                    LocationResult orig = (LocationResult) param.args[0];
                    Location tpl = orig.size() > 0 ? orig.getLastLocation() : null;
                    String prov = spoofProviderName(name instanceof String ? (String) name : null, tpl);
                    Location spoofed = GeoMath.buildSpoofedLocation(prov, cur, tpl);
                    param.args[0] = LocationResult.create(spoofed);
                } catch (Throwable t) {
                    HookApi.log(t);
                }
            }
        };

        if (locRegClass != null) {
            HookApi.findAndHookMethod(locRegClass, "acceptLocationChange", LocationResult.class, acceptHook);
        }
        if (curRegClass != null) {
            HookApi.findAndHookMethod(curRegClass, "acceptLocationChange", LocationResult.class, acceptHook);
        }

        if (lpmClass != null) {
            // getLastLocation(LastLocationRequest, CallerIdentity, int permissionLevel)
            HookApi.hookAllMethods(lpmClass, "getLastLocation", new HookApi.MethodHook() {
                @Override
                protected void afterHookedMethod(HookApi.MethodHookParam param) {
                    try {
                        SimState cur = sState;
                        if (!cur.active || param.args.length < 3 || param.args[1] == null) return;
                        Object identity = param.args[1];
                        Object pkg = HookApi.callMethod(identity, "getPackageName");
                        if (!cur.isPackageTargeted(pkg instanceof String ? (String) pkg : null)) return;
                        Location orig = (Location) param.getResult();
                        if (orig == null) {
                            // null also means the provider is off for this user; answer only
                            // when it is on, as a real cached fix would.
                            Object userId = HookApi.callMethod(identity, "getUserId");
                            if (!(userId instanceof Integer)) return;
                            if (!Boolean.TRUE.equals(HookApi.callMethod(param.thisObject, "isEnabled", userId))) return;
                        }
                        Object name = HookApi.getObjectField(param.thisObject, "mName");
                        String prov = spoofProviderName(name instanceof String ? (String) name : null, orig);
                        Location spoofed = GeoMath.buildSpoofedLocation(prov, cur, orig);
                        // Coarse callers get the same fudged location a real fix would give them.
                        Object permitted = param.args[2] instanceof Integer
                                ? HookApi.callMethod(param.thisObject, "getPermittedLocation", spoofed, param.args[2])
                                : null;
                        param.setResult(permitted instanceof Location ? permitted : spoofed);
                    } catch (Throwable t) {
                        HookApi.log(t);
                    }
                }
            });

            // Observe only: remember when each provider last produced a real fix so the
            // ticker stays out of its way. The report itself is not changed here.
            HookApi.hookAllMethods(lpmClass, "onReportLocation", new HookApi.MethodHook() {
                @Override
                protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                    Object name = HookApi.getObjectField(param.thisObject, "mName");
                    if (name instanceof String) {
                        sLastRealReportMs.put((String) name, SystemClock.elapsedRealtime());
                    }
                }
            });
        }
    }

    private static void resolveGnssProvidersFromLms(Object lms) {
        if (lms == null) return;
        try {
            Object gms = HookApi.getObjectField(lms, "mGnssManagerService");
            if (gms == null) return;
            Object st = HookApi.getObjectField(gms, "mGnssStatusProvider");
            if (st != null) sGnssStatusProvider = st;
            Object ms = HookApi.getObjectField(gms, "mGnssMeasurementsProvider");
            if (ms != null) sGnssMeasProvider = ms;
            Object nav = HookApi.getObjectField(gms, "mGnssNavigationMessageProvider");
            if (nav != null) sGnssNavProvider = nav;
            Object nmea = HookApi.getObjectField(gms, "mGnssNmeaProvider");
            if (nmea != null) sGnssNmeaProvider = nmea;
        } catch (Throwable ignored) {}
    }

    private static String extractGnssRegPackage(Object reg) {
        if (reg == null) return null;
        try {
            Object identity = HookApi.callMethod(reg, "getIdentity");
            if (identity != null) {
                Object pkg = HookApi.callMethod(identity, "getPackageName");
                if (pkg instanceof String) return (String) pkg;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object makeNoOpListenerOperation(Class<?> listenerOpClass) {
        return Proxy.newProxyInstance(
                listenerOpClass.getClassLoader(),
                new Class<?>[]{listenerOpClass},
                (proxy, method, args) -> null);
    }

    private static boolean hasActiveGnssRegistrations(Object multiplexer) {
        if (multiplexer == null) return false;
        try {
            Object cnt = HookApi.getObjectField(multiplexer, "mActiveRegistrationsCount");
            if (cnt instanceof Number && ((Number) cnt).intValue() > 0) return true;
            Object regs = HookApi.getObjectField(multiplexer, "mRegistrations");
            if (regs != null) {
                Object sz = HookApi.callMethod(regs, "size");
                return (sz instanceof Number) && ((Number) sz).intValue() > 0;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static void pushSyntheticGnssIfSilent(SimState cur) {
        if (cur == null || !cur.active) return;
        long now = System.currentTimeMillis();
        if (now - sLastSyntheticGnssPushMs < 950L) return;
        if (now - sLastGnssHalReportMs < 950L) return;
        sLastSyntheticGnssPushMs = now;

        if (sGnssStatusProvider == null || sGnssMeasProvider == null || sGnssNmeaProvider == null) {
            resolveGnssProvidersFromLms(sLmsInstance);
        }

        sInSelfGnssPush.set(Boolean.TRUE);
        try {
            if (Build.VERSION.SDK_INT >= 30 && hasActiveGnssRegistrations(sGnssStatusProvider)) {
                GnssStatus fakeSt = GeoMath.buildSyntheticGnssStatus(cur);
                if (fakeSt != null) {
                    HookApi.callMethod(sGnssStatusProvider, "onReportSvStatus", fakeSt);
                }
            }
            if (Build.VERSION.SDK_INT >= 31 && hasActiveGnssRegistrations(sGnssMeasProvider)) {
                GnssMeasurementsEvent fakeMeas = GeoMath.buildSyntheticGnssMeasurements(cur);
                if (fakeMeas != null) {
                    HookApi.callMethod(sGnssMeasProvider, "onReportMeasurements", fakeMeas);
                }
            }
            if (hasActiveGnssRegistrations(sGnssNmeaProvider)) {
                HookApi.callMethod(sGnssNmeaProvider, "onReportNmea", now);
            }
        } catch (Throwable t) {
            HookApi.log(t);
        } finally {
            sInSelfGnssPush.set(Boolean.FALSE);
        }
    }

    private static void hookGnssProviders(ClassLoader cl) {
        final Class<?> listenerOpClass = HookApi.findClassIfExists("com.android.internal.listeners.ListenerExecutor$ListenerOperation", cl);

        // 1. NMEA Provider
        Class<?> nmeaClass = HookApi.findClassIfExists("com.android.server.location.gnss.GnssNmeaProvider", cl);
        if (nmeaClass != null) {
            HookApi.MethodHook nmeaCap = new HookApi.MethodHook() {
                @Override
                protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                    if (param.thisObject != null) sGnssNmeaProvider = param.thisObject;
                    if (!Boolean.TRUE.equals(sInSelfGnssPush.get()) && "onReportNmea".equals(param.method.getName())) {
                        sLastGnssHalReportMs = System.currentTimeMillis();
                    }
                }
            };
            HookApi.hookAllConstructors(nmeaClass, nmeaCap);
            HookApi.hookAllMethods(nmeaClass, "addListener", nmeaCap);
            HookApi.hookAllMethods(nmeaClass, "onReportNmea", nmeaCap);
        }

        Class<?> nmeaApplyClass = HookApi.findClassIfExists("com.android.server.location.gnss.GnssNmeaProvider$1", cl);
        if (nmeaApplyClass != null && listenerOpClass != null) {
            HookApi.hookAllMethods(nmeaApplyClass, "apply", new HookApi.MethodHook() {
                @Override
                protected void afterHookedMethod(HookApi.MethodHookParam param) {
                    try {
                        SimState cur = sState;
                        if (!cur.active || param.getResult() == null || param.args.length < 1 || param.args[0] == null) {
                            return;
                        }
                        String pkg = extractGnssRegPackage(param.args[0]);
                        if (!cur.isPackageTargeted(pkg)) {
                            if (Boolean.TRUE.equals(sInSelfGnssPush.get())) {
                                param.setResult(makeNoOpListenerOperation(listenerOpClass));
                            }
                            return;
                        }

                        final long ts = HookApi.getLongField(param.thisObject, "val$timestamp");
                        final String nmea = GeoMath.buildGpgga(cur.lat, cur.lon, cur.alt, System.currentTimeMillis())
                                + GeoMath.buildGprmc(cur.lat, cur.lon, cur.speed, cur.bearing, System.currentTimeMillis());

                        Object proxy = Proxy.newProxyInstance(
                                listenerOpClass.getClassLoader(),
                                new Class<?>[]{listenerOpClass},
                                (p, method, args) -> {
                                    if ("operate".equals(method.getName()) && args != null && args.length == 1
                                            && args[0] instanceof IGnssNmeaListener) {
                                        ((IGnssNmeaListener) args[0]).onNmeaReceived(ts, nmea);
                                    }
                                    return null;
                                });
                        param.setResult(proxy);
                    } catch (Throwable t) {
                        HookApi.log(t);
                    }
                }
            });
        }

        // 2. GnssStatus, GnssMeasurements & GnssNavigationMessage multiplexers via unified helper
        if (Build.VERSION.SDK_INT >= 30) {
            hookGnssMultiplexer(cl, "com.android.server.location.gnss.GnssStatusProvider",
                    "onReportSvStatus", GnssStatus.class, listenerOpClass, GNSS_KIND_STATUS);
        }
        if (Build.VERSION.SDK_INT >= 31) {
            hookGnssMultiplexer(cl, "com.android.server.location.gnss.GnssMeasurementsProvider",
                    "onReportMeasurements", GnssMeasurementsEvent.class, listenerOpClass, GNSS_KIND_MEAS);
        }
        hookGnssMultiplexer(cl, "com.android.server.location.gnss.GnssNavigationMessageProvider",
                "onReportNavigationMessage", GnssNavigationMessage.class, listenerOpClass, GNSS_KIND_NAV);
    }

    private static final int GNSS_KIND_STATUS = 1;
    private static final int GNSS_KIND_MEAS = 2;
    private static final int GNSS_KIND_NAV = 3;

    private static Object buildSyntheticGnssPayload(int kind, SimState cur) {
        if (kind == GNSS_KIND_STATUS) return GeoMath.buildSyntheticGnssStatus(cur);
        if (kind == GNSS_KIND_MEAS) return GeoMath.buildSyntheticGnssMeasurements(cur);
        return null;
    }

    private static void saveGnssProviderInstance(int kind, Object inst) {
        if (inst == null) return;
        if (kind == GNSS_KIND_STATUS) sGnssStatusProvider = inst;
        else if (kind == GNSS_KIND_MEAS) sGnssMeasProvider = inst;
        else if (kind == GNSS_KIND_NAV) sGnssNavProvider = inst;
    }

    private static void hookGnssMultiplexer(
            ClassLoader cl,
            String className,
            String reportMethod,
            Class<?> eventCls,
            final Class<?> listenerOpClass,
            final int kind) {
        Class<?> cls = HookApi.findClassIfExists(className, cl);
        if (cls == null) return;

        HookApi.MethodHook capHook = new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                saveGnssProviderInstance(kind, param.thisObject);
            }
        };
        HookApi.hookAllConstructors(cls, capHook);
        HookApi.hookAllMethods(cls, "addListener", capHook);

        HookApi.hookAllMethods(cls, reportMethod, new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                saveGnssProviderInstance(kind, param.thisObject);
                if (Boolean.TRUE.equals(sInSelfGnssPush.get())) return;
                if (kind != GNSS_KIND_NAV) sLastGnssHalReportMs = System.currentTimeMillis();
                SimState cur = sState;
                if (!cur.active || !cur.globalMode || param.args == null || param.args.length < 1) return;
                if (kind == GNSS_KIND_NAV) {
                    param.setResult(null);
                    return;
                }
                Object fake = buildSyntheticGnssPayload(kind, cur);
                if (fake != null) param.args[0] = fake;
            }
        });

        if (listenerOpClass == null) return;
        HookApi.MethodHook lambdaHook = new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                try {
                    SimState cur = sState;
                    if (!cur.active || param.args == null || param.args.length < 2 || param.args[1] == null) return;
                    String pkg = extractGnssRegPackage(param.args[1]);
                    boolean targeted = cur.isPackageTargeted(pkg);
                    if (kind == GNSS_KIND_NAV) {
                        if (targeted) param.setResult(makeNoOpListenerOperation(listenerOpClass));
                        return;
                    }
                    if (!targeted) {
                        if (Boolean.TRUE.equals(sInSelfGnssPush.get())) {
                            param.setResult(makeNoOpListenerOperation(listenerOpClass));
                        }
                        return;
                    }
                    Object fake = buildSyntheticGnssPayload(kind, cur);
                    if (fake != null) param.args[0] = fake;
                } catch (Throwable t) {
                    HookApi.log(t);
                }
            }
        };
        for (Method m : cls.getDeclaredMethods()) {
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length == 2 && pts[0] == eventCls && listenerOpClass.isAssignableFrom(m.getReturnType())) {
                HookApi.hookMethod(m, lambdaHook);
            }
        }
    }

    private static void hookWifiService(ClassLoader cl) {
        Class<?> wifiClass = HookApi.findClassIfExists("com.android.server.wifi.WifiServiceImpl", cl);
        if (wifiClass == null) {
            IBinder wifiBinder = SystemBridge.getSystemServiceBinder("wifi");
            if (wifiBinder != null) {
                wifiClass = HookApi.findClassIfExists(
                        "com.android.server.wifi.WifiServiceImpl", wifiBinder.getClass().getClassLoader());
            }
        }
        if (wifiClass == null) return;

        HookApi.hookAllMethods(wifiClass, "getConnectionInfo", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                try {
                    SimState cur = sState;
                    if (!cur.active || !cur.wifiEnabled) return;
                    if (!isWifiRequestTargeted(cur, param.args)) return;
                    WifiInfo fake = buildFakeWifiInfo(cur);
                    if (fake != null) param.setResult(fake);
                } catch (Throwable t) {
                    HookApi.log(t);
                }
            }
        });

        HookApi.hookAllMethods(wifiClass, "getScanResults", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                try {
                    SimState cur = sState;
                    if (!cur.active || !cur.wifiEnabled) return;
                    if (!isWifiRequestTargeted(cur, param.args)) return;
                    List<ScanResult> list = buildFakeScanResults(cur);
                    Object slice = wrapScanResultSlice(param.method, list);
                    if (slice != null) param.setResult(slice);
                } catch (Throwable t) {
                    HookApi.log(t);
                }
            }
        });
    }

    private static boolean isWifiRequestTargeted(SimState cur, Object[] args) {
        if (args != null) {
            for (Object arg : args) {
                if (arg instanceof String) {
                    String s = (String) arg;
                    if (!s.isEmpty() && s.contains(".")) {
                        return cur.isPackageTargeted(s);
                    }
                } else if (arg != null && arg.getClass().getName().endsWith("AttributionSource")) {
                    try {
                        Object p = HookApi.callMethod(arg, "getPackageName");
                        if (p instanceof String && !((String) p).isEmpty()) {
                            return cur.isPackageTargeted((String) p);
                        }
                    } catch (Throwable ignored) {}
                }
            }
        }
        return cur.globalMode;
    }

    private static Object wrapScanResultSlice(Object memberObj, List<ScanResult> list) {
        if (memberObj instanceof Method) {
            Class<?> retType = ((Method) memberObj).getReturnType();
            if (retType != null && retType != Object.class && retType != List.class) {
                try {
                    Constructor<?> ctor = retType.getConstructor(List.class);
                    return ctor.newInstance(list);
                } catch (Throwable ignored) {}
            }
        }
        return new ParceledListSlice<>(list);
    }

    private static void hookTelephonyRegistry(ClassLoader cl) {
        Class<?> regCls = HookApi.findClassIfExists("com.android.server.TelephonyRegistry", cl);
        if (regCls == null) return;

        HookApi.MethodHook cellInfoHook = new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState cur = sState;
                if (!cur.active || !cur.cellEnabled || !cur.globalMode || param.args == null) return;
                for (int i = 0; i < param.args.length; i++) {
                    if (param.args[i] instanceof List) {
                        List<CellInfo> fake = PhoneHooks.buildFakeCellList(cur);
                        if (fake != null) param.args[i] = fake;
                        break;
                    }
                }
            }
        };
        HookApi.hookAllMethods(regCls, "notifyCellInfo", cellInfoHook);
        HookApi.hookAllMethods(regCls, "notifyCellInfoForSubscriber", cellInfoHook);

        HookApi.hookAllMethods(regCls, "notifyCellLocationForSubscriber", new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState cur = sState;
                if (!cur.active || !cur.cellEnabled || !cur.globalMode || param.args == null) return;
                for (int i = 0; i < param.args.length; i++) {
                    if (param.args[i] instanceof CellIdentity) {
                        CellIdentity cid = PhoneHooks.buildFakeCellIdentity(cur);
                        if (cid != null) param.args[i] = cid;
                        break;
                    }
                }
            }
        });

        HookApi.hookAllMethods(regCls, "notifyServiceStateForPhoneId", new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState cur = sState;
                if (!cur.active || !cur.cellEnabled || !cur.globalMode || param.args == null) return;
                for (int i = 0; i < param.args.length; i++) {
                    if (param.args[i] instanceof ServiceState) {
                        param.args[i] = PhoneHooks.buildFakeServiceState(cur, (ServiceState) param.args[i]);
                        break;
                    }
                }
            }
        });
    }

    public static WifiInfo buildFakeWifiInfo(SimState cur) {
        if (Build.VERSION.SDK_INT < 31) return null;
        WifiInfo info = new WifiInfo.Builder()
                .setSsid(cur.wifiSsid.getBytes(StandardCharsets.UTF_8))
                .setBssid(cur.wifiBssid)
                .setRssi(cur.wifiRssi)
                .setNetworkId(1)
                .setCurrentSecurityType(2)
                .build();
        try {
            HookApi.callMethod(info, "setFrequency", cur.wifiFreq);
            HookApi.callMethod(info, "setLinkSpeed", 433);
        } catch (Throwable ignored) {}
        return info;
    }

    public static List<ScanResult> buildFakeScanResults(SimState cur) {
        List<ScanResult> list = new ArrayList<>();
        long us = SystemClock.elapsedRealtime() * 1000L;
        list.add(makeScanResult(cur.wifiSsid, cur.wifiBssid, cur.wifiRssi, cur.wifiFreq, us));
        list.add(makeScanResult(cur.wifiSsid + "_5G", bumpMac(cur.wifiBssid, 1), cur.wifiRssi - 9, 5220, us));
        list.add(makeScanResult("Office_AP_" + (Math.abs(cur.wifiSsid.hashCode()) % 90 + 10),
                bumpMac(cur.wifiBssid, 2), cur.wifiRssi - 16, 2437, us));
        return list;
    }

    private static ScanResult makeScanResult(String ssid, String bssid, int level, int freq, long ts) {
        ScanResult sr = new ScanResult();
        sr.SSID = ssid;
        sr.BSSID = bssid;
        sr.level = level;
        sr.frequency = freq;
        sr.capabilities = "[WPA2-PSK-CCMP][ESS]";
        sr.timestamp = ts;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                HookApi.setObjectField(sr, "wifiSsid", WifiSsid.fromBytes(ssid.getBytes(StandardCharsets.UTF_8)));
            } catch (Throwable ignored) {}
        }
        return sr;
    }

    private static String bumpMac(String mac, int delta) {
        if (mac == null || mac.length() < 17) return "02:1a:2b:3c:4d:5" + delta;
        try {
            int last = Integer.parseInt(mac.substring(15, 17), 16);
            return mac.substring(0, 15) + String.format("%02x", (last + delta) & 0xFF);
        } catch (Throwable t) {
            return "02:1a:2b:3c:4d:5" + delta;
        }
    }

    private static boolean isMarsrutUid(int uid) {
        if (uid <= 0) return false;
        if (sMarsrutUid == uid) return true;
        Context ctx = sContext;
        if (ctx == null) return false;
        try {
            PackageManager pm = ctx.getPackageManager();
            int u = pm.getPackageUid(HookApi.SELF_PKG, 0);
            sMarsrutUid = u;
            return u == uid;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isPrivilegedQuerier(int uid) {
        if (uid == 1000) return true;
        if (sGmsUid == uid) return true;
        Context ctx = sContext;
        if (ctx == null) return false;
        try {
            int u = ctx.getPackageManager().getPackageUid(HookApi.GMS_PKG, 0);
            sGmsUid = u;
            return u == uid;
        } catch (Throwable t) {
            return false;
        }
    }

    private static boolean isCallerUidTargeted(int uid, SimState cur) {
        if (cur.globalMode) return uid != sMarsrutUid;
        Context ctx = sContext;
        if (ctx == null) return false;
        try {
            String[] pkgs = ctx.getPackageManager().getPackagesForUid(uid);
            if (pkgs == null) return false;
            for (String p : pkgs) {
                if (cur.isPackageTargeted(p)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }
}
