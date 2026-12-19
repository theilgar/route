package com.marsrut.studio.hook;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Unified runtime hooking facade for Native Root ptrace injection
 * (NativeHookBridge + libmarsrut_art.so).
 */
public final class HookApi {
    public static final String SELF_PKG = "com.marsrut.studio";
    public static final String GMS_PKG = "com.google.android.gms";

    public interface Backend {
        void hookMethod(Member member, MethodHook callback);
        void log(String message);
        void log(Throwable throwable);
        String readInitialStateJson(String selfPkg, String prefName);
    }

    public static final class MethodHookParam {
        public Member method;
        public Object thisObject;
        public Object[] args;
        private Object result;
        private Throwable throwable;
        public boolean returnEarly = false;

        public Object getResult() {
            return result;
        }

        public void setResult(Object r) {
            this.result = r;
            this.throwable = null;
            this.returnEarly = true;
        }

        public Throwable getThrowable() {
            return throwable;
        }

        public void setThrowable(Throwable t) {
            this.throwable = t;
            this.result = null;
            this.returnEarly = true;
        }

        /** Internal setter used when recording the original invocation result. */
        void setOriginalResult(Object r) {
            this.result = r;
            this.throwable = null;
        }

        void setOriginalThrowable(Throwable t) {
            this.throwable = t;
            this.result = null;
        }
    }

    public static class MethodHook {
        protected void beforeHookedMethod(MethodHookParam param) throws Throwable {}
        protected void afterHookedMethod(MethodHookParam param) throws Throwable {}
    }

    private static volatile Backend sBackend;

    private HookApi() {}

    public static void setBackend(Backend backend) {
        sBackend = backend;
    }

    public static boolean isNativeMode() {
        return sBackend instanceof NativeHookBridge;
    }

    public static void log(String msg) {
        Backend b = sBackend;
        if (b != null) b.log(msg);
    }

    public static void log(Throwable t) {
        Backend b = sBackend;
        if (b != null) b.log(t);
    }

    public static String readInitialStateJson(String selfPkg, String prefName) {
        Backend b = sBackend;
        return b != null ? b.readInitialStateJson(selfPkg, prefName) : null;
    }

    public static Class<?> findClassIfExists(String className, ClassLoader cl) {
        if (className == null) return null;
        try {
            return Class.forName(className, false, cl != null ? cl : HookApi.class.getClassLoader());
        } catch (Throwable ignored) {
            return null;
        }
    }

    /** FL/LHooker-style hook: patch entries only, invoke original through a real Java copy method. */
    public static boolean hookMethodWithCopy(Member target, Method copyMethod, MethodHook callback, int[] outSlot) {
        Backend b = sBackend;
        if (b instanceof NativeHookBridge && target != null && copyMethod != null) {
            return ((NativeHookBridge) b).hookMethodWithCopy(target, copyMethod, callback, outSlot);
        }
        return false;
    }

    public static void hookMethod(Member member, MethodHook callback) {
        Backend b = sBackend;
        if (b != null && member != null && callback != null) {
            b.hookMethod(member, callback);
        }
    }

    public static void findAndHookMethod(Class<?> clazz, String methodName, Object... parameterTypesAndCallback) {
        if (clazz == null || parameterTypesAndCallback == null || parameterTypesAndCallback.length == 0) return;
        Object last = parameterTypesAndCallback[parameterTypesAndCallback.length - 1];
        if (!(last instanceof MethodHook)) return;
        MethodHook cb = (MethodHook) last;

        int nParams = parameterTypesAndCallback.length - 1;
        Class<?>[] pTypes = new Class<?>[nParams];
        for (int i = 0; i < nParams; i++) {
            Object p = parameterTypesAndCallback[i];
            if (p instanceof Class<?>) {
                pTypes[i] = (Class<?>) p;
            } else if (p instanceof String) {
                pTypes[i] = findClassIfExists((String) p, clazz.getClassLoader());
                if (pTypes[i] == null) return;
            } else {
                return;
            }
        }

        Class<?> cur = clazz;
        while (cur != null && cur != Object.class) {
            try {
                Method m = cur.getDeclaredMethod(methodName, pTypes);
                hookMethod(m, cb);
                return;
            } catch (NoSuchMethodException ignored) {
                cur = cur.getSuperclass();
            } catch (Throwable t) {
                log(t);
                return;
            }
        }
    }

    public static void hookAllMethods(Class<?> clazz, String methodName, MethodHook callback) {
        if (clazz == null || methodName == null || callback == null) return;
        try {
            for (Method m : clazz.getDeclaredMethods()) {
                if (methodName.equals(m.getName())) {
                    hookMethod(m, callback);
                }
            }
        } catch (Throwable t) {
            log(t);
        }
    }

    public static void hookAllConstructors(Class<?> clazz, MethodHook callback) {
        if (clazz == null || callback == null) return;
        try {
            for (Constructor<?> c : clazz.getDeclaredConstructors()) {
                hookMethod(c, callback);
            }
        } catch (Throwable t) {
            log(t);
        }
    }

    public static Object getObjectField(Object obj, String fieldName) {
        if (obj == null || fieldName == null) return null;
        Field f = findField(obj.getClass(), fieldName);
        if (f == null) return null;
        try {
            return f.get(obj);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static long getLongField(Object obj, String fieldName) {
        Object v = getObjectField(obj, fieldName);
        return (v instanceof Number) ? ((Number) v).longValue() : 0L;
    }

    public static void setObjectField(Object obj, String fieldName, Object value) {
        if (obj == null || fieldName == null) return;
        Field f = findField(obj.getClass(), fieldName);
        if (f != null) {
            try {
                f.set(obj, value);
            } catch (Throwable ignored) {}
        }
    }

    public static Object callMethod(Object obj, String methodName, Object... args) {
        if (obj == null || methodName == null) return null;
        Method m = findBestMethod(obj.getClass(), methodName, args);
        if (m == null) return null;
        try {
            m.setAccessible(true);
            return m.invoke(obj, args);
        } catch (Throwable t) {
            log(t);
            return null;
        }
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                Field f = c.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static Method findBestMethod(Class<?> cls, String name, Object[] args) {
        int argLen = args != null ? args.length : 0;
        Class<?> c = cls;
        List<Method> fallback = new ArrayList<>();
        while (c != null) {
            for (Method m : c.getDeclaredMethods()) {
                if (!name.equals(m.getName())) continue;
                Class<?>[] pts = m.getParameterTypes();
                if (pts.length != argLen) continue;
                if (argsMatch(pts, args)) return m;
                fallback.add(m);
            }
            c = c.getSuperclass();
        }
        return fallback.isEmpty() ? null : fallback.get(0);
    }

    private static boolean argsMatch(Class<?>[] pts, Object[] args) {
        for (int i = 0; i < pts.length; i++) {
            Object a = args[i];
            Class<?> pt = pts[i];
            if (a == null) {
                if (pt.isPrimitive()) return false;
                continue;
            }
            if (pt.isAssignableFrom(a.getClass())) continue;
            if (pt == boolean.class && a instanceof Boolean) continue;
            if (pt == int.class && a instanceof Integer) continue;
            if (pt == long.class && a instanceof Long) continue;
            if (pt == float.class && a instanceof Float) continue;
            if (pt == double.class && a instanceof Double) continue;
            if (pt == byte.class && a instanceof Byte) continue;
            if (pt == char.class && a instanceof Character) continue;
            if (pt == short.class && a instanceof Short) continue;
            return false;
        }
        return true;
    }
}
