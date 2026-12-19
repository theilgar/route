package com.marsrut.studio.xposed;

import com.marsrut.studio.hook.HookApi;
import com.marsrut.studio.hook.SystemServerHooks;
import com.marsrut.studio.hook.XposedBackend;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed entry point (assets/xposed_init). Runs SystemServerHooks inside system_server with
 * the LSPosed backend: the location Binder IPC channel, LocationProviderManager delivery and
 * last-location hooks, the GNSS/proxy report boundaries and the synthetic location ticker.
 *
 * Enable the module for "System Framework" in LSPosed and reboot. Disable Fake Location's
 * system hooks at the same time: two location payloads in system_server hook the same chain.
 */
public final class SystemLocationModule implements IXposedHookLoadPackage {

    private static final String TAG = "MarsrutXposed";
    private static volatile boolean sInitialized;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) {
        if (lpparam == null || !"android".equals(lpparam.packageName)) return;
        synchronized (SystemLocationModule.class) {
            if (sInitialized) return;
            sInitialized = true;
        }
        try {
            HookApi.setBackend(XposedBackend.INSTANCE);
            SystemServerHooks.initXposed(lpparam.classLoader);
        } catch (Throwable t) {
            XposedBridge.log(TAG + ": init failed: " + t);
            XposedBridge.log(t);
        }
    }
}
