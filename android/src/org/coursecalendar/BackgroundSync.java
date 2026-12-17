package org.coursecalendar;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;
import android.net.Network;
import android.os.Build;
import android.util.Log;

public final class BackgroundSync extends JobService {
    static final int ID = 0x43414c;
    private static final long PERIOD = 30 * 60 * 1000L;
    private JobParameters current;
    private long generation;

    // Repeated app opens must not postpone the next scheduled run.
    static boolean reconcile(Context context) {
        JobScheduler jobs = context.getSystemService(JobScheduler.class);
        if (jobs == null) return false;
        if (!new SyncSettings(context).configured()) {
            jobs.cancel(ID);
            return true;
        }
        JobInfo known = jobs.getPendingJob(ID);
        if (known != null && known.getIntervalMillis() == PERIOD && known.isPersisted()) return true;
        JobInfo job = new JobInfo.Builder(ID, new ComponentName(context, BackgroundSync.class))
            .setRequiredNetworkType(JobInfo.NETWORK_TYPE_ANY)
            .setPeriodic(PERIOD)
            .setPersisted(true)
            .build();
        return jobs.schedule(job) == JobScheduler.RESULT_SUCCESS;
    }

    @Override public boolean onStartJob(JobParameters params) {
        if (!new SyncSettings(this).configured()) return false;
        long run = ++generation;
        current = params;
        Network network = Build.VERSION.SDK_INT >= 28 ? params.getNetwork() : null;
        Sync.refresh(this, network, message -> new android.os.Handler(getMainLooper()).post(() -> {
            if (current != params || generation != run) return;
            current = null;
            // A periodic job gets another opportunity after transient errors; stay within OS quotas.
            Log.i("CalendarBackgroundSync", "finished: " + message);
            jobFinished(params, false);
        }));
        return true;
    }

    @Override public boolean onStopJob(JobParameters params) {
        if (current == params) {
            current = null;
            ++generation;
        }
        return new SyncSettings(this).configured();
    }
}
