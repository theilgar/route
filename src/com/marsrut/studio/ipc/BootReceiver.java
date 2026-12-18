package com.marsrut.studio.ipc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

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
                RootHelper.reinjectHookedProcesses(appCtx);
            } catch (Throwable ignored) {}
        }, "MarsrutBootReinject").start();
    }
}
