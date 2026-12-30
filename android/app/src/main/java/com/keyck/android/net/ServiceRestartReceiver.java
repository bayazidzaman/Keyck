package com.keyck.android.net;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.util.Log;

/**
 * Non-root keep-alive restart receiver invoked after Recents swipe-kill,
 * unexpected service destruction, or OEM memory reclamation.
 */
public final class ServiceRestartReceiver extends BroadcastReceiver {
    private static final String TAG = "KeyckKeepAlive";
    public static final String ACTION_RESTART = "com.keyck.android.ACTION_RESTART_SERVICE";

    @Override
    public void onReceive(Context context, Intent intent) {
        if (KeyckService.isRunning) return;
        Log.i(TAG, "Restarting KeyckService from " + (intent != null ? intent.getAction() : "alarm"));
        startKeyckServiceSafely(context);
    }

    public static void startKeyckServiceSafely(Context context) {
        try {
            Intent svc = new Intent(context, KeyckService.class);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                context.startForegroundService(svc);
            } else {
                context.startService(svc);
            }
        } catch (Throwable t) {
            Log.w(TAG, "startForegroundService blocked: " + t.getMessage());
        }
    }

    public static void scheduleRestart(Context context, long delayMs) {
        try {
            AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return;
            Intent i = new Intent(context, ServiceRestartReceiver.class);
            i.setAction(ACTION_RESTART);
            PendingIntent pi = PendingIntent.getBroadcast(
                context, 9001, i,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE
            );
            long triggerAt = SystemClock.elapsedRealtime() + Math.max(300L, delayMs);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            } else {
                am.set(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi);
            }
        } catch (Throwable t) {
            Log.w(TAG, "scheduleRestart failed: " + t.getMessage());
        }
    }
}
