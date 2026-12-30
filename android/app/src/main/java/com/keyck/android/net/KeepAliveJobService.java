package com.keyck.android.net;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.util.Log;

/**
 * Official Android persisted 15-minute watchdog (root-free, near-zero battery).
 * Revives KeyckService if an aggressive OEM task killer ever wipes both the
 * foreground service and pending restart alarm.
 */
public final class KeepAliveJobService extends JobService {
    private static final String TAG = "KeyckJob";
    private static final int JOB_ID = 7701;
    private static final long PERIOD_MS = 15L * 60L * 1000L;

    public static void schedule(Context context) {
        try {
            JobScheduler js = (JobScheduler) context.getSystemService(Context.JOB_SCHEDULER_SERVICE);
            if (js == null) return;
            ComponentName comp = new ComponentName(context, KeepAliveJobService.class);
            JobInfo info = new JobInfo.Builder(JOB_ID, comp)
                .setPeriodic(PERIOD_MS)
                .setPersisted(true)
                .build();
            js.schedule(info);
        } catch (Throwable t) {
            Log.w(TAG, "Job schedule failed: " + t.getMessage());
        }
    }

    @Override
    public boolean onStartJob(JobParameters params) {
        if (!KeyckService.isRunning) {
            Log.i(TAG, "Periodic watchdog reviving KeyckService");
            ServiceRestartReceiver.startKeyckServiceSafely(this);
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
