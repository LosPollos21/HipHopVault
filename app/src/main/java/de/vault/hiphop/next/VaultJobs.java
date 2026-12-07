package de.vault.hiphop.next;

import android.content.Context;
import android.content.SharedPreferences;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import androidx.work.BackoffPolicy;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.OneTimeWorkRequest;
import androidx.work.PeriodicWorkRequest;
import androidx.work.WorkManager;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.KeyStore;
import java.util.concurrent.TimeUnit;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import javax.crypto.spec.GCMParameterSpec;

public final class VaultJobs {
    private static final String TOKEN_ALIAS="vault20_discovery";
    private static final String QUEUE="vault21.queue";
    private static final int TIMEOUT_SECONDS=30;
    private VaultJobs() {}

    static void start(Context context) {
        WorkManager wm=WorkManager.getInstance(context);
        wm.enqueueUniqueWork("vault20.recovery.start",ExistingWorkPolicy.KEEP,
                new OneTimeWorkRequest.Builder(RecoverWorker.class).build());
        wm.enqueueUniquePeriodicWork("vault20.recovery",ExistingPeriodicWorkPolicy.KEEP,
                new PeriodicWorkRequest.Builder(RecoverWorker.class,15,TimeUnit.MINUTES).build());
    }

    public static long add(Context context,String artist,String title) {
        VaultStore store=new VaultStore(context);
        long id=store.queue(0,artist,title);
        schedule(context);
        return id;
    }

    public static int enrich(Context context) {
        int count=0;
        VaultStore store=new VaultStore(context);
        for(JSONObject a:store.albums())
            if(queueEnrichment(store,a)) count++;
        if(count>0) schedule(context);
        return count;
    }

    public static void enrichOne(Context context,long id) {
        VaultStore store=new VaultStore(context);
        JSONObject a=store.album(id);
        if(a!=null && queueEnrichment(store,a)) schedule(context);
    }

    private static boolean queueEnrichment(VaultStore store,JSONObject a) {
        boolean incomplete=false;
        for(String key:new String[]{"year","label","format","tracks","cover"}) incomplete|=VaultStore.missing(a,key);
        int pixels=a.optInt("coverPixels");
        if(!incomplete && !(pixels>0 && pixels<1200)) return false;
        store.queue(a.optLong("id"),a.optString("artist"),a.optString("title"));
        return true;
    }

    public static void retry(Context context,long jobId) {
        VaultStore store=new VaultStore(context);
        JSONObject j=store.readJob(jobId);
        if(j==null) return;
        long albumId=j.optLong("albumId");
        if(albumId>0&&store.album(albumId)==null) return;
        store.queue(albumId,j.optString("artist"),j.optString("title"));
        schedule(context);
    }

    static int cancel(Context context, long onlyJob) {
        var ids = new VaultStore(context).cancelOpen(onlyJob);
        QueueWorker.cancelRequests(ids);
        if (onlyJob == 0) QueueForegroundService.stop(context);
        return ids.size();
    }

    static void schedule(Context context) {
        OneTimeWorkRequest work=new OneTimeWorkRequest.Builder(QueueWorker.class)
                .setConstraints(new Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL,TIMEOUT_SECONDS,TimeUnit.SECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(QUEUE,ExistingWorkPolicy.APPEND_OR_REPLACE,work);
    }

    static void scheduleWake(Context context, long delayMs) {
        OneTimeWorkRequest wake=new OneTimeWorkRequest.Builder(QueueWakeWorker.class)
                .setInitialDelay(Math.max(1000, delayMs),TimeUnit.MILLISECONDS).build();
        WorkManager.getInstance(context).enqueueUniqueWork(QUEUE+".wake",ExistingWorkPolicy.REPLACE,wake);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("private_metadata",Context.MODE_PRIVATE);
    }

    public static boolean hasDiscogsToken(Context context) { return prefs(context).contains("discogs"); }

    private static synchronized SecretKey key() throws Exception {
        KeyStore store=KeyStore.getInstance("AndroidKeyStore");
        store.load(null);
        SecretKey existing=(SecretKey)store.getKey(TOKEN_ALIAS,null);
        if(existing!=null)return existing;
        KeyGenerator g=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,"AndroidKeyStore");
        g.init(new KeyGenParameterSpec.Builder(TOKEN_ALIAS,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM).setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
        return g.generateKey();
    }

    public static void setDiscogsToken(Context context,String token) {
        String value=token.trim();
        SharedPreferences p=prefs(context);
        if(value.isEmpty()) { if(!p.edit().remove("discogs").commit()) throw new IllegalStateException("Speichern fehlgeschlagen."); return; }
        if(!value.matches("[A-Za-z0-9_-]{8,200}"))throw new IllegalArgumentException("Der Token enthält ungültige Zeichen.");
        try {
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.ENCRYPT_MODE,key());
            String encoded=Base64.encodeToString(c.getIV(),Base64.NO_WRAP)+":"+
                    Base64.encodeToString(c.doFinal(value.getBytes(StandardCharsets.UTF_8)),Base64.NO_WRAP);
            if(!p.edit().putString("discogs",encoded).commit()) throw new IllegalStateException();
        }catch(Exception e){throw new IllegalStateException("Discogs-Token konnte nicht sicher gespeichert werden.");}
    }

    static String discogsToken(Context context) {
        String encoded=prefs(context).getString("discogs","");
        if(encoded.isEmpty())return "";
        try {
            String[] parts=encoded.split(":",2);
            Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
            c.init(Cipher.DECRYPT_MODE,key(),new GCMParameterSpec(128,Base64.decode(parts[0],Base64.NO_WRAP)));
            return new String(c.doFinal(Base64.decode(parts[1],Base64.NO_WRAP)),StandardCharsets.UTF_8);
        }catch(Exception e){return "";}
    }
}
