package de.vault.hiphop.next;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

/** A delayed retry wake never occupies the queue's slot for fresh albums. */
public final class QueueWakeWorker extends Worker {
    public QueueWakeWorker(@NonNull Context context, @NonNull WorkerParameters parameters) {
        super(context, parameters);
    }
    @NonNull @Override public Result doWork() {
        VaultJobs.schedule(getApplicationContext());
        return Result.success();
    }
}
