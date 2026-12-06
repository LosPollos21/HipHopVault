package de.vault.hiphop.next;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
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
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.Base64;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.RejectedExecutionException;

import javax.net.ssl.HttpsURLConnection;

public final class MainActivity extends Activity {
    private static final int BG = 0xff101012, PANEL = 0xff19191d, PANEL2 = 0xff232328;
    private static final int GOLD = 0xffeac276, TEXT = 0xfffaf4e9, MUTED = 0xffbfb7aa, LINE = 0xff38312a;
    private static final int IMPORT = 110, EXPORT = 111, COVER = 112;
    private static final int MAX_BACKUP = 48 * 1024 * 1024, MAX_COVER = 5 * 1024 * 1024;
    private static final String DISCOGS_ATTRIBUTION = "Data provided by Discogs";
    private static final String DISCOGS_NOTICE = "This application uses Discogs’ API but is not affiliated with, "
            + "sponsored or endorsed by Discogs. ‘Discogs’ is a trademark of Zink Media, LLC.";
    private static final String[] FILTERS = {"Alle Einträge", "Sammlung", "Wunschliste", "Favoriten", "Vinyl", "CD", "Tape"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService data = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor art = new ThreadPoolExecutor(2, 2, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(96), new ThreadPoolExecutor.DiscardOldestPolicy());
    private final LruCache<String, Bitmap> images = new LruCache<String, Bitmap>(12 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap value) { return value.getAllocationByteCount() + key.length() * 2; }
    };
    private VaultStore store;
    private TextView stats, jobsButton, empty;
    private EditText search;
    private ListView list;
    private AlbumAdapter adapter;
    private List<JSONObject> albums = new ArrayList<>(), jobs = new ArrayList<>();
    private boolean foreground, querying;
    private int filter;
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
        stats = label("2.0   /   SAMMLUNG", 12, MUTED);
        stats.setLetterSpacing(.08f);
        add(root, stats, 5);

        LinearLayout actions = row();
        actions.addView(button("+  Album finden", true, this::onlineDialog), weighted());
        LinearLayout.LayoutParams second = weighted();
        second.leftMargin = dp(8);
        actions.addView(button("Manuell", false, () -> editDialog(null)), second);
        add(root, actions, 16);

        search = field("Sammlung durchsuchen", "", false);
        search.setSingleLine(true);
        search.setInputType(InputType.TYPE_CLASS_TEXT);
        search.setText(state == null ? "" : state.getString("query", ""));
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { renderAlbums(); }
            @Override public void afterTextChanged(Editable s) {}
        });
        add(root, search, 12);

        LinearLayout options = row();
        options.setGravity(Gravity.CENTER_VERTICAL);
        Spinner selector = spinner(FILTERS);
        filter = state == null ? 0 : state.getInt("filter", 0);
        selector.setSelection(filter);
        selector.setContentDescription("Sammlungsfilter");
        selector.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> v, View cell, int index, long id) {
                filter = index;
                renderAlbums();
            }
            @Override public void onNothingSelected(AdapterView<?> v) {}
        });
        options.addView(selector, weighted());
        jobsButton = button("Aufträge", false, this::jobsDialog);
        LinearLayout.LayoutParams jp = new LinearLayout.LayoutParams(-2, dp(44));
        jp.leftMargin = dp(8);
        options.addView(jobsButton, jp);
        add(root, options, 9);
        FrameLayout listings = new FrameLayout(this);
        LinearLayout.LayoutParams listingParams = new LinearLayout.LayoutParams(-1, 0, 1);
        listingParams.topMargin = dp(8);
        root.addView(listings, listingParams);
        list = new ListView(this);
        list.setDivider(null);
        list.setClipToPadding(false);
        list.setPadding(0, 0, 0, dp(8));
        adapter = new AlbumAdapter();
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
        art.shutdownNow();
        super.onDestroy();
    }
    @Override protected void onSaveInstanceState(Bundle out) {
        out.putString("query", search.getText().toString());
        out.putInt("filter", filter);
        super.onSaveInstanceState(out);
    }

    private void refresh(boolean force) {
        if (querying && !force) return;
        querying = true;
        String old = jobFingerprint;
        async(() -> {
            List<JSONObject> currentJobs = store.jobs();
            String newFingerprint = currentJobs.toString();
            List<JSONObject> currentAlbums = force || !newFingerprint.equals(old) ? store.albums() : null;
            ui(() -> {
                querying = false;
                jobs = currentJobs;
                jobFingerprint = newFingerprint;
                if (currentAlbums != null) {
                    albums = currentAlbums;
                    renderAlbums();
                }
                renderJobsButton();
                renderJobsPanel();
            });
        }, error -> {
            querying = false;
            if (force) toast("Sammlung konnte nicht gelesen werden.");
        });
    }

    private void renderAlbums() {
        if (adapter == null) return;
        String q = normalize(search.getText().toString());
        List<JSONObject> shown = new ArrayList<>();
        int count = 0, wish = 0;
        for (JSONObject album : albums) {
            boolean wanted = album.optBoolean("wish");
            if (wanted) wish++; else count++;
            String format = album.optString("format").toLowerCase(Locale.ROOT);
            boolean valid;
            switch (filter) {
                case 1: valid = !wanted; break;
                case 2: valid = wanted; break;
                case 3: valid = album.optBoolean("favorite"); break;
                case 4: valid = format.contains("vinyl"); break;
                case 5: valid = format.contains("cd"); break;
                case 6: valid = format.contains("tape") || format.contains("cassette"); break;
                default: valid = true;
            }
            if (!valid) continue;
            String value = normalize(album.optString("artist") + " " + album.optString("title") + " "
                    + album.optString("year") + " " + album.optString("label") + " " + tracks(album));
            for (String word : q.split("\\s+")) if (!value.contains(word)) { valid = false; break; }
            if (valid) shown.add(album);
        }
        stats.setText(count + " IN DER SAMMLUNG" + "   /   " + wish + " AUF DER WUNSCHLISTE");
        empty.setText(albums.isEmpty() ? "Deine Sammlung ist noch leer.\nFinde ein Album oder importiere eine JSON-Sicherung über das Menü."
                : "Keine Alben für diese Suche oder Auswahl.");
        adapter.items = shown;
        adapter.notifyDataSetChanged();
    }

    private void onlineDialog() {
        LinearLayout body = dialogBody();
        body.addView(label("Gesucht wird nach Künstler und Albumtitel. Der Auftrag läuft im Hintergrund, auch wenn du die App verlässt.", 14, MUTED));
        EditText artist = input(body, "Künstler", "", false);
        EditText title = input(body, "Albumtitel", "", false);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle("Album automatisch finden")
                .setView(scroller(body)).setNegativeButton("Abbrechen", null).setPositiveButton("Einreihen", null).create();
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String a = value(artist), t = value(title);
            if (a.isEmpty()) { artist.setError("Künstler fehlt"); return; }
            if (t.isEmpty()) { title.setError("Albumtitel fehlt"); return; }
            v.setEnabled(false);
            async(() -> {
                VaultJobs.add(getApplicationContext(), a, t);
                ui(() -> { dialog.dismiss(); toast("Suchauftrag gespeichert."); refresh(true); });
            }, error -> { v.setEnabled(true); toast(error instanceof IllegalArgumentException
                    ? "Dieses Album ist bereits vorhanden oder wird gesucht." : "Der Suchauftrag konnte nicht gespeichert werden."); });
        });
    }

    private void showMenu() {
        String[] options = {"Fehlende Albumdaten ergänzen", "JSON importieren", "JSON exportieren", "Discogs-Token einstellen", "Über Hip-Hop Vault 2.0"};
        new AlertDialog.Builder(this).setTitle("Dein Vault").setItems(options, (d, choice) -> {
            switch (choice) {
                case 0: enrichDialog(); break;
                case 1: chooseImport(); break;
                case 2: chooseExport(); break;
                case 3: tokenDialog(); break;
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

    private static boolean active(JSONObject job) {
        String status = job.optString("status");
        return "pending".equals(status) || "running".equals(status) || "retry".equals(status);
    }

    private void renderJobsButton() {
        int n = 0;
        for (JSONObject j : jobs) if (active(j)) n++;
        jobsButton.setText(n == 0 ? "Aufträge" : "Aufträge · " + n);
    }

    private String jobFingerprintRendered;
    private void renderJobsPanel() {
        if (jobPanel == null) return;
        String snapshot = jobs.toString();
        if (snapshot.equals(jobFingerprintRendered)) return;
        jobFingerprintRendered = snapshot;
        jobPanel.removeAllViews();
        if (jobs.isEmpty()) {
            jobPanel.addView(label("Noch keine Aufträge.", 15, MUTED));
            return;
        }
        int open = 0;
        for (JSONObject j : jobs) if (active(j)) open++;
        jobPanel.addView(label(jobs.size() + " GESAMT  /  " + open + " OFFEN", 11, GOLD));
        List<JSONObject> displayed = new ArrayList<>(jobs);
        displayed.sort((a, b) -> {
            int byActive = Boolean.compare(active(b), active(a));
            return byActive != 0 ? byActive : Long.compare(b.optLong("id"), a.optLong("id"));
        });
        if (displayed.size() > 80) add(jobPanel, label("Die 80 wichtigsten bzw. neuesten Aufträge werden angezeigt.", 13, MUTED), 6);
        for (JSONObject j : displayed.subList(0, Math.min(80, displayed.size()))) {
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
            if ("failed".equals(status) || "not_found".equals(status)) {
                Button retry = button("Erneut versuchen", false, () -> async(() -> {
                    VaultJobs.retry(getApplicationContext(), j.optLong("id"));
                    ui(() -> { toast("Auftrag erneut eingereiht."); refresh(true); });
                }, e -> toast("Der Auftrag konnte nicht erneut eingereiht werden.")));
                add(card, retry, 6);
            }
            add(jobPanel, card, 8);
        }
    }

    private static String statusText(String status) {
        switch (status) {
            case "pending": return "Wartet";
            case "running": return "Wird verarbeitet";
            case "retry": return "Wird automatisch wiederholt";
            case "complete": return "Abgeschlossen";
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
            body.addView(image, new LinearLayout.LayoutParams(-1, dp(232)));
            loadArt(image, cover, 1200);
        }
        TextView artist = label(album.optString("artist"), 17, GOLD);
        artist.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        add(body, artist, cover.isEmpty() ? 0 : 13);
        String tags = join(" · ", album.optString("format"), album.optString("year"), album.optString("label"),
                album.optBoolean("wish") ? "Wunschliste" : "", album.optBoolean("favorite") ? "★ Favorit" : "");
        if (!tags.isEmpty()) add(body, label(tags, 14, MUTED), 6);
        details(body, "Pressung", album.optString("pressing"));
        details(body, "Zustand", album.optString("condition"));
        details(body, "Kaufpreis", album.optString("price"));
        details(body, "Wert", album.optString("value"));
        details(body, "Titelliste", tracks(album));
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
        dialog.show();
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

    private void editDialog(JSONObject original) {
        JSONObject old = original == null ? new JSONObject() : original;
        LinearLayout body = dialogBody();
        String[] fields = {"artist", "title", "format", "year", "label", "condition", "pressing", "price", "value", "tracks", "notes", "cover"};
        String[] names = {"Künstler", "Albumtitel", "Format (Vinyl / CD / Tape)", "Jahr", "Label", "Zustand",
                "Pressung", "Kaufpreis", "Wert", "Titelliste", "Notizen", "Cover-Link (HTTPS)"};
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
        CheckBox enrich = check("Fehlende Angaben online ergänzen", true);
        if (original == null) add(body, enrich, 6);

        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(original == null ? "Album manuell hinzufügen" : "Album bearbeiten")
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
            JSONObject patch = new JSONObject();
            try {
                if (original != null) patch.put("id", old.getLong("id"));
                for (int i = 0; i < fields.length - 1; i++) {
                    String edited = value(cells[i]);
                    if (original == null || !edited.equals(initial[i].trim())) patch.put(fields[i], edited);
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
                .putExtra(Intent.EXTRA_TITLE, "HipHopVault-2.0-Sammlung.json");
        launch(intent, EXPORT);
    }

    private void launch(Intent intent, int code) {
        try { startActivityForResult(intent, code); }
        catch (RuntimeException e) { toast("Die Dateiauswahl ist auf diesem Gerät nicht verfügbar."); }
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent result) {
        super.onActivityResult(requestCode, resultCode, result);
        if (requestCode == COVER && resultCode != RESULT_OK) pendingCover = null;
        if (resultCode != RESULT_OK || result == null || result.getData() == null) return;
        Uri uri = result.getData();
        if (!"content".equals(uri.getScheme())) return;
        if (requestCode == IMPORT) {
            async(() -> {
                byte[] contents;
                try (InputStream input = getContentResolver().openInputStream(uri)) { contents = bytes(input, MAX_BACKUP); }
                String json = new String(contents, StandardCharsets.UTF_8);
                if (json.startsWith("\ufeff")) json = json.substring(1);
                JSONObject count = store.importJson(json);
                ui(() -> {
                    refresh(true);
                    new AlertDialog.Builder(this).setTitle("Import abgeschlossen")
                            .setMessage(count.optInt("added") + " hinzugefügt\n" + count.optInt("duplicates")
                                    + " Dubletten übersprungen\n" + count.optInt("invalid") + " ungültige Einträge")
                            .setPositiveButton("OK", null).show();
                });
            }, e -> toast("Import fehlgeschlagen: ungültiges JSON, eine zu große Datei oder kein Dateizugriff."));
        } else if (requestCode == EXPORT) {
            async(() -> {
                byte[] json = store.exportJson().getBytes(StandardCharsets.UTF_8);
                try (OutputStream output = getContentResolver().openOutputStream(uri, "wt")) {
                    if (output == null) throw new IOException("Keine Ausgabedatei");
                    output.write(json);
                }
                ui(() -> toast("JSON-Sicherung exportiert."));
            }, e -> toast("JSON-Sicherung konnte nicht gespeichert werden."));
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
        @Override public View getView(int position, View recycled, ViewGroup parent) {
            Row holder;
            if (recycled == null) {
                LinearLayout shell = column();
                shell.setPadding(0, 0, 0, dp(7));
                LinearLayout tile = row();
                tile.setGravity(Gravity.CENTER_VERTICAL);
                tile.setPadding(dp(9), dp(9), dp(12), dp(9));
                tile.setBackground(new RippleDrawable(ColorStateList.valueOf(0x28eac276), surface(PANEL, 15, LINE), null));
                shell.addView(tile, new LinearLayout.LayoutParams(-1, -2));
                ImageView image = new ImageView(MainActivity.this);
                image.setBackground(surface(PANEL2, 8, LINE));
                image.setClipToOutline(true);
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                tile.addView(image, new LinearLayout.LayoutParams(dp(62), dp(62)));
                LinearLayout caption = column();
                LinearLayout.LayoutParams caps = new LinearLayout.LayoutParams(0, -2, 1);
                caps.leftMargin = dp(12);
                tile.addView(caption, caps);
                TextView title = label("", 17, TEXT);
                title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
                title.setMaxLines(2);
                caption.addView(title);
                TextView artist = label("", 14, GOLD);
                artist.setMaxLines(1);
                add(caption, artist, 3);
                TextView meta = label("", 12, MUTED);
                meta.setMaxLines(1);
                add(caption, meta, 4);
                TextView attribution = label(DISCOGS_ATTRIBUTION, 12, GOLD);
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
            holder.meta.setVisibility(meta.isEmpty() ? View.GONE : View.VISIBLE);
            String link = discogsUrl(album);
            holder.attribution.setVisibility(link.isEmpty() ? View.GONE : View.VISIBLE);
            holder.attribution.setOnClickListener(link.isEmpty() ? null : v -> openLink(Uri.parse(link)));
            holder.attribution.setFocusable(false);
            loadArt(holder.image, displayedCover(album), 192);
            return recycled;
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

    private static String normalize(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKD).replaceAll("\\p{M}+", "").toLowerCase(Locale.ROOT).trim();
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
    private Spinner spinner(String[] options) {
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> values = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, options);
        values.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(values);
        spinner.setPadding(dp(7), dp(3), dp(7), dp(3));
        spinner.setMinimumHeight(dp(48));
        return spinner;
    }
    private CheckBox check(String label, boolean checked) {
        CheckBox checkbox = new CheckBox(this);
        checkbox.setText(label);
        checkbox.setTextColor(TEXT);
        checkbox.setChecked(checked);
        return checkbox;
    }
}
