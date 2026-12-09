package de.vault.hiphop.next;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.text.TextUtils;
import android.util.Base64;
import android.util.LruCache;
import android.view.Gravity;
import android.view.Menu;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.GridView;
import android.widget.ScrollView;
import android.widget.PopupMenu;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

import javax.net.ssl.HttpsURLConnection;

public final class MainActivity extends Activity {
    private static final int BG = 0xff101012, PANEL = 0xff19191d, PANEL2 = 0xff232328;
    private static final int GOLD = 0xffeac276, TEXT = 0xfffaf4e9, MUTED = 0xffbfb7aa, LINE = 0xff38312a;
    private static final int IMPORT = 110, EXPORT = 111, COVER = 112, LONG_RUN_NOTIFICATIONS = 114;
    static final int BARCODE = 113;
    private static final int MAX_COVER = 5 * 1024 * 1024;
    private static final String DISCOGS_ATTRIBUTION = "Data provided by Discogs";
    private static final String DISCOGS_NOTICE = "This application uses Discogs’ API but is not affiliated with, "
            + "sponsored or endorsed by Discogs. ‘Discogs’ is a trademark of Zink Media, LLC.";
    private static final String[] FILTERS = {"Alle Einträge", "Sammlung", "Wunschliste", "Favoriten", "Vinyl", "CD", "Tape", "Ohne Cover"};
    private static final int ALL = 0, VINYL = 4, CD = 5;
    private static final int[] QUICK_FILTERS = {ALL, VINYL, CD};
    private static final String[] QUICK_LABELS = {"Alle", "Vinyl", "CD"};
    private static final String[] SORTS = {"Neueste zuerst", "Künstler A–Z", "Album A–Z", "Jahr (neu → alt)"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService data = Executors.newSingleThreadExecutor();
    private final ExecutorService catalog = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor art = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(96), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount() + key.length() * 2; }
    };
    private VaultStore store;
    private TextView stats, jobsSummary, empty, layoutButton;
    private EditText search;
    private Button filterButton;
    private final Button[] quickButtons = new Button[QUICK_FILTERS.length];
    private GridView list;
    private AlbumAdapter adapter;
    private List<JSONObject> albums = Collections.emptyList();
    private CollectionSearch.Index searchIndex = CollectionSearch.index(albums);
    private VaultStore.JobSnapshot jobs = new VaultStore.JobSnapshot(0, 0, 0, 0, 0, 0, 0, 0, Collections.emptyList());
    private boolean foreground, querying;
    private int filter, sort;
    private boolean grid;
    private long restoredAlbumId;
    private int restoredTop;
    private String jobFingerprint;
    private LinearLayout jobPanel;
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!foreground) return;
            refresh(false);
            main.postDelayed(this, 2200);
        }
    };

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        store = new VaultStore(getApplicationContext());
        filter = checkedIndex(getPreferences(MODE_PRIVATE).getInt("albumFilter", ALL), FILTERS.length);
        if (state != null) {
            filter = checkedIndex(state.getInt("filter", filter), FILTERS.length);
            restoredAlbumId = state.getLong("visibleAlbumId");
            restoredTop = state.getInt("visibleTop");
        }
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        LinearLayout root = column();
        root.setBackgroundColor(BG);
        root.setPadding(dp(18), dp(12), dp(18), dp(8));
        // Target SDK 35+: honor system insets even where edge-to-edge is enforced.
        root.setOnApplyWindowInsetsListener((view, insets) -> {
            boolean edge = android.os.Build.VERSION.SDK_INT >= 35 && getApplicationInfo().targetSdkVersion >= 35;
            view.setPadding(dp(18) + (edge ? insets.getSystemWindowInsetLeft() : 0),
                    dp(12) + (edge ? insets.getSystemWindowInsetTop() : 0),
                    dp(18) + (edge ? insets.getSystemWindowInsetRight() : 0),
                    dp(8) + (edge ? insets.getSystemWindowInsetBottom() : 0));
            return insets;
        });
        setContentView(root);

        LinearLayout head = row();
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout wordmark = column();
        TextView kicker = label("DIE PLATTENSAMMLUNG", 10, GOLD);
        kicker.setLetterSpacing(.19f);
        kicker.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        wordmark.addView(kicker);
        TextView title = label("Hip-Hop Vault", 29, TEXT);
        title.setTypeface(Typeface.create("sans-serif-black", Typeface.BOLD));
        wordmark.addView(title);
        head.addView(wordmark, new LinearLayout.LayoutParams(0, -2, 1));
        Button menu = button("Menü", false, this::showMenu);
        head.addView(menu, new LinearLayout.LayoutParams(-2, dp(46)));
        root.addView(head);
        stats = label("SAMMLUNG", 11, MUTED);
        stats.setLetterSpacing(.08f);
        add(root, stats, 5);

        search = field("Sammlung durchsuchen …", "", false);
        search.setContentDescription("Sammlung durchsuchen: Künstler, Album oder Track");
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setText(state == null ? "" : state.getString("query", ""));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                renderAlbums();
                if (list != null) list.setSelection(0);
            }
            @Override public void afterTextChanged(Editable s) {}
        });
        add(root, search, 12);

        LinearLayout formats = row();
        for (int i = 0; i < QUICK_FILTERS.length; i++) {
            int category = QUICK_FILTERS[i];
            Button choice = button(QUICK_LABELS[i], false, () -> setCategory(category));
            quickButtons[i] = choice;
            LinearLayout.LayoutParams slot = weighted();
            if (i > 0) slot.leftMargin = dp(6);
            formats.addView(choice, slot);
        }
        add(root, formats, 7);

        LinearLayout options = row();
        options.setGravity(Gravity.CENTER_VERTICAL);
        filterButton = button("", false, this::showCategories);
        updateCategoryLabel();
        options.addView(filterButton, new LinearLayout.LayoutParams(0, -2, 1.15f));

        grid = getPreferences(MODE_PRIVATE).getBoolean("coverGrid", false);
        sort = checkedIndex(getPreferences(MODE_PRIVATE).getInt("albumSort", 0), SORTS.length);
        layoutButton = button(grid ? "Liste anzeigen" : "Cover-Raster", false, () -> {
            long anchor = firstVisibleAlbumId();
            grid = !grid;
            getPreferences(MODE_PRIVATE).edit().putBoolean("coverGrid", grid).apply();
            layoutButton.setText(grid ? "Liste anzeigen" : "Cover-Raster");
            configureLayout();
            adapter.notifyDataSetChanged();
            restoreAlbumPosition(anchor, list.getPaddingTop());
        });
        LinearLayout.LayoutParams layoutParams = weighted();
        layoutParams.leftMargin = dp(6);
        options.addView(layoutButton, layoutParams);
        Button sortButton = button("⇅", false, () -> {});
        sortButton.setOnClickListener(this::showSortMenu);
        sortButton.setTextSize(20);
        sortButton.setContentDescription("Alben sortieren");
        sortButton.setTooltipText("Alben sortieren");
        LinearLayout.LayoutParams sortParams = new LinearLayout.LayoutParams(dp(48), -2);
        sortParams.leftMargin = dp(6);
        options.addView(sortButton, sortParams);
        add(root, options, 8);

        FrameLayout listings = new FrameLayout(this);
        LinearLayout.LayoutParams listingParams = new LinearLayout.LayoutParams(-1, 0, 1);
        listingParams.topMargin = dp(8);
        root.addView(listings, listingParams);
        list = new GridView(this);
        list.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(8));
        adapter = new AlbumAdapter();
        configureLayout();
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> detailDialog(adapter.items.get(position)));
        listings.addView(list, new FrameLayout.LayoutParams(-1, -1));
        empty = label("Sammlung wird geladen …", 15, MUTED);
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(24), dp(24), dp(24), dp(24));
        listings.addView(empty, new FrameLayout.LayoutParams(-1, -1));
        list.setEmptyView(empty);
        root.setFocusableInTouchMode(true);
        root.requestFocus();
    }

    @Override protected void onResume() {
        super.onResume();
        foreground = true;
        refresh(true);
        main.removeCallbacks(tick);
        main.postDelayed(tick, 2200);
    }
    @Override protected void onPause() {
        foreground = false;
        main.removeCallbacks(tick);
        super.onPause();
    }
    @Override protected void onDestroy() {
        main.removeCallbacksAndMessages(null);
        data.shutdown();
        if (catalogCall != null) cancelCatalog(catalogCall);
        catalog.shutdownNow();
        art.shutdownNow();
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("query", search.getText().toString());
        out.putInt("filter", filter);
        out.putLong("visibleAlbumId", firstVisibleAlbumId());
        View first = list.getChildAt(0);
        out.putInt("visibleTop", first == null ? list.getPaddingTop() : first.getTop());
        super.onSaveInstanceState(out);
    }

    private void refresh(boolean force) {
        if (querying && !force) return;
        querying = true;
        String old = jobFingerprint;
        async(() -> {
            VaultStore.JobSnapshot currentJobs = store.jobSnapshot();
            String newFingerprint = currentJobs.fingerprint();
            List<JSONObject> currentAlbums = force || !newFingerprint.equals(old) ? store.albums() : null;
            CollectionSearch.Index currentIndex = currentAlbums == null ? null : CollectionSearch.index(currentAlbums);
            ui(() -> {
                querying = false;
                jobs = currentJobs;
                jobFingerprint = newFingerprint;
                if (currentAlbums != null) {
                    albums = currentAlbums;
                    searchIndex = currentIndex;
                    renderAlbums();
                }
                renderJobsSummary();
                renderJobsPanel();
            });
        }, error -> {
            querying = false;
            if (force) toast("Sammlung konnte nicht gelesen werden.");
        });
    }

    private void configureLayout() {
        list.setNumColumns(grid ? 2 : 1);
        list.setHorizontalSpacing(grid ? dp(10) : 0);
        list.setVerticalSpacing(grid ? dp(10) : 0);
    }

    private long firstVisibleAlbumId() {
        int position = list.getFirstVisiblePosition();
        return position >= 0 && position < adapter.getCount() ? adapter.getItemId(position) : 0;
    }

    private void restoreAlbumPosition(long id, int top) {
        if (id == 0) return;
        for (int i = 0; i < adapter.getCount(); i++) {
            if (adapter.getItemId(i) != id) continue;
            // GridView selection cannot anchor an off-screen row in touch mode.
            list.smoothScrollToPositionFromTop(grid ? i - i % 2 : i, top - list.getPaddingTop(), 180);
            break;
        }
    }

    private boolean visibleAlbum(JSONObject album) {
        String format = Identity.medium(album.optString("format"));
        return switch (filter) {
            case 1 -> !album.optBoolean("wish");
            case 2 -> album.optBoolean("wish");
            case 3 -> album.optBoolean("favorite");
            case 4 -> format.contains("vinyl") || format.equals("lp");
            case 5 -> format.matches(".*\\bcd\\b.*") || format.equals("compact disc");
            case 6 -> format.contains("tape") || format.contains("cassette") || format.contains("kassette");
            case 7 -> displayedCover(album).isEmpty();
            default -> true;
        };
    }

    private void renderAlbums() {
        if (adapter == null) return;
        String q = search.getText().toString().trim();
        int wish = 0;
        for (JSONObject album : albums) if (album.optBoolean("wish")) wish++;
        int count = albums.size() - wish;
        Comparator<JSONObject> order = null;
        if (sort == 1 || sort == 2) {
            Collator alpha = Collator.getInstance(Locale.GERMAN);
            alpha.setStrength(Collator.PRIMARY);
            String key = sort == 1 ? "artist" : "title";
            order = Comparator.comparing((JSONObject a) -> a.optString(key), alpha)
                    .thenComparing(a -> a.optString("title"), alpha);
        } else if (sort == 3) {
            order = Comparator.comparingInt((JSONObject a) -> a.optInt("year")).reversed();
        }
        List<JSONObject> shown = searchIndex.search(q, this::visibleAlbum, order);
        stats.setText(count + " IN DER SAMMLUNG" + "   /   " + wish + " AUF DER WUNSCHLISTE");
        empty.setText(albums.isEmpty() ? "Deine Sammlung ist noch leer.\nTippe auf ▾ und wähle „Neues Album“.\nEine JSON-Sicherung importierst du über „Menü“."
                : q.isEmpty() ? "Keine Alben für diese Auswahl." : "Kein Treffer für „" + q + "“.");
        if (!q.isEmpty()) stats.append("   ·   " + shown.size() + " TREFFER");
        adapter.items = shown;
        adapter.notifyDataSetChanged();
        if (restoredAlbumId != 0 && !albums.isEmpty()) {
            restoreAlbumPosition(restoredAlbumId, restoredTop);
            restoredAlbumId = 0;
        }
    }

    private void onlineDialog() { onlineDialog("", ""); }

    private void onlineDialog(String initialArtist, String initialTitle) {
        LinearLayout body = dialogBody();
        body.addView(label("Finde eine passende Ausgabe oder lass die App im Hintergrund suchen.", 14, MUTED));
        EditText artist = input(body, "Künstler", initialArtist, false);
        EditText title = input(body, "Albumtitel", initialTitle, false);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Album online finden")
                .setView(scroller(body)).setNegativeButton("Abbrechen", null)
                .setNeutralButton("Im Hintergrund", null).setPositiveButton("Ausgaben suchen", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String a = value(artist), t = value(title);
            if (a.isEmpty()) { artist.setError("Künstler fehlt"); return; }
            if (t.isEmpty()) { title.setError("Albumtitel fehlt"); return; }
            dialog.dismiss();
            findEditions(a, t, "");
        });
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            String a = value(artist), t = value(title);
            if (a.isEmpty()) { artist.setError("Künstler fehlt"); return; }
            if (t.isEmpty()) { title.setError("Albumtitel fehlt"); return; }
            v.setEnabled(false);
            async(() -> {
                VaultJobs.add(getApplicationContext(), a, t);
                ui(() -> { dialog.dismiss(); toast("Suchauftrag gespeichert."); refresh(true); });
            }, error -> { v.setEnabled(true); toast("Der Suchauftrag konnte nicht gespeichert werden."); });
        });
    }

    private void barcodeDialog() { barcodeDialog(""); }

    private void barcodeDialog(String barcode) {
        LinearLayout body = dialogBody();
        body.addView(label(barcode.isEmpty() ? "Scanne den Strichcode auf der Rückseite oder gib die Ziffern ein."
                : "Barcode übernommen. Die App prüft zuerst deine Sammlung.", 14, MUTED));
        EditText code = input(body, "EAN / UPC", barcode, false);
        code.setInputType(InputType.TYPE_CLASS_NUMBER);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Barcode suchen")
                .setView(scroller(body)).setNegativeButton("Abbrechen", null)
                .setNeutralButton("Scannen", null).setPositiveButton("Suchen", null).create();
        add(body, button("In meiner Sammlung prüfen", false, () -> {
            String gtin = BarcodeDecoder.normalizeGtin(value(code));
            if (gtin == null || gtin.isEmpty()) { code.setError("Gültigen EAN- oder UPC-Barcode eingeben"); return; }
            dialog.dismiss();
            setCategory(0);
            search.setText(gtin);
        }), 8);
        add(body, button("Manuell anlegen", false, () -> {
            String input = value(code);
            String gtin = input.isEmpty() ? "" : BarcodeDecoder.normalizeGtin(input);
            if (gtin == null || !input.isEmpty() && gtin.isEmpty()) {
                code.setError("Gültigen EAN- oder UPC-Barcode eingeben");
                return;
            }
            dialog.dismiss();
            manualEdition("", "", gtin);
        }), 8);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            dialog.dismiss();
            launch(new Intent(this, BarcodeScannerActivity.class), BARCODE);
        });
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String gtin = BarcodeDecoder.normalizeGtin(value(code));
            if (gtin == null || gtin.isEmpty()) { code.setError("Gültigen EAN- oder UPC-Barcode eingeben"); return; }
            dialog.dismiss();
            findBarcode(gtin);
        });
    }

    private void findBarcode(String barcode) {
        List<JSONObject> local = new ArrayList<>();
        for (JSONObject entry : albums) {
            if (Metadata.sameBarcode(barcode, entry.optString("barcode"))) local.add(entry);
        }
        if (local.isEmpty()) {
            findEditions("", "", barcode, true);
            return;
        }
        LinearLayout body = dialogBody();
        body.addView(label("Barcode " + barcode + " · Auf diesem Gerät gefunden", 14, MUTED));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("In deiner Sammlung gefunden")
                .setView(scroller(body)).setNegativeButton("Schließen", null)
                .setPositiveButton("Weitere Ausgaben online", (d, w) -> findEditions("", "", barcode)).create();
        for (JSONObject entry : local) {
            String suffix = join(" · ", entry.optString("format"), entry.optString("pressing"),
                    entry.optBoolean("wish") ? "Wunschliste" : "");
            String title = join(" · ", entry.optString("artist"), entry.optString("title"), suffix);
            add(body, button(title, false, () -> {
                dialog.dismiss();
                detailDialog(entry);
            }), 8);
        }
        dialog.show();
    }

    private Metadata.CancelToken catalogCall;
    private Future<?> catalogTask;

    private void cancelCatalog(Metadata.CancelToken call) {
        if (catalogCall != call) return;
        catalogCall = null;
        call.cancel();
        if (catalogTask != null) catalogTask.cancel(true);
        catalogTask = null;
    }

    private boolean finishCatalog(Metadata.CancelToken call, AlertDialog progress) {
        if (catalogCall != call || call.cancelled()) return false;
        catalogCall = null;
        catalogTask = null;
        if (!progress.isShowing()) return false;
        progress.dismiss();
        return true;
    }

    private void findEditions(String artist, String title, String barcode) {
        findEditions(artist, title, barcode, false);
    }

    private void findEditions(String artist, String title, String barcode, boolean addScanned) {
        if (catalogCall != null) { toast("Eine Online-Suche läuft bereits."); return; }
        boolean byCode = !barcode.isEmpty();
        Metadata.CancelToken call = new Metadata.CancelToken();
        catalogCall = call;
        AlertDialog progress = new AlertDialog.Builder(this).setTitle("Kataloge werden durchsucht")
                .setMessage(byCode ? "Barcode: " + barcode : join(" · ", artist, title))
                .setNegativeButton("Suche abbrechen", (d, w) -> cancelCatalog(call)).show();
        progress.setOnDismissListener(d -> cancelCatalog(call));
        catalogTask = catalog.submit(() -> {
            try {
                String token = VaultJobs.discogsToken(getApplicationContext());
                List<JSONObject> results = Metadata.searchCandidates(artist, title, byCode ? barcode : null, token,
                        call.request(true));
                ui(() -> {
                    if (!finishCatalog(call, progress)) return;
                    JSONObject unique = addScanned ? Metadata.singleBarcodeCandidate(results, barcode) : null;
                    if (unique != null) addScannedAlbum(barcode, unique);
                    else showEditions(results, artist, title, barcode, addScanned);
                });
            } catch (Exception error) {
                String sources = error instanceof Metadata.CatalogUnavailable unavailable ? unavailable.sources : "";
                ui(() -> {
                    if (finishCatalog(call, progress)) noEditions(artist, title, barcode, true, sources);
                });
            }
        });
    }

    private void manualEdition(String artist, String title, String barcode) {
        JSONObject seed = new JSONObject();
        try { seed.put("artist", artist).put("title", title).put("barcode", barcode); }
        catch (org.json.JSONException ignored) { }
        editDialog(null, seed);
    }

    private void noEditions(String artist, String title, String barcode, boolean failed, String sources) {
        if (!barcode.isEmpty()) {
            String status = failed ? "Die Online-Abfrage war unvollständig."
                    : "Die abgefragten Kataloge hatten keinen bestätigten Treffer.";
            if (!sources.isEmpty()) status += "\nBetroffen: " + sources;
            if (!VaultJobs.hasDiscogsToken(this)) status += "\nDiscogs wurde ohne persönlichen Token nicht abgefragt.";
            LinearLayout body = dialogBody();
            body.addView(label("Gelesener Barcode: " + barcode + "\n\n" + status, 15, TEXT));
            AlertDialog dialog = new AlertDialog.Builder(this)
                    .setTitle(failed ? "Barcode erkannt, Katalogabfrage fehlgeschlagen" : "Keine passende Ausgabe zum Barcode")
                    .setView(scroller(body)).setNegativeButton("Schließen", null)
                    .setPositiveButton(failed ? "Erneut versuchen" : "Eingabe ändern", (d, w) -> {
                        if (failed) findBarcode(barcode); else barcodeDialog(barcode);
                    }).create();
            add(body, button("Manuell mit Barcode anlegen", false, () -> {
                dialog.dismiss();
                manualEdition(artist, title, barcode);
            }), 8);
            if (failed) add(body, button("Barcode prüfen oder ändern", false, () -> {
                dialog.dismiss();
                barcodeDialog(barcode);
            }), 8);
            dialog.show();
            return;
        }
        String status = failed ? "Die Online-Suche konnte nicht vollständig ausgeführt werden."
                : "Prüfe die Eingabe oder lege die Ausgabe manuell an.";
        if (!sources.isEmpty()) status += "\nBetroffen: " + sources;
        new AlertDialog.Builder(this).setTitle(failed ? "Katalog vorübergehend nicht erreichbar" : "Keine passende Ausgabe gefunden")
                .setMessage(status).setNegativeButton("Schließen", null)
                .setNeutralButton("Manuell", (d, w) -> manualEdition(artist, title, barcode))
                .setPositiveButton("Eingabe ändern", (d, w) -> onlineDialog(artist, title)).show();
    }

    private void addScannedAlbum(String barcode, JSONObject candidate) {
        async(() -> {
            VaultStore.ScannedAlbum saved = store.saveScanned(barcode, candidate);
            if (saved.added()) {
                try { VaultJobs.schedule(getApplicationContext()); }
                catch (RuntimeException ignored) { /* The persisted job is recovered by the queue. */ }
            }
            ui(() -> {
                refresh(true);
                if (saved.added()) {
                    toast(candidate.optString("title") + " hinzugefügt. Details werden geladen.");
                } else {
                    toast("Schon gespeichert. Der Eintrag blieb unverändert.");
                }
            });
        }, error -> {
            new AlertDialog.Builder(this).setTitle("Album nicht gespeichert")
                    .setMessage("Versuch es erneut oder lege das Album manuell mit dem Barcode an.")
                    .setNegativeButton("Schließen", null)
                    .setPositiveButton("Manuell", (d, w) -> manualEdition(
                            candidate.optString("artist"), candidate.optString("title"), barcode)).show();
        });
    }

    private void showEditions(List<JSONObject> results, String artist, String title, String barcode,
            boolean addScanned) {
        if (results.isEmpty()) { noEditions(artist, title, barcode, false, ""); return; }
        LinearLayout body = dialogBody();
        body.addView(label(addScanned
                ? "Mehrere passende Ausgaben. Tippe auf deine Ausgabe, um sie hinzuzufügen."
                : "Wähle die Ausgabe, die zu deiner Platte oder CD passt. Gespeichert wird erst nach Bestätigung.", 14, MUTED));
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Passende Ausgaben")
                .setView(scroller(body)).setNegativeButton("Schließen", null).create();
        for (JSONObject candidate : results) {
            String attribution = discogsUrl(candidate);
            String current = "";
            for (JSONObject saved : albums) {
                if (Identity.albumKey(saved.optString("artist"), saved.optString("title")).equals(
                        Identity.albumKey(candidate.optString("artist"), candidate.optString("title")))) {
                    current = join(" · ", saved.optBoolean("wish") ? "Auf der Wunschliste" : "Schon in deiner Sammlung", saved.optString("format"));
                    if (!saved.optBoolean("wish")) break;
                }
            }
            String caption = join(" · ", candidate.optString("format"), candidate.optString("year"),
                    candidate.optString("country"), candidate.optString("label"), candidate.optString("pressing"));
            String heading = join(" · ", candidate.optString("artist"), candidate.optString("title"));
            LinearLayout tile = column();
            tile.setBackground(surface(PANEL, 12, LINE));
            tile.setPadding(dp(9), dp(6), dp(9), dp(8));
            add(tile, button(heading, false, () -> {
                dialog.dismiss();
                if (addScanned) addScannedAlbum(barcode, candidate);
                else loadSelectedEdition(candidate);
            }), 0);
            if (!caption.isEmpty()) add(tile, label(caption, 13, MUTED), 3);
            if (!current.isEmpty()) add(tile, label(current, 13, GOLD), 3);
            if (!attribution.isEmpty()) link(tile, DISCOGS_ATTRIBUTION, attribution);
            else add(tile, label(candidate.optString("source"), 12, MUTED), 4);
            add(body, tile, 8);
        }
        dialog.show();
    }

    private void loadSelectedEdition(JSONObject candidate) {
        if (catalogCall != null) { editDialog(null, candidate); return; }
        Metadata.CancelToken call = new Metadata.CancelToken();
        catalogCall = call;
        AlertDialog progress = new AlertDialog.Builder(this).setTitle("Ausgabe wird geladen")
                .setMessage("Titelliste und Cover werden geladen, falls verfügbar.")
                .setNegativeButton("Abbrechen", (d, w) -> cancelCatalog(call))
                .setNeutralButton("Ohne Details fortfahren", (d, w) -> {
                    cancelCatalog(call);
                    editDialog(null, candidate);
                }).show();
        progress.setOnDismissListener(d -> cancelCatalog(call));
        catalogTask = catalog.submit(() -> {
            JSONObject selected = candidate;
            try {
                selected = Metadata.editionDetails(candidate, VaultJobs.discogsToken(getApplicationContext()),
                        call.request(true));
            } catch (Exception ignored) { /* The selected edition can still be saved. */ }
            JSONObject edition = selected == null ? candidate : selected;
            ui(() -> {
                if (finishCatalog(call, progress)) editDialog(null, edition);
            });
        });
    }

    private static int checkedIndex(int value, int size) {
        return value >= 0 && value < size ? value : 0;
    }

    private void updateCategoryLabel() {
        boolean quick = filter == ALL || filter == VINYL || filter == CD;
        filterButton.setText((quick ? "Kategorien" : FILTERS[filter]) + " ▾");
        filterButton.setContentDescription("Kategorien: " + FILTERS[filter]);
        for (int i = 0; i < quickButtons.length; i++) {
            Button button = quickButtons[i];
            boolean selected = filter == QUICK_FILTERS[i];
            button.setSelected(selected);
            button.setTextColor(selected ? 0xff221b0d : TEXT);
            button.setBackground(new RippleDrawable(ColorStateList.valueOf(selected ? 0x30000000 : 0x35eac276),
                    surface(selected ? GOLD : PANEL, 11, selected ? Color.TRANSPARENT : LINE), null));
        }
    }

    private void setCategory(int category) {
        if (filter == category) return;
        filter = category;
        getPreferences(MODE_PRIVATE).edit().putInt("albumFilter", filter).apply();
        updateCategoryLabel();
        renderAlbums();
        list.setSelection(0);
    }

    private void showCategories() {
        PopupMenu popup = new PopupMenu(this, filterButton, Gravity.START);
        Menu menu = popup.getMenu();
        final int newAlbum = FILTERS.length + 1;
        menu.add(2, newAlbum, 0, "Neues Album");
        for (int i = 0; i < FILTERS.length; i++) menu.add(1, i + 1, i + 1, FILTERS[i]);
        menu.setGroupCheckable(1, true, true);
        menu.findItem(filter + 1).setChecked(true);
        if (android.os.Build.VERSION.SDK_INT >= 28) menu.setGroupDividerEnabled(true);
        popup.setOnMenuItemClickListener(item -> {
            if (item.getItemId() == newAlbum) showNewAlbum();
            else setCategory(item.getItemId() - 1);
            return true;
        });
        popup.show();
    }

    private void showSortMenu(View anchor) {
        PopupMenu popup = new PopupMenu(this, anchor, Gravity.END);
        Menu menu = popup.getMenu();
        for (int i = 0; i < SORTS.length; i++) menu.add(1, i + 1, i, SORTS[i]);
        menu.setGroupCheckable(1, true, true);
        menu.findItem(sort + 1).setChecked(true);
        popup.setOnMenuItemClickListener(item -> {
            sort = item.getItemId() - 1;
            getPreferences(MODE_PRIVATE).edit().putInt("albumSort", sort).apply();
            renderAlbums();
            list.setSelection(0);
            return true;
        });
        popup.show();
    }

    private void showNewAlbum() {
        LinearLayout body = dialogBody();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Neues Album")
                .setView(scroller(body)).setNegativeButton("Schließen", null).create();
        sectionLabel(body, "ALBUM HINZUFÜGEN", 3);
        albumAction(body, "Manuell anlegen", "Albumdaten und Cover selbst wählen",
                dialog, () -> editDialog(null), true);
        albumAction(body, "Album finden", "Nach Künstler und Titel online suchen",
                dialog, this::onlineDialog, false);
        albumAction(body, "Barcode", "Strichcode scannen oder eingeben",
                dialog, this::barcodeDialog, false);

        sectionLabel(body, "HINTERGRUND", 16);
        jobsSummary = albumAction(body, "Aufträge", "", dialog, this::jobsDialog, false);
        TextView summary = jobsSummary;
        renderJobsSummary();
        albumAction(body, "Sammlung ergänzen", "Fehlende Angaben nachschlagen lassen",
                dialog, this::enrichDialog, false);
        dialog.setOnDismissListener(ignored -> { if (jobsSummary == summary) jobsSummary = null; });
        dialog.show();
    }

    private void sectionLabel(LinearLayout body, String title, int margin) {
        TextView text = label(title, 11, GOLD);
        text.setLetterSpacing(.15f);
        text.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        if (android.os.Build.VERSION.SDK_INT >= 28) text.setAccessibilityHeading(true);
        add(body, text, margin);
    }

    private TextView albumAction(LinearLayout parent, String title, String subtitle, AlertDialog dialog,
                                 Runnable open, boolean featured) {
        LinearLayout card = row();
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(13), dp(10), dp(13), dp(10));
        card.setMinimumHeight(dp(54));
        card.setBackground(new RippleDrawable(ColorStateList.valueOf(0x35eac276),
                surface(featured ? 0xff2b2319 : PANEL2, 11, featured ? 0xff735831 : LINE), null));
        LinearLayout labels = column();
        TextView heading = label(title, 15, featured ? GOLD : TEXT);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        labels.addView(heading);
        TextView detail = label(subtitle, 13, MUTED);
        labels.addView(detail);
        card.addView(labels, weighted());
        TextView arrow = label("›", 22, GOLD);
        arrow.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        card.addView(arrow);
        card.setFocusable(true);
        card.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName(Button.class.getName());
                info.setText(title + ", " + detail.getText());
            }
        });
        labels.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        card.setOnClickListener(v -> {
            dialog.dismiss();
            open.run();
        });
        add(parent, card, 6);
        return detail;
    }

    private void showMenu() {
        String[] options = {"JSON importieren", "JSON exportieren", "Discogs-Token einstellen", "Über Hip-Hop Vault 2.0"};
        new AlertDialog.Builder(this).setTitle("Dein Vault").setItems(options, (d, choice) -> {
            switch (choice) {
                case 0: chooseImport(); break;
                case 1: chooseExport(); break;
                case 2: tokenDialog(); break;
                default:
                    new AlertDialog.Builder(this).setTitle("Hip-Hop Vault 2.0")
                            .setMessage("Diese App hat einen eigenen Speicher. Deine alte App und ihre Sammlung bleiben unverändert.\n\n"
                                    + "Albumdaten: MusicBrainz, Cover Art Archive, iTunes und Discogs (mit eigenem Token).\n\n"
                                    + DISCOGS_NOTICE)
                            .setPositiveButton("OK", null).show();
            }
        }).show();
    }

    private void enrichDialog() {
        new AlertDialog.Builder(this).setTitle("Sammlung ergänzen")
                .setMessage("Fehlende Felder und verfügbare bessere Online-Cover werden geprüft. Vorhandene Angaben bleiben erhalten.")
                .setNegativeButton("Abbrechen", null).setPositiveButton("Starten", (d, w) -> async(() -> {
                    int count = VaultJobs.enrich(getApplicationContext());
                    ui(() -> {
                        toast(count == 0 ? "Keine neuen Aufträge nötig." : count + (count == 1 ? " Auftrag eingereiht." : " Aufträge eingereiht."));
                        refresh(true);
                    });
                }, e -> toast("Die Aufträge konnten nicht gespeichert werden."))).show();
    }

    private void tokenDialog() {
        LinearLayout body = dialogBody();
        boolean stored = VaultJobs.hasDiscogsToken(this);
        body.addView(label(stored ? "Ein Token ist auf diesem Gerät gespeichert. Gib einen neuen ein, um ihn zu ersetzen."
                : "Discogs benötigt einen persönlichen API-Token. Ohne ihn werden die anderen Quellen verwendet.", 14, MUTED));
        add(body, label(DISCOGS_NOTICE, 12, MUTED), 8);
        EditText token = input(body, "Persönlicher Discogs-Token", "", false);
        token.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        token.setSaveEnabled(false);
        AlertDialog.Builder builder = new AlertDialog.Builder(this).setTitle("Discogs").setView(scroller(body))
                .setNegativeButton("Abbrechen", null).setPositiveButton("Speichern", null);
        if (stored) builder.setNeutralButton("Entfernen", (d, w) -> storeToken(""));
        AlertDialog dialog = builder.create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String value = value(token);
            if (value.isEmpty() || value.length() > 200 || !value.matches("[A-Za-z0-9._~-]+")) {
                token.setError("Gültigen Discogs-Token eingeben");
                return;
            }
            token.setText("");
            dialog.dismiss();
            storeToken(value);
        });
    }

    private void storeToken(String token) {
        async(() -> {
            VaultJobs.setDiscogsToken(getApplicationContext(), token);
            ui(() -> toast(token.isEmpty() ? "Discogs-Token entfernt." : "Discogs-Token gespeichert."));
        }, e -> toast("Der Token konnte nicht geändert werden."));
    }

    private void jobsDialog() {
        LinearLayout body = dialogBody();
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Hintergrundaufträge")
                .setView(scroller(body)).setPositiveButton("Schließen", null).create();
        jobPanel = body;
        jobFingerprintRendered = null;
        renderJobsPanel();
        dialog.setOnDismissListener(d -> { if (jobPanel == body) jobPanel = null; });
        dialog.show();
    }

    private void renderJobsSummary() {
        if (jobsSummary == null) return;
        int n = jobs.open();
        jobsSummary.setText(n == 0 ? "Fortschritt und letzte Ergebnisse"
                : n == 1 ? "1 offene Suche" : n + " offene Suchen");
    }

    private void confirmLongRun() {
        new AlertDialog.Builder(this).setTitle("Langen Suchlauf starten?")
                .setMessage("Die App arbeitet ohne die kurzen Hintergrund-Etappen weiter und zeigt eine Benachrichtigung. "
                        + "Du kannst den Bildschirm ausschalten oder den Lauf jederzeit beenden. "
                        + "Der Lauf kann mehr Akku und mobile Daten verbrauchen.")
                .setNegativeButton("Abbrechen", null).setPositiveButton("Starten", (d, w) -> {
                    if (android.os.Build.VERSION.SDK_INT >= 33
                            && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                            && !getPreferences(MODE_PRIVATE).getBoolean("longRunAsked", false)) {
                        getPreferences(MODE_PRIVATE).edit().putBoolean("longRunAsked", true).apply();
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, LONG_RUN_NOTIFICATIONS);
                    } else startLongRun();
                }).show();
    }

    @Override public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(requestCode, permissions, results);
        if (requestCode == LONG_RUN_NOTIFICATIONS) startLongRun();
    }

    private void startLongRun() {
        try {
            QueueForegroundService.start(this);
            toast("Langer Suchlauf wird gestartet.");
        } catch (IllegalStateException | SecurityException cannotStart) {
            toast("Android konnte den langen Lauf gerade nicht starten. Aufträge bleiben gespeichert.");
        }
    }

    private void showBatteryHelp() {
        new AlertDialog.Builder(this).setTitle("Wenn Android den Suchlauf bremst")
                .setMessage("Im Energiesparmodus kann Android die Suche unterbrechen. In den App-Infos findest du gegebenenfalls "
                        + "die Einstellung für die Akkunutzung. Ändere sie nur, wenn du mehr Akkuverbrauch für längere Suchläufe akzeptierst.")
                .setNegativeButton("Schließen", null).setPositiveButton("App-Infos öffnen", (d, w) -> {
                    Intent settings = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.fromParts("package", getPackageName(), null));
                    try { startActivity(settings); }
                    catch (RuntimeException unavailable) { toast("App-Infos in den Android-Einstellungen öffnen."); }
                }).show();
    }

    private void confirmCancelJobs(long id) {
        boolean all = id == 0;
        new AlertDialog.Builder(this).setTitle(all ? "Alle offenen Suchen abbrechen?" : "Diesen Suchauftrag abbrechen?")
                .setMessage("Es folgen keine automatischen Wiederholungen für abgebrochene Aufträge. "
                        + "Deine Alben und bereits ergänzte Angaben bleiben erhalten.")
                .setNegativeButton("Weiter suchen", null)
                .setPositiveButton("Suche abbrechen", (d, w) -> async(() -> {
                    int cancelled = VaultJobs.cancel(getApplicationContext(), id);
                    ui(() -> {
                        toast(cancelled == 0 ? "Kein offener Suchauftrag."
                                : cancelled == 1 ? "Suchauftrag abgebrochen." : cancelled + " Suchaufträge abgebrochen.");
                        refresh(true);
                    });
                }, e -> toast("Suche konnte nicht abgebrochen werden."))).show();
    }

    private String jobFingerprintRendered;
    private void renderJobsPanel() {
        if (jobPanel == null) return;
        boolean longRun = QueueForegroundService.running();
        PowerManager power = getSystemService(PowerManager.class);
        boolean saver = power != null && power.isPowerSaveMode();
        String snapshot = jobs.fingerprint() + longRun + saver;
        if (snapshot.equals(jobFingerprintRendered)) return;
        jobFingerprintRendered = snapshot;
        jobPanel.removeAllViews();
        if (jobs.total() == 0) {
            jobPanel.addView(label("Noch keine Aufträge.", 15, MUTED));
            return;
        }
        jobPanel.addView(label(jobs.total() + " GESAMT  /  " + jobs.open() + " OFFEN", 11, GOLD));
        if (jobs.total() > VaultStore.JOB_DETAIL_LIMIT)
            add(jobPanel, label("Bis zu " + VaultStore.JOB_DETAIL_LIMIT
                    + " Aufträge. Laufende und zur Wiederholung vorgemerkte Aufträge stehen oben.", 13, MUTED), 6);
        int other = jobs.total() - jobs.open() - jobs.enriched() - jobs.unchanged() - jobs.noMatch() - jobs.failed() - jobs.cancelled();
        add(jobPanel, label(jobs.enriched() + " ergänzt · " + jobs.unchanged() + " unverändert · "
                + jobs.noMatch() + " ohne Treffer · " + jobs.failed() + " nicht abgeschlossen"
                + (jobs.cancelled() > 0 ? " · " + jobs.cancelled() + " abgebrochen" : "")
                + (other > 0 ? " · " + other + " weitere beendet" : ""), 13, MUTED), 7);
        if (jobs.open() > 0)
            add(jobPanel, button("Alle offenen Suchen abbrechen", false, () -> confirmCancelJobs(0)), 7);
        if (jobs.open() > 0 || longRun) {
            add(jobPanel, button(longRun ? "Zurück in den Hintergrund" : "Langen Suchlauf starten", !longRun, () -> {
                if (longRun) QueueForegroundService.stop(this); else confirmLongRun();
            }), 7);
            if (saver) add(jobPanel, label("Android-Energiesparmodus ist aktiv.", 13, GOLD), 4);
            add(jobPanel, button("Hinweise zur Akkunutzung", false, this::showBatteryHelp), 3);
        }
        if (jobs.partlyEnriched() > 0) add(jobPanel, label(jobs.partlyEnriched()
                + " offene Aufträge haben bereits Angaben ergänzt.", 13, GOLD), 7);
        if (jobs.total() > jobs.open() || jobs.partlyEnriched() > 0)
            add(jobPanel, button("Letzte Ergebnisse", false, this::resultsDialog), 7);
        for (JSONObject j : jobs.details()) add(jobPanel, jobCard(j), 8);
    }

    private void resultsDialog() {
        async(() -> {
            List<JSONObject> results = store.recentResults();
            ui(() -> {
                LinearLayout body = dialogBody();
                if (results.isEmpty()) add(body, label("Noch keine Ergebnisse.", 14, MUTED), 4);
                for (JSONObject j : results) add(body, jobCard(j), 8);
                new AlertDialog.Builder(this).setTitle("Letzte Ergebnisse").setView(scroller(body))
                        .setPositiveButton("Schließen", null).show();
            });
        }, error -> toast("Ergebnisse konnten nicht geladen werden."));
    }

    private LinearLayout jobCard(JSONObject j) {
        LinearLayout card = column();
        card.setPadding(dp(13), dp(12), dp(13), dp(12));
        card.setBackground(surface(PANEL, 12, LINE));
        String status = j.optString("status");
        int attempts = j.optInt("attempts");
        String name = join(" · ", j.optString("artist"), j.optString("title"));
        card.addView(label(name.isEmpty() ? "Album" : name, 15, TEXT));
        String display = statusText(status);
        if (attempts > 0) display += " · " + attempts + (attempts == 1 ? " Versuch" : " Versuche");
        add(card, label(display, 13, GOLD), 4);
        String message = j.optString("message").trim();
        if (!message.isEmpty()) add(card, label(message, 13, MUTED), 3);
        if ("pending".equals(status) || "running".equals(status) || "retry".equals(status))
            add(card, button("Auftrag abbrechen", false, () -> confirmCancelJobs(j.optLong("id"))), 6);
        if ("failed".equals(status) || "not_found".equals(status) || "cancelled".equals(status)) {
            Button retry = button("Erneut versuchen", false, () -> async(() -> {
                VaultJobs.retry(getApplicationContext(), j.optLong("id"));
                ui(() -> { toast("Auftrag erneut eingereiht."); refresh(true); });
            }, e -> toast("Der Auftrag konnte nicht erneut eingereiht werden.")));
            add(card, retry, 6);
        }
        return card;
    }

    private static String statusText(String status) {
        switch (status) {
            case "pending": return "Wartet";
            case "running": return "Wird verarbeitet";
            case "retry": return "Wird automatisch wiederholt";
            case "complete": return "Abgeschlossen";
            case "enriched": return "Album ergänzt";
            case "unchanged": return "Keine neuen Angaben";
            case "not_found": return "Kein eindeutiger Treffer";
            case "failed": return "Nicht abgeschlossen";
            case "duplicate": return "Bereits in der Sammlung";
            case "cancelled": return "Abgebrochen";
            default: return "Ausstehend";
        }
    }

    private void detailDialog(JSONObject album) {
        LinearLayout body = dialogBody();
        String cover = displayedCover(album);
        if (!cover.isEmpty()) {
            ImageView image = new ImageView(this);
            image.setBackground(surface(PANEL2, 14, LINE));
            image.setClipToOutline(true);
            image.setScaleType(ImageView.ScaleType.FIT_CENTER);
            image.setContentDescription("Cover: " + album.optString("title"));
            int side = Math.min(dp(304), getResources().getDisplayMetrics().widthPixels - dp(104));
            LinearLayout.LayoutParams hero = new LinearLayout.LayoutParams(-1, Math.max(dp(120), side));
            body.addView(image, hero);
            loadArt(image, cover, 1200);
        }
        TextView artist = label(album.optString("artist"), 17, GOLD);
        artist.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(body, artist, cover.isEmpty() ? 0 : 13);
        String tags = join(" · ", album.optString("format"), album.optString("year"), album.optString("label"),
                album.optBoolean("wish") ? "Wunschliste" : "", album.optBoolean("favorite") ? "★ Favorit" : "");
        if (!tags.isEmpty()) add(body, label(tags, 14, MUTED), 6);
        details(body, "Pressung", album.optString("pressing"));
        details(body, "Titelliste", tracks(album));
        details(body, "Barcode", album.optString("barcode"));
        details(body, "Zustand", album.optString("condition"));
        details(body, "Kaufpreis", album.optString("price"));
        details(body, "Wert", album.optString("value"));
        details(body, "Notizen", album.optString("notes"));
        details(body, "Datenquellen", join(" · ", album.optString("source"), album.optString("coverSource")));
        String discogs = discogsUrl(album);
        if (!discogs.isEmpty()) link(body, DISCOGS_ATTRIBUTION, discogs);
        link(body, "Album bei iTunes / Apple Music öffnen", album.optString("itunesUrl"));
        add(body, button("Fehlende Daten ergänzen", false, () -> async(() -> {
            VaultJobs.enrichOne(getApplicationContext(), album.optLong("id"));
            ui(() -> { toast("Aufträge zeigen den Stand der Ergänzung."); refresh(true); });
        }, error -> toast("Album konnte nicht eingereiht werden."))), 10);
        String provider = album.optString("providerLink");
        if (!provider.equals(album.optString("itunesUrl")) && !provider.equals(discogs)) link(body, "Albumquelle öffnen", provider);

        AlertDialog.Builder dialog = new AlertDialog.Builder(this).setTitle(album.optString("title"))
                .setView(scroller(body)).setPositiveButton("Bearbeiten", (d, w) -> editDialog(album))
                .setNegativeButton("Schließen", null);
        dialog.setNeutralButton("Löschen", (d, w) -> confirmDelete(album));
        AlertDialog shown = dialog.show();
        if (album.optBoolean("wish")) {
            for (JSONObject owned : albums) {
                if (!owned.optBoolean("wish") && Identity.albumKey(owned.optString("artist"), owned.optString("title"))
                        .equals(Identity.albumKey(album.optString("artist"), album.optString("title")))) {
                    add(body, label("Schon in deiner Sammlung: " + join(" · ", owned.optString("format"),
                            owned.optString("pressing"), owned.optString("year")), 14, GOLD), 10);
                }
            }
            add(body, button("Als gekauft markieren", true, () -> new AlertDialog.Builder(this)
                    .setTitle("In die Sammlung verschieben?")
                    .setMessage("Notizen und Angaben zu dieser Ausgabe bleiben erhalten.")
                    .setNegativeButton("Abbrechen", null).setPositiveButton("Verschieben", (d, w) -> async(() -> {
                        store.save(new JSONObject().put("id", album.getLong("id")).put("wish", false));
                        ui(() -> { shown.dismiss(); toast("In deine Sammlung verschoben."); refresh(true); });
                    }, error -> toast(error instanceof IllegalArgumentException
                            ? "Diese Ausgabe ist schon in deiner Sammlung." : "Eintrag konnte nicht verschoben werden.")))
                    .show()), 10);
        }
    }

    private void details(LinearLayout body, String key, String value) {
        if (value.isEmpty()) return;
        add(body, label(key, 13, GOLD), 12);
        add(body, label(value, 15, TEXT), 3);
    }

    private void link(LinearLayout body, String text, String url) {
        Uri parsed = Uri.parse(url);
        String h = parsed.getHost();
        if (!"https".equalsIgnoreCase(parsed.getScheme()) || h == null || parsed.getEncodedUserInfo() != null
                || !(h.equalsIgnoreCase("musicbrainz.org") || sameDomain(h, "discogs.com") || sameDomain(h, "apple.com"))) return;
        add(body, button(text, false, () -> openLink(parsed)), 8);
    }

    private void openLink(Uri parsed) {
        try { startActivity(new Intent(Intent.ACTION_VIEW, parsed)); }
        catch (RuntimeException e) { toast("Für diesen Link ist kein Browser verfügbar."); }
    }

    private static String discogsUrl(JSONObject album) {
        String value = album.optString("discogsUrl");
        Uri link = Uri.parse(value);
        return "https".equalsIgnoreCase(link.getScheme()) && link.getEncodedUserInfo() == null
                && sameDomain(link.getHost(), "discogs.com") ? value : "";
    }

    private void confirmDelete(JSONObject album) {
        new AlertDialog.Builder(this).setTitle("Album löschen?")
                .setMessage("„" + album.optString("title") + "“ wird nur aus deiner 2.0-Sammlung entfernt.")
                .setNegativeButton("Abbrechen", null).setPositiveButton("Löschen", (d, w) -> async(() -> {
                    store.delete(album.optLong("id"));
                    ui(() -> { toast("Album entfernt."); refresh(true); });
                }, error -> toast("Album konnte nicht gelöscht werden."))).show();
    }

    private void editDialog(JSONObject original) { editDialog(original, null); }

    private void editDialog(JSONObject original, JSONObject seed) {
        JSONObject old = original != null ? original : seed != null ? seed : new JSONObject();
        LinearLayout body = dialogBody();
        boolean manualNew = original == null && (seed == null || seed.optString("source").isEmpty());
        if (manualNew && !old.optString("barcode").isEmpty())
            add(body, label("Barcode übernommen: " + old.optString("barcode"), 14, GOLD), 0);
        String[] fields = {"artist", "title", "format", "year", "label", "condition", "pressing", "price", "value", "tracks", "notes", "barcode", "cover"};
        String[] names = {"Künstler", "Albumtitel", "Format (Vinyl / CD / Tape)", "Jahr", "Label", "Zustand",
                "Pressung", "Kaufpreis", "Wert", "Titelliste", "Notizen", "Barcode (EAN / UPC)", "Cover-Link (HTTPS)"};
        EditText[] cells = new EditText[fields.length];
        String[] initial = new String[fields.length];
        String oldCover = old.optString("cover");
        String[] chosenCover = {oldCover.startsWith("data:image/") ? oldCover : ""};
        EditText cover;
        TextView choiceLabel = label(chosenCover[0].isEmpty() ? "" : "Ein lokales Cover ist hinterlegt.", 13, MUTED);
        for (int i = 0; i < fields.length; i++) {
            String key = fields[i];
            initial[i] = ("tracks".equals(key) ? tracks(old) : old.optString(key));
            if ("cover".equals(key) && !chosenCover[0].isEmpty()) initial[i] = "";
            cells[i] = input(body, names[i], initial[i], "tracks".equals(key) || "notes".equals(key));
        }
        cover = cells[cells.length - 1];
        cover.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        cells[3].setInputType(InputType.TYPE_CLASS_NUMBER);
        cells[cells.length - 2].setInputType(InputType.TYPE_CLASS_NUMBER);
        add(body, choiceLabel, 3);
        LinearLayout artworkActions = row();
        artworkActions.addView(button("Cover-Datei", false, () -> {
            pendingCover = dataUrl -> {
                chosenCover[0] = dataUrl;
                cover.setText("");
                choiceLabel.setText("Datei als Cover ausgewählt.");
            };
            Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("image/*").addCategory(Intent.CATEGORY_OPENABLE);
            launch(intent, COVER);
        }), weighted());
        LinearLayout.LayoutParams right = weighted();
        right.leftMargin = dp(8);
        artworkActions.addView(button("Cover löschen", false, () -> {
            chosenCover[0] = "";
            cover.setText("");
            choiceLabel.setText("Kein Cover ausgewählt.");
        }), right);
        add(body, artworkActions, 7);
        CheckBox wish = check("Auf die Wunschliste", old.optBoolean("wish"));
        CheckBox favorite = check("Als Favorit markieren", old.optBoolean("favorite"));
        add(body, wish, 8);
        add(body, favorite, 0);
        CheckBox enrich = check("Fehlende Angaben online ergänzen", false);
        if (original == null) add(body, enrich, 6);

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(original == null ? (manualNew ? "Album manuell hinzufügen" : "Ausgabe übernehmen") : "Album bearbeiten")
                .setView(scroller(body)).setNegativeButton("Abbrechen", null).setPositiveButton("Speichern", null).create();
        dialog.setOnDismissListener(d -> pendingCover = null);
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            if (value(cells[0]).isEmpty()) { cells[0].setError("Künstler fehlt"); return; }
            if (value(cells[1]).isEmpty()) { cells[1].setError("Albumtitel fehlt"); return; }
            String url = value(cover);
            if (!url.isEmpty() && !url.equals(oldCover) && !permittedCover(url)) {
                cover.setError("Nutze eine Cover-Datei oder einen HTTPS-Bildlink einer Albumquelle.");
                return;
            }
            String finalCover = url.isEmpty() ? chosenCover[0] : url;
            JSONObject patch;
            try {
                patch = seed == null ? new JSONObject() : new JSONObject(seed.toString());
                patch.remove("id");
                if (original != null) patch.put("id", old.getLong("id"));
                for (int i = 0; i < fields.length - 1; i++) {
                    String edited = value(cells[i]);
                    boolean preserveTracks = seed != null && "tracks".equals(fields[i])
                            && seed.optJSONArray("tracks") != null && edited.equals(initial[i].trim());
                    if (!preserveTracks && (original == null || !edited.equals(initial[i].trim()))) patch.put(fields[i], edited);
                }
                if (!finalCover.equals(oldCover)) {
                    patch.put("cover", finalCover).put("coverSource", "").put("coverPixels", 0).put("itunesUrl", "");
                }
                if (original == null || wish.isChecked() != old.optBoolean("wish")) patch.put("wish", wish.isChecked());
                if (original == null || favorite.isChecked() != old.optBoolean("favorite")) patch.put("favorite", favorite.isChecked());
            } catch (org.json.JSONException e) { toast("Das Album konnte nicht gelesen werden."); return; }
            boolean enrichNew = original == null && enrich.isChecked();
            v.setEnabled(false);
            async(() -> {
                long id = store.save(patch);
                String status = "Album gespeichert.";
                if (enrichNew) {
                    try { VaultJobs.enrichOne(getApplicationContext(), id); }
                    catch (RuntimeException e) { status = "Album gespeichert. Online-Ergänzung bitte über das Menü starten."; }
                }
                String message = status;
                ui(() -> { dialog.dismiss(); toast(message); refresh(true); });
            }, error -> {
                v.setEnabled(true);
                toast(error instanceof IllegalArgumentException ? "Diesen Eintrag gibt es bereits oder eine Angabe ist ungültig."
                        : "Album konnte nicht gespeichert werden.");
            });
        });
    }

    private interface CoverReceiver { void accept(String dataUrl); }
    private CoverReceiver pendingCover;

    private void chooseImport() {
        new AlertDialog.Builder(this).setTitle("JSON-Sicherung importieren")
                .setMessage("Neue Alben werden zu Hip-Hop Vault 2.0 hinzugefügt. Dubletten werden übersprungen; vorhandene Einträge und die alte App bleiben unverändert.")
                .setNegativeButton("Abbrechen", null).setPositiveButton("Datei wählen", (d, w) -> {
                    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE);
                    launch(intent, IMPORT);
                }).show();
    }

    private void chooseExport() {
        Intent intent = new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/json").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE, "HipHopVault-Sammlung-" + new java.text.SimpleDateFormat(
                        "yyyy-MM-dd_HHmmss", Locale.ROOT).format(new java.util.Date()) + ".json");
        launch(intent, EXPORT);
    }

    private void launch(Intent intent, int code) {
        try { startActivityForResult(intent, code); }
        catch (RuntimeException e) { toast("Die Dateiauswahl ist auf diesem Gerät nicht verfügbar."); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        if (requestCode == BARCODE) {
            String code = result == null ? null : result.getStringExtra(BarcodeScannerActivity.EXTRA_BARCODE);
            String normalized = BarcodeDecoder.normalizeGtin(code);
            if (resultCode == RESULT_OK && normalized != null && !normalized.isEmpty())
                findBarcode(normalized);
            else barcodeDialog();
            return;
        }
        if (requestCode == COVER && resultCode != RESULT_OK) pendingCover = null;
        if (resultCode != RESULT_OK) return;
        Uri uri = result == null ? null : result.getData();
        if (uri == null || !"content".equals(uri.getScheme())) {
            if (requestCode == EXPORT) toast("Kein erreichbarer Speicherort. Wähle einen Ordner auf diesem Gerät.");
            return;
        }
        if (requestCode == IMPORT) {
            async(() -> {
                JSONObject count;
                try (InputStream input = getContentResolver().openInputStream(uri)) {
                    if (input == null) throw new IOException("Backup unavailable");
                    count = store.readBackup(new InputStreamReader(input, StandardCharsets.UTF_8));
                }
                ui(() -> {
                    refresh(true);
                    new AlertDialog.Builder(this).setTitle("Import abgeschlossen")
                            .setMessage(count.optInt("added") + " hinzugefügt\n" + count.optInt("duplicates")
                                    + " Dubletten übersprungen\n" + count.optInt("invalid") + " ungültige Einträge")
                            .setPositiveButton("OK", null).show();
                });
            }, e -> toast("Import fehlgeschlagen: ungültiges JSON oder kein Dateizugriff."));
        } else if (requestCode == EXPORT) {
            toast("JSON-Sicherung wird geschrieben und geprüft …");
            async(() -> {
                int count = VaultBackup.exportTo(store, getCacheDir(), getContentResolver(), uri);
                ui(() -> new AlertDialog.Builder(this).setTitle("JSON-Sicherung gespeichert")
                        .setMessage(count + " Einträge exportiert. Die gespeicherte Datei wurde geprüft.")
                        .setPositiveButton("OK", null).show());
            }, e -> new AlertDialog.Builder(this).setTitle("JSON-Sicherung nicht gespeichert")
                    .setMessage("Die Datei konnte nicht vollständig geschrieben oder geprüft werden. "
                            + "Verwende sie nicht als Backup. Wähle beim nächsten Versuch einen "
                            + "lokalen Ordner wie Downloads. Deine Sammlung wurde nicht verändert.")
                    .setPositiveButton("OK", null).show());
        } else if (requestCode == COVER) {
            CoverReceiver receiver = pendingCover;
            pendingCover = null;
            if (receiver == null) return;
            async(() -> {
                byte[] contents;
                try (InputStream input = getContentResolver().openInputStream(uri)) { contents = bytes(input, MAX_COVER); }
                Bitmap bitmap = decode(contents, 1200);
                if (bitmap == null) throw new IOException("Invalid artwork");
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try {
                    for (int quality = 92; quality >= 32; quality -= 10) {
                        out.reset();
                        if (!bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out)) throw new IOException("Compress");
                        if (out.size() <= 950_000) break;
                    }
                    if (out.size() > 950_000) throw new IOException("Cover exceeds album limit");
                } finally { bitmap.recycle(); }
                String image = "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
                ui(() -> receiver.accept(image));
            }, e -> toast("Cover nicht lesbar oder größer als 5 MB."));
        }
    }

    private final class AlbumAdapter extends BaseAdapter {
        List<JSONObject> items = new ArrayList<>();
        @Override public int getCount() { return items.size(); }
        @Override public Object getItem(int position) { return items.get(position); }
        @Override public long getItemId(int position) { return items.get(position).optLong("id"); }
        @Override public boolean hasStableIds() { return true; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int position) { return grid ? 1 : 0; }
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row holder;
            if (recycled == null) {
                LinearLayout shell = column();
                if (!grid) shell.setPadding(0, 0, 0, dp(7));
                LinearLayout tile = grid ? column() : row();
                tile.setGravity(grid ? Gravity.START : Gravity.CENTER_VERTICAL);
                tile.setPadding(dp(grid ? 5 : 9), dp(grid ? 5 : 9), dp(grid ? 5 : 12), dp(grid ? 8 : 9));
                tile.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28eac276), surface(PANEL, 15, LINE), null));
                shell.addView(tile, new LinearLayout.LayoutParams(-1, -2));
                ImageView image = grid ? new SquareCoverView() : new ImageView(MainActivity.this);
                image.setBackground(surface(PANEL2, 8, LINE));
                image.setClipToOutline(true);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                tile.addView(image, new LinearLayout.LayoutParams(grid ? -1 : dp(62), grid ? -2 : dp(62)));
                LinearLayout caption = column();
                LinearLayout.LayoutParams caps = grid ? new LinearLayout.LayoutParams(-1, -2) : new LinearLayout.LayoutParams(0, -2, 1);
                if (grid) {
                    caps.topMargin = dp(7);
                    caption.setPadding(dp(4), 0, dp(4), 0);
                } else caps.leftMargin = dp(12);
                tile.addView(caption, caps);
                TextView title = label("", grid ? 15 : 17, TEXT);
                title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                title.setMaxLines(2);
                title.setEllipsize(TextUtils.TruncateAt.END);
                if (grid) title.setMinLines(2);
                caption.addView(title);
                TextView artist = label("", grid ? 13 : 14, GOLD);
                artist.setMaxLines(1);
                artist.setEllipsize(TextUtils.TruncateAt.END);
                add(caption, artist, 3);
                TextView meta = label("", 12, MUTED);
                meta.setMaxLines(1);
                add(caption, meta, 4);
                TextView attribution = label(DISCOGS_ATTRIBUTION, 12, GOLD);
                if (grid) attribution.setMaxLines(1);
                attribution.setPaintFlags(attribution.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
                attribution.setPadding(0, dp(4), 0, dp(4));
                add(caption, attribution, 2);
                shell.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
                holder = new Row(image, title, artist, meta, attribution);
                shell.setTag(holder);
                recycled = shell;
            } else holder = (Row) recycled.getTag();

            JSONObject album = items.get(position);
            holder.title.setText(album.optString("title"));
            holder.artist.setText(album.optString("artist"));
            String meta = join(" · ", album.optString("format"), album.optString("year"),
                    album.optBoolean("wish") ? "Wunschliste" : "", album.optBoolean("favorite") ? "★ Favorit" : "");
            holder.meta.setText(meta);
            holder.meta.setVisibility(grid || meta.isEmpty() ? View.GONE : View.VISIBLE);
            String link = discogsUrl(album);
            holder.attribution.setVisibility(link.isEmpty() ? (grid ? View.INVISIBLE : View.GONE) : View.VISIBLE);
            holder.attribution.setOnClickListener(link.isEmpty() ? null : v -> openLink(Uri.parse(link)));
            holder.attribution.setFocusable(false);
            loadArt(holder.image, displayedCover(album), grid ? 384 : 192);
            return recycled;
        }
    }

    private final class SquareCoverView extends ImageView {
        SquareCoverView() { super(MainActivity.this); }

        @Override protected void onMeasure(int widthSpec, int heightSpec) {
            int side = View.MeasureSpec.getSize(widthSpec);
            int exact = View.MeasureSpec.makeMeasureSpec(side, View.MeasureSpec.EXACTLY);
            super.onMeasure(exact, exact);
        }
    }

    private static final class Row {
        final ImageView image;
        final TextView title, artist, meta, attribution;
        Row(ImageView image, TextView title, TextView artist, TextView meta, TextView attribution) {
            this.image = image; this.title = title; this.artist = artist; this.meta = meta; this.attribution = attribution;
        }
    }

    private static String displayedCover(JSONObject album) {
        String cover = album.optString("cover");
        if (cover.contains(".mzstatic.com/") || "iTunes".equalsIgnoreCase(album.optString("coverSource"))) {
            Uri link = Uri.parse(album.optString("itunesUrl"));
            if (!"https".equalsIgnoreCase(link.getScheme()) || !sameDomain(link.getHost(), "apple.com")) return "";
        }
        return cover;
    }

    private void loadArt(ImageView target, String path, int size) {
        String key = size + ":" + path;
        Object binding = new Object();
        target.setTag(binding);
        target.setImageResource(R.drawable.ic_vault);
        if (path.isEmpty()) return;
        Bitmap cached = images.get(key);
        if (cached != null) { target.setImageBitmap(cached); return; }
        try {
            art.execute(() -> {
                try {
                    byte[] content = path.startsWith("data:") ? imageDataUrl(path) : fetchImage(path);
                    Bitmap bitmap = decode(content, size);
                    if (bitmap == null) return;
                    images.put(key, bitmap);
                    ui(() -> { if (target.getTag() == binding) target.setImageBitmap(bitmap); });
                } catch (IOException | RuntimeException ignored) { /* Keep placeholder; repeat on next render. */ }
            });
        } catch (RejectedExecutionException ignored) { /* Activity is closing. */ }
    }

    private static byte[] imageDataUrl(String path) throws IOException {
        int comma = path.indexOf(',');
        if (comma < 0 || comma > 64 || path.length() - comma - 1 > MAX_COVER * 4L / 3 + 8
                || !path.substring(0, comma).matches("(?i)data:image/(png|jpe?g|webp|gif);base64")) {
            throw new IOException("Unsupported artwork");
        }
        return Base64.decode(path.substring(comma + 1), Base64.DEFAULT);
    }

    private static boolean sameDomain(String host, String domain) {
        if (host == null) return false;
        String h = host.toLowerCase(Locale.ROOT);
        return h.equals(domain) || h.endsWith("." + domain);
    }

    private static boolean permittedCover(String path) {
        try {
            URL url = new URL(path);
            String host = url.getHost();
            if (!"https".equalsIgnoreCase(url.getProtocol()) || url.getUserInfo() != null
                    || url.getPort() != -1 && url.getPort() != 443 || path.length() > 4096) return false;
            return host.equalsIgnoreCase("coverartarchive.org") || sameDomain(host, "archive.org")
                    || sameDomain(host, "mzstatic.com") || sameDomain(host, "discogs.com") || sameDomain(host, "discogs.net") || sameDomain(host, "discogsusercontent.com");
        } catch (Exception e) { return false; }
    }

    private static byte[] fetchImage(String url) throws IOException {
        for (int i = 0; i < 5; i++) {
            if (!permittedCover(url)) throw new IOException("Untrusted artwork URL");
            HttpsURLConnection con = (HttpsURLConnection) new URL(url).openConnection();
            try {
                con.setConnectTimeout(5000);
                con.setReadTimeout(7000);
                con.setInstanceFollowRedirects(false);
                con.setRequestProperty("Accept", "image/*");
                con.setRequestProperty("User-Agent", "HipHopVault/2.0 (+https://github.com/LosPollos21/HipHopVault)");
                int status = con.getResponseCode();
                if (status == 301 || status == 302 || status == 303 || status == 307 || status == 308) {
                    String redirect = con.getHeaderField("Location");
                    if (redirect == null) throw new IOException("Missing redirect");
                    URL destination = new URL(new URL(url), redirect);
                    String candidate = destination.toExternalForm();
                    if ("http".equalsIgnoreCase(destination.getProtocol())
                            && sameDomain(destination.getHost(), "archive.org") && destination.getPort() == -1) {
                        candidate = "https:" + candidate.substring(candidate.indexOf(':') + 1);
                    }
                    url = candidate;
                    continue;
                }
                String type = con.getContentType();
                if (status != 200 || type == null || !type.toLowerCase(Locale.ROOT).startsWith("image/")
                        || con.getContentLengthLong() > MAX_COVER) throw new IOException("Unavailable artwork");
                try (InputStream input = con.getInputStream()) { return bytes(input, MAX_COVER); }
            } finally { con.disconnect(); }
        }
        throw new IOException("Too many redirects");
    }

    private static Bitmap decode(byte[] contents, int targetSize) {
        if (contents.length == 0 || contents.length > MAX_COVER) return null;
        BitmapFactory.Options opts = new BitmapFactory.Options();
        opts.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(contents, 0, contents.length, opts);
        if (opts.outWidth <= 0 || opts.outHeight <= 0 || (long) opts.outWidth * opts.outHeight > 120_000_000L) return null;
        int dimension = Math.max(opts.outWidth, opts.outHeight);
        opts.inSampleSize = 1;
        while (dimension / (opts.inSampleSize * 2) >= targetSize) opts.inSampleSize *= 2;
        opts.inJustDecodeBounds = false;
        Bitmap result = BitmapFactory.decodeByteArray(contents, 0, contents.length, opts);
        if (result == null) return null;
        int longest = Math.max(result.getWidth(), result.getHeight());
        if (longest <= targetSize) return result;
        Bitmap scaled = Bitmap.createScaledBitmap(result, Math.max(1, result.getWidth() * targetSize / longest),
                Math.max(1, result.getHeight() * targetSize / longest), true);
        if (scaled != result) result.recycle();
        return scaled;
    }

    private static byte[] bytes(InputStream input, int limit) throws IOException {
        if (input == null) throw new IOException("No input");
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        for (int n; (n = input.read(buffer)) != -1;) {
            if (out.size() > limit - n) throw new IOException("Input too large");
            out.write(buffer, 0, n);
        }
        return out.toByteArray();
    }

    private static String tracks(JSONObject album) {
        JSONArray array = album.optJSONArray("tracks");
        if (array == null) return album.optString("tracks");
        StringBuilder text = new StringBuilder();
        for (int i = 0; i < array.length(); i++) {
            JSONObject t = array.optJSONObject(i);
            String name = t == null ? array.optString(i) : t.optString("title");
            if (name.isEmpty()) continue;
            if (text.length() != 0) text.append('\n');
            text.append(name);
        }
        return text.toString();
    }
    private static String join(String separator, String... values) {
        StringBuilder out = new StringBuilder();
        for (String value : values) {
            if (value == null || value.trim().isEmpty()) continue;
            if (out.length() != 0) out.append(separator);
            out.append(value.trim());
        }
        return out.toString();
    }

    private interface Task { void run() throws Exception; }
    private interface Failure { void accept(Exception error); }
    private void async(Task operation, Failure failure) {
        data.execute(() -> {
            try { operation.run(); }
            catch (Exception error) { ui(() -> failure.accept(error)); }
        });
    }
    private void ui(Runnable change) {
        main.post(() -> { if (!isDestroyed() && !isFinishing()) change.run(); });
    }
    private void toast(String message) { Toast.makeText(this, message, Toast.LENGTH_SHORT).show(); }
    private String value(EditText input) { return input.getText().toString().trim(); }
    private int dp(int px) { return Math.round(px * getResources().getDisplayMetrics().density); }
    private LinearLayout row() { return new LinearLayout(this); }
    private LinearLayout column() { LinearLayout l = row(); l.setOrientation(LinearLayout.VERTICAL); return l; }
    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1); }
    private void add(LinearLayout layout, View view, int margin) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(margin);
        layout.addView(view, p);
    }
    private TextView label(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(color);
        return text;
    }
    private GradientDrawable surface(int fill, int radius, int stroke) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fill);
        bg.setCornerRadius(dp(radius));
        if (stroke != Color.TRANSPARENT) bg.setStroke(dp(1), stroke);
        return bg;
    }
    private Button button(String text, boolean primary, Runnable click) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        b.setTextColor(primary ? 0xff221b0d : TEXT);
        b.setPadding(dp(12), dp(8), dp(12), dp(8));
        b.setMinHeight(dp(48)); b.setMinimumHeight(dp(48));
        b.setMinWidth(0); b.setMinimumWidth(0);
        b.setBackground(new RippleDrawable(ColorStateList.valueOf(primary ? 0x40000000 : 0x35eac276),
                surface(primary ? GOLD : PANEL2, 11, primary ? Color.TRANSPARENT : LINE), null));
        b.setOnClickListener(v -> click.run());
        return b;
    }
    private LinearLayout dialogBody() {
        LinearLayout c = column();
        c.setPadding(dp(23), dp(8), dp(23), dp(16));
        return c;
    }
    private ScrollView scroller(LinearLayout c) {
        ScrollView s = new ScrollView(this);
        s.setFillViewport(false);
        s.addView(c);
        return s;
    }
    private EditText field(String hint, String initial, boolean wraps) {
        EditText e = new EditText(this);
        e.setTextSize(16);
        e.setTextColor(TEXT); e.setHintTextColor(MUTED);
        e.setPadding(dp(12), dp(10), dp(12), dp(10));
        e.setMinHeight(dp(48));
        e.setBackground(surface(PANEL, 11, LINE));
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_TEXT | (wraps ? InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES : 0));
        e.setSingleLine(!wraps);
        if (wraps) { e.setMinLines(2); e.setGravity(Gravity.TOP | Gravity.START); }
        e.setText(initial);
        return e;
    }
    private EditText input(LinearLayout body, String name, String initial, boolean multiline) {
        TextView caption = label(name, 13, MUTED);
        add(body, caption, 10);
        EditText e = field(name, initial, multiline);
        e.setId(View.generateViewId());
        caption.setLabelFor(e.getId());
        add(body, e, 4);
        return e;
    }
    private CheckBox check(String label, boolean checked) {
        CheckBox checkbox = new CheckBox(this);
        checkbox.setText(label);
        checkbox.setTextColor(TEXT);
        checkbox.setChecked(checked);
        return checkbox;
    }
}
