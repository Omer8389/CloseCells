package com.closecells.app;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.util.Log;

/** Resume an already configured connection after the user unlocks a rebooted device. */
public final class BackgroundStartReceiver extends BroadcastReceiver {
    static final String ALLOWED = "background-start-allowed";
    static final String USER_STOPPED = "background-service-user-stopped";

    @Override public void onReceive(Context context, Intent intent) {
        if (!Intent.ACTION_BOOT_COMPLETED.equals(intent.getAction())) return;
        SharedPreferences state = context.getSharedPreferences("closecells", Context.MODE_PRIVATE);
        if (!shouldStart(state)) return;
        try {
            context.startForegroundService(new Intent(context, MessageService.class));
        } catch (IllegalStateException | SecurityException blocked) {
            // OEM / Android policy can prevent startup; normal app launch remains available.
            Log.w("CloseCells", "Background startup blocked by system", blocked);
        }
    }

    static boolean shouldStart(SharedPreferences state) {
        // Manual P2P sessions cannot survive a reboot. MessageService restores hybrid mode on creation.
        return state.getBoolean(ALLOWED, false) && !state.getBoolean(USER_STOPPED, false)
                && (InternetRelay.enabled(state) || InternetRelay.p2pOnly(state))
                && InternetRelay.hasCredentials(state);
    }
}
