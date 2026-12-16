package com.marsrut.studio.ipc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Bundle;
import com.marsrut.studio.model.SimState;
import com.marsrut.studio.service.SimForegroundService;

/**
 * External ADB / Tasker / Automation broadcast receiver.
 * Disabled by default unless explicitly enabled by the user in Settings ("Xarici API").
 */
public final class ExternalApiReceiver extends BroadcastReceiver {
    public static final String ACTION_API_SET_LOCATION = "com.marsrut.studio.API_SET_LOCATION";
    public static final String ACTION_API_STOP = "com.marsrut.studio.API_STOP";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        PrefsStore prefs = new PrefsStore(context.getApplicationContext());
        if (!prefs.isExternalApiEnabled()) {
            return;
        }

        String action = intent.getAction();
        if (ACTION_API_SET_LOCATION.equals(action)) {
            Bundle extras = intent.getExtras();
            Double lat = readDoubleExtra(extras, "lat");
            Double lon = readDoubleExtra(extras, "lon");
            if (lat == null || lon == null
                    || Double.isNaN(lat) || Double.isNaN(lon)
                    || lat < -90.0 || lat > 90.0 || lon < -180.0 || lon > 180.0) {
                return;
            }
            Double alt = readDoubleExtra(extras, "alt");
            Double speed = readDoubleExtra(extras, "speed");
            Double bearing = readDoubleExtra(extras, "bearing");
            Double accuracy = readDoubleExtra(extras, "accuracy");
            String label = extras != null ? extras.getString("label", "Xarici API") : "Xarici API";

            SimState st = prefs.loadState();
            st.lat = lat;
            st.lon = lon;
            if (alt != null && !Double.isNaN(alt)) st.alt = alt;
            if (accuracy != null && accuracy > 0.5) st.accuracy = accuracy.floatValue();
            st.active = true;
            prefs.saveState(st);

            Intent svc = new Intent(context, SimForegroundService.class);
            svc.setAction(SimForegroundService.ACTION_START_POINT);
            svc.putExtra("lat", lat);
            svc.putExtra("lon", lon);
            if (alt != null && !Double.isNaN(alt)) svc.putExtra("alt", alt);
            if (speed != null && speed >= 0.0) svc.putExtra("speed", speed.floatValue());
            if (bearing != null && !Double.isNaN(bearing)) svc.putExtra("bearing", bearing.floatValue());
            if (accuracy != null && accuracy > 0.5) svc.putExtra("accuracy", accuracy.floatValue());
            svc.putExtra("label", label);
            dispatchService(context, svc);
        } else if (ACTION_API_STOP.equals(action)) {
            Intent svc = new Intent(context, SimForegroundService.class);
            svc.setAction(SimForegroundService.ACTION_STOP_SIM);
            dispatchService(context, svc);
        }
    }

    private static void dispatchService(Context ctx, Intent svc) {
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.startForegroundService(svc);
        } else {
            ctx.startService(svc);
        }
    }

    private static Double readDoubleExtra(Bundle extras, String key) {
        if (extras == null || !extras.containsKey(key)) return null;
        Object v = extras.get(key);
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            try {
                return Double.parseDouble(((String) v).trim());
            } catch (NumberFormatException ignored) {}
        }
        return null;
    }
}
