package com.marsrut.studio.hook;

import de.robv.android.xposed.IXposedHookLoadPackage;
import de.robv.android.xposed.XC_MethodReplacement;
import de.robv.android.xposed.XposedBridge;
import de.robv.android.xposed.XposedHelpers;
import de.robv.android.xposed.callbacks.XC_LoadPackage;

/**
 * LSPosed module entry point routing hooks to system_server, GMS, self check, and optional target apps.
 */
public final class HookEntry implements IXposedHookLoadPackage {
    public static final String SELF_PKG = HookApi.SELF_PKG;
    public static final String GMS_PKG = HookApi.GMS_PKG;

    @Override
    public void handleLoadPackage(XC_LoadPackage.LoadPackageParam lpparam) throws Throwable {
        HookApi.setBackend(XposedBackend.INSTANCE);
        String pkg = lpparam.packageName;
        if (pkg == null) return;

        if ("android".equals(pkg)) {
            SystemServerHooks.init(lpparam.classLoader);
        } else if (GMS_PKG.equals(pkg)) {
            GmsHooks.init(lpparam.classLoader);
        } else if ("com.android.phone".equals(pkg)) {
            PhoneHooks.init(lpparam.classLoader);
        } else if (SELF_PKG.equals(pkg)) {
            try {
                XposedHelpers.findAndHookMethod(
                        "com.marsrut.studio.MainActivity",
                        lpparam.classLoader,
                        "isModuleLoadedByXposed",
                        XC_MethodReplacement.returnConstant(true));
            } catch (Throwable t) {
                XposedBridge.log(t);
            }
        } else {
            AppHooks.init(lpparam.classLoader, pkg);
        }
    }
}
