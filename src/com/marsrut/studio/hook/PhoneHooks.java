package com.marsrut.studio.hook;

import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.telephony.CellIdentityLte;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellSignalStrengthLte;
import android.telephony.ServiceState;
import android.telephony.SubscriptionInfo;
import android.telephony.TelephonyManager;
import android.telephony.gsm.GsmCellLocation;
import com.marsrut.studio.ipc.SystemBridge;
import com.marsrut.studio.model.SimState;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * Telephony / Phone Services (com.android.phone) hooks providing system-wide Cell tower
 * and optional Mock SIM spoofing without touching individual target apps.
 */
public final class PhoneHooks {
    private static volatile SimState sCachedState;
    private static volatile long sLastFetchMs = 0L;
    private static final long CACHE_TTL_MS = 80L;

    private PhoneHooks() {}

    public static void init(ClassLoader cl) {
        hookPhoneInterfaceManager(cl);
        hookSubscriptionManagerService(cl);
        HookApi.log("Marsrut[phone]: initialized com.android.phone hooks ("
                + (HookApi.isNativeMode() ? "native" : "xposed") + ")");
    }

    private static SimState queryCached() {
        long now = System.currentTimeMillis();
        SimState cur = sCachedState;
        if (cur != null && (now - sLastFetchMs) < CACHE_TTL_MS) {
            return cur;
        }
        SimState fresh = SystemBridge.queryStateForPackage(null);
        sLastFetchMs = now;
        if (fresh != null) {
            sCachedState = fresh;
            return fresh;
        }
        sCachedState = null;
        return null;
    }

    private static String extractCallingPackage(Object[] args) {
        if (args == null) return null;
        for (Object a : args) {
            if (a instanceof String) {
                String s = (String) a;
                if (!s.isEmpty() && s.contains(".")) {
                    return s;
                }
            }
        }
        return null;
    }

    private static boolean isRequestTargeted(SimState s, Object[] args) {
        if (s == null || !s.active) return false;
        String pkg = extractCallingPackage(args);
        if (pkg != null) {
            return s.isPackageTargeted(pkg);
        }
        return s.globalMode;
    }

    private static void hookPhoneInterfaceManager(ClassLoader cl) {
        Class<?> pimCls = HookApi.findClassIfExists("com.android.phone.PhoneInterfaceManager", cl);
        if (pimCls == null) return;

        HookApi.hookAllMethods(pimCls, "getAllCellInfo", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.cellEnabled || !isRequestTargeted(s, param.args)) return;
                List<CellInfo> list = buildFakeCellList(s);
                if (list != null) {
                    param.setResult(list);
                }
            }
        });

        HookApi.hookAllMethods(pimCls, "getCellLocation", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.cellEnabled || !isRequestTargeted(s, param.args)) return;
                Class<?> retType = (param.method instanceof Method)
                        ? ((Method) param.method).getReturnType()
                        : null;
                CellIdentityLte cid = buildFakeCellIdentity(s);
                if (cid == null) return;
                if (retType != null && android.telephony.CellIdentity.class.isAssignableFrom(retType)) {
                    param.setResult(cid);
                } else if (retType != null && Bundle.class.isAssignableFrom(retType)) {
                    GsmCellLocation loc = new GsmCellLocation();
                    loc.setLacAndCid(s.cellLac, s.cellCi);
                    loc.setPsc(s.cellPci);
                    Bundle b = new Bundle();
                    loc.fillInNotifierBundle(b);
                    param.setResult(b);
                } else if (param.getResult() instanceof android.telephony.CellIdentity) {
                    param.setResult(cid);
                }
            }
        });

        HookApi.MethodHook cellReqHook = new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.cellEnabled || !isRequestTargeted(s, param.args)) return;
                if (param.args == null) return;
                for (Object arg : param.args) {
                    if (arg != null && arg.getClass().getName().contains("CellInfoCallback")) {
                        List<CellInfo> list = buildFakeCellList(s);
                        if (list != null) {
                            try {
                                HookApi.callMethod(arg, "onCellInfo", list);
                                param.setResult(null);
                                return;
                            } catch (Throwable ignored) {}
                        }
                    }
                }
            }
        };
        HookApi.hookAllMethods(pimCls, "requestCellInfoUpdate", cellReqHook);
        HookApi.hookAllMethods(pimCls, "requestCellInfoUpdateWithWorkSource", cellReqHook);

        HookApi.hookAllMethods(pimCls, "getServiceStateForSlot", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.cellEnabled || !isRequestTargeted(s, param.args)) return;
                ServiceState orig = (param.getResult() instanceof ServiceState)
                        ? (ServiceState) param.getResult()
                        : null;
                param.setResult(buildFakeServiceState(s, orig));
            }
        });

        HookApi.hookAllMethods(pimCls, "getSimStateForSlotIndex", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !s.globalMode) return;
                if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer) {
                    int slot = (Integer) param.args[0];
                    if (slot != 0) return;
                }
                param.setResult(TelephonyManager.SIM_STATE_READY);
            }
        });

        HookApi.MethodHook iccHook = new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !s.globalMode) return;
                if (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer) {
                    int slot = (Integer) param.args[0];
                    if (slot != 0) return;
                }
                param.setResult(Boolean.TRUE);
            }
        };
        HookApi.hookAllMethods(pimCls, "hasIccCard", iccHook);
        HookApi.hookAllMethods(pimCls, "hasIccCardUsingSlotIndex", iccHook);
    }

    private static void hookSubscriptionManagerService(ClassLoader cl) {
        Class<?> subCls = HookApi.findClassIfExists(
                "com.android.internal.telephony.subscription.SubscriptionManagerService", cl);
        if (subCls == null) return;

        HookApi.hookAllMethods(subCls, "getActiveSubIdList", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !s.globalMode) return;
                int[] cur = (param.getResult() instanceof int[]) ? (int[]) param.getResult() : null;
                if (cur == null || cur.length == 0) {
                    param.setResult(new int[]{1});
                }
            }
        });

        HookApi.hookAllMethods(subCls, "getActiveSubInfoCount", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !isRequestTargeted(s, param.args)) return;
                Integer cnt = (param.getResult() instanceof Integer) ? (Integer) param.getResult() : 0;
                if (cnt == null || cnt <= 0) {
                    param.setResult(1);
                }
            }
        });

        HookApi.hookAllMethods(subCls, "getActiveSubscriptionInfoList", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !isRequestTargeted(s, param.args)) return;
                List<?> cur = (param.getResult() instanceof List) ? (List<?>) param.getResult() : null;
                if (cur == null || cur.isEmpty()) {
                    SubscriptionInfo fake = buildFakeSubscriptionInfo(s, 1, 0);
                    if (fake != null) {
                        param.setResult(Collections.singletonList(fake));
                    }
                }
            }
        });

        HookApi.hookAllMethods(subCls, "getActiveSubscriptionInfo", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !isRequestTargeted(s, param.args)) return;
                if (param.getResult() == null) {
                    int subId = (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer)
                            ? (Integer) param.args[0] : 1;
                    SubscriptionInfo fake = buildFakeSubscriptionInfo(s, Math.max(1, subId), 0);
                    if (fake != null) param.setResult(fake);
                }
            }
        });

        HookApi.hookAllMethods(subCls, "getActiveSubscriptionInfoForSimSlotIndex", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = queryCached();
                if (s == null || !s.active || !s.cellEnabled || !s.mockSimEnabled || !isRequestTargeted(s, param.args)) return;
                int slot = (param.args != null && param.args.length >= 1 && param.args[0] instanceof Integer)
                        ? (Integer) param.args[0] : 0;
                if (slot == 0 && param.getResult() == null) {
                    SubscriptionInfo fake = buildFakeSubscriptionInfo(s, 1, 0);
                    if (fake != null) param.setResult(fake);
                }
            }
        });
    }

    public static String formatMcc(int mcc) {
        return String.format(Locale.US, "%03d", Math.max(100, Math.min(999, mcc)));
    }

    public static String formatMnc(int mnc) {
        int clamped = Math.max(0, Math.min(999, mnc));
        return clamped >= 100
                ? String.format(Locale.US, "%03d", clamped)
                : String.format(Locale.US, "%02d", clamped);
    }

    public static String operatorLongName(int mcc, int mnc) {
        if (mcc == 400) {
            if (mnc == 1) return "Azercell Telecom";
            if (mnc == 2) return "Bakcell";
            if (mnc == 4) return "Nar Mobile";
        }
        return "Carrier " + formatMcc(mcc) + formatMnc(mnc);
    }

    public static String operatorShortName(int mcc, int mnc) {
        if (mcc == 400) {
            if (mnc == 1) return "Azercell";
            if (mnc == 2) return "Bakcell";
            if (mnc == 4) return "Nar";
        }
        return "OP" + formatMcc(mcc) + formatMnc(mnc);
    }

    public static String countryIsoForMcc(int mcc) {
        if (mcc == 400) return "az";
        if (mcc == 286) return "tr";
        if (mcc == 250) return "ru";
        if (mcc == 282) return "ge";
        return "us";
    }

    public static CellIdentityLte buildFakeCellIdentity(SimState s) {
        if (s == null) return null;
        String mccStr = formatMcc(s.cellMcc);
        String mncStr = formatMnc(s.cellMnc);
        String opLong = operatorLongName(s.cellMcc, s.cellMnc);
        String opShort = operatorShortName(s.cellMcc, s.cellMnc);
        if (Build.VERSION.SDK_INT >= 30) {
            try {
                return new CellIdentityLte(
                        s.cellCi, s.cellPci, s.cellLac, 1850, new int[]{3}, 20000,
                        mccStr, mncStr, opLong, opShort, Collections.emptySet(), null);
            } catch (Throwable ignored) {}
        }
        try {
            return new CellIdentityLte(s.cellMcc, s.cellMnc, s.cellCi, s.cellPci, s.cellLac);
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static List<CellInfo> buildFakeCellList(SimState s) {
        if (Build.VERSION.SDK_INT < 30 || s == null) return null;
        try {
            CellIdentityLte id = buildFakeCellIdentity(s);
            if (id == null) return null;
            CellSignalStrengthLte sig = new CellSignalStrengthLte(99, s.cellDbm, -9, 12, 10, 2);
            CellInfoLte info = new CellInfoLte(
                    CellInfo.CONNECTION_PRIMARY_SERVING,
                    true,
                    SystemClock.elapsedRealtimeNanos(),
                    id,
                    sig,
                    null);
            List<CellInfo> list = new ArrayList<>(1);
            list.add(info);
            return list;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static ServiceState buildFakeServiceState(SimState s, ServiceState template) {
        ServiceState ss = template != null ? new ServiceState(template) : new ServiceState();
        ss.setState(ServiceState.STATE_IN_SERVICE);
        ss.setRoaming(false);
        String numeric = formatMcc(s.cellMcc) + formatMnc(s.cellMnc);
        ss.setOperatorName(
                operatorLongName(s.cellMcc, s.cellMnc),
                operatorShortName(s.cellMcc, s.cellMnc),
                numeric);
        return ss;
    }

    public static SubscriptionInfo buildFakeSubscriptionInfo(SimState s, int subId, int slotIndex) {
        if (s == null) return null;
        try {
            String opShort = operatorShortName(s.cellMcc, s.cellMnc);
            String mccStr = formatMcc(s.cellMcc);
            String mncStr = formatMnc(s.cellMnc);
            String iso = countryIsoForMcc(s.cellMcc);
            if (Build.VERSION.SDK_INT >= 34) {
                return new SubscriptionInfo.Builder()
                        .setId(subId)
                        .setSimSlotIndex(slotIndex)
                        .setDisplayName(opShort)
                        .setCarrierName(opShort)
                        .setMcc(mccStr)
                        .setMnc(mncStr)
                        .setCountryIso(iso)
                        .setIccId("8999400000000000001")
                        .build();
            }
        } catch (Throwable ignored) {}
        return null;
    }
}
