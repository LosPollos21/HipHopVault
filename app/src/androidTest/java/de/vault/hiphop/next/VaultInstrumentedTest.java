package de.vault.hiphop.next;

import static org.junit.Assert.*;
import android.app.UiAutomation;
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
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.ViewGroup;
import android.widget.TextView;
import android.widget.GridView;
import android.widget.ImageView;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.work.ListenableWorker;
import org.json.JSONArray;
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
        // Keep these scenarios independent now that collection filters persist across launches.
        String prefs = new android.content.ComponentName(context, MainActivity.class).getShortClassName();
        if (prefs.startsWith(".")) prefs = prefs.substring(1);
        context.getSharedPreferences(prefs, Context.MODE_PRIVATE).edit()
                .remove("albumFilter").remove("coverGrid").remove("albumSort").commit();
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
                assertTrue(containsText(content,"Kategorien ▾"));
                for (String action : new String[]{"+  Album finden", "Album finden", "Barcode", "Aufträge", "Neues Album"}) {
                    assertFalse("Unexpected action on the home screen: " + action, containsText(content, action));
                }
            });
        }
    }

    @Test public void albumToolsOpenFromTheCategoryDropdownWithoutChangingTheFilter() throws Exception {
        android.app.Instrumentation runner = InstrumentationRegistry.getInstrumentation();
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            UiAutomation ui = runner.getUiAutomation();
            tapWindowText(ui, "Kategorien ▾", false);
            tapWindowText(ui, "Wunschliste", false);
            waitForText(scenario, "Wunschliste ▾");
            String[][] routes = {
                {"Manuell anlegen", "Album manuell hinzufügen", "Abbrechen"},
                {"Album finden", "Album online finden", "Abbrechen"},
                {"Barcode", "Barcode suchen", "Abbrechen"},
                {"Aufträge", "Hintergrundaufträge", ""},
                {"Sammlung ergänzen", "Sammlung ergänzen", "Abbrechen"}
            };
            for (String[] route : routes) {
                tapWindowText(ui, "Wunschliste ▾", false);
                tapWindowText(ui, "Neues Album", false);
                tapWindowText(ui, route[0] + ",", true);
                awaitWindowText(ui, route[1], false);
                if (route[2].isEmpty()) shell("input keyevent KEYCODE_BACK");
                else tapWindowText(ui, route[2], false);
                waitForText(scenario, "Wunschliste ▾");
            }
        }
    }

    @Test public void barcodeFindsSavedEditionLocallyAndManualEntryKeepsDigits() throws Exception {
        VaultStore appStore = new VaultStore(context);
        String upc = "012345678905";
        long album = appStore.save(new JSONObject().put("artist", "Barcode Fixture")
                .put("title", "Offline Match").put("barcode", "0" + upc));
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            UiAutomation ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            waitForText(scenario, "Offline Match");
            scenario.onActivity(activity -> activity.onActivityResult(MainActivity.BARCODE,
                    android.app.Activity.RESULT_OK, new Intent().putExtra(BarcodeScannerActivity.EXTRA_BARCODE, upc)));
            awaitWindowText(ui, "In deiner Sammlung gefunden", false);
            awaitWindowText(ui, "Barcode Fixture · Offline Match", true);
            // Android may render ß as SS in the all-caps dialog button.
            shell("input keyevent KEYCODE_BACK");

            openBarcodeDialog(ui);
            enterBarcode(ui, upc);
            tapWindowText(ui, "Manuell anlegen", false);
            awaitWindowText(ui, "Album manuell hinzufügen", false);
            awaitWindowText(ui, "Barcode übernommen: " + upc, false);
            tapWindowText(ui, "Abbrechen", false);
        } finally {
            appStore.delete(album);
            appStore.closeForTest();
        }
    }

    @Test public void exactScanSavesOnceAndQueuesMatchingTracksAndCover() throws Exception {
        String code = "012345678905";
        String release = "10000000-0000-0000-0000-000000000001";
        JSONObject candidate = new JSONObject().put("artist", "Barcode Fixture").put("title", "Exact Pressing")
                .put("barcode", "0" + code).put("musicBrainzReleaseId", release);
        assertThrows(IllegalArgumentException.class, () -> store.saveScanned("4006381333931", candidate));
        VaultStore.ScannedAlbum saved = store.saveScanned(code, candidate);
        assertTrue(saved.added());
        assertEquals(code, store.album(saved.albumId()).getString("barcode"));
        assertFalse(store.saveScanned("0" + code, candidate).added());
        assertEquals(1, store.albums().size());
        long job = store.queue(saved.albumId(), "Barcode Fixture", "Exact Pressing");
        assertEquals(1, store.queueEntries().size());
        JSONObject detail = new JSONObject().put("id", release).put("barcode", code).put("date", "1998-01-02")
                .put("media", new JSONArray().put(new JSONObject().put("format", "CD").put("tracks",
                        new JSONArray().put(new JSONObject().put("title", "Exact Track")))));
        Metadata.CatalogRequest response = (url, token) -> {
            if (url.startsWith("https://musicbrainz.org/ws/2/release/" + release + "?")) return detail;
            assertEquals("https://coverartarchive.org/release/" + release, url);
            return new JSONObject().put("images", new JSONArray().put(new JSONObject().put("front", true)
                    .put("thumbnails", new JSONObject().put("1200", "https://archive.org/exact.jpg"))));
        };
        AlbumWorker.process(store, job, (artist, title) ->
                QueueWorker.lookupAlbum(store.album(saved.albumId()), artist, title, "", null, response), () -> false);
        JSONObject filled = store.album(saved.albumId());
        assertEquals("Exact Track", filled.getJSONArray("tracks").getString(0));
        assertEquals("https://archive.org/exact.jpg", filled.getString("cover"));
        assertEquals("1998", filled.getString("year"));
        assertEquals("enriched", store.readJob(job).getString("status"));
        assertFalse(store.exportJson().contains("_scanEdition"));
    }

    @Test public void scanningDoesNotOverwriteAnExistingManuallyCorrectedEntry() throws Exception {
        String code = "012345678905";
        long original = store.save(new JSONObject().put("artist", "Existing").put("title", "Manually corrected")
                .put("barcode", code).put("cover", "https://archive.org/mycover.jpg"));
        VaultStore.ScannedAlbum result = store.saveScanned("0" + code, new JSONObject()
                .put("artist", "Different artist").put("title", "Different release")
                .put("barcode", "0" + code).put("discogsReleaseId", 42));
        assertFalse(result.added());
        assertEquals(original, result.albumId());
        assertEquals("https://archive.org/mycover.jpg", store.album(original).getString("cover"));
        assertTrue(store.queueEntries().isEmpty());
    }

    private static void openBarcodeDialog(UiAutomation ui) {
        tapWindowText(ui, "Kategorien ▾", false);
        tapWindowText(ui, "Neues Album", false);
        tapWindowText(ui, "Barcode,", true);
        awaitWindowText(ui, "Barcode suchen", false);
    }

    private static void enterBarcode(UiAutomation ui, String barcode) {
        java.util.ArrayDeque<AccessibilityNodeInfo> nodes = new java.util.ArrayDeque<>();
        nodes.add(ui.getRootInActiveWindow());
        AccessibilityNodeInfo input = null;
        while (!nodes.isEmpty()) {
            AccessibilityNodeInfo node = nodes.removeFirst();
            if ("android.widget.EditText".contentEquals(node.getClassName()) && node.isVisibleToUser()
                    && "EAN / UPC".contentEquals(node.getHintText() == null ? "" : node.getHintText())) {
                input = node;
                break;
            }
            for (int j = 0; j < node.getChildCount(); j++) {
                AccessibilityNodeInfo child = node.getChild(j);
                if (child != null) nodes.add(child);
            }
        }
        assertNotNull("EAN / UPC editor", input);
        android.os.Bundle args = new android.os.Bundle();
        args.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, barcode);
        assertTrue(input.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args));
        awaitWindowText(ui, barcode, false);
    }

    private static AccessibilityNodeInfo windowText(UiAutomation ui, String expected, boolean prefix) {
        AccessibilityNodeInfo root = ui.getRootInActiveWindow();
        if (root == null) return null;
        // A custom card's accessible text is supplied by its delegate, not by a TextView.
        java.util.ArrayDeque<AccessibilityNodeInfo> queue = new java.util.ArrayDeque<>();
        queue.add(root);
        while (!queue.isEmpty()) {
            AccessibilityNodeInfo candidate = queue.removeFirst();
            CharSequence actual = candidate.getText();
            if (candidate.isVisibleToUser() && actual != null
                    && (prefix ? actual.toString().startsWith(expected) : expected.equalsIgnoreCase(actual.toString()))) {
                return candidate;
            }
            for (int i = 0; i < candidate.getChildCount(); i++) {
                AccessibilityNodeInfo child = candidate.getChild(i);
                if (child != null) queue.addLast(child);
            }
        }
        return null;
    }

    private static AccessibilityNodeInfo awaitWindowText(UiAutomation ui, String expected, boolean prefix) {
        long deadline = SystemClock.elapsedRealtime() + 8_000;
        do {
            AccessibilityNodeInfo match = windowText(ui, expected, prefix);
            if (match != null) return match;
            SystemClock.sleep(120);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Text not shown in window: " + expected);
    }

    private static void tapWindowText(UiAutomation ui, String expected, boolean prefix) {
        AccessibilityNodeInfo node = awaitWindowText(ui, expected, prefix);
        while (node != null && !node.isClickable()) node = node.getParent();
        assertNotNull("No tappable element for " + expected, node);
        assertTrue("Cannot tap " + expected, node.performAction(AccessibilityNodeInfo.ACTION_CLICK));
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

    @Test public void filtersByFormatAndRemembersTheSquareCoverViewOnRelaunch() throws Exception {
        VaultStore appStore = new VaultStore(context);
        long vinyl = appStore.save(new JSONObject().put("artist", "Format Fixture").put("title", "Record Fixture")
                .put("format", "Vinyl").put("pressing", "First Pressing").put("tracks", "Intro Fixture"));
        long cd = appStore.save(new JSONObject().put("artist", "Format Fixture").put("title", "Disc Fixture")
                .put("format", "CD"));
        try {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                waitForText(scenario, "Disc Fixture");
                tapQuickFilter(scenario, "Vinyl");
                waitForText(scenario, "Record Fixture");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertFalse(containsText(root, "Disc Fixture"));
                    assertTrue(textView(root, "Cover-Raster").performClick());
                });
            }
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                waitForText(scenario, "Record Fixture");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertFalse(containsText(root, "Disc Fixture"));
                    assertTrue(textView(root, "Vinyl").isSelected());
                    assertNotNull(textView(root, "Liste anzeigen"));
                    GridView grid = findByClass(root, GridView.class);
                    assertNotNull(grid);
                    assertEquals(2, grid.getNumColumns());
                    ImageView cover = findByClass(grid.getChildAt(0), ImageView.class);
                    assertNotNull(cover);
                    assertTrue(cover.getWidth() > 0);
                    assertEquals(cover.getWidth(), cover.getHeight());
                    int position = grid.getFirstVisiblePosition();
                    assertTrue(grid.performItemClick(grid.getChildAt(0), position, grid.getItemIdAtPosition(position)));
                });
                UiAutomation ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
                awaitWindowText(ui, "First Pressing", false);
                awaitWindowText(ui, "Intro Fixture", false);
                awaitWindowText(ui, "Bearbeiten", false);
                shell("input keyevent KEYCODE_BACK");
                waitForText(scenario, "Record Fixture");
                tapQuickFilter(scenario, "CD");
                waitForText(scenario, "Disc Fixture");
                scenario.onActivity(activity ->
                        assertFalse(containsText(activity.findViewById(android.R.id.content), "Record Fixture")));
                tapQuickFilter(scenario, "Alle");
                waitForText(scenario, "Record Fixture");
            }
        } finally {
            appStore.delete(vinyl);
            appStore.delete(cd);
        }
    }

    @Test public void keepsPlaceWhenClosingAlbumAndRecreatingCollection() throws Exception {
        VaultStore appStore = new VaultStore(context);
        long[] seeded = new long[24];
        try {
            for (int i = 0; i < seeded.length; i++) {
                seeded[i] = appStore.save(new JSONObject().put("artist", "Shelf Position Fixture")
                        .put("title", "Shelf Position " + i).put("format", "Vinyl"));
            }
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                waitForText(scenario, "Shelf Position 23");
                java.util.concurrent.atomic.AtomicReference<String> title = new java.util.concurrent.atomic.AtomicReference<>();
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    inputField(root).setText("Shelf Position Fixture");
                    GridView grid = findByClass(root, GridView.class);
                    title.set(((JSONObject) grid.getItemAtPosition(8)).optString("title"));
                    grid.smoothScrollToPositionFromTop(8, 0, 180);
                });
                awaitNearTop(scenario, title.get());
                // Android's smooth scroll may leave a sliver of the preceding row visible.
                // Track the actual first row and offset, not the requested test target.
                java.util.concurrent.atomic.AtomicReference<String> firstTitle = new java.util.concurrent.atomic.AtomicReference<>();
                java.util.concurrent.atomic.AtomicInteger firstTop = new java.util.concurrent.atomic.AtomicInteger();
                scenario.onActivity(activity -> {
                    GridView grid = findByClass(activity.findViewById(android.R.id.content), GridView.class);
                    int first = grid.getFirstVisiblePosition();
                    assertTrue("The collection must have scrolled", first >= 7);
                    firstTitle.set(((JSONObject) grid.getItemAtPosition(first)).optString("title"));
                    firstTop.set(grid.getChildAt(0).getTop());
                    assertTrue(grid.performItemClick(grid.getChildAt(8 - first), 8, grid.getItemIdAtPosition(8)));
                });
                UiAutomation ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
                awaitWindowText(ui, "Bearbeiten", false);
                shell("input keyevent KEYCODE_BACK");
                waitForText(scenario, title.get());
                scenario.onActivity(activity -> {
                    GridView grid = findByClass(activity.findViewById(android.R.id.content), GridView.class);
                    JSONObject first = (JSONObject) grid.getItemAtPosition(grid.getFirstVisiblePosition());
                    assertEquals(firstTitle.get(), first.optString("title"));
                    assertEquals(firstTop.get(), grid.getChildAt(0).getTop());
                });
                scenario.recreate();
                // Recreated layouts can round the scroll offset to the nearest visible row.
                awaitNearTop(scenario, title.get());
            }
        } finally {
            for (long id : seeded) if (id != 0) appStore.delete(id);
        }
    }

    private static void awaitNearTop(ActivityScenario<MainActivity> scenario, String title) {
        long deadline = SystemClock.elapsedRealtime() + 8_000;
        java.util.concurrent.atomic.AtomicBoolean nearTop = new java.util.concurrent.atomic.AtomicBoolean();
        do {
            scenario.onActivity(activity -> {
                GridView grid = findByClass(activity.findViewById(android.R.id.content), GridView.class);
                int first = grid.getFirstVisiblePosition();
                nearTop.set(false);
                for (int i = 0; i < Math.min(2, grid.getChildCount()); i++) {
                    JSONObject item = (JSONObject) grid.getItemAtPosition(first + i);
                    if (item != null && title.equals(item.optString("title"))) nearTop.set(true);
                }
            });
            if (nearTop.get()) {
                // Let the final few animation frames settle before measuring or opening the row.
                SystemClock.sleep(350);
                return;
            }
            SystemClock.sleep(120);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Album did not return near the top: " + title);
    }

    private static void tapQuickFilter(ActivityScenario<MainActivity> scenario, String name) {
        scenario.onActivity(activity -> {
            View button = textView(activity.findViewById(android.R.id.content), name);
            assertNotNull(button);
            assertTrue(button.performClick());
        });
    }

    private static <T extends View> T findByClass(View view, Class<T> type) {
        if (type.isInstance(view)) return type.cast(view);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                T match = findByClass(group.getChildAt(i), type);
                if (match != null) return match;
            }
        }
        return null;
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

    @Test public void largeBackupRoundTripsThroughAndroidDownloadsWithLocalCovers() throws Exception {
        if (android.os.Build.VERSION.SDK_INT < 29) {
            org.junit.Assume.assumeTrue("Android Downloads provider requires API 29", false);
            return;
        }
        char[] pixels = new char[650_000];
        java.util.Arrays.fill(pixels, 'A');
        String cover = "data:image/jpeg;base64," + new String(pixels);
        for (int i = 0; i < 80; i++)
            store.save(new JSONObject().put("artist", "Export Fixture").put("title", "Übung " + i)
                    .put("format", "Vinyl").put("cover", cover).put("notes", "Line 1\nLine 2")
                    .put("tracks", new JSONArray().put("Intro").put("Titelliste")));
        android.content.ContentResolver resolver = context.getContentResolver();
        android.content.ContentValues values = new android.content.ContentValues();
        values.put(android.provider.MediaStore.MediaColumns.DISPLAY_NAME,
                "Vault-backup-test-" + SystemClock.elapsedRealtime() + ".json");
        values.put(android.provider.MediaStore.MediaColumns.MIME_TYPE, "application/json");
        values.put(android.provider.MediaStore.MediaColumns.IS_PENDING, 1);
        android.net.Uri uri = resolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        assertNotNull(uri);
        String restoreDb = "backup-restore-test.db";
        context.deleteDatabase(restoreDb);
        VaultStore restore = new VaultStore(context, restoreDb);
        try {
            assertEquals(80, VaultBackup.exportTo(store, context.getCacheDir(), resolver, uri));
            try (ParcelFileDescriptor file = resolver.openFileDescriptor(uri, "r")) {
                assertNotNull(file);
                assertTrue(file.getStatSize() > 48L * 1024 * 1024);
            }
            try (java.io.InputStream input = resolver.openInputStream(uri)) {
                JSONObject result = restore.readBackup(new java.io.InputStreamReader(input,
                        java.nio.charset.StandardCharsets.UTF_8));
                assertEquals(80, result.getInt("added"));
                assertEquals(0, result.getInt("invalid"));
            }
            JSONObject lastInExport = restore.album(80);
            assertEquals("Übung 0", lastInExport.getString("title"));
            assertEquals(cover, lastInExport.getString("cover"));
            assertEquals("Line 1\nLine 2", lastInExport.getString("notes"));
            assertEquals("Titelliste", lastInExport.getJSONArray("tracks").getString(1));
            assertEquals(cover, store.album(1).getString("cover"));
        } finally {
            restore.closeForTest();
            context.deleteDatabase(restoreDb);
            resolver.delete(uri, null, null);
        }
    }

    @Test public void malformedStreamRollsBackWithoutChangingTheCollection() throws Exception {
        long intact = store.save(new JSONObject().put("artist", "Keep").put("title", "Original"));
        assertThrows(IllegalArgumentException.class, () -> store.importJson(
                "{\"albums\":[{\"artist\":\"Test\",\"title\":\"Do not keep\"}]} trailing"));
        assertEquals(1, store.albums().size());
        assertEquals("Original", store.album(intact).getString("title"));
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

    @Test public void onlyLocallyValidatedCoverIdentitySurvivesPersistence() throws Exception {
        String release = "00000000-0000-0000-0000-000000000001";
        long album = store.save(new JSONObject().put("artist", "Fixture").put("title", "Verified").put("format", "CD"));
        long job = store.queue(album, "Fixture", "Verified");
        AlbumWorker.process(store, job, (artist, title) -> new JSONObject().put("source", "MusicBrainz")
                .put("format", "CD").put("musicBrainzReleaseId", release), () -> false);
        JSONObject verified = store.album(album);
        assertEquals(Metadata.coverIdentity(verified), verified.getString("_mbIdentity"));
        store.save(new JSONObject().put("id", album).put("notes", "Keep"));
        assertTrue(store.album(album).has("_mbIdentity"));
        store.save(new JSONObject().put("id", album).put("title", "Edited"));
        assertFalse(store.album(album).has("_mbIdentity"));

        verified.put("title", "Imported").put("_mbIdentity", Metadata.coverIdentity(verified));
        assertEquals(1, store.importJson(new org.json.JSONArray().put(verified).toString()).getInt("added"));
        for (JSONObject row : store.albums()) assertFalse(row.has("_mbIdentity"));
    }

    @Test public void fasterLanesSaveUsefulPartialResultsWhileOneCatalogCallStalls() throws Exception {
        String baselineDb = "instrumentation-baseline-213.db";
        context.deleteDatabase(baselineDb);
        VaultStore before = new VaultStore(context, baselineDb);
        var controllers = java.util.concurrent.Executors.newFixedThreadPool(2);
        var oldLanes = java.util.concurrent.Executors.newFixedThreadPool(3);
        var blocked = new java.util.concurrent.CountDownLatch(1);
        var bothSlowCallsStarted = new java.util.concurrent.CountDownLatch(2);
        try {
            long[] oldJobs = seedBenchmark(before);
            seedBenchmark(store);
            long start = SystemClock.elapsedRealtime();
            java.util.concurrent.Future<?> legacy = controllers.submit(() -> {
                // Pinned 2.1.3 scheduler: all three responses must finish before the next group starts.
                for (int i = 0; i < oldJobs.length; i += 3) {
                    var batch = new java.util.ArrayList<java.util.concurrent.Callable<Void>>();
                    for (int j = i; j < Math.min(i + 3, oldJobs.length); j++) {
                        long id = oldJobs[j];
                        batch.add(() -> {
                            AlbumWorker.process(before, id, (artist, title) ->
                                    fixtureLookup(before, id, artist, title, bothSlowCallsStarted, blocked), () -> false);
                            return null;
                        });
                    }
                    for (var result : oldLanes.invokeAll(batch)) result.get();
                }
                return null;
            });
            java.util.concurrent.Future<?> fixed = controllers.submit(() -> {
                QueueWorker.drain(store, () -> false, start + 75_000, null,
                        (id, artist, title, call) -> fixtureLookup(store, id, artist, title, bothSlowCallsStarted, blocked));
                return null;
            });
            assertTrue(bothSlowCallsStarted.await(10, java.util.concurrent.TimeUnit.SECONDS));
            long firstOld = 0, firstNew = 0;
            while (SystemClock.elapsedRealtime() - start < 60_000) {
                if (firstOld == 0 && improved(before) > 0) firstOld = SystemClock.elapsedRealtime() - start;
                if (firstNew == 0 && improved(store) > 0) firstNew = SystemClock.elapsedRealtime() - start;
                SystemClock.sleep(120);
            }
            int oldImproved = improved(before), newImproved = improved(store);
            android.util.Log.i("VaultBenchmark", "60s synthetic (one stalled catalog call): baseline="
                    + oldImproved + ", current=" + newImproved + ", first writes ms: " + firstOld + "/" + firstNew);
            assertTrue(firstOld > 0 && firstNew > 0);
            assertEquals(2, oldImproved);
            assertEquals(7, newImproved);
            assertEquals(7, store.jobSnapshot().partlyEnriched());
            assertEquals(7, store.recentResults().size());
            blocked.countDown();
            fixed.get(12, java.util.concurrent.TimeUnit.SECONDS);
            legacy.get(12, java.util.concurrent.TimeUnit.SECONDS);
        } finally {
            blocked.countDown();
            controllers.shutdownNow();
            oldLanes.shutdownNow();
            before.closeForTest();
            context.deleteDatabase(baselineDb);
        }
    }

    private static long[] seedBenchmark(VaultStore target) throws Exception {
        long[] jobs = new long[8];
        for (int i = 0; i < jobs.length; i++) {
            String title = i == 0 ? "Slow fixture" : "Fast fixture " + i;
            long album = target.save(new JSONObject().put("artist", "Fixture").put("title", title)
                    .put("format", "CD").put("cover", "data:image/jpeg;base64,xxxx").put("tracks", "Intro"));
            jobs[i] = target.queue(album, "Fixture", title);
        }
        return jobs;
    }

    private static int improved(VaultStore target) {
        int count = 0;
        for (JSONObject row : target.albums()) if ("1998".equals(row.optString("year"))) count++;
        return count;
    }

    private static JSONObject fixtureLookup(VaultStore target, long id, String artist, String title,
            java.util.concurrent.CountDownLatch arrived, java.util.concurrent.CountDownLatch release)
            throws java.io.IOException, org.json.JSONException {
        JSONObject job = target.readJob(id);
        return Metadata.lookup(artist, title, "", target.album(job.optLong("albumId")), target.partial(id), (url, token) -> {
            if (url.startsWith("https://musicbrainz.org/")) {
                if ("Slow fixture".equals(title)) {
                    arrived.countDown();
                    try {
                        if (!release.await(70, java.util.concurrent.TimeUnit.SECONDS))
                            throw new java.io.IOException("Stalled fixture timeout");
                    } catch (InterruptedException stopped) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException();
                    }
                }
                throw new java.net.SocketTimeoutException("Fixture provider offline");
            }
            return new JSONObject().put("results", new org.json.JSONArray().put(new JSONObject()
                    .put("artistName", artist).put("collectionName", title).put("collectionId", 42)
                    .put("releaseDate", "1998-01-01")));
        });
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
