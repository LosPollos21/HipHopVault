package de.vault.hiphop.next;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteConstraintException;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.Reader;
import java.io.StringReader;
import java.io.StringWriter;
import java.io.Writer;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.List;

public final class VaultStore {
    private static volatile Database singleton;
    private static final String[] FIELDS = {"artist","title","year","label","format","tracks","cover","barcode",
            "condition","pressing","price","value","notes","wish","favorite","source","coverSource",
            "coverPixels","providerLink","itunesUrl","musicBrainzUrl","discogsUrl","musicBrainzReleaseId","musicBrainzReleaseGroupId","discogsReleaseId","itunesCollectionId","discogsAuthRequired", "_mbIdentity", "_scanEdition"};
    private static final String[] ENRICH = {"year","label","format","tracks","source",
            "providerLink","itunesUrl","musicBrainzUrl","discogsUrl","musicBrainzReleaseId","musicBrainzReleaseGroupId","discogsReleaseId","itunesCollectionId","discogsAuthRequired"};
    private static final int MAX_ALBUM_CHARS = 1_500_000;
    private final Database database;

    public VaultStore(Context context) {
        if (singleton == null) synchronized (VaultStore.class) {
            if (singleton == null) singleton = new Database(context.getApplicationContext(), "vault20.db");
        }
        database = singleton;
    }

    VaultStore(Context context, String databaseName) { database = new Database(context, databaseName); }
    void closeForTest() { database.close(); }

    private static final class Database extends SQLiteOpenHelper {
        Database(Context context, String name) { super(context, name, null, 1); setWriteAheadLoggingEnabled(true); }

        @Override public void onCreate(SQLiteDatabase db) {
            db.execSQL("CREATE TABLE albums(id INTEGER PRIMARY KEY AUTOINCREMENT, album_key TEXT NOT NULL," +
                    " edition_key TEXT NOT NULL UNIQUE, json TEXT NOT NULL)");
            db.execSQL("CREATE INDEX album_identity ON albums(album_key)");
            db.execSQL("CREATE TABLE jobs(id INTEGER PRIMARY KEY AUTOINCREMENT, album_id INTEGER," +
                    " artist TEXT NOT NULL, title TEXT NOT NULL, active_key TEXT UNIQUE," +
                    " status TEXT NOT NULL, attempts INTEGER NOT NULL DEFAULT 0, message TEXT NOT NULL DEFAULT ''," +
                    " partial TEXT, updated INTEGER NOT NULL)");
        }

        @Override public void onUpgrade(SQLiteDatabase db, int oldVersion, int newVersion) {
            throw new IllegalStateException("Fehlende Datenbankmigration " + oldVersion);
        }
    }

    public List<JSONObject> albums() {
        var list = new ArrayList<JSONObject>();
        try (Cursor c = database.getReadableDatabase().rawQuery("SELECT id,json FROM albums ORDER BY id DESC", null)) {
            while (c.moveToNext()) list.add(album(c));
        }
        return list;
    }

    private static JSONObject album(Cursor c) {
        JSONObject data = parse(c.getString(1));
        put(data, "id", c.getLong(0));
        return data;
    }

    JSONObject album(long id) { return readAlbum(database.getReadableDatabase(),id); }

    private static JSONObject readAlbum(SQLiteDatabase db, long id) {
        try (Cursor c = db.rawQuery("SELECT id,json FROM albums WHERE id=?", args(id))) {
            return c.moveToFirst() ? album(c) : null;
        }
    }

    public long save(JSONObject candidate) {
        SQLiteDatabase db = database.getWritableDatabase();
        long id = candidate.optLong("id",0);
        db.beginTransaction();
        try {
            JSONObject merged = id > 0 ? readAlbum(db,id) : new JSONObject();
            if (merged==null) throw new IllegalArgumentException("Dieses Album wurde bereits entfernt.");
            if(candidate.has("cover") && !candidate.optString("cover","").equals(merged.optString("cover",""))) {
                merged.remove("coverPixels"); merged.remove("coverSource"); merged.remove("providerLink");
            }
            String identity = Metadata.coverIdentity(merged);
            String scannedIdentity = Metadata.scannedEditionIdentity(merged);
            for(String key: FIELDS) if(!"_mbIdentity".equals(key) && !"_scanEdition".equals(key) && candidate.has(key)) {
                if(candidate.isNull(key)) merged.remove(key); else put(merged,key,candidate.opt(key));
            }
            if (!identity.equals(Metadata.coverIdentity(merged))) merged.remove("_mbIdentity");
            if (merged.has("_scanEdition") && (!identity.equals(Metadata.coverIdentity(merged))
                    || !scannedIdentity.equals(Metadata.scannedEditionIdentity(merged))))
                put(merged, "_scanEdition", "edited");
            long saved = writeAlbum(db,merged,id);
            db.setTransactionSuccessful();
            return saved;
        } catch (SQLiteConstraintException e) {
            throw new IllegalArgumentException("Dieses Album ist in dieser Ausgabe schon gespeichert.");
        } finally { db.endTransaction(); }
    }

    record ScannedAlbum(long albumId, boolean added) {}

    ScannedAlbum saveScanned(String barcode, JSONObject candidate) {
        if (!Metadata.verifiedBarcodeCandidate(candidate, barcode))
            throw new IllegalArgumentException("Kein bestätigter Barcode-Treffer.");
        JSONObject entry = new JSONObject();
        for (String field : FIELDS)
            if (candidate.has(field) && !"_mbIdentity".equals(field) && !"_scanEdition".equals(field))
                put(entry, field, candidate.opt(field));
        entry.remove("id");
        put(entry, "wish", false);
        put(entry, "barcode", barcode);
        put(entry, "_scanEdition", Metadata.scannedEditionIdentity(entry));
        String edition = Identity.editionKey(entry.optString("artist"), entry.optString("title"),
                entry.optString("format"), entry.optString("pressing"), false);
        SQLiteDatabase db = database.getWritableDatabase();
        db.beginTransaction();
        try {
            try (Cursor c = db.rawQuery("SELECT id,json,edition_key FROM albums", null)) {
                while (c.moveToNext()) {
                    JSONObject saved = album(c);
                    if (edition.equals(c.getString(2))
                            || Metadata.sameBarcode(barcode, saved.optString("barcode"))) {
                        db.setTransactionSuccessful();
                        return new ScannedAlbum(saved.optLong("id"), false);
                    }
                }
            }
            long id = writeAlbum(db, entry, 0);
            queue(db, id, entry.optString("artist"), entry.optString("title"));
            db.setTransactionSuccessful();
            return new ScannedAlbum(id, true);
        } finally { db.endTransaction(); }
    }

    private static long writeAlbum(SQLiteDatabase db, JSONObject input, long id) {
        JSONObject clean = cleaned(input);
        ContentValues values = new ContentValues();
        String artist = clean.optString("artist"), title = clean.optString("title");
        values.put("album_key", Identity.albumKey(artist, title));
        values.put("edition_key", Identity.editionKey(artist,title,clean.optString("format"),
                clean.optString("pressing"),clean.optBoolean("wish")));
        values.put("json", clean.toString());
        if (id == 0) return db.insertOrThrow("albums", null, values);
        if (db.update("albums",values,"id=?",args(id)) != 1)
            throw new IllegalArgumentException("Dieses Album wurde bereits entfernt.");
        return id;
    }

    private static JSONObject cleaned(JSONObject input) {
        JSONObject clean = new JSONObject();
        for (String key : FIELDS) {
            Object value = input.opt(key);
            if (value == null || value == JSONObject.NULL) continue;
            if ("wish".equals(key) || "favorite".equals(key) || "discogsAuthRequired".equals(key)) {
                if (value instanceof Boolean) put(clean,key,value);
            } else if ("tracks".equals(key) && value instanceof JSONArray) {
                JSONArray tracks = new JSONArray();
                JSONArray original = (JSONArray) value;
                for (int i=0; i<Math.min(500,original.length()); i++)
                    if (original.opt(i) instanceof String) tracks.put(original.optString(i));
                put(clean,key,tracks);
            } else if (value instanceof String || value instanceof Number) {
                String s = value.toString().trim();
                if (key.equals("cover")) {
                    if (!(s.startsWith("https://") || s.startsWith("data:image/jpeg;base64,") ||
                          s.startsWith("data:image/png;base64,") || s.startsWith("data:image/webp;base64,"))) continue;
                } else if ((key.equals("providerLink") || key.endsWith("Url")) && !s.startsWith("https://")) {
                    continue;
                } else if (s.length() > ("artist".equals(key) || "title".equals(key) ? 250 : 40_000)) {
                    throw new IllegalArgumentException("Ein Albumfeld ist zu lang.");
                }
                put(clean,key,value instanceof Number ? value : s);
            }
        }
        requireIdentity(clean.optString("artist"),clean.optString("title"));
        if (clean.toString().length() > MAX_ALBUM_CHARS) throw new IllegalArgumentException("Album oder Cover ist zu groß.");
        return clean;
    }

    static void requireIdentity(String artist, String title) {
        if (artist.length()>250 || title.length()>250 || Identity.normalize(artist).isEmpty() ||
                Identity.normalize(title).isEmpty()) throw new IllegalArgumentException("Bitte Künstler und Albumtitel angeben (max. 250 Zeichen).");
    }

    public void delete(long id) { database.getWritableDatabase().delete("albums","id=?",args(id)); }

    public String exportJson() {
        StringWriter writer = new StringWriter();
        try { writeBackup(writer); }
        catch (IOException e) { throw new IllegalStateException(e); }
        return writer.toString();
    }

    int writeBackup(Writer writer) throws IOException {
        int count = 0;
        SQLiteDatabase db = database.getReadableDatabase();
        db.beginTransactionNonExclusive();
        try {
            writer.write("{\"version\":2,\"albums\":[");
            try (Cursor cursor = db.rawQuery("SELECT id,json FROM albums ORDER BY id DESC", null)) {
                while (cursor.moveToNext()) {
                    JSONObject row = album(cursor);
                    row.remove("_scanEdition");
                    if (count > 0) writer.write(',');
                    writer.write(row.toString());
                    count++;
                }
            }
            writer.write("]}");
            db.setTransactionSuccessful();
            return count;
        } finally { db.endTransaction(); }
    }

    public JSONObject importJson(String text) {
        try { return readBackup(new StringReader(text)); }
        catch (IOException e) { throw new IllegalArgumentException("Keine gültige Vault-Sicherungsdatei.", e); }
    }

    JSONObject readBackup(Reader source) throws IOException {
        SQLiteDatabase db = database.getWritableDatabase();
        db.beginTransaction();
        try (JsonReader reader = new JsonReader(source)) {
            JSONObject outcome = null;
            if (reader.peek() == JsonToken.BEGIN_ARRAY) {
                outcome = readBackupAlbums(db, reader);
            } else {
                reader.beginObject();
                while (reader.hasNext()) {
                    if ("albums".equals(reader.nextName())) {
                        if (outcome != null) throw new IOException("Duplicate albums field");
                        outcome = readBackupAlbums(db, reader);
                    } else reader.skipValue();
                }
                reader.endObject();
            }
            if (outcome == null || reader.peek() != JsonToken.END_DOCUMENT)
                throw new IOException("Invalid backup");
            db.setTransactionSuccessful();
            return outcome;
        } catch (IllegalStateException | JSONException e) {
            throw new IOException("Invalid backup", e);
        } finally { db.endTransaction(); }
    }

    private static JSONObject readBackupAlbums(SQLiteDatabase db, JsonReader reader)
            throws IOException, JSONException {
        int added = 0, duplicates = 0, invalid = 0, count = 0;
        reader.beginArray();
        while (reader.hasNext()) {
            if (++count > 100_000) throw new IOException("Too many albums");
            if (reader.peek() != JsonToken.BEGIN_OBJECT) {
                reader.skipValue();
                invalid++;
                continue;
            }
            JSONObject row = new JSONObject();
            reader.beginObject();
            while (reader.hasNext()) {
                String name = reader.nextName();
                if ("_mbIdentity".equals(name) || "_scanEdition".equals(name)
                        || !java.util.Arrays.asList(FIELDS).contains(name)) {
                    reader.skipValue();
                    continue;
                }
                JsonToken kind = reader.peek();
                if (kind == JsonToken.STRING) row.put(name, reader.nextString());
                else if (kind == JsonToken.BOOLEAN) row.put(name, reader.nextBoolean());
                else if (kind == JsonToken.NUMBER) {
                    String number = reader.nextString();
                    try { row.put(name, Long.parseLong(number)); }
                    catch (NumberFormatException e) {
                        double decimal = Double.parseDouble(number);
                        if (Double.isFinite(decimal)) row.put(name, decimal);
                    }
                } else if (kind == JsonToken.BEGIN_ARRAY && "tracks".equals(name)) {
                    JSONArray tracks = new JSONArray();
                    reader.beginArray();
                    while (reader.hasNext()) {
                        if (reader.peek() == JsonToken.STRING && tracks.length() < 500)
                            tracks.put(reader.nextString());
                        else reader.skipValue();
                    }
                    reader.endArray();
                    row.put(name, tracks);
                } else reader.skipValue();
            }
            reader.endObject();
            try { writeAlbum(db,row,0); added++; }
            catch (SQLiteConstraintException e) { duplicates++; }
            catch (IllegalArgumentException e) { invalid++; }
        }
        reader.endArray();
        return new JSONObject().put("added", added).put("duplicates", duplicates).put("invalid", invalid);
    }

    static boolean missing(JSONObject a, String field) {
        Object v = a.opt(field);
        if (v == null || v == JSONObject.NULL) return true;
        if (v instanceof JSONArray) return ((JSONArray)v).length()==0;
        return v.toString().trim().isEmpty();
    }

    static final int JOB_DETAIL_LIMIT = 80;
    // partial is app-generated JSON; only an existing album can have persisted field updates.
    private static final String PARTIAL_CHANGE = "active_key IS NOT NULL AND album_id>0 "
            + "AND instr(partial, '\"_appliedFields\":[\"')>0";
    record JobSnapshot(int total, int open, int enriched, int unchanged, int noMatch, int failed, int cancelled, int partlyEnriched,
                       List<JSONObject> details) {
        String fingerprint() { return total + ":" + open + ":" + enriched + ":" + unchanged + ":"
                + noMatch + ":" + failed + ":" + cancelled + ":" + partlyEnriched + ":" + details; }
    }

    JobSnapshot jobSnapshot() {
        // Count and select from one database snapshot, without counting only the displayed rows.
        String sql = "WITH stats AS (SELECT COUNT(*) AS total, COUNT(active_key) AS open, " +
                "COUNT(CASE WHEN status='enriched' THEN 1 END) AS enriched, " +
                "COUNT(CASE WHEN status='unchanged' THEN 1 END) AS unchanged, " +
                "COUNT(CASE WHEN status='not_found' THEN 1 END) AS no_match, " +
                "COUNT(CASE WHEN status='failed' THEN 1 END) AS failed, " +
                "COUNT(CASE WHEN status='cancelled' THEN 1 END) AS cancelled, " +
                "COUNT(DISTINCT CASE WHEN " + PARTIAL_CHANGE + " THEN album_id END) AS partly_enriched FROM jobs), " +
                "details AS (SELECT *, CASE status WHEN 'running' THEN 0 WHEN 'retry' THEN 1 " +
                "WHEN 'pending' THEN 2 ELSE 3 END AS priority FROM jobs " +
                "ORDER BY priority, updated DESC, id DESC LIMIT " + JOB_DETAIL_LIMIT + ") " +
                "SELECT d.id,d.album_id,d.artist,d.title,d.status,d.attempts,d.message,s.total,s.open,s.enriched,s.unchanged,s.no_match,s.failed,s.cancelled,s.partly_enriched " +
                "FROM stats s LEFT JOIN details d ON 1=1 ORDER BY d.priority,d.updated DESC,d.id DESC";
        var details = new ArrayList<JSONObject>();
        try (Cursor c = database.getReadableDatabase().rawQuery(sql, null)) {
            if (!c.moveToFirst()) throw new IllegalStateException("Missing job counts");
            int total = c.getInt(7), open = c.getInt(8), enriched = c.getInt(9), unchanged = c.getInt(10),
                    noMatch = c.getInt(11), failed = c.getInt(12), cancelled = c.getInt(13), partlyEnriched = c.getInt(14);
            do { if (!c.isNull(0)) details.add(job(c)); } while (c.moveToNext());
            return new JobSnapshot(total, open, enriched, unchanged, noMatch, failed, cancelled, partlyEnriched, details);
        }
    }

    List<JSONObject> recentResults() { return readJobs("WHERE active_key IS NULL OR (" + PARTIAL_CHANGE + ") ORDER BY updated DESC,id DESC LIMIT 50"); }

    record QueueEntry(long id, String status, int attempts, long updated) {}

    List<QueueEntry> queueEntries() {
        var entries = new ArrayList<QueueEntry>();
        try (Cursor c = database.getReadableDatabase().rawQuery(
                "SELECT id,status,attempts,updated FROM jobs WHERE active_key IS NOT NULL "
                        + "ORDER BY CASE status WHEN 'retry' THEN 1 ELSE 0 END, "
                        + "CASE WHEN album_id IS NULL OR album_id=0 THEN 0 ELSE 1 END, id", null)) {
            while (c.moveToNext()) entries.add(new QueueEntry(c.getLong(0), c.getString(1), c.getInt(2), c.getLong(3)));
        }
        return entries;
    }

    void recoverInterrupted() {
        database.getWritableDatabase().execSQL(
                "UPDATE jobs SET status='pending',attempts=MAX(0,attempts-1),message='' "
                        + "WHERE active_key IS NOT NULL AND status='running'");
    }

    private List<JSONObject> readJobs(String clause) {
        var list = new ArrayList<JSONObject>();
        try (Cursor c = database.getReadableDatabase().rawQuery(
                "SELECT id,album_id,artist,title,status,attempts,message FROM jobs " + clause,null)) {
            while (c.moveToNext()) list.add(job(c));
        }
        return list;
    }

    JSONObject readJob(long id) {
        try (Cursor c = database.getReadableDatabase().rawQuery(
                "SELECT id,album_id,artist,title,status,attempts,message FROM jobs WHERE id=?",args(id))) {
            return c.moveToFirst()?job(c):null;
        }
    }

    private static JSONObject job(Cursor c) {
        JSONObject j = new JSONObject();
        put(j,"id",c.getLong(0)); put(j,"albumId",c.getLong(1)); put(j,"artist",c.getString(2)); put(j,"title",c.getString(3));
        put(j,"status",c.getString(4)); put(j,"attempts",c.getInt(5)); put(j,"message",c.getString(6));
        return j;
    }

    private static String jobKey(long albumId,String artist,String title) {
        return albumId > 0 ? "enrich:" + albumId : "add:" + Identity.albumKey(artist,title);
    }

    long queue(long albumId,String artist,String title) {
        SQLiteDatabase db = database.getWritableDatabase();
        db.beginTransaction();
        try {
            long id = queue(db, albumId, artist, title);
            db.setTransactionSuccessful();
            return id;
        } finally { db.endTransaction(); }
    }

    private static long queue(SQLiteDatabase db, long albumId, String artist, String title) {
        requireIdentity(artist,title);
        String activeKey = jobKey(albumId,artist,title);
        ContentValues v = new ContentValues();
        if(albumId>0) v.put("album_id",albumId);
        v.put("artist",artist.trim()); v.put("title",title.trim()); v.put("active_key",activeKey);
        v.put("status","pending"); v.put("updated",System.currentTimeMillis());
        long id = db.insertWithOnConflict("jobs",null,v,SQLiteDatabase.CONFLICT_IGNORE);
        if (id < 0) try (Cursor c = db.rawQuery("SELECT id FROM jobs WHERE active_key=?",new String[]{activeKey})) {
            if (!c.moveToFirst()) throw new IllegalStateException("Auftrag konnte nicht gespeichert werden.");
            id=c.getLong(0);
        }
        return id;
    }

    List<Long> cancelOpen(long onlyId) {
        SQLiteDatabase db = database.getWritableDatabase();
        var ids = new ArrayList<Long>();
        db.beginTransaction();
        try {
            String where = onlyId > 0 ? "active_key IS NOT NULL AND id=?" : "active_key IS NOT NULL";
            String[] values = onlyId > 0 ? args(onlyId) : null;
            try (Cursor c = db.query("jobs", new String[]{"id"}, where, values, null, null, null)) {
                while (c.moveToNext()) ids.add(c.getLong(0));
            }
            if (!ids.isEmpty()) {
                ContentValues change = new ContentValues();
                change.put("status", "cancelled");
                change.put("message", "Suche abgebrochen. Bereits gespeicherte Angaben bleiben erhalten.");
                change.put("updated", System.currentTimeMillis());
                change.putNull("active_key");
                change.putNull("partial");
                db.update("jobs", change, where, values);
            }
            db.setTransactionSuccessful();
            return ids;
        } finally { db.endTransaction(); }
    }

    private static boolean active(SQLiteDatabase db, long id) {
        try (Cursor c = db.rawQuery("SELECT 1 FROM jobs WHERE id=? AND active_key IS NOT NULL", args(id))) {
            return c.moveToFirst();
        }
    }

    boolean begin(long id) {
        try (android.database.sqlite.SQLiteStatement statement = database.getWritableDatabase().compileStatement(
                "UPDATE jobs SET status='running', attempts=attempts+1, message='', updated=? WHERE active_key IS NOT NULL AND id=?")) {
            statement.bindLong(1,System.currentTimeMillis());
            statement.bindLong(2,id);
            return statement.executeUpdateDelete()>0;
        }
    }

    void state(long id,String status,String message,boolean terminal) {
        state(database.getWritableDatabase(),id,status,message,terminal);
    }

    private static void state(SQLiteDatabase db,long id,String status,String message,boolean terminal) {
        ContentValues v=new ContentValues();
        v.put("status",status); v.put("message",message); v.put("updated",System.currentTimeMillis());
        if (terminal) { v.putNull("active_key"); v.putNull("partial"); }
        db.update("jobs",v,"id=? AND active_key IS NOT NULL",args(id));
    }

    boolean existsForAdd(String artist,String title) {
        return existsForAdd(database.getReadableDatabase(),artist,title);
    }
    private static boolean existsForAdd(SQLiteDatabase db,String artist,String title) {
        try (Cursor c=db.rawQuery("SELECT 1 FROM albums WHERE album_key=? LIMIT 1",new String[]{Identity.albumKey(artist,title)})) {
            return c.moveToFirst();
        }
    }

    JSONObject partial(long id) {
        try(Cursor c=database.getReadableDatabase().rawQuery("SELECT partial FROM jobs WHERE id=?",args(id))) {
            return c.moveToFirst()&&!c.isNull(0)?parse(c.getString(0)):null;
        }
    }

    private static final String[] CHANGE_FIELDS = {"year", "label", "format", "tracks", "cover"};
    private static final String[] CHANGE_LABELS = {"Jahr", "Label", "Format", "Titelliste", "Cover"};

    private static LinkedHashSet<String> applied(JSONObject data) {
        var labels = new LinkedHashSet<String>();
        JSONArray previous = data.optJSONArray("_appliedFields");
        if (previous != null) {
            for (String label : CHANGE_LABELS)
                for (int i = 0; i < previous.length(); i++)
                    if (label.equals(previous.optString(i))) labels.add(label);
        }
        return labels;
    }

    void finish(JSONObject job, JSONObject data, boolean retry) {
        long id=job.optLong("id"), albumId=job.optLong("albumId");
        String artist=job.optString("artist"), title=job.optString("title");
        SQLiteDatabase db=database.getWritableDatabase();
        db.beginTransaction();
        try {
            // A cancellation and a result commit serialize in the same SQLite transaction.
            if (!active(db, id)) return;
            if (albumId==0 && existsForAdd(db,artist,title)) {
                state(db,id,"duplicate","Dieses Album ist bereits in deiner Sammlung.",true);
            } else if (albumId>0 && readAlbum(db,albumId)==null) {
                state(db,id,"complete","Album wurde aus Vault 2.0 entfernt.",true);
            } else if (data==null) {
                state(db,id,"not_found","Kein eindeutiger Treffer. Künstler und Titel prüfen.",true);
            } else {
                JSONObject current=albumId>0?readAlbum(db,albumId):new JSONObject();
                if (albumId > 0 && (!Identity.albumKey(artist,title).equals(
                        Identity.albumKey(current.optString("artist"),current.optString("title")))
                        || data.has("_scanEdition") && !data.optString("_scanEdition")
                        .equals(current.optString("_scanEdition")))) {
                    state(db,id,"complete","Album wurde während der Suche bearbeitet.",true);
                } else {
                    Object[] beforeFields = new Object[CHANGE_FIELDS.length];
                    for (int i = 0; i < CHANGE_FIELDS.length; i++) beforeFields[i] = current.opt(CHANGE_FIELDS[i]);
                    if (albumId==0) { put(current,"artist",artist); put(current,"title",title); }
                    for (String f:ENRICH) if(missing(current,f)&&!missing(data,f)) put(current,f,data.opt(f));
                    if (!missing(data,"cover") && (missing(current,"cover") ||
                            (!data.has("_scanEdition") && !current.optString("cover").startsWith("data:") && current.optInt("coverPixels")>0 &&
                                    data.optInt("coverPixels")>current.optInt("coverPixels")))) {
                        for (String key : new String[]{"cover","coverPixels","coverSource"})
                            if (data.has(key)) put(current,key,data.opt(key)); else current.remove(key);
                        if (!missing(data,"providerLink")) put(current,"providerLink",data.opt("providerLink")); else current.remove("providerLink");
                    }
                    if (albumId==0 && retry) {
                        // Save partial metadata privately until this job can atomically create the album.
                        ContentValues saved=new ContentValues();
                        saved.put("partial",data.toString());
                        db.update("jobs",saved,"id=? AND active_key IS NOT NULL",args(id));
                        state(db,id,"retry","Teilergebnis. Suche wird automatisch fortgesetzt.",false);
                    } else {
                        if (Metadata.canTrustCoverIdentity(current, data)) put(current, "_mbIdentity", Metadata.coverIdentity(current));
                        boolean written=true;
                        try { writeAlbum(db,current,albumId); }
                        catch(SQLiteConstraintException e) {
                            if (albumId == 0) written=false;
                            else {
                                // Keep the original edition when the inferred format collides.
                                JSONObject before = readAlbum(db,albumId);
                                if (before.has("format")) put(current,"format",before.opt("format")); else current.remove("format");
                                current.remove("_mbIdentity");
                                writeAlbum(db,current,albumId);
                            }
                        }
                        if (!written) state(db,id,"duplicate","Diese Ausgabe ist bereits gespeichert.",true);
                        else if (albumId > 0) {
                            var changed = applied(data);
                            for (int i = 0; i < CHANGE_FIELDS.length; i++)
                                if (!Objects.equals(beforeFields[i], current.opt(CHANGE_FIELDS[i])))
                                    changed.add(CHANGE_LABELS[i]);
                            String added = changed.isEmpty() ? "" : "Ergänzt: " + String.join(", ", changed) + ".";
                            String sources = data.optString("retrySources");
                            String trouble = sources.isEmpty() ? "Nicht alle Quellen waren erreichbar."
                                    : sources + ": vorübergehend nicht erreichbar.";
                            if (retry) {
                                put(data, "_appliedFields", new JSONArray(changed));
                                ContentValues saved = new ContentValues();
                                saved.put("partial", data.toString());
                                db.update("jobs", saved, "id=? AND active_key IS NOT NULL", args(id));
                                state(db, id, "retry", added.isEmpty()
                                        ? trouble + " Erneuter Versuch folgt."
                                        : added + " " + trouble + " Erneuter Versuch folgt.", false);
                            } else if (!changed.isEmpty()) {
                                state(db, id, "enriched", added + (data.optBoolean("retry")
                                        ? " " + trouble : ""), true);
                            } else if (data.optBoolean("retry")) {
                                state(db, id, "failed", trouble + " Keine Angaben ergänzt.", true);
                            } else {
                                state(db, id, "unchanged", "Keine weiteren Angaben gefunden.", true);
                            }
                        } else state(db,id,"complete",data.optBoolean("retry") ?
                                "Teilergebnis gespeichert. Eine Quelle blieb vorübergehend unerreichbar." :
                                "Album gespeichert.",true);
                    }
                }
            }
            db.setTransactionSuccessful();
        } finally { db.endTransaction(); }
    }

    private static String[] args(long id) { return new String[]{Long.toString(id)}; }

    private static JSONObject parse(String s) {
        try { return new JSONObject(s); }
        catch (JSONException e) { throw new IllegalStateException("Ungültiger lokaler Datensatz.",e); }
    }
    private static void put(JSONObject target,String key,Object value) {
        try { target.put(key,value); }
        catch (JSONException e) { throw new IllegalArgumentException("Ungültiger Wert für " + key,e); }
    }
}
