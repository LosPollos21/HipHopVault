package de.vault.hiphop.next;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.HashMap;
import java.util.TreeMap;

/** Public catalog adapters. No catalog receives the user's collection or Discogs credentials
 * except that Discogs itself receives the optional token in the Authorization header. */
final class Metadata {
    private static final String AGENT =
            "HipHopVault/2.0 (https://github.com/LosPollos21/HipHopVault)";
    private static final String MB = "https://musicbrainz.org/ws/2/";
    private static final String CAA = "https://coverartarchive.org/";
    private static final String DISCOGS = "https://api.discogs.com/";
    private static final String ITUNES = "https://itunes.apple.com/";
    private static final int MAX_RESPONSE = 4 * 1024 * 1024;
    private static final Map<String, Long> NEXT_REQUEST = new HashMap<>();

    private Metadata() {}

    static JSONObject lookup(String artist, String title, String discogsToken)
            throws IOException, JSONException {
        if (normalize(artist).isEmpty() || normalize(title).isEmpty()) return null;

        JSONObject result = new JSONObject();
        boolean retry = false;
        String token = discogsToken == null ? "" : discogsToken.trim();
        try {
            merge(result, musicBrainz(artist, title));
        } catch (IOException | JSONException e) {
            retry = true;
        }

        if (has(result, "musicBrainzReleaseId")) {
            try {
                String release = result.getString("musicBrainzReleaseId");
                JSONObject art = coverArt("release", release);
                if (art == null && has(result, "musicBrainzReleaseGroupId")) {
                    art = coverArt("release-group", result.getString("musicBrainzReleaseGroupId"));
                }
                merge(result, art);
            } catch (IOException | JSONException e) {
                retry = true;
            }
        }

        // Discogs provides factual catalog data, but its restricted images are not imported.
        if (!token.isEmpty() && (!has(result,"year") || !has(result,"label")
                || !has(result,"format") || !has(result,"tracks"))) {
            try {
                merge(result, discogs(artist, title, token));
            } catch (CredentialException e) {
                result.put("discogsAuthRequired", true);
            } catch (IOException | JSONException e) {
                retry = true;
            }
        }

        if (!has(result, "year") || !has(result, "tracks")) {
            try {
                merge(result, itunes(artist, title, !has(result, "tracks")));
            } catch (IOException | JSONException e) {
                retry = true;
            }
        }

        if (!has(result, "title")) {
            if (retry) throw new IOException("Mindestens ein Musikkatalog ist vorübergehend nicht erreichbar.");
            return null;
        }
        if ((retry || result.optBoolean("retry"))
                && (!complete(result) || result.optInt("coverPixels") < 1200)) {
            result.put("retry", true);
        } else {
            result.remove("retry");
        }
        return result;
    }

    private static boolean complete(JSONObject o) {
        return has(o, "year") && has(o, "label") && has(o, "format")
                && has(o, "tracks") && has(o, "cover");
    }

    private static boolean has(JSONObject o, String key) {
        Object v = o.opt(key);
        return v != null && v != JSONObject.NULL && !v.toString().trim().isEmpty()
                && (!(v instanceof JSONArray) || ((JSONArray) v).length() > 0);
    }

    private static void put(JSONObject target, String key, String value) throws JSONException {
        if (value != null && !value.trim().isEmpty()
                && !"null".equalsIgnoreCase(value.trim())) target.put(key, value.trim());
    }

    static void merge(JSONObject target, JSONObject source) throws JSONException {
        if (source == null) return;
        if (source.optBoolean("retry")) target.put("retry", true);
        for (String key : new String[]{"artist", "title", "year", "label", "format", "tracks",
                "musicBrainzReleaseId", "musicBrainzReleaseGroupId", "discogsReleaseId",
                "itunesCollectionId", "discogsUrl", "itunesUrl", "musicBrainzUrl"}) {
            if (!has(target, key) && has(source, key)) target.put(key, source.get(key));
        }
        if (has(source, "source")) {
            String name = source.getString("source");
            String existing = target.optString("source");
            if (!existing.contains(name)) target.put("source", existing.isEmpty() ? name : existing + " · " + name);
        }
        if (has(source, "cover") && (!has(target, "cover")
                || source.optInt("coverPixels") > target.optInt("coverPixels"))) {
            target.put("cover", source.getString("cover"));
            target.put("coverPixels", source.optInt("coverPixels"));
            target.put("coverSource", source.getString("coverSource"));
            if (has(source, "providerLink")) target.put("providerLink", source.getString("providerLink"));
            else target.remove("providerLink");
        }
    }

    static String normalize(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value, Normalizer.Form.NFKD)
                .toLowerCase(Locale.ROOT).replaceAll("\\p{M}+", "")
                .replace("&", " and ").replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    static boolean exact(String requested, String candidate) {
        String want = normalize(requested);
        return !want.isEmpty() && want.equals(normalize(candidate));
    }

    private static String quoted(String value) {
        return "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String encode(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (java.io.UnsupportedEncodingException impossible) {
            throw new AssertionError(impossible);
        }
    }

    private static String year(String value) {
        return value != null && value.matches("[12]\\d{3}([-/].*)?")
                ? value.substring(0, 4) : "";
    }

    private static boolean mbid(String value) {
        return value.matches("[a-fA-F0-9]{8}(?:-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}");
    }

    private static String credit(JSONArray entries, boolean musicBrainz, boolean canonical) {
        StringBuilder text = new StringBuilder();
        for (int i = 0; entries != null && i < entries.length(); i++) {
            JSONObject item = entries.optJSONObject(i);
            if (item == null) continue;
            JSONObject artist = item.optJSONObject("artist");
            String name = musicBrainz && canonical && artist != null
                    ? artist.optString("name") : item.optString("name");
            if (name.isEmpty() && artist != null) name = artist.optString("name");
            if (!musicBrainz) name = name.replaceFirst("\\s+\\(\\d+\\)$", "");
            text.append(name);
            if (i + 1 < entries.length()) {
                text.append(musicBrainz ? item.optString("joinphrase") :
                        " " + item.optString("join", "&") + " ");
            }
        }
        return text.toString().trim();
    }

    private static JSONObject musicBrainz(String artist, String title) throws IOException, JSONException {
        String q = "release:" + quoted(title) + " AND artist:" + quoted(artist);
        JSONArray releases = array(json(MB + "release/?fmt=json&limit=35&query=" + encode(q), ""), "releases");
        JSONObject best = null;
        int bestScore = Integer.MIN_VALUE;
        boolean tieAcrossGroups = false;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject r = releases.optJSONObject(i);
            if (r == null || !mbid(r.optString("id")) || !exact(title, r.optString("title"))) continue;
            JSONArray credits = r.optJSONArray("artist-credit");
            if (!exact(artist, credit(credits, true, false))
                    && !exact(artist, credit(credits, true, true))) continue;
            JSONObject group = r.optJSONObject("release-group");
            int score = 0;
            if ("Official".equalsIgnoreCase(r.optString("status"))) score += 1000;
            if (group != null && "Album".equalsIgnoreCase(group.optString("primary-type"))) score += 300;
            if (array(r, "label-info").length() > 0) score += 30;
            if (has(r, "date")) score += 10;
            JSONObject availability = r.optJSONObject("cover-art-archive");
            if (availability != null && availability.optBoolean("front")) score += 20;
            JSONObject medium = array(r, "media").optJSONObject(0);
            if (medium != null && has(medium, "format")) score += 5;
            if (score > bestScore) {
                tieAcrossGroups = false;
                best = r;
                bestScore = score;
            } else if (score == bestScore && best != null) {
                String groupId = group == null ? r.optString("id") : group.optString("id", r.optString("id"));
                JSONObject bestGroup = best.optJSONObject("release-group");
                String bestGroupId = bestGroup == null ? best.optString("id")
                        : bestGroup.optString("id", best.optString("id"));
                if (!groupId.equals(bestGroupId)) tieAcrossGroups = true;
                String date = r.optString("date");
                String chosenDate = best.optString("date");
                if (!date.isEmpty() && (chosenDate.isEmpty() || date.compareTo(chosenDate) < 0)) best = r;
            }
        }
        if (best == null || tieAcrossGroups) return null;
        String id = best.getString("id");
        JSONObject details;
        boolean detailsRetry = false;
        try {
            details = json(MB + "release/" + id + "?fmt=json&inc=recordings+labels+artist-credits+release-groups", "");
        } catch (IOException | JSONException ignored) {
            details = best;
            detailsRetry = true;
        }
        if (details == null) details = best;
        JSONObject data = album(artist, title, "MusicBrainz");
        if (detailsRetry) data.put("retry", true);
        data.put("musicBrainzReleaseId", id);
        data.put("musicBrainzUrl", "https://musicbrainz.org/release/" + id);
        JSONObject group = details.optJSONObject("release-group");
        if (group == null) group = best.optJSONObject("release-group");
        if (group != null && mbid(group.optString("id"))) {
            data.put("musicBrainzReleaseGroupId", group.optString("id"));
        }
        String groupYear = group == null ? "" : year(group.optString("first-release-date"));
        put(data, "year", groupYear.isEmpty() ? year(details.optString("date")) : groupYear);
        for (int i = 0; i < array(details, "label-info").length(); i++) {
            JSONObject item = array(details, "label-info").optJSONObject(i);
            JSONObject label = item == null ? null : item.optJSONObject("label");
            if (label != null && !"nolabel".equals(normalize(label.optString("name")))) {
                put(data, "label", label.optString("name"));
                if (has(data, "label")) break;
            }
        }
        JSONArray media = array(details, "media");
        JSONArray tracks = new JSONArray();
        for (int i = 0; i < media.length(); i++) {
            JSONObject m = media.optJSONObject(i);
            if (m == null) continue;
            if (!has(data, "format")) put(data, "format", physical(m.optString("format")));
            JSONArray list = array(m, "tracks");
            for (int j = 0; j < list.length(); j++) {
                JSONObject track = list.optJSONObject(j);
                if (track == null) continue;
                JSONObject recording = track.optJSONObject("recording");
                track(tracks, track.optString("title", recording == null ? "" : recording.optString("title")));
            }
        }
        if (tracks.length() > 0) data.put("tracks", tracks);
        return data;
    }

    private static JSONObject coverArt(String entity, String id) throws IOException, JSONException {
        if (!mbid(id)) return null;
        JSONArray list = array(json(CAA + entity + "/" + id, ""), "images");
        for (int i = 0; i < list.length(); i++) {
            JSONObject image = list.optJSONObject(i);
            if (image == null || !image.optBoolean("front") || !image.optBoolean("approved", true)) continue;
            JSONObject thumbs = image.optJSONObject("thumbnails");
            if (thumbs == null) continue;
            for (int size : new int[]{1200, 500, 250}) {
                String url = safeAsset(thumbs.optString(String.valueOf(size)), "coverartarchive.org",
                        "archive.org");
                if (url != null) {
                    JSONObject result = new JSONObject();
                    result.put("source", "Cover Art Archive");
                    cover(result, url, size, "Cover Art Archive", CAA + entity + "/" + id);
                    return result;
                }
            }
        }
        return null;
    }

    private static JSONObject discogs(String artist, String title, String token)
            throws IOException, JSONException {
        JSONArray search = array(json(DISCOGS + "database/search?type=release&per_page=20&artist="
                + encode(artist) + "&release_title=" + encode(title), token), "results");
        List<Long> candidates = new ArrayList<>();
        for (int i = 0; i < search.length() && candidates.size() < 4; i++) {
            JSONObject row = search.optJSONObject(i);
            if (row == null || row.optLong("id") <= 0) continue;
            String value = row.optString("title");
            int divider = value.indexOf(" - ");
            if (divider < 0 || !exact(title, value.substring(divider + 3))) continue;
            if (exact(artist, value.substring(0, divider).replaceFirst("\\s+\\(\\d+\\)$", ""))) {
                candidates.add(0, row.optLong("id"));
            } else {
                candidates.add(row.optLong("id"));
            }
        }
        for (Long id : candidates) {
            JSONObject details = json(DISCOGS + "releases/" + id, token);
            if (details == null || !exact(title, details.optString("title"))
                    || !exact(artist, credit(details.optJSONArray("artists"), false, false))) continue;
            JSONObject result = album(artist, title, "Discogs");
            String link = "https://www.discogs.com/release/" + id;
            result.put("discogsUrl", link);
            result.put("discogsReleaseId", id);
            put(result, "year", year(details.optString("year")));
            JSONArray labels = array(details, "labels");
            for (int i = 0; i < labels.length(); i++) {
                JSONObject label = labels.optJSONObject(i);
                if (label != null && !"notonlabel".equals(normalize(label.optString("name")))) {
                    put(result, "label", label.optString("name"));
                    if (has(result, "label")) break;
                }
            }
            JSONArray formats = array(details, "formats");
            for (int i = 0; i < formats.length() && !has(result, "format"); i++) {
                JSONObject format = formats.optJSONObject(i);
                if (format != null) put(result, "format", physical(format.optString("name")));
            }
            JSONArray tracks = new JSONArray();
            discogsTracks(array(details, "tracklist"), tracks, 0);
            if (tracks.length() > 0) result.put("tracks", tracks);
            return result;
        }
        return null;
    }

    private static void discogsTracks(JSONArray entries, JSONArray tracks, int depth) {
        if (depth > 4) return;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i);
            if (row == null) continue;
            if ("track".equals(row.optString("type_"))) track(tracks, row.optString("title"));
            else discogsTracks(array(row, "sub_tracks"), tracks, depth + 1);
        }
    }

    private static JSONObject itunes(String artist, String title, boolean needTracks)
            throws IOException, JSONException {
        String local = Locale.getDefault().getCountry().toUpperCase(Locale.ROOT);
        String[] countries = local.matches("[A-Z]{2}") && !"US".equals(local)
                ? new String[]{local, "US"} : new String[]{"US"};
        for (String country : countries) {
            JSONArray results = array(json(ITUNES + "search?media=music&entity=album&limit=25&country="
                    + country + "&term=" + encode(artist + " " + title), ""), "results");
            for (int i = 0; i < results.length(); i++) {
                JSONObject row = results.optJSONObject(i);
                if (row == null || !exact(artist, row.optString("artistName"))
                        || !exact(title, row.optString("collectionName"))) continue;
                long id = row.optLong("collectionId");
                if (id <= 0) continue;
                JSONObject result = album(artist, title, "iTunes");
                result.put("itunesCollectionId", id);
                put(result, "year", year(row.optString("releaseDate")));
                String link = safeAsset(row.optString("collectionViewUrl"), "apple.com");
                put(result, "itunesUrl", link);
                if (needTracks) {
                    try {
                        JSONArray lookup = array(json(ITUNES + "lookup?id=" + id
                                + "&entity=song&country=" + country, ""), "results");
                        Map<Integer, String> ordered = new TreeMap<>();
                        for (int j = 0; j < lookup.length(); j++) {
                            JSONObject song = lookup.optJSONObject(j);
                            if (song == null || !"track".equals(song.optString("wrapperType"))
                                    || song.optLong("collectionId") != id) continue;
                            int n = song.optInt("trackNumber");
                            if (n > 0 && has(song, "trackName"))
                                ordered.put(10000 * song.optInt("discNumber", 1) + n, song.getString("trackName"));
                        }
                        JSONArray tracks = new JSONArray();
                        for (String name : ordered.values()) track(tracks, name);
                        if (tracks.length() > 0) result.put("tracks", tracks);
                    } catch (IOException | JSONException e) {
                        result.put("retry", true);
                    }
                }
                return result;
            }
        }
        return null;
    }

    private static JSONObject album(String artist, String title, String source) throws JSONException {
        JSONObject o = new JSONObject();
        o.put("artist", artist.trim());
        o.put("title", title.trim());
        o.put("source", source);
        return o;
    }

    private static void track(JSONArray list, String title) {
        if (!title.trim().isEmpty() && list.length() < 500) list.put(title.trim());
    }

    private static void cover(JSONObject o, String url, int size, String source, String link)
            throws JSONException {
        o.put("cover", url);
        o.put("coverPixels", size);
        o.put("coverSource", source);
        put(o, "providerLink", link);
    }

    private static String physical(String format) {
        String v = format.toLowerCase(Locale.ROOT);
        if (v.contains("vinyl")) return "Vinyl";
        if (v.contains("cassette") || "tape".equals(v)) return "Tape";
        if (v.matches("(?:[\\w]+-)?cd(?:[- ].*)?")) return "CD";
        return "";
    }

    private static JSONArray array(JSONObject o, String key) {
        JSONArray a = o == null ? null : o.optJSONArray(key);
        return a == null ? new JSONArray() : a;
    }

    static String safeAsset(String raw, String... domains) {
        if (raw == null) return null;
        if (raw.startsWith("http://")) raw = "https://" + raw.substring(7);
        try {
            URL u = new URL(raw);
            if (!"https".equals(u.getProtocol()) || u.getUserInfo() != null
                    || (u.getPort() != -1 && u.getPort() != 443)) return null;
            String host = u.getHost().toLowerCase(Locale.ROOT);
            for (String domain : domains) {
                if (host.equals(domain) || host.endsWith("." + domain)) return u.toExternalForm();
            }
        } catch (IOException ignored) {
            // Invalid external asset.
        }
        return null;
    }

    private static void rateLimit(String host) throws IOException {
        long delay = host.equals("itunes.apple.com") ? 3300
                : host.equals("musicbrainz.org") || host.equals("api.discogs.com") ? 1100 : 0;
        if (delay == 0) return;
        final long wait;
        synchronized (NEXT_REQUEST) {
            long now = System.nanoTime() / 1_000_000;
            long next = Math.max(now, NEXT_REQUEST.getOrDefault(host, now));
            NEXT_REQUEST.put(host, next + delay);
            wait = next - now;
        }
        try {
            if (wait > 0) Thread.sleep(wait);
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
            throw new IOException("Katalogabfrage wurde unterbrochen.");
        }
    }

    private static HttpURLConnection connect(URL url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) url.openConnection();
        c.setInstanceFollowRedirects(false);
        c.setConnectTimeout(7000);
        c.setReadTimeout(8000);
        c.setRequestProperty("User-Agent", AGENT);
        return c;
    }



    private static JSONObject json(String raw, String token) throws IOException, JSONException {
        URL url = new URL(raw);
        for (int hop = 0; hop < 6; hop++) {
            String host = url.getHost();
            rateLimit(host);
            HttpURLConnection c = connect(url);
            try {
                c.setRequestProperty("Accept", "application/json");
                if (!token.isEmpty() && "api.discogs.com".equals(host)) {
                    if (!token.matches("[A-Za-z0-9_-]{1,200}")) throw new CredentialException();
                    c.setRequestProperty("Authorization", "Discogs token=" + token);
                }
                int status = c.getResponseCode();
                if (status == 404 || status == 410) return null;
                if (status == 401 || (!token.isEmpty() && status == 403)) {
                    throw new CredentialException();
                }
                if (status >= 300 && status < 400) {
                    String destination = c.getHeaderField("Location");
                    String next = destination == null ? null : safeAsset(
                            new URL(url, destination).toString(), "coverartarchive.org", "archive.org");
                    if (!raw.startsWith(CAA) || next == null)
                        throw new IOException("Unerwartete Weiterleitung vom Musikkatalog.");
                    url = new URL(next);
                    continue;
                }
                if (status != 200) throw new IOException("Musikkatalog antwortet mit HTTP " + status + ".");
                try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int size;
                    while ((size = in.read(buffer)) != -1) {
                        if (out.size() + size > MAX_RESPONSE) throw new IOException("Katalogantwort ist zu groß.");
                        out.write(buffer, 0, size);
                    }
                    return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
                }
            } finally {
                c.disconnect();
            }
        }
        throw new IOException("Zu viele Weiterleitungen beim Musikkatalog.");
    }

    private static final class CredentialException extends IOException {
        private static final long serialVersionUID = 1L;
        CredentialException() { super("Discogs-Anmeldung fehlgeschlagen."); }
    }
}
