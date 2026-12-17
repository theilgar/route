package com.marsrut.studio.ipc;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Re-installs the native bridge at boot. LSPosed marks a telephony method as
 * native without an implementation on some ROMs; the bridge registers a safe
 * implementation in com.android.phone and prevents a crash loop.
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
