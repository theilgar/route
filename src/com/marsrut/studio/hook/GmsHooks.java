package com.marsrut.studio.hook;

import android.location.Location;
import android.os.Handler;
import android.os.HandlerThread;
import com.marsrut.studio.engine.GeoMath;
import com.marsrut.studio.ipc.PrefsStore;
import com.marsrut.studio.model.SimState;
import java.lang.ref.WeakReference;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hooks Google Play Services FusedLocationManager inside com.google.android.gms
 * to enforce fast (40ms TTL + active 200ms push) per-app and global spoofing on FusedLocationProviderClient requests.
 */
public final class GmsHooks {
    private static final ConcurrentHashMap<String, CachedEntry> sCache = new ConcurrentHashMap<>();
    private static final long CACHE_TTL_MS = 20L;
    private static final Map<Object, RegRecord> sTrackedRegs = Collections.synchronizedMap(new WeakHashMap<>());
    private static final ThreadLocal<Boolean> sInSelfPush = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static volatile Handler sGmsPushHandler;
    private static volatile boolean sTickerRunning = false;
    private static volatile boolean sFusedHooked = false;
    private static volatile long sLastPushedSeq = -1L;

    private GmsHooks() {}

    private static final class CachedEntry {
        final SimState state;
        final long timeMs;
        CachedEntry(SimState state, long timeMs) {
            this.state = state;
            this.timeMs = timeMs;
        }
    }

    private static final class RegRecord {
        final Method method;
        final Method execMethod;
        final Class<?> wrapperCls;
        volatile boolean lastFlag;

        RegRecord(Method method, Method execMethod, Class<?> wrapperCls, boolean lastFlag) {
            this.method = method;
            this.execMethod = execMethod;
            this.wrapperCls = wrapperCls;
            this.lastFlag = lastFlag;
        }
    }

    public static void init(ClassLoader cl) {
        // Global Location.isMock / LocationAvailability hooks are disabled: they alter
        // framework classes used by every GMS call path and contributed to Binder
        // parcel crashes. Generated fixes already have mock flags cleared in GeoMath.
        if (!tryHookFused(cl)) {
            scanLoadedAppClassLoaders();
        }
        ensureGmsPushTicker();
        HookApi.log("Marsrut[gms]: initialized hooks (fused=" + sFusedHooked + ")");
    }

    /**
     * Some clients (e.g. courier apps) refuse to show a fix while GMS reports
     * location as unavailable. Keep the availability/settings state consistent
     * with the active simulation instead of leaving real hardware state visible.
     */
    private static void hookLocationAvailability(ClassLoader cl) {
        String[] classes = {
                "com.google.android.gms.location.LocationAvailability",
                "com.google.android.gms.location.LocationSettingsStates"
        };
        String[] methods = {
                "isLocationAvailable",
                "isLocationPresent",
                "isLocationUsable",
                "isGpsPresent",
                "isGpsUsable",
                "isNetworkLocationPresent",
                "isNetworkLocationUsable",
                "isBlePresent",
                "isBleUsable"
        };
        for (String clsName : classes) {
            try {
                Class<?> cls = Class.forName(clsName, false, cl);
                for (String mName : methods) {
                    try {
                        HookApi.hookAllMethods(cls, mName, new HookApi.MethodHook() {
                            @Override
                            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                                SimState s = queryCached("");
                                if (s != null && s.active) param.setResult(true);
                            }
                        });
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {}
        }
    }

    private static void scanLoadedAppClassLoaders() {
        try {
            Class<?> atCls = Class.forName("android.app.ActivityThread");
            Object at = atCls.getDeclaredMethod("currentActivityThread").invoke(null);
            if (at == null) return;
            for (String fieldName : new String[]{"mPackages", "mResourcePackages"}) {
                Object mapObj = HookApi.getObjectField(at, fieldName);
                if (!(mapObj instanceof Map)) continue;
                for (Object val : ((Map<?, ?>) mapObj).values()) {
                    Object loadedApk = (val instanceof WeakReference) ? ((WeakReference<?>) val).get() : null;
                    if (loadedApk == null) continue;
                    Object clObj = HookApi.getObjectField(loadedApk, "mClassLoader");
                    if (clObj instanceof ClassLoader && tryHookFused((ClassLoader) clObj)) {
                        return;
                    }
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void ensureGmsPushTicker() {
        if (sTickerRunning) return;
        synchronized (GmsHooks.class) {
            if (sTickerRunning) return;
            HandlerThread ht = new HandlerThread("MarsrutGmsPush");
            ht.start();
            sGmsPushHandler = new Handler(ht.getLooper());
            sTickerRunning = true;
            sGmsPushHandler.postDelayed(new Runnable() {
                @Override
                public void run() {
                    long nextDelay = 1000L;
                    try {
                        if (!sFusedHooked) {
                            scanLoadedAppClassLoaders();
                        }
                        if (!sTrackedRegs.isEmpty()) {
                            SimState s = queryFresh("");
                            if (s != null && s.active) {
                                long interval = Math.max(20L, Math.min(1000L, s.updateIntervalMs));
                                nextDelay = Math.min((s.speed > 0.25f) ? 100L : 180L, interval);
                                if (s.seq != sLastPushedSeq || s.speed > 0.1f) {
                                    sLastPushedSeq = s.seq;
                                    pushToTrackedGmsRegs(s);
                                }
                            } else {
                                nextDelay = 500L;
                            }
                        }
                    } catch (Throwable t) {
                        HookApi.log(t);
                    } finally {
                        if (sGmsPushHandler != null) {
                            sGmsPushHandler.postDelayed(this, nextDelay);
                        }
                    }
                }
            }, 300L);
        }
    }

    private static void pushToTrackedGmsRegs(SimState s) {
        List<Map.Entry<Object, RegRecord>> snapshot;
        synchronized (sTrackedRegs) {
            if (sTrackedRegs.isEmpty()) return;
            snapshot = new ArrayList<>(sTrackedRegs.entrySet());
        }
        sInSelfPush.set(Boolean.TRUE);
        try {
            for (Map.Entry<Object, RegRecord> e : snapshot) {
                Object reg = e.getKey();
                RegRecord rec = e.getValue();
                if (reg == null || rec == null) continue;
                try {
                    String clientPkg = extractClientPackage(reg);
                    // ClientIdentity may not be resolvable on newer GMS builds.
                    // In global mode such registrations must still be spoofed;
                    // isPackageTargeted(null) is false and would silently drop them.
                    if (clientPkg != null && !s.isPackageTargeted(clientPkg)) continue;
                    if (clientPkg == null && !s.globalMode) continue;
                    Object wrapper = buildFreshWrapper(rec.wrapperCls, s);
                    if (wrapper != null) {
                        rec.method.setAccessible(true);
                        Object op = rec.method.invoke(reg, wrapper, rec.lastFlag);
                        if (op != null && rec.execMethod != null) {
                            rec.execMethod.setAccessible(true);
                            rec.execMethod.invoke(reg, op);
                        }
                    }
                } catch (Throwable ignored) {}
            }
        } finally {
            sInSelfPush.set(Boolean.FALSE);
        }
    }

    private static void hookLocationMockFlag() {
        HookApi.hookAllMethods(Location.class, "isMock", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached("");
                if (s != null && s.active) {
                    param.setResult(false);
                }
            }
        });
        HookApi.hookAllMethods(Location.class, "isFromMockProvider", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached("");
                if (s != null && s.active) {
                    param.setResult(false);
                }
            }
        });
    }

    private static synchronized boolean tryHookFused(ClassLoader cl) {
        if (sFusedHooked || cl == null) return sFusedHooked;
        Class<?> regBase = HookApi.findClassIfExists(
                "com.google.android.gms.location.fused.manager.FusedLocationManager$Registration", cl);
        Class<?> locReg = HookApi.findClassIfExists(
                "com.google.android.gms.location.fused.manager.FusedLocationManager$LocationRegistration", cl);
        Class<?> curReg = HookApi.findClassIfExists(
                "com.google.android.gms.location.fused.manager.FusedLocationManager$CurrentLocationRegistration", cl);

        if (locReg == null && regBase == null) return false;

        Class<?>[] targetClasses = new Class<?>[]{locReg, curReg};
        for (final Class<?> cls : targetClasses) {
            if (cls == null) continue;
            for (final Method m : cls.getDeclaredMethods()) {
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 2 && pts[1] == boolean.class && !pts[0].isPrimitive()
                        && isLocationWrapperClass(pts[0])) {
                    final Class<?> wrapperCls = pts[0];
                    final Method execOpMethod = findExecuteOpMethod(cls, m.getReturnType());
                    // No constructor hook: invoking a relocated GMS constructor through the
                    // ART bridge left its outer-class field null and crash-looped GMS
                    // ("read from field on a null object" in LocationRegistration.<init>).
                    // The delivery-method hook below registers the same objects safely.
                    HookApi.hookMethod(m, new HookApi.MethodHook() {
                        @Override
                        protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                            if (Boolean.TRUE.equals(sInSelfPush.get())) return;
                            try {
                                String clientPkg = extractClientPackage(param.thisObject);
                                if (param.thisObject != null) {
                                    boolean flag = (param.args.length >= 2 && param.args[1] instanceof Boolean)
                                            ? (Boolean) param.args[1]
                                            : true;
                                    sTrackedRegs.put(param.thisObject,
                                            new RegRecord(m, execOpMethod, wrapperCls, flag));
                                }
                                SimState s = queryCached(clientPkg);
                                if (s == null) return;
                                if (clientPkg != null && !s.isPackageTargeted(clientPkg)) return;
                                if (clientPkg == null && !s.globalMode) return;
                                Object wrapper = param.args[0];
                                if (wrapper == null) return;
                                Object replaced = replaceLocationsInWrapper(wrapperCls, wrapper, s);
                                if (replaced != null) {
                                    param.args[0] = replaced;
                                }
                            } catch (Throwable t) {
                                HookApi.log(t);
                            }
                        }
                    });
                }
            }
        }

        Class<?> mgrClass = findOuterManagerClass(locReg, regBase);
        if (mgrClass != null) {
            for (Method m : mgrClass.getDeclaredMethods()) {
                if (m.getReturnType() == Location.class) {
                    HookApi.hookMethod(m, new HookApi.MethodHook() {
                        @Override
                        protected void afterHookedMethod(HookApi.MethodHookParam param) {
                            try {
                                String clientPkg = extractPackageFromArgs(param.args);
                                SimState s = queryCached(clientPkg);
                                if (s == null) return;
                                if (clientPkg != null && !s.isPackageTargeted(clientPkg)) return;
                                if (clientPkg == null && !s.globalMode) return;
                                Location orig = (Location) param.getResult();
                                param.setResult(GeoMath.buildSpoofedLocation("fused", s, orig));
                            } catch (Throwable t) {
                                HookApi.log(t);
                            }
                        }
                    });
                }
            }
        }
        sFusedHooked = true;
        return true;
    }

    /** Only hook (wrapper, boolean) delivery methods whose wrapper actually carries Location(s). */
    private static boolean isLocationWrapperClass(Class<?> cls) {
        if (cls == null || cls.isPrimitive() || cls.getName().startsWith("java.")) return false;
        try {
            for (Field f : cls.getDeclaredFields()) {
                Class<?> ft = f.getType();
                if (ft == Location.class || List.class.isAssignableFrom(ft)
                        || (ft.isArray() && ft.getComponentType() == Location.class)) {
                    return true;
                }
            }
            for (Method m : cls.getDeclaredMethods()) {
                if (!java.lang.reflect.Modifier.isStatic(m.getModifiers())) continue;
                for (Class<?> pt : m.getParameterTypes()) {
                    if (pt == Location.class || (pt.isArray() && pt.getComponentType() == Location.class)) {
                        return true;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static Method findExecuteOpMethod(Class<?> regCls, Class<?> opType) {
        if (regCls == null || opType == null || opType == void.class) return null;
        Class<?> cur = regCls;
        while (cur != null && cur != Object.class) {
            for (Method m : cur.getDeclaredMethods()) {
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 1 && pts[0].equals(opType) && m.getReturnType() == void.class) {
                    m.setAccessible(true);
                    return m;
                }
            }
            cur = cur.getSuperclass();
        }
        return null;
    }

    private static Class<?> findOuterManagerClass(Class<?> locReg, Class<?> regBase) {
        Class<?>[] candidates = new Class<?>[]{locReg, regBase};
        for (Class<?> c : candidates) {
            if (c == null) continue;
            for (Field f : c.getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers())) continue;
                Class<?> ft = f.getType();
                if (!ft.isPrimitive() && !ft.getName().startsWith("android.") && !ft.getName().startsWith("java.")) {
                    for (Method m : ft.getDeclaredMethods()) {
                        if (m.getReturnType() == Location.class) {
                            return ft;
                        }
                    }
                }
            }
        }
        return null;
    }

    private static Object buildFreshWrapper(Class<?> wrapperCls, SimState s) {
        Location spoofed = GeoMath.buildSpoofedLocation("fused", s, null);
        for (Method m : wrapperCls.getDeclaredMethods()) {
            if (!Modifier.isStatic(m.getModifiers()) || m.getReturnType() != wrapperCls) continue;
            Class<?>[] pts = m.getParameterTypes();
            if (pts.length == 1 && pts[0] == Location.class) {
                try {
                    m.setAccessible(true);
                    return m.invoke(null, spoofed);
                } catch (Throwable ignored) {}
            } else if (pts.length == 1 && List.class.isAssignableFrom(pts[0])) {
                try {
                    m.setAccessible(true);
                    List<Location> lst = toCompatibleList(pts[0], wrapperCls.getClassLoader(), Collections.singletonList(spoofed));
                    if (lst != null) return m.invoke(null, lst);
                } catch (Throwable ignored) {}
            }
        }
        for (Constructor<?> ctor : wrapperCls.getDeclaredConstructors()) {
            Class<?>[] pts = ctor.getParameterTypes();
            if (pts.length == 1 && pts[0] == Location.class) {
                try {
                    ctor.setAccessible(true);
                    return ctor.newInstance(spoofed);
                } catch (Throwable ignored) {}
            } else if (pts.length == 1 && List.class.isAssignableFrom(pts[0])) {
                try {
                    ctor.setAccessible(true);
                    List<Location> lst = toCompatibleList(pts[0], wrapperCls.getClassLoader(), Collections.singletonList(spoofed));
                    if (lst != null) return ctor.newInstance(lst);
                } catch (Throwable ignored) {}
            }
        }
        return null;
    }

    private static List<Location> toCompatibleList(Class<?> targetType, ClassLoader cl, List<Location> src) {
        if (targetType.isAssignableFrom(ArrayList.class)) {
            return new ArrayList<>(src);
        }
        try {
            Class<?> imm = Class.forName("com.google.common.collect.ImmutableList", false, cl);
            if (targetType.isAssignableFrom(imm)) {
                Method copyOf = imm.getMethod("copyOf", java.util.Collection.class);
                @SuppressWarnings("unchecked")
                List<Location> res = (List<Location>) copyOf.invoke(null, src);
                return res;
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Object replaceLocationsInWrapper(Class<?> wrapperCls, Object wrapper, SimState s) {
        Object fresh = buildFreshWrapper(wrapperCls, s);
        if (fresh != null) return fresh;

        try {
            for (Field f : wrapperCls.getDeclaredFields()) {
                f.setAccessible(true);
                Object val = f.get(wrapper);
                if (val instanceof List) {
                    List<?> list = (List<?>) val;
                    if (!list.isEmpty() && list.get(0) instanceof Location) {
                        List<Location> out = new ArrayList<>(list.size());
                        for (int i = 0; i < list.size(); i++) {
                            out.add(GeoMath.buildSpoofedLocation("fused", s, (Location) list.get(i)));
                        }
                        List<Location> compat = toCompatibleList(f.getType(), wrapperCls.getClassLoader(), out);
                        if (compat != null) {
                            f.set(wrapper, compat);
                            return wrapper;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractClientPackage(Object regObj) {
        if (regObj == null) return null;
        try {
            Class<?> c = regObj.getClass();
            while (c != null && c != Object.class) {
                for (Field f : c.getDeclaredFields()) {
                    if (f.getType().getName().endsWith("ClientIdentity")) {
                        f.setAccessible(true);
                        Object ci = f.get(regObj);
                        return extractPackageFromClientIdentity(ci);
                    }
                }
                c = c.getSuperclass();
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static String extractPackageFromArgs(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a != null && a.getClass().getName().endsWith("ClientIdentity")) {
                return extractPackageFromClientIdentity(a);
            }
        }
        return null;
    }

    private static String extractPackageFromClientIdentity(Object ci) {
        if (ci == null) return null;
        try {
            for (Field f : ci.getClass().getDeclaredFields()) {
                if (f.getType() == String.class) {
                    f.setAccessible(true);
                    String val = (String) f.get(ci);
                    if (val != null && val.contains(".")) {
                        return val;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static SimState queryFresh(String pkg) {
        String key = pkg != null ? pkg : "";
        // No system_server Binder hook: read the app's world-readable state file.
        String raw = HookApi.readInitialStateJson(HookApi.SELF_PKG, PrefsStore.PREF_NAME);
        SimState fresh = PrefsStore.fromJsonString(raw);
        if (raw != null && raw.contains("\"active\":true")) {
            sCache.put(key, new CachedEntry(fresh, System.currentTimeMillis()));
        } else {
            sCache.remove(key);
            fresh = null;
        }
        return fresh;
    }

    private static SimState queryCached(String pkg) {
        String key = pkg != null ? pkg : "";
        long now = System.currentTimeMillis();
        CachedEntry ce = sCache.get(key);
        if (ce != null && (now - ce.timeMs) < CACHE_TTL_MS) {
            return ce.state;
        }
        return queryFresh(key);
    }
}
