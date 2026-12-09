package com.samiya.gallery;

import android.app.job.JobInfo;
import android.app.job.JobParameters;
import android.app.job.JobScheduler;
import android.app.job.JobService;
import android.content.ComponentName;
import android.content.Context;

import java.util.concurrent.TimeUnit;

public final class BackupJob extends JobService {
    private static final int JOB_ID = 240;
    private Thread worker;

    static void schedule(Context context) {
        JobScheduler scheduler = context.getSystemService(JobScheduler.class);
        if (scheduler.getPendingJob(JOB_ID) != null) return;
        int result = scheduler.schedule(new JobInfo.Builder(JOB_ID, new ComponentName(context, BackupJob.class))
                .setPersisted(true).setPeriodic(TimeUnit.HOURS.toMillis(24)).build());
        if (result != JobScheduler.RESULT_SUCCESS) throw new IllegalStateException("Could not schedule daily backups.");
    }

    @Override public boolean onStartJob(JobParameters parameters) {
        worker = new Thread(() -> {
            boolean retry = false;
            try {
                Backup.run(this);
                record(this, "lastBackup", null);
            } catch (Exception failure) {
                if (!Thread.currentThread().isInterrupted()) record(this, null, failure);
                retry = true;
            }
            boolean reschedule = retry;
            Thread current = Thread.currentThread();
            getMainExecutor().execute(() -> {
                if (worker == current) {
                    worker = null;
                    jobFinished(parameters, reschedule);
                }
            });
        }, "samiya-backup");
        worker.start();
        return true;
    }

    @Override public boolean onStopJob(JobParameters parameters) {
        if (worker != null) {
            worker.interrupt();
            worker = null;
        }
        return true;
    }

    static void record(Context context, String timeKey, Exception error) {
        var editor = Secrets.prefs(context).edit();
        if (error == null) editor.remove("backupError").putLong(timeKey, System.currentTimeMillis());
        else editor.putString("backupError", error.getMessage() == null ? "Backup failed." : error.getMessage());
        editor.apply();
    }
}
