package com.keyck.android.net;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.util.Log;

/**
 * Starts KeyckService automatically after phone reboot or app update.
 * On HyperOS, ensure Autostart permission is enabled for Keyck.
 */
public final class BootReceiver extends BroadcastReceiver {
    private static final String TAG = "KeyckBoot";

    @Override
    public void onReceive(Context context, Intent intent) {
        String action = (intent != null) ? intent.getAction() : null;
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
            || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            Log.i(TAG, "Starting KeyckService on " + action);
            KeepAliveJobService.schedule(context);
            ServiceRestartReceiver.startKeyckServiceSafely(context);
        }
    }
}
