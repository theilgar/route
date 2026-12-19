package com.marsrut.studio.ipc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.location.Location;
import android.location.LocationManager;

import java.io.FileWriter;

/** Diagnostic-only receiver: dumps getLastKnownLocation() results so Monitor/testing can verify hooks. */
public final class LocationTestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        StringBuilder b = new StringBuilder();
        try {
            for (String cn : new String[]{"com.android.server.location.LocationManagerService",
                    "com.android.server.location.provider.LocationProviderManager$LocationRegistration"}) {
                try {
                    Class<?> c = Class.forName(cn);
                    for (java.lang.reflect.Method m : c.getDeclaredMethods()) {
                        if (m.getName().contains("getLastLocation") || m.getName().contains("callLocationChanged")) {
                            b.append("SIG ").append(cn).append(".").append(m.getName())
                                    .append(java.util.Arrays.toString(m.getParameterTypes())).append("\n");
                        }
                    }
                } catch (Throwable t) { b.append("SIGERR ").append(cn).append(" ").append(t).append("\n"); }
            }
        } catch (Throwable ignored) {}
        try {
            LocationManager lm = (LocationManager) context.getSystemService(Context.LOCATION_SERVICE);
            for (String p : new String[]{"gps", "network", "fused", "passive"}) {
                try {
                    Location l = lm.getLastKnownLocation(p);
                    b.append(p).append("=").append(l == null ? "null" : l.toString()).append("\n");
                } catch (Throwable t) {
                    b.append(p).append(" ERR ").append(t).append("\n");
                }
            }
        } catch (Throwable t) {
            b.append("FATAL ").append(t).append("\n");
        }
        try {
            FileWriter w = new FileWriter("/data/user/0/com.marsrut.studio/files/loc_test_result.txt");
            w.write(b.toString());
            w.close();
        } catch (Throwable ignored) {}
    }
}
