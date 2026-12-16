package com.marsrut.studio.hook;

import android.location.Location;
import com.marsrut.studio.engine.GeoMath;
import com.marsrut.studio.ipc.SystemBridge;
import com.marsrut.studio.model.SimState;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Hooks Google Play Services FusedLocationManager inside com.google.android.gms
 * to enforce per-app and global spoofing on FusedLocationProviderClient requests.
 */
public final class GmsHooks {
    private static final ConcurrentHashMap<String, CachedEntry> sCache = new ConcurrentHashMap<>();
    private static final long CACHE_TTL_MS = 150L;

    private GmsHooks() {}

    private static final class CachedEntry {
        final SimState state;
        final long timeMs;
        CachedEntry(SimState state, long timeMs) {
            this.state = state;
            this.timeMs = timeMs;
        }
    }

    public static void init(ClassLoader cl) {
        hookFusedLocationManager(cl);
        hookLocationMockFlag();
        HookApi.log("Marsrut[gms]: initialized hooks");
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

    private static void hookFusedLocationManager(ClassLoader cl) {
        Class<?> regBase = HookApi.findClassIfExists(
                "com.google.android.gms.location.fused.manager.FusedLocationManager$Registration", cl);
        Class<?> locReg = HookApi.findClassIfExists(
                "com.google.android.gms.location.fused.manager.FusedLocationManager$LocationRegistration", cl);
        Class<?> curReg = HookApi.findClassIfExists(
                "com.google.android.gms.location.fused.manager.FusedLocationManager$CurrentLocationRegistration", cl);

        if (locReg == null && regBase == null) return;

        Class<?>[] targetClasses = new Class<?>[]{locReg, curReg};
        for (Class<?> cls : targetClasses) {
            if (cls == null) continue;
            for (Method m : cls.getDeclaredMethods()) {
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length == 2 && pts[1] == boolean.class && !pts[0].isPrimitive()) {
                    final Class<?> wrapperCls = pts[0];
                    HookApi.hookMethod(m, new HookApi.MethodHook() {
                        @Override
                        protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                            try {
                                String clientPkg = extractClientPackage(param.thisObject);
                                SimState s = queryCached(clientPkg);
                                if (s == null || !s.isPackageTargeted(clientPkg)) return;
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

    private static Object replaceLocationsInWrapper(Class<?> wrapperCls, Object wrapper, SimState s) {
        Location spoofed = GeoMath.buildSpoofedLocation("fused", s, null);
        for (Method m : wrapperCls.getDeclaredMethods()) {
            if (Modifier.isStatic(m.getModifiers())
                    && m.getReturnType() == wrapperCls
                    && m.getParameterCount() == 1
                    && m.getParameterTypes()[0] == Location.class) {
                try {
                    return m.invoke(null, spoofed);
                } catch (Throwable ignored) {}
            }
        }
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
                        if (f.getType().isAssignableFrom(ArrayList.class)) {
                            f.set(wrapper, out);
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

    private static SimState queryCached(String pkg) {
        String key = pkg != null ? pkg : "";
        long now = System.currentTimeMillis();
        CachedEntry ce = sCache.get(key);
        if (ce != null && (now - ce.timeMs) < CACHE_TTL_MS) {
            return ce.state;
        }
        SimState fresh = SystemBridge.queryStateForPackage(key);
        if (fresh != null) {
            sCache.put(key, new CachedEntry(fresh, now));
        } else {
            sCache.remove(key);
        }
        return fresh;
    }
}
