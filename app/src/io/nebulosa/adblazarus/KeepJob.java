package io.nebulosa.adblazarus;

import android.app.job.JobParameters;
import android.app.job.JobService;

/** The slow safety net: the same as every other trigger. */
public final class KeepJob extends JobService {
    @Override
    public boolean onStartJob(JobParameters params) {
        if (params.getJobId() == Enabler.JOB_ON_WIFI) {
            if (!Enabler.refusesServices(this)) {
                Enabler.scheduleOnWifi(this, Enabler.WIFI_RECHECK_MS);
            }
            Enabler.wake(this, "job-wifi");
        } else {
            Enabler.wake(this, "job-timer");
        }
        return false;
    }

    @Override
    public boolean onStopJob(JobParameters params) {
        return false;
    }
}
