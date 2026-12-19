package com.marsrut.studio.ipc;

import android.app.Activity;
import android.content.Context;
import android.location.Location;
import android.location.LocationManager;
import android.os.Bundle;

import java.io.FileWriter;

/** Diagnostic-only activity: writes getLastKnownLocation() results to app files dir. */
public final class LocationTestActivity extends Activity {
    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        StringBuilder b = new StringBuilder();
        LocationManager lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        final android.location.LocationListener probe = new android.location.LocationListener() {
            public void onLocationChanged(Location l) {}
            public void onStatusChanged(String s, int i, android.os.Bundle bb) {}
            public void onProviderEnabled(String s) {}
            public void onProviderDisabled(String s) {}
        };
        try {
            lm.requestLocationUpdates("gps", 0L, 0f, probe, getMainLooper());
            lm.requestLocationUpdates("network", 0L, 0f, probe, getMainLooper());
            Thread.sleep(1200L);
        } catch (Throwable ignored) {}
        for (String p : new String[]{"gps", "network", "fused", "passive"}) {
            try {
                Location l = lm.getLastKnownLocation(p);
                b.append(p).append("=").append(l == null ? "null" : l.toString()).append("\n");
            } catch (Throwable t) {
                b.append(p).append(" ERR ").append(t).append("\n");
            }
        }
        try {
            FileWriter w = new FileWriter(getFilesDir() + "/loc_test_result.txt");
            w.write(b.toString());
            w.close();
        } catch (Throwable ignored) {}
        finish();
    }
}
