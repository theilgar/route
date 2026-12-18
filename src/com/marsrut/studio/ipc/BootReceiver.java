package com.marsrut.studio.ipc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import com.marsrut.studio.service.SimForegroundService;

/**
 * Re-installs the native bridges at boot. GMS restarts independently of our
 * service and loses the FusedLocationProvider hooks; com.android.phone is
 * deliberately never injected (see NativeHookBridge) to avoid persisting
 * modified ART method flags into its runtime app image.
 */
public final class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        final Context appCtx = context.getApplicationContext();
        new Thread(() -> {
            try {
                // Start the engine service first: ACTION_PUSH_STATE re-injects system_server
                // with the current APK when the hook backend is gone after a reboot.
                Intent svc = new Intent(appCtx, SimForegroundService.class);
                svc.setAction(SimForegroundService.ACTION_PUSH_STATE);
                if (Build.VERSION.SDK_INT >= 26) {
                    appCtx.startForegroundService(svc);
                } else {
                    appCtx.startService(svc);
                }
                Thread.sleep(1500L);
                RootHelper.reinjectHookedProcesses(appCtx);
            } catch (Throwable ignored) {}
        }, "MarsrutBootReinject").start();
    }
}
