package de.vault.hiphop.next;

import android.content.Context;
import androidx.annotation.NonNull;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.IOException;

public final class AlbumWorker extends Worker {
    private static final int MAX_ATTEMPTS=6;
    public AlbumWorker(@NonNull Context context,@NonNull WorkerParameters parameters){super(context,parameters);}

    @NonNull @Override public Result doWork(){
        // A 2.0/2.1 WorkManager request may survive an APK update. The persistent
        // SQLite record is recovered by the new queue, not executed twice.
        return Result.success();
    }

    interface Lookup { JSONObject find(String artist,String title) throws IOException,JSONException; }

    static Result process(VaultStore db,long id,Lookup lookup,java.util.function.BooleanSupplier stopped) {
        if(id<=0)return Result.failure();
        if(!db.begin(id))return Result.success();
        JSONObject job=db.readJob(id);
        long albumId=job.optLong("albumId");
        boolean again=job.optInt("attempts")<MAX_ATTEMPTS;
        String artist=job.optString("artist"),title=job.optString("title");
        JSONObject previous=db.partial(id);
        if(albumId==0 && db.existsForAdd(artist,title)){
            db.state(id,"duplicate","Dieses Album ist bereits in deiner Sammlung.",true);
            return Result.success();
        }
        try {
            if(albumId>0&&db.album(albumId)==null){
                db.state(id,"complete","Album wurde aus Vault 2.0 entfernt.",true);
                return Result.success();
            }
            JSONObject found=lookup.find(artist,title);
            if(stopped.getAsBoolean())return Result.retry();
            boolean retry=found!=null&&found.optBoolean("retry");
            JSONObject merged=combine(previous,found,retry);
            db.finish(job,merged,retry&&again);
            return retry&&again?Result.retry():Result.success();
        } catch(IOException | JSONException e) {
            if(stopped.getAsBoolean())return Result.retry();
            String cause = e instanceof Metadata.CatalogUnavailable unavailable
                    ? unavailable.sources + ": vorübergehend nicht erreichbar."
                    : "Quelle vorübergehend nicht erreichbar.";
            if(again) {
                db.state(id,"retry",cause + " Erneuter Versuch folgt.",false);
                return Result.retry();
            }
            if(previous!=null){
                try {
                    previous.put("retry", true);
                    if (e instanceof Metadata.CatalogUnavailable unavailable)
                        previous.put("retrySources", unavailable.sources);
                } catch (JSONException ignored) { }
                db.finish(job,previous,false);
                return Result.success();
            }
            db.state(id,"failed",cause + " Du kannst den Auftrag erneut starten.",true);
            return Result.failure();
        } catch(IllegalArgumentException e) {
            db.state(id,"failed","Gefundene Angaben konnten nicht gespeichert werden.",true);
            return Result.failure();
        }
    }

    private static JSONObject combine(JSONObject old,JSONObject fresh,boolean retry) throws JSONException {
        if(old==null)return fresh;
        Metadata.merge(old,fresh);
        old.put("retry",retry);
        if (fresh != null && fresh.has("retrySources"))
            old.put("retrySources", fresh.optString("retrySources"));
        else old.remove("retrySources");
        return old;
    }
}
