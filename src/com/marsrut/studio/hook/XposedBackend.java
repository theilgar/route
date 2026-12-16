package com.marsrut.studio.hook;

import de.robv.android.xposed.XC_MethodHook;
import de.robv.android.xposed.XSharedPreferences;
import de.robv.android.xposed.XposedBridge;
import java.lang.reflect.Member;

/**
 * LSPosed backend adapter for HookApi.
 * Isolated from HookApi/SystemServerHooks so Native Root injection works without Xposed classes.
 */
public final class XposedBackend implements HookApi.Backend {
    public static final XposedBackend INSTANCE = new XposedBackend();

    private XposedBackend() {}

    @Override
    public void hookMethod(Member member, final HookApi.MethodHook callback) {
        XposedBridge.hookMethod(member, new XC_MethodHook() {
            @Override
            protected void beforeHookedMethod(MethodHookParam xp) throws Throwable {
                HookApi.MethodHookParam p = new HookApi.MethodHookParam();
                p.method = xp.method;
                p.thisObject = xp.thisObject;
                p.args = xp.args;
                callback.beforeHookedMethod(p);
                xp.args = p.args;
                if (p.returnEarly) {
                    if (p.getThrowable() != null) {
                        xp.setThrowable(p.getThrowable());
                    } else {
                        xp.setResult(p.getResult());
                    }
                }
            }

            @Override
            protected void afterHookedMethod(MethodHookParam xp) throws Throwable {
                HookApi.MethodHookParam p = new HookApi.MethodHookParam();
                p.method = xp.method;
                p.thisObject = xp.thisObject;
                p.args = xp.args;
                if (xp.hasThrowable()) {
                    p.setOriginalThrowable(xp.getThrowable());
                } else {
                    p.setOriginalResult(xp.getResult());
                }
                callback.afterHookedMethod(p);
                if (p.returnEarly) {
                    if (p.getThrowable() != null) {
                        xp.setThrowable(p.getThrowable());
                    } else {
                        xp.setResult(p.getResult());
                    }
                }
            }
        });
    }

    @Override
    public void log(String message) {
        XposedBridge.log(message);
    }

    @Override
    public void log(Throwable throwable) {
        XposedBridge.log(throwable);
    }

    @Override
    public String readInitialStateJson(String selfPkg, String prefName) {
        try {
            XSharedPreferences xp = new XSharedPreferences(selfPkg, prefName);
            xp.makeWorldReadable();
            xp.reload();
            return xp.getString("state_json", null);
        } catch (Throwable t) {
            XposedBridge.log(t);
            return null;
        }
    }
}
