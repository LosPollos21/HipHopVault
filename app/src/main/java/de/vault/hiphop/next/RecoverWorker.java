package de.vault.hiphop.next;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import org.json.JSONObject;

public final class RecoverWorker extends Worker {
    public RecoverWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}
    @NonNull @Override public Result doWork(){
        Context c=getApplicationContext();
        for(JSONObject j:new VaultStore(c).unfinished()) VaultJobs.schedule(c,j.optLong("id"));
        return Result.success();
    }
}
