package de.vault.hiphop.next;

import static org.junit.Assert.*;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.Intent;
import androidx.test.core.app.ActivityScenario;
import androidx.test.core.app.ApplicationProvider;
import androidx.test.platform.app.InstrumentationRegistry;
import android.os.ParcelFileDescriptor;
import android.os.PowerManager;
import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.work.ListenableWorker;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.IOException;

@RunWith(AndroidJUnit4.class)
public final class VaultInstrumentedTest {
    private static final String DB="instrumentation-fixture.db";
    Context context;
    VaultStore store;

    @Before public void open() {
        context=ApplicationProvider.getApplicationContext();
        context.deleteDatabase(DB);
        store=new VaultStore(context,DB);
    }
    @After public void close() {
        store.closeForTest();
        context.deleteDatabase(DB);
    }

    @Test public void launchesAnIndependentPackage() {
        assertEquals("de.vault.hiphop.vault20",context.getPackageName());
        Intent launcher=context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        assertNotNull(launcher);
        ResolveInfo resolved=context.getPackageManager().resolveActivity(launcher,PackageManager.MATCH_DEFAULT_ONLY);
        assertNotNull(resolved);
        assertEquals(MainActivity.class.getName(),resolved.activityInfo.name);
        assertEquals(0,context.getApplicationInfo().flags & android.content.pm.ApplicationInfo.FLAG_ALLOW_BACKUP);
    }

    @Test public void opensTheNativeCollectionScreen() {
        try(ActivityScenario<MainActivity> scenario=ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity->{
                View content=activity.findViewById(android.R.id.content);
                assertTrue(containsText(content,"Hip-Hop Vault"));
                assertTrue(containsText(content,"+  Album finden"));
            });
        }
    }

    @Test public void searchesTheCollectionAndKeepsMatchesInCoverView() throws Exception {
        VaultStore appStore = new VaultStore(context);
        long wanted = appStore.save(new JSONObject().put("artist", "2 Pac").put("title", "Evidence Fixture")
                .put("format", "Vinyl").put("wish", true));
        long other = appStore.save(new JSONObject().put("artist", "Different").put("title", "Do Not Show Fixture"));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            waitForText(scenario, "Do Not Show Fixture");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                android.widget.EditText query = inputField(root);
                assertNotNull(query);
                query.setText("tupac evidnce");
            });
            waitForText(scenario, "Evidence Fixture");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                assertFalse(containsText(root, "Do Not Show Fixture"));
                View toggle = textView(root, "Cover-Raster");
                assertNotNull(toggle);
                assertTrue(toggle.performClick());
            });
            waitForText(scenario, "Evidence Fixture");
            scenario.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                assertFalse(containsText(root, "Do Not Show Fixture"));
                View toggle = textView(root, "Liste anzeigen");
                assertNotNull(toggle);
                toggle.performClick();
            });
        } finally {
            appStore.delete(wanted);
            appStore.delete(other);
        }
    }

    private static void waitForText(ActivityScenario<MainActivity> scenario, String expected) {
        long deadline = SystemClock.elapsedRealtime() + 8_000;
        java.util.concurrent.atomic.AtomicBoolean found = new java.util.concurrent.atomic.AtomicBoolean();
        do {
            scenario.onActivity(activity -> found.set(containsText(activity.findViewById(android.R.id.content), expected)));
            if (found.get()) return;
            SystemClock.sleep(120);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Text not shown: " + expected);
    }

    private static android.widget.EditText inputField(View view) {
        if (view instanceof android.widget.EditText) return (android.widget.EditText) view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                android.widget.EditText found = inputField(group.getChildAt(i));
                if (found != null) return found;
            }
        }
        return null;
    }

    private static View textView(View view, String text) {
        if (view instanceof TextView && text.contentEquals(((TextView) view).getText())) return view;
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                View found = textView(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    private static boolean containsText(View view,String expected) {
        if(view instanceof TextView && expected.contentEquals(((TextView)view).getText()))return true;
        if(view instanceof ViewGroup) {
            ViewGroup group=(ViewGroup)view;
            for(int i=0;i<group.getChildCount();i++)if(containsText(group.getChildAt(i),expected))return true;
        }
        return false;
    }

    private static void shell(String command) throws Exception {
        try(ParcelFileDescriptor fd=InstrumentationRegistry.getInstrumentation().getUiAutomation().executeShellCommand(command);
            java.io.InputStream in=new ParcelFileDescriptor.AutoCloseInputStream(fd)) {
            byte[] discard=new byte[512];
            while(in.read(discard)!=-1) { }
        }
    }

    @Test public void workManagerProcessesAnAlbumJobWithScreenOffAndNoActivity() throws Exception {
        VaultStore appStore=new VaultStore(context);
        String fixture="Fixture "+System.nanoTime();
        long album=appStore.save(new JSONObject().put("artist",fixture).put("title","Android fixture"));
        PowerManager power=context.getSystemService(PowerManager.class);
        try {
            shell("input keyevent KEYCODE_SLEEP");
            long deadline=SystemClock.elapsedRealtime()+10_000;
            while(power.isInteractive()&&SystemClock.elapsedRealtime()<deadline) SystemClock.sleep(200);
            assertFalse("Unable to turn emulator screen off",power.isInteractive());
            long id=VaultJobs.add(context,fixture,"Android fixture");
            deadline=SystemClock.elapsedRealtime()+45_000;
            JSONObject job=appStore.readJob(id);
            while(!"duplicate".equals(job.optString("status"))&&SystemClock.elapsedRealtime()<deadline) {
                SystemClock.sleep(300);
                job=appStore.readJob(id);
            }
            assertEquals("duplicate",job.getString("status"));
            assertFalse("Screen woke while job was running",power.isInteractive());
        } finally {
            shell("input keyevent KEYCODE_WAKEUP");
            appStore.delete(album);
        }
    }

    @Test public void persistentQueueDrainsMoreThanOneAndroidSchedulerWindowWithScreenOff() throws Exception {
        VaultStore appStore = new VaultStore(context);
        String fixture = "Queue fixture " + System.nanoTime();
        long[] ids = new long[36], albums = new long[ids.length];
        PowerManager power = context.getSystemService(PowerManager.class);
        try {
            for (int i = 0; i < ids.length; i++) {
                String title = "Fixture " + i;
                albums[i] = appStore.save(new JSONObject().put("artist", fixture).put("title", title));
                ids[i] = appStore.queue(0, fixture, title);
            }
            shell("input keyevent KEYCODE_SLEEP");
            long screenDeadline = SystemClock.elapsedRealtime() + 10_000;
            while (power.isInteractive() && SystemClock.elapsedRealtime() < screenDeadline) SystemClock.sleep(150);
            assertFalse(power.isInteractive());
            VaultJobs.schedule(context);
            long deadline = SystemClock.elapsedRealtime() + 45_000;
            while (SystemClock.elapsedRealtime() < deadline
                    && !"duplicate".equals(appStore.readJob(ids[ids.length - 1]).optString("status"))) SystemClock.sleep(200);
            for (long id : ids) assertEquals("duplicate", appStore.readJob(id).optString("status"));
            assertFalse(power.isInteractive());
        } finally {
            shell("input keyevent KEYCODE_WAKEUP");
            for (long album : albums) if (album > 0) appStore.delete(album);
        }
    }

    @Test public void retryWaitDoesNotBlockFreshJobsAndInterruptedJobsKeepTheirAttempt() throws Exception {
        long retry = store.queue(0, "Held", "Retry fixture");
        assertTrue(store.begin(retry));
        store.state(retry, "retry", "Provider paused", false);
        long fresh = store.queue(0, "New", "Fresh fixture");
        long running = store.queue(0, "Interrupted", "Resume fixture");
        assertTrue(store.begin(running));
        store.recoverInterrupted();
        assertEquals(0, store.readJob(running).getInt("attempts"));
        assertEquals("pending", store.readJob(running).getString("status"));
        long now = System.currentTimeMillis();
        QueueWorker.Plan first = QueueWorker.plan(store.queueEntries(), now, 3);
        assertEquals(java.util.Arrays.asList(fresh, running), first.ready());
        assertTrue(first.delayMs() > 0 && first.delayMs() <= 60_000);
        assertTrue(QueueWorker.plan(store.queueEntries(), now + 61_000, 3).ready().contains(retry));
    }

    @Test public void userStartsExplicitLongRunFromVisibleActivity() throws Exception {
        VaultStore appStore = new VaultStore(context);
        String fixture = "Long run fixture " + System.nanoTime();
        long[] ids = new long[24], albums = new long[ids.length];
        PowerManager power = context.getSystemService(PowerManager.class);
        android.content.pm.ServiceInfo service = context.getPackageManager().getServiceInfo(
                new android.content.ComponentName(context, QueueForegroundService.class), 0);
        assertFalse(service.exported);
        if (android.os.Build.VERSION.SDK_INT >= 29) assertEquals(
                android.content.pm.ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC, service.getForegroundServiceType());
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            for (int i = 0; i < ids.length; i++) {
                String title = "Fixture " + i;
                albums[i] = appStore.save(new JSONObject().put("artist", fixture).put("title", title));
                ids[i] = appStore.queue(0, fixture, title);
            }
            scenario.onActivity(QueueForegroundService::start);
            shell("input keyevent KEYCODE_SLEEP");
            long screenDeadline = SystemClock.elapsedRealtime() + 10_000;
            while (power.isInteractive() && SystemClock.elapsedRealtime() < screenDeadline) SystemClock.sleep(150);
            assertFalse(power.isInteractive());
            long deadline = SystemClock.elapsedRealtime() + 45_000;
            while (SystemClock.elapsedRealtime() < deadline
                    && !"duplicate".equals(appStore.readJob(ids[ids.length - 1]).optString("status"))) SystemClock.sleep(200);
            for (long id : ids) assertEquals("duplicate", appStore.readJob(id).optString("status"));
        } finally {
            QueueForegroundService.stop(context);
            shell("input keyevent KEYCODE_WAKEUP");
            for (long album : albums) if (album > 0) appStore.delete(album);
        }
    }

    @Test public void importsLegacyArrayAndEnvelopeWithoutOverwriting() throws Exception {
        String legacy="{\"version\":1,\"albums\":[{\"id\":\"old-1\",\"artist\":\"Nas\",\"title\":\"Illmatic\",\"format\":\"CD\",\"year\":\"1994\",\"tracks\":\"N.Y. State of Mind\",\"favorite\":true}]}";
        assertEquals(1,store.importJson(legacy).getInt("added"));
        assertEquals(1,store.importJson("[{\"artist\":\"nas\",\"title\":\"illmatic\",\"format\":\"cd\",\"year\":\"2026\"}]").getInt("duplicates"));
        assertEquals(2,store.importJson("[null,{\"title\":\"orphan\"}]").getInt("invalid"));
        assertEquals("1994",store.albums().get(0).getString("year"));
        assertTrue(store.albums().get(0).getBoolean("favorite"));
        assertEquals("N.Y. State of Mind",new JSONObject(store.exportJson()).getJSONArray("albums").getJSONObject(0).getString("tracks"));
        try { store.importJson("{\"albums\":[]} extra"); fail(); }
        catch(IllegalArgumentException expected) { assertEquals(1,store.albums().size()); }
    }

    @Test public void workerPersistsRetryAndPartialMatchThenCreatesAlbumExactlyOnce() throws Exception {
        long id=store.queue(0,"Nas","Illmatic");
        assertEquals(id,store.queue(0,"NAS","illmatic"));
        assertEquals(ListenableWorker.Result.retry(),AlbumWorker.process(store,id,(a,t)->
                new JSONObject("{\"year\":\"1994\",\"retry\":true}"),()->false));
        assertEquals(0,store.albums().size());
        store.closeForTest();
        store=new VaultStore(context,DB);
        assertEquals("retry",store.readJob(id).getString("status"));
        assertEquals(1,store.readJob(id).getInt("attempts"));
        assertEquals(ListenableWorker.Result.retry(),AlbumWorker.process(store,id,(a,t)->{
            throw new IOException("fixture outage");
        },()->false));
        assertEquals(ListenableWorker.Result.success(),AlbumWorker.process(store,id,(a,t)->
                new JSONObject("{\"label\":\"Columbia\",\"format\":\"CD\"}"),()->false));
        assertEquals(ListenableWorker.Result.success(),AlbumWorker.process(store,id,(a,t)->{
            fail("Terminal work must not look up again"); return null;
        },()->false));
        assertEquals(1,store.albums().size());
        assertEquals("1994",store.albums().get(0).getString("year"));
        assertEquals("Columbia",store.albums().get(0).getString("label"));
        assertEquals("complete",store.readJob(id).getString("status"));
        assertEquals(3,store.readJob(id).getInt("attempts"));
    }

    @Test public void updatesOnlyMissingFieldsAndMergesPartialUserEdits() throws Exception {
        long album=store.save(new JSONObject("{\"artist\":\"Nas\",\"title\":\"Illmatic\",\"year\":\"1994\",\"format\":\"Vinyl\"}"));
        long job=store.queue(album,"Nas","Illmatic");
        AlbumWorker.process(store,job,(a,t)->new JSONObject("{\"year\":\"2000\",\"format\":\"CD\",\"label\":\"Columbia\"}"),()->false);
        store.save(new JSONObject().put("id",album).put("notes","Erstpressung"));
        JSONObject saved=store.album(album);
        assertEquals("1994",saved.getString("year"));
        assertEquals("Vinyl",saved.getString("format"));
        assertEquals("Columbia",saved.getString("label"));
        assertEquals("Erstpressung",saved.getString("notes"));
    }

    @Test public void reportsWholeQueueAndShowsOldRunningJobsBeforeTheListLimit() throws Exception {
        VaultStore.JobSnapshot empty = store.jobSnapshot();
        assertEquals(0, empty.total());
        assertEquals(0, empty.open());
        assertTrue(empty.details().isEmpty());

        long oldest = store.queue(0, "Fixture", "Oldest");
        long retry = store.queue(0, "Fixture", "Retry");
        for (int i = 0; i < 250; i++) store.queue(0, "Fixture", "Album " + i);
        assertTrue(store.begin(oldest));
        store.state(retry, "retry", "Fixture temporary failure", false);

        VaultStore.JobSnapshot active = store.jobSnapshot();
        assertEquals(252, active.total());
        assertEquals(252, active.open());
        assertEquals(VaultStore.JOB_DETAIL_LIMIT, active.details().size());
        assertEquals(oldest, active.details().get(0).getLong("id"));
        assertEquals("running", active.details().get(0).getString("status"));
        assertEquals(retry, active.details().get(1).getLong("id"));

        store.state(oldest, "complete", "Fixture success", true);
        VaultStore.JobSnapshot after = store.jobSnapshot();
        assertEquals(252, after.total());
        assertEquals(251, after.open());
        assertEquals(retry, after.details().get(0).getLong("id"));
        assertNotEquals(active.fingerprint(), after.fingerprint());
    }

    @Test public void recordsAddedFieldsAcrossRetriesAndSeparatesUnchangedAlbums() throws Exception {
        long album = store.save(new JSONObject().put("artist", "Fixture").put("title", "Changed").put("year", "2000"));
        long job = store.queue(album, "Fixture", "Changed");
        assertEquals(ListenableWorker.Result.retry(), AlbumWorker.process(store, job, (a, t) ->
                new JSONObject().put("format", "Vinyl").put("retry", true), () -> false));
        assertEquals("Vinyl", store.album(album).getString("format"));
        assertTrue(store.readJob(job).getString("message").contains("Format"));
        assertEquals(ListenableWorker.Result.success(), AlbumWorker.process(store, job, (a, t) -> {
            assertEquals("", store.readJob(job).getString("message"));
            return new JSONObject().put("tracks", new org.json.JSONArray().put("First Track"));
        }, () -> false));
        assertEquals("enriched", store.readJob(job).getString("status"));
        assertTrue(store.readJob(job).getString("message").contains("Format, Titelliste"));
        assertEquals("2000", store.album(album).getString("year"));
        long same = store.queue(album, "Fixture", "Changed");
        AlbumWorker.process(store, same, (a, t) -> new JSONObject().put("format", "Vinyl"), () -> false);
        assertEquals("unchanged", store.readJob(same).getString("status"));
        assertEquals(1, store.jobSnapshot().enriched());
        assertEquals(1, store.jobSnapshot().unchanged());
        assertEquals(2, store.recentResults().size());
    }

    @Test public void selectedEditionBarcodeSurvivesJsonAndWishlistMove() throws Exception {
        long id = store.save(new JSONObject().put("artist", "Fixture").put("title", "Edition")
                .put("barcode", "0075678268417").put("pressing", "US · 1994").put("wish", true)
                .put("notes", "Keep this"));
        store.save(new JSONObject().put("id", id).put("wish", false));
        JSONObject album = new JSONObject(store.exportJson()).getJSONArray("albums").getJSONObject(0);
        assertEquals("0075678268417", album.getString("barcode"));
        assertEquals("US · 1994", album.getString("pressing"));
        assertEquals("Keep this", album.getString("notes"));
        assertFalse(album.getBoolean("wish"));
    }

    @Test public void cancellingIsPersistentAndLateResultsCannotSaveOrRequeueAnAlbum() throws Exception {
        long album = store.save(new JSONObject().put("artist", "Cancel fixture").put("title", "Owned")
                .put("year", "1994").put("notes", "Keep"));
        long active = store.queue(album, "Cancel fixture", "Owned");
        assertTrue(store.begin(active));
        JSONObject stale = store.readJob(active);
        long waiting = store.queue(0, "Cancel fixture", "Waiting");
        long retry = store.queue(0, "Cancel fixture", "Retry");
        store.state(retry, "retry", "Provider paused", false);
        long done = store.queue(0, "Cancel fixture", "Already finished");
        store.state(done, "complete", "Completed", true);

        assertEquals(java.util.Collections.singletonList(active), store.cancelOpen(active));
        assertEquals(2, store.jobSnapshot().open());
        store.finish(stale, new JSONObject().put("label", "Must not be applied"), true);
        assertFalse(store.album(album).has("label"));
        assertEquals("1994", store.album(album).getString("year"));
        assertEquals("Keep", store.album(album).getString("notes"));
        assertEquals("cancelled", store.readJob(active).getString("status"));

        assertEquals(2, store.cancelOpen(0).size());
        store.closeForTest();
        store = new VaultStore(context, DB);
        assertEquals(0, store.jobSnapshot().open());
        assertEquals(3, store.jobSnapshot().cancelled());
        assertTrue(store.queueEntries().isEmpty());
        assertFalse(store.begin(waiting));
        assertFalse(store.begin(retry));
        assertEquals("complete", store.readJob(done).getString("status"));
        long newJob = store.queue(0, "Cancel fixture", "Waiting");
        assertNotEquals(waiting, newJob);
        assertEquals("pending", store.readJob(newJob).getString("status"));
    }

    @Test public void abortAfterFetchingNeverCreatesANewAlbum() throws Exception {
        long id = store.queue(0, "Cancel fixture", "Never added");
        AlbumWorker.process(store, id, (artist, title) -> {
            assertEquals(1, store.cancelOpen(id).size());
            return new JSONObject().put("year", "1996");
        }, () -> false);
        assertTrue(store.albums().isEmpty());
        assertEquals("cancelled", store.readJob(id).getString("status"));
    }

    @Test public void terminalNoMatchDoesNotCreateAnAlbum() throws Exception {
        long job=store.queue(0,"No Example","Nothing");
        AlbumWorker.process(store,job,(a,t)->null,()->false);
        assertEquals(0,store.albums().size());
        assertEquals("not_found",store.readJob(job).getString("status"));
    }
}
