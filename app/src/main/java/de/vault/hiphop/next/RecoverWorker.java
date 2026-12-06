package de.vault.hiphop.next;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

public final class RecoverWorker extends Worker {
    public RecoverWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}
    @NonNull @Override public Result doWork(){
        Context c=getApplicationContext();
        if (!new VaultStore(c).queueEntries().isEmpty()) VaultJobs.schedule(c);
        return Result.success();
    }
}
