package com.marsrut.studio.hook;

import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Native Root ptrace/ART hook backend loaded inside target processes by libmarsrut_art.so.
 * Exposes JNI probes and dispatches intercepted Java/ART calls cleanly back into HookApi callbacks.
 */
public final class NativeHookBridge implements HookApi.Backend {
    public static final String NATIVE_STATE_FILE = "/data/local/tmp/marsrut_state.json";
    private static final String TAG = "MarsrutNativeHook";
    private static final int MAX_SLOTS = 128;

    private static final SlotEntry[] sSlots = new SlotEntry[MAX_SLOTS];
    private static volatile boolean sEngineReady = false;

    private static final class SlotEntry {
        final Member origMember;
        final Method backupMethod;
        final List<HookApi.MethodHook> callbacks = new CopyOnWriteArrayList<>();

        SlotEntry(Member origMember, Method backupMethod) {
            this.origMember = origMember;
            this.backupMethod = backupMethod;
        }
    }

    /** Probe layout markers matched dynamically at runtime by libmarsrut_art.c. */
    public static final class Probe {
        private static final void m1() {}
        public static void m2() {}
        public static native void m3(int a, long b);
    }

    private NativeHookBridge() {}

    /** Bound by libmarsrut_art.c via JNI RegisterNatives. */
    private static native boolean nativeInitArtEngine(Class<?> probeCls);

    /** Bound by libmarsrut_art.c via JNI RegisterNatives. */
    private static native Method nativeHookMember(Member member, int[] outSlotIdx);

    /** FL/LHooker-style hook backed by a real Java copy method (no ArtMethod relocation). */
    private static native Method nativeHookMemberWithCopy(Member member, Method copyMethod, int[] outSlotIdx);

    /** Bound by libmarsrut_art.c inside system_server for SensorEventQueue::write GOT hook. */
    private static native boolean nativeInitSensorHook();

    /** Bound by libmarsrut_art.c inside system_server to feed Step Counter/Detector & gait wave. */
    private static native void nativePushSensorStep(
            boolean active, boolean stepEnabled, long stepTotal, float strideHz, float speed);

    public static boolean initSensorHook() {
        if (!sEngineReady) return false;
        try {
            return nativeInitSensorHook();
        } catch (Throwable t) {
            safeLogError("initSensorHook error", t);
            return false;
        }
    }

    public static void pushSensorStep(
            boolean active, boolean stepEnabled, long stepTotal, float strideHz, float speed) {
        if (!sEngineReady) return;
        try {
            nativePushSensorStep(active, stepEnabled, stepTotal, strideHz, speed);
        } catch (Throwable ignored) {}
    }

    private static void safeLogInfo(String msg) {
        try {
            Log.i(TAG, msg != null ? msg : "");
        } catch (UnsatisfiedLinkError ignored) {}
    }

    private static void safeLogError(String msg, Throwable t) {
        try {
            if (t != null) Log.e(TAG, msg != null ? msg : "", t);
            else Log.e(TAG, msg != null ? msg : "");
        } catch (UnsatisfiedLinkError ignored) {
            if (t != null) t.printStackTrace();
        }
    }

    /** Entry point invoked by libmarsrut_art.c inside system_server or target process. */
    public static void initFromNative(String targetPkg, ClassLoader cl, String apkPath) {
        try {
            if (!sEngineReady) {
                sEngineReady = nativeInitArtEngine(Probe.class);
            }
            if (!sEngineReady) {
                safeLogError("ART probe initialization failed in " + targetPkg, null);
                return;
            }
            NativeHookBridge backend = new NativeHookBridge();
            HookApi.setBackend(backend);

            if ("android".equals(targetPkg)) {
                // Never install the in-house ART method hooks in system_server: they borrow
                // the original framework code into a copy method declared in our APK, so
                // Android 16 resolves that code's dex references against our dex and aborts
                // system_server (NoSuchFieldError / method_index < num_methods_).
                // Location spoofing is delivered by the LSPosed SystemLocationModule; only
                // the native sensor GOT hook (no ArtMethod changes) is installed here.
                boolean sensorNative = initSensorHook();
                safeLogInfo("Native ART location hooks disabled; sensorCxx=" + sensorNative);
            } else if ("com.android.phone".equals(targetPkg)) {
                // Never hook the phone service: our ART flag changes are written into
                // its runtime app image (TeleService.art) and survive app removal /
                // reboot, crash-looping com.android.phone with UnsatisfiedLinkError.
                safeLogInfo("Skipping com.android.phone hooks (runtime app image corruption)");
            } else if (HookApi.GMS_PKG.equals(targetPkg)
                    || "com.google.android.gms.persistent".equals(targetPkg)) {
                // GMS ART hooking crash-loops GMS on Android 16 (Parcel/Binder state
                // corruption). Stable mode is the default; experimental hooks can be
                // re-enabled here only after the native hook engine is rewritten.
                safeLogInfo("GMS hooks disabled (stable mode) for " + targetPkg);
            } else if (targetPkg != null && !targetPkg.isEmpty()) {
                AppHooks.init(cl, targetPkg);
                safeLogInfo("AppHooks active via native ptrace ART engine for " + targetPkg);
            }
        } catch (Throwable t) {
            safeLogError("initFromNative error", t);
        }
    }

    /** Hooks [target] using a real Java [copyMethod] as the original-behaviour container. */
    public boolean hookMethodWithCopy(Member target, Method copyMethod, HookApi.MethodHook callback, int[] outSlot) {
        if (!sEngineReady || target == null || copyMethod == null) return false;
        Method backup = nativeHookMemberWithCopy(target, copyMethod, outSlot);
        if (backup == null) {
            safeLogError("nativeHookMemberWithCopy failed for " + target, null);
            return false;
        }
        int idx = outSlot != null && outSlot.length > 0 ? outSlot[0] : -1;
        if (idx < 0 || idx >= MAX_SLOTS) return false;
        synchronized (sSlots) {
            SlotEntry entry = sSlots[idx];
            if (entry == null) {
                entry = new SlotEntry(target, backup);
                sSlots[idx] = entry;
            }
            if (callback != null) entry.callbacks.add(callback);
        }
        return true;
    }

    @Override
    public void hookMethod(Member member, HookApi.MethodHook callback) {
        if (!sEngineReady || member == null || callback == null) return;
        int[] outSlot = new int[]{-1};
        Method backup = nativeHookMember(member, outSlot);
        int idx = outSlot[0];
        if (idx < 0 || idx >= MAX_SLOTS || backup == null) {
            safeLogError("nativeHookMember failed for " + member, null);
            return;
        }
        synchronized (sSlots) {
            SlotEntry entry = sSlots[idx];
            if (entry == null) {
                entry = new SlotEntry(member, backup);
                sSlots[idx] = entry;
            }
            entry.callbacks.add(callback);
        }
    }

    /** Called directly by C marsrut_jni_dispatch on every hooked Java method invocation. */
    public static Object onNativeDispatch(int slotIdx, Object thiz, Object[] args) throws Throwable {
        SlotEntry entry = (slotIdx >= 0 && slotIdx < MAX_SLOTS) ? sSlots[slotIdx] : null;
        if (entry == null) return null;

        HookApi.MethodHookParam param = new HookApi.MethodHookParam();
        param.method = entry.origMember;
        param.thisObject = thiz;
        param.args = (args != null) ? args : new Object[0];

        int executedBefore = 0;
        List<HookApi.MethodHook> cbs = entry.callbacks;
        for (int i = 0; i < cbs.size(); i++) {
            HookApi.MethodHook cb = cbs.get(i);
            try {
                cb.beforeHookedMethod(param);
                executedBefore = i + 1;
            } catch (Throwable t) {
                param.setOriginalThrowable(t);
                executedBefore = i + 1;
                param.returnEarly = true;
                break;
            }
            if (param.returnEarly) {
                break;
            }
        }

        if (!param.returnEarly) {
            try {
                boolean isStatic = entry.origMember instanceof Method
                        && java.lang.reflect.Modifier.isStatic(((Method) entry.origMember).getModifiers());
                if (param.thisObject == null && !isStatic) {
                    // An instance method without a receiver cannot be invoked. Calling
                    // Method.invoke(null, ...) throws "null receiver" and crashes the host
                    // process (observed in GMS). Return a neutral result instead.
                    safeLogError("Skipping instance hook without receiver: " + entry.origMember, null);
                } else if (java.lang.reflect.Modifier.isStatic(entry.backupMethod.getModifiers())) {
                    // FL-style copy methods are static and take the original receiver as arg 0.
                    Object[] fullArgs = new Object[param.args.length + 1];
                    fullArgs[0] = param.thisObject;
                    System.arraycopy(param.args, 0, fullArgs, 1, param.args.length);
                    Object origRes = entry.backupMethod.invoke(null, fullArgs);
                    param.setOriginalResult(origRes);
                } else {
                    Object origRes = entry.backupMethod.invoke(param.thisObject, param.args);
                    param.setOriginalResult(origRes);
                }
            } catch (InvocationTargetException ite) {
                param.setOriginalThrowable(ite.getCause() != null ? ite.getCause() : ite);
            } catch (IllegalArgumentException | NullPointerException iae) {
                // Bad receiver / argument shape must not kill the injected process.
                safeLogError("Backup invocation rejected for " + entry.origMember, iae);
            } catch (Throwable t) {
                param.setOriginalThrowable(t);
            }
        }

        for (int i = executedBefore - 1; i >= 0; i--) {
            HookApi.MethodHook cb = cbs.get(i);
            try {
                cb.afterHookedMethod(param);
            } catch (Throwable t) {
                param.setOriginalThrowable(t);
            }
        }

        Throwable thr = param.getThrowable();
        if (thr != null) {
            throw thr;
        }
        return param.getResult();
    }

    @Override
    public void log(String message) {
        safeLogInfo(message);
    }

    @Override
    public void log(Throwable throwable) {
        safeLogError("Hook exception", throwable);
    }

    @Override
    public String readInitialStateJson(String selfPkg, String prefName) {
        File f = new File("/data/local/tmp/marsrut_rt/marsrut_state.json");
        if (!f.exists() || !f.canRead()) {
            f = new File(NATIVE_STATE_FILE);
        }
        if (!f.exists() || !f.canRead()) {
            f = new File("/data/user/0/" + selfPkg + "/shared_prefs/" + prefName + ".xml");
            if (!f.exists() || !f.canRead()) return null;
        }
        try (FileInputStream fis = new FileInputStream(f)) {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int n;
            while ((n = fis.read(buf)) != -1) {
                bos.write(buf, 0, n);
            }
            String txt = bos.toString(StandardCharsets.UTF_8.name());
            return txt != null && txt.trim().startsWith("{") ? txt : null;
        } catch (Throwable ignored) {
            return null;
        }
    }
}
