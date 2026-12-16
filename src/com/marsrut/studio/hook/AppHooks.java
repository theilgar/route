package com.marsrut.studio.hook;

import android.hardware.Sensor;
import android.location.Location;
import android.location.LocationManager;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.SystemClock;
import android.telephony.CellIdentityLte;
import android.telephony.CellInfo;
import android.telephony.CellInfoLte;
import android.telephony.CellSignalStrengthLte;
import android.telephony.TelephonyManager;
import android.telephony.gsm.GsmCellLocation;
import com.marsrut.studio.engine.GeoMath;
import com.marsrut.studio.ipc.SystemBridge;
import com.marsrut.studio.model.SimState;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * Target-process hooks (when target apps are also checked in LSPosed scope):
 * hides mock flags, overrides CellInfo/Telephony, Wi-Fi fallback, and step sensor events.
 */
public final class AppHooks {
    private static volatile SimState sCachedState;
    private static volatile long sLastFetchMs = 0L;
    private static volatile float sStepBaseline = -1f;
    private static volatile long sStartFakeStep = -1L;

    private AppHooks() {}

    public static void init(ClassLoader cl, String pkg) {
        hookLocation(pkg);
        hookWifi(pkg);
        hookTelephony(pkg);
        hookStepSensors(cl, pkg);
    }

    private static SimState getActiveState(String pkg) {
        long now = System.currentTimeMillis();
        if (now - sLastFetchMs < 150L) {
            SimState c = sCachedState;
            return (c != null && c.isPackageTargeted(pkg)) ? c : null;
        }
        sLastFetchMs = now;
        SimState fresh = SystemBridge.queryStateForPackage(null);
        sCachedState = fresh;
        return (fresh != null && fresh.isPackageTargeted(pkg)) ? fresh : null;
    }

    private static void hookLocation(String pkg) {
        HookApi.hookAllMethods(Location.class, "isMock", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                if (getActiveState(pkg) != null) {
                    param.setResult(false);
                }
            }
        });
        HookApi.hookAllMethods(Location.class, "isFromMockProvider", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                if (getActiveState(pkg) != null) {
                    param.setResult(false);
                }
            }
        });
        HookApi.hookAllMethods(LocationManager.class, "getLastKnownLocation", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = getActiveState(pkg);
                if (s != null) {
                    String prov = param.args.length > 0 && param.args[0] instanceof String ? (String) param.args[0] : "gps";
                    param.setResult(GeoMath.buildSpoofedLocation(prov, s, (Location) param.getResult()));
                }
            }
        });
    }

    private static void hookWifi(String pkg) {
        HookApi.hookAllMethods(WifiManager.class, "getConnectionInfo", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = getActiveState(pkg);
                if (s != null && s.wifiEnabled) {
                    param.setResult(SystemServerHooks.buildFakeWifiInfo(s));
                }
            }
        });
        HookApi.hookAllMethods(WifiManager.class, "getScanResults", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = getActiveState(pkg);
                if (s != null && s.wifiEnabled) {
                    param.setResult(SystemServerHooks.buildFakeScanResults(s));
                }
            }
        });
    }

    private static void hookTelephony(String pkg) {
        HookApi.hookAllMethods(TelephonyManager.class, "getAllCellInfo", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = getActiveState(pkg);
                if (s != null && s.cellEnabled) {
                    List<CellInfo> list = buildFakeCellList(s);
                    if (list != null) param.setResult(list);
                }
            }
        });

        HookApi.hookAllMethods(TelephonyManager.class, "getCellLocation", new HookApi.MethodHook() {
            @Override
            protected void afterHookedMethod(HookApi.MethodHookParam param) {
                SimState s = getActiveState(pkg);
                if (s != null && s.cellEnabled) {
                    GsmCellLocation cell = new GsmCellLocation();
                    cell.setLacAndCid(s.cellLac, s.cellCi);
                    cell.setPsc(s.cellPci);
                    param.setResult(cell);
                }
            }
        });

        if (Build.VERSION.SDK_INT >= 29) {
            HookApi.hookAllMethods(TelephonyManager.class, "requestCellInfoUpdate", new HookApi.MethodHook() {
                @Override
                protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                    SimState s = getActiveState(pkg);
                    if (s != null && s.cellEnabled && param.args.length >= 2
                            && param.args[0] instanceof Executor
                            && param.args[1] instanceof TelephonyManager.CellInfoCallback) {
                        List<CellInfo> list = buildFakeCellList(s);
                        if (list == null) return;
                        Executor ex = (Executor) param.args[0];
                        TelephonyManager.CellInfoCallback cb = (TelephonyManager.CellInfoCallback) param.args[1];
                        ex.execute(() -> cb.onCellInfo(list));
                        param.setResult(null);
                    }
                }
            });
        }
    }

    private static List<CellInfo> buildFakeCellList(SimState s) {
        if (Build.VERSION.SDK_INT < 30) return null;
        try {
            List<CellInfo> list = new ArrayList<>(1);
            CellIdentityLte id = new CellIdentityLte(s.cellMcc, s.cellMnc, s.cellCi, s.cellPci, s.cellLac);
            CellSignalStrengthLte sig = new CellSignalStrengthLte(99, s.cellDbm, -9, 12, 10, 2);
            CellInfoLte info = new CellInfoLte(CellInfo.CONNECTION_PRIMARY_SERVING, true,
                    SystemClock.elapsedRealtimeNanos(), id, sig, null);
            list.add(info);
            return list;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static void hookStepSensors(ClassLoader cl, String pkg) {
        Class<?> seqClass = HookApi.findClassIfExists("android.hardware.SystemSensorManager$SensorEventQueue", cl);
        if (seqClass == null) return;

        HookApi.hookAllMethods(seqClass, "dispatchSensorEvent", new HookApi.MethodHook() {
            @Override
            protected void beforeHookedMethod(HookApi.MethodHookParam param) {
                SimState s = getActiveState(pkg);
                if (s == null || !s.stepEnabled || param.args.length < 2) return;
                try {
                    int handle = (int) param.args[0];
                    float[] values = (float[]) param.args[1];
                    Object mgr = HookApi.getObjectField(param.thisObject, "mManager");
                    if (mgr == null) return;
                    @SuppressWarnings("unchecked")
                    HashMap<Integer, Sensor> map = (HashMap<Integer, Sensor>) HookApi.getObjectField(mgr, "mHandleToSensor");
                    Sensor sensor = map != null ? map.get(handle) : null;
                    if (sensor == null) return;

                    if (sensor.getType() == Sensor.TYPE_STEP_COUNTER && values.length > 0) {
                        if (sStepBaseline < 0f) {
                            sStepBaseline = values[0];
                            sStartFakeStep = s.stepTotal;
                        }
                        long delta = Math.max(0L, s.stepTotal - sStartFakeStep);
                        values[0] = sStepBaseline + delta;
                    } else if (sensor.getType() == Sensor.TYPE_STEP_DETECTOR && values.length > 0 && s.speed > 0.2f) {
                        values[0] = 1.0f;
                    }
                } catch (Throwable ignored) {}
            }
        });
    }
}
