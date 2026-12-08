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
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.Set;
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
    private static final Map<String, Long> PAUSE_UNTIL = new HashMap<>();
    private static final Map<String, Integer> PAUSE_STATUS = new HashMap<>();
    private static final Map<String, Integer> WAITING_INTERACTIVE = new HashMap<>();
    private static final int CANDIDATE_LIMIT = 24;

    private Metadata() {}

    static JSONObject lookup(String artist, String title, String discogsToken,
            JSONObject existing, JSONObject previous) throws IOException, JSONException {
        return lookup(artist, title, discogsToken, existing, previous, Metadata::json);
    }

    /** Available values count toward the goal; do not make detail calls for already filled fields. */
    static JSONObject lookup(String artist, String title, String discogsToken,
            JSONObject existing, JSONObject previous, CatalogRequest request) throws IOException, JSONException {
        if (normalize(artist).isEmpty() || normalize(title).isEmpty()) return null;

        JSONObject result = new JSONObject();
        String token = discogsToken == null ? "" : discogsToken.trim();
        var failed = new java.util.LinkedHashMap<String, String>();
        boolean needCover = coverNeeded(existing, previous);
        if (!missingCore(existing, previous, result) && !needCover && existing != null)
            return album(artist, title, "");

        if (needCover && !missingCore(existing, previous, result) && existing != null
                && mbid(existing.optString("musicBrainzReleaseId"))
                && coverIdentity(existing).equals(existing.optString("_mbIdentity"))) {
            merge(result, album(artist, title, "MusicBrainz")
                    .put("musicBrainzReleaseId", existing.optString("musicBrainzReleaseId"))
                    .put("musicBrainzReleaseGroupId", existing.optString("musicBrainzReleaseGroupId")));
        } else {
            try {
                merge(result, musicBrainz(artist, title, existing, previous, request));
                if (result.optBoolean("retry")) failed.put("MusicBrainz", result.optString("detailFailure"));
            } catch (IOException | JSONException e) {
                failed.put("MusicBrainz", safeFailure(e));
            }
        }

        if (needCover) {
            String release = result.optString("musicBrainzReleaseId",
                    previous == null ? "" : previous.optString("musicBrainzReleaseId"));
            String group = result.optString("musicBrainzReleaseGroupId",
                    previous == null ? "" : previous.optString("musicBrainzReleaseGroupId"));
            if (mbid(release)) {
                try {
                    JSONObject art = coverArt("release", release, request);
                    if (art == null && mbid(group)) art = coverArt("release-group", group, request);
                    merge(result, art);
                } catch (IOException | JSONException e) {
                    failed.put("Cover Art Archive", safeFailure(e));
                }
            }
        }

        if (!token.isEmpty() && missingCore(existing, previous, result)) {
            try {
                merge(result, discogs(artist, title, token, request));
            } catch (CredentialException e) {
                result.put("discogsAuthRequired", true);
            } catch (IOException | JSONException e) {
                failed.put("Discogs", safeFailure(e));
            }
        }

        boolean needYear = missingAcross("year", existing, previous, result);
        boolean needTracks = missingAcross("tracks", existing, previous, result);
        if (needYear || needTracks) {
            try {
                JSONObject apple = itunes(artist, title, needTracks, request);
                if (apple != null && apple.optBoolean("retry")) failed.put("iTunes", apple.optString("detailFailure"));
                merge(result, apple);
            } catch (IOException | JSONException e) {
                failed.put("iTunes", safeFailure(e));
            }
        }

        result.remove("retry");
        boolean coreMissing = missingCore(existing, previous, result);
        boolean coverMissing = needCover && !has(result, "cover");
        if (!coreMissing) failed.remove("Discogs");
        if (!coverMissing) failed.remove("Cover Art Archive");
        if (!coreMissing && !coverMissing) failed.remove("MusicBrainz");
        if (!missingAcross("year", existing, previous, result)
                && !missingAcross("tracks", existing, previous, result)) failed.remove("iTunes");
        if (!failed.isEmpty()) {
            var entries = new ArrayList<String>();
            failed.forEach((name, reason) -> entries.add(reason.isEmpty() ? name : name + " (" + reason + ")"));
            String sources = String.join(", ", entries);
            if (!has(result, "title")) throw new CatalogUnavailable(sources);
            result.put("retry", true);
            result.put("retrySources", sources);
        }
        if (!has(result, "title")) return null;
        return result;
    }

    static final class CatalogUnavailable extends IOException {
        final String sources;
        CatalogUnavailable(String sources) { super("Katalog vorübergehend nicht erreichbar"); this.sources = sources; }
    }

    static String coverIdentity(JSONObject album) {
        return Identity.editionKey(album.optString("artist"), album.optString("title"),
                album.optString("format"), album.optString("pressing"), false)
                + "|" + album.optString("musicBrainzReleaseId") + "|" + album.optString("musicBrainzReleaseGroupId");
    }

    static boolean canTrustCoverIdentity(JSONObject album, JSONObject data) {
        String release = data.optString("musicBrainzReleaseId");
        String group = data.optString("musicBrainzReleaseGroupId");
        return mbid(release) && release.equals(album.optString("musicBrainzReleaseId"))
                && group.equals(album.optString("musicBrainzReleaseGroupId"))
                && data.optString("source").contains("MusicBrainz")
                && (!has(album, "pressing") || exact(album.optString("pressing"), data.optString("pressing")))
                && (!has(album, "format") || Identity.medium(album.optString("format"))
                        .equals(Identity.medium(data.optString("format"))));
    }

    private static boolean coverNeeded(JSONObject existing, JSONObject previous) {
        if (has(previous, "cover")) return false;
        if (!has(existing, "cover")) return true;
        int pixels = existing.optInt("coverPixels");
        return pixels > 0 && pixels < 1200 && !existing.optString("cover").startsWith("data:");
    }

    private static boolean missingCore(JSONObject existing, JSONObject previous, JSONObject fresh) {
        for (String key : new String[]{"year", "label", "format", "tracks"})
            if (missingAcross(key, existing, previous, fresh)) return true;
        return false;
    }

    private static boolean missingAcross(String key, JSONObject... sources) {
        for (JSONObject source : sources) if (has(source, key)) return false;
        return true;
    }

    @FunctionalInterface
    interface CatalogRequest {
        JSONObject read(String url, String token) throws IOException, JSONException;
    }

    static final class CancelToken {
        private volatile boolean cancelled;
        private final java.util.concurrent.atomic.AtomicReference<HttpURLConnection> connection =
                new java.util.concurrent.atomic.AtomicReference<>();

        boolean cancelled() { return cancelled; }

        void cancel() {
            cancelled = true;
            HttpURLConnection current = connection.getAndSet(null);
            if (current != null) java.util.concurrent.CompletableFuture.runAsync(current::disconnect);
        }

        void requireActive() throws java.io.InterruptedIOException {
            if (cancelled || Thread.currentThread().isInterrupted())
                throw new java.io.InterruptedIOException("Suche abgebrochen.");
        }

        void attach(HttpURLConnection current) throws java.io.InterruptedIOException {
            connection.set(current);
            requireActive();
        }

        void detach(HttpURLConnection current) { connection.compareAndSet(current, null); }

        CatalogRequest request(boolean interactive) {
            return (url, token) -> json(url, token, interactive, this);
        }
    }

    /** The result is a list of individual editions, never a cross-catalog merge. */
    static List<JSONObject> searchByBarcode(String barcode, String discogsToken)
            throws IOException, JSONException {
        return searchCandidates("", "", barcode, discogsToken, Metadata::interactiveJson);
    }

    static List<JSONObject> searchEditions(String artist, String title, String discogsToken)
            throws IOException, JSONException {
        return searchCandidates(artist, title, null, discogsToken, Metadata::interactiveJson);
    }

    /** Test seam at the HTTP boundary; fixture responses use the real parsers and queries. */
    static List<JSONObject> searchCandidates(String artist, String title, String rawBarcode,
            String discogsToken, CatalogRequest request) throws IOException, JSONException {
        String barcode = normalizeBarcode(rawBarcode);
        if (rawBarcode != null && barcode.isEmpty())
            throw new IllegalArgumentException("Ungültiger EAN-/UPC-Barcode.");
        if (barcode.isEmpty() && (normalize(artist).isEmpty() || normalize(title).isEmpty()))
            return Collections.emptyList();

        var choices = new ArrayList<Choice>();
        Set<String> seen = new HashSet<>();
        Map<String, String> failures = new java.util.LinkedHashMap<>();
        String token = discogsToken == null ? "" : discogsToken.trim();
        try {
            String q = barcode.isEmpty()
                    ? "release:" + quoted(title) + " AND " + mbArtistQuery(artist)
                    : barcodeQuery(barcode);
            JSONArray rows = array(request.read(MB + "release/?fmt=json&limit=50&query=" + encode(q), ""),
                    "releases");
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null || !mbid(row.optString("id"))) continue;
                String name = credit(row.optJSONArray("artist-credit"), true, false);
                String canonical = credit(row.optJSONArray("artist-credit"), true, true);
                String releaseTitle = row.optString("title");
                if (name.trim().isEmpty() || releaseTitle.trim().isEmpty()) continue;
                if (barcode.isEmpty()) {
                    if (!exact(title, releaseTitle) || (!artistExact(artist, name)
                            && !artistExact(artist, canonical))) continue;
                } else if (!sameBarcode(barcode, row.optString("barcode"))) continue;
                String id = row.getString("id");
                if (!seen.add("mb:" + id)) continue;
                JSONObject data = mbRelease(row, row, name, releaseTitle, false);
                addMbEdition(data, row);
                if (!barcode.isEmpty()) data.remove("year");
                put(data, "year", year(row.optString("date")));
                JSONObject medium = array(row, "media").optJSONObject(0);
                if (!has(data, "format") && medium != null
                        && "Digital Media".equalsIgnoreCase(medium.optString("format")))
                    data.put("format", "Digital");
                if (!barcode.isEmpty()) data.put("barcode", barcode);
                int score = 80;
                if ("Official".equalsIgnoreCase(row.optString("status"))) score += 12;
                if (has(data, "format")) score += 5;
                if (has(data, "pressing")) score += 4;
                if (has(data, "year")) score += 3;
                choices.add(new Choice(data, score));
            }
        } catch (IOException | JSONException e) {
            failures.put("MusicBrainz", safeFailure(e));
        }

        if (!token.isEmpty()) {
            try {
                String url = DISCOGS + "database/search?type=release&per_page=24&";
                String args = barcode.isEmpty()
                        ? "artist=" + encode(searchArtist(artist)) + "&release_title=" + encode(title)
                        : "barcode=" + encode(barcode);
                String variant = barcodeVariant(barcode);
                int candidatesBefore = choices.size();
                int remainingChecks = 3;
                Set<Long> checkedDetails = new HashSet<>();
                for (String query : variant.isEmpty() ? new String[]{args} : new String[]{args, "barcode=" + variant}) {
                    JSONArray rows = array(request.read(url + query, token), "results");
                    for (int i = 0; i < rows.length(); i++) {
                        JSONObject row = rows.optJSONObject(i);
                        if (row == null || row.optLong("id") <= 0) continue;
                        String combined = row.optString("title");
                        int divider = combined.indexOf(" - ");
                        if (divider <= 0 || divider + 3 >= combined.length()) continue;
                        String name = combined.substring(0, divider).replaceFirst("\\s+\\(\\d+\\)$", "");
                        String releaseTitle = combined.substring(divider + 3);
                        if (barcode.isEmpty()) {
                            if (!artistExact(artist, name) || !exact(title, releaseTitle)) continue;
                        }
                        long id = row.getLong("id");
                        if (!barcode.isEmpty() && !barcodeIn(row, barcode)) {
                            // Search summaries can omit identifiers; verify the release before offering it.
                            if (row.has("barcode") && !row.isNull("barcode")
                                    && (array(row, "barcode").length() > 0
                                    || row.opt("barcode") instanceof String code && !code.trim().isEmpty())) continue;
                            if (remainingChecks == 0 || !checkedDetails.add(id)) continue;
                            remainingChecks--;
                            try {
                                JSONObject detail = request.read(DISCOGS + "releases/" + id, token);
                                if (detail == null || detail.optLong("id") != id
                                        || !discogsIdentifiersMatch(detail, barcode)) continue;
                            } catch (CredentialException denied) {
                                throw denied;
                            } catch (IOException | JSONException e) {
                                failures.put("Discogs", safeFailure(e));
                                continue;
                            }
                        }
                        if (!seen.add("dc:" + id)) continue;
                        JSONObject data = album(name, releaseTitle, "Discogs");
                        data.put("discogsReleaseId", id);
                        data.put("discogsUrl", "https://www.discogs.com/release/" + id);
                        put(data, "year", year(row.optString("year")));
                        put(data, "label", array(row, "label").optString(0));
                        JSONArray formats = array(row, "format");
                        if (formats.length() == 0) {
                            for (int j = 0; j < array(row, "formats").length(); j++) {
                                JSONObject f = array(row, "formats").optJSONObject(j);
                                if (f != null) formats.put(f.optString("name"));
                            }
                        }
                        for (int j = 0; j < formats.length() && !has(data, "format"); j++)
                            put(data, "format", physical(formats.optString(j)));
                        String country = row.optString("country").trim();
                        put(data, "country", country);
                        put(data, "pressing", editionLabel(country, row.optString("catno"), ""));
                        if (!barcode.isEmpty()) data.put("barcode", barcode);
                        else put(data, "barcode", normalizeBarcode(array(row, "barcode").optString(0)));
                        choices.add(new Choice(data, 84 + (has(data, "format") ? 8 : 0)
                                + (has(data, "pressing") ? 5 : 0) + (has(data, "year") ? 3 : 0)));
                    }
                    if (choices.size() > candidatesBefore) break;
                }
            } catch (CredentialException denied) {
                failures.put("Discogs", "Token fehlt oder ist ungültig");
            } catch (IOException | JSONException e) {
                failures.put("Discogs", safeFailure(e));
            }
        }

        // iTunes is a digital fallback only and must never be treated as a barcode match
        // or a physical pressing. Search results deliberately do not load artwork.
        if (choices.isEmpty() && barcode.isEmpty()) {
            try {
                JSONArray rows = array(request.read(ITUNES
                        + "search?media=music&entity=album&limit=25&country=" + localCountry()
                        + "&term=" + encode(searchArtist(artist) + " " + title), ""), "results");
                for (int i = 0; i < rows.length(); i++) {
                    JSONObject row = rows.optJSONObject(i);
                    if (row == null || !artistExact(artist, row.optString("artistName"))) continue;
                    String candidateTitle = row.optString("collectionName");
                    boolean alternate = !exact(title, candidateTitle);
                    if (alternate && !sameDigitalEditionFamily(title, candidateTitle)) continue;
                    long id = row.optLong("collectionId");
                    if (id <= 0 || !seen.add("it:" + id)) continue;
                    JSONObject data = album(row.optString("artistName"), row.optString("collectionName"), "iTunes");
                    data.put("itunesCollectionId", id);
                    data.put("format", "Digital");
                    put(data, "year", year(row.optString("releaseDate")));
                    put(data, "itunesUrl", safeAsset(row.optString("collectionViewUrl"), "apple.com"));
                    choices.add(new Choice(data, alternate ? 40 : 50));
                }
            } catch (IOException | JSONException e) {
                failures.put("iTunes", safeFailure(e));
            }
        }

        if (choices.isEmpty() && !failures.isEmpty()) {
            List<String> sources = new ArrayList<>();
            failures.forEach((source, reason) -> sources.add(source
                    + (reason.isEmpty() ? "" : " (" + reason + ")")));
            throw new CatalogUnavailable(String.join(", ", sources));
        }
        choices.sort(Comparator.comparingInt(Choice::score).reversed());
        var result = new ArrayList<JSONObject>();
        for (Choice choice : choices) {
            if (result.size() == CANDIDATE_LIMIT) break;
            result.add(choice.data());
        }
        return result;
    }

    private record Choice(JSONObject data, int score) {}

    static boolean verifiedBarcodeCandidate(JSONObject candidate, String barcode) {
        return sameBarcode(barcode, candidate.optString("barcode"))
                && (mbid(candidate.optString("musicBrainzReleaseId")) || candidate.optLong("discogsReleaseId") > 0)
                && !normalize(candidate.optString("artist")).isEmpty()
                && !normalize(candidate.optString("title")).isEmpty();
    }

    static JSONObject singleBarcodeCandidate(List<JSONObject> results, String barcode) {
        if (results.size() != 1) return null;
        JSONObject candidate = results.get(0);
        return verifiedBarcodeCandidate(candidate, barcode) ? candidate : null;
    }

    static String scannedEditionIdentity(JSONObject album) {
        return Identity.albumKey(album.optString("artist"), album.optString("title"))
                + "|" + normalizeBarcode(album.optString("barcode"))
                + "|" + album.optString("musicBrainzReleaseId") + "|" + album.optLong("discogsReleaseId");
    }

    static JSONObject scannedEditionDetails(JSONObject album, String token, CatalogRequest request)
            throws IOException, JSONException {
        if (!scannedEditionIdentity(album).equals(album.optString("_scanEdition"))) return null;
        String code = normalizeBarcode(album.optString("barcode"));
        if (!verifiedBarcodeCandidate(album, code)) return null;
        String artist = album.getString("artist"), title = album.getString("title");
        JSONObject result = new JSONObject().put("_scanEdition", album.getString("_scanEdition"));
        var failed = new java.util.LinkedHashMap<String, String>();
        String mb = album.optString("musicBrainzReleaseId");
        if (mbid(mb)) {
            boolean verified = false;
            try {
                JSONObject detail = request.read(MB + "release/" + mb
                        + "?fmt=json&inc=recordings+labels+artist-credits+release-groups", "");
                verified = detail != null && mb.equals(detail.optString("id"))
                        && sameBarcode(code, detail.optString("barcode"));
                if (verified) {
                    JSONObject data = mbRelease(detail, detail, artist, title, false);
                    data.remove("year");
                    put(data, "year", year(detail.optString("date")));
                    merge(result, data);
                }
            } catch (IOException | JSONException e) {
                failed.put("MusicBrainz", safeFailure(e));
            }
            // Only archive art from the exact release, never another pressing or release group.
            if (verified && !has(album, "cover")) {
                try { merge(result, coverArt("release", mb, request)); }
                catch (IOException | JSONException e) { failed.put("Cover Art Archive", safeFailure(e)); }
            }
        }
        long dc = album.optLong("discogsReleaseId");
        if (dc > 0 && (!has(album, "tracks") && !has(result, "tracks")
                || !has(album, "label") && !has(result, "label")
                || !has(album, "year") && !has(result, "year")
                || !has(album, "format") && !has(result, "format"))) {
            if (token == null || token.trim().isEmpty()) result.put("discogsAuthRequired", true);
            else try {
                JSONObject detail = request.read(DISCOGS + "releases/" + dc, token.trim());
                if (detail != null && detail.optLong("id") == dc
                        && discogsIdentifiersMatch(detail, code))
                    merge(result, discogsRelease(detail, artist, title, dc));
            } catch (CredentialException denied) {
                result.put("discogsAuthRequired", true);
            } catch (IOException | JSONException e) {
                failed.put("Discogs", safeFailure(e));
            }
        }
        if (!failed.isEmpty()) {
            List<String> names = new ArrayList<>();
            failed.forEach((source, reason) -> names.add(source + (reason.isEmpty() ? "" : " (" + reason + ")")));
            result.put("retry", true).put("retrySources", String.join(", ", names));
        }
        return result;
    }

    static JSONObject editionDetails(JSONObject candidate, String discogsToken) throws IOException, JSONException {
        return editionDetails(candidate, discogsToken, Metadata::interactiveJson);
    }

    static JSONObject editionDetails(JSONObject candidate, String discogsToken, CatalogRequest request)
            throws IOException, JSONException {
        JSONObject result = new JSONObject(candidate.toString());
        String id = result.optString("musicBrainzReleaseId");
        if (mbid(id)) {
            JSONObject detail = request.read(MB + "release/" + id
                    + "?fmt=json&inc=recordings+labels+artist-credits+release-groups", "");
            if (detail != null && id.equals(detail.optString("id"))) {
                JSONObject parsed = mbRelease(detail, detail, result.getString("artist"),
                        result.getString("title"), false);
                addMbEdition(parsed, detail);
                merge(result, parsed);
            }
            // The archival image lookup is optional; do not throw away tracks if it fails.
            try {
                JSONObject art = coverArt("release", id, request);
                if (art == null) art = coverArt("release-group",
                        result.optString("musicBrainzReleaseGroupId"), request);
                merge(result, art);
            } catch (IOException | JSONException ignored) { }
        } else if (result.optLong("discogsReleaseId") > 0) {
            String token = discogsToken == null ? "" : discogsToken.trim();
            long discogsId = result.getLong("discogsReleaseId");
            if (!token.isEmpty()) {
                JSONObject item = request.read(DISCOGS + "releases/" + discogsId, token);
                if (item != null && item.optLong("id") == discogsId) merge(result,
                        discogsRelease(item, result.getString("artist"), result.getString("title"), discogsId));
            }
        } else if (result.optLong("itunesCollectionId") > 0) {
            merge(result, itunesTracks(result.getLong("itunesCollectionId"), localCountry(), request));
        }
        return result;
    }

    private static void addMbEdition(JSONObject data, JSONObject row) throws JSONException {
        String country = row.optString("country").trim();
        if (country.isEmpty()) {
            JSONObject event = array(row, "release-events").optJSONObject(0);
            JSONObject area = event == null ? null : event.optJSONObject("area");
            if (area != null) country = array(area, "iso-3166-1-codes").optString(0);
        }
        put(data, "country", country);
        JSONObject label = array(row, "label-info").optJSONObject(0);
        put(data, "pressing", editionLabel(country, label == null ? "" : label.optString("catalog-number"),
                row.optString("disambiguation")));
        put(data, "barcode", normalizeBarcode(row.optString("barcode")));
    }

    private static String editionLabel(String country, String catalogNo, String description) {
        var parts = new ArrayList<String>();
        for (String part : new String[]{country, catalogNo, description})
            if (part != null && !part.trim().isEmpty() && !"none".equalsIgnoreCase(part.trim())
                    && !"[none]".equalsIgnoreCase(part.trim())) parts.add(part.trim());
        return String.join(" · ", parts);
    }

    static String normalizeBarcode(String input) {
        if (input == null || !input.matches("[0-9 -]{8,40}")) return "";
        String digits = input.replace(" ", "").replace("-", "");
        int n = digits.length();
        if (n != 8 && n != 12 && n != 13 && n != 14) return "";
        if (digits.replace("0", "").isEmpty()) return "";
        int sum = 0;
        for (int i = n - 2, weight = 3; i >= 0; i--, weight = 4 - weight)
            sum += weight * (digits.charAt(i) - '0');
        return (10 - sum % 10) % 10 == digits.charAt(n - 1) - '0' ? digits : "";
    }

    private static String barcodeVariant(String barcode) {
        if (barcode.length() == 12) return "0" + barcode;
        if (barcode.length() == 13 && barcode.charAt(0) == '0') return barcode.substring(1);
        return "";
    }

    private static String barcodeQuery(String barcode) {
        String variant = barcodeVariant(barcode);
        String term = "barcode:" + quoted(barcode);
        return variant.isEmpty() ? term : "(" + term + " OR barcode:" + quoted(variant) + ")";
    }

    static boolean sameBarcode(String expected, String candidate) {
        String normalized = normalizeBarcode(candidate);
        return !normalized.isEmpty()
                && (expected.equals(normalized) || barcodeVariant(expected).equals(normalized));
    }

    private static boolean barcodeIn(JSONObject row, String barcode) {
        if (row.opt("barcode") instanceof String direct && sameBarcode(barcode, direct)) return true;
        JSONArray entries = array(row, "barcode");
        for (int i = 0; i < entries.length(); i++)
            if (sameBarcode(barcode, entries.optString(i))) return true;
        return false;
    }

    private static boolean discogsIdentifiersMatch(JSONObject detail, String barcode) {
        if (barcodeIn(detail, barcode)) return true;
        JSONArray identifiers = array(detail, "identifiers");
        for (int i = 0; i < identifiers.length(); i++) {
            JSONObject identifier = identifiers.optJSONObject(i);
            if (identifier != null && "Barcode".equalsIgnoreCase(identifier.optString("type"))
                    && sameBarcode(barcode, identifier.optString("value"))) return true;
        }
        return false;
    }

    private static String localCountry() {
        String local = Locale.getDefault().getCountry().toUpperCase(Locale.ROOT);
        return local.matches("[A-Z]{2}") ? local : "US";
    }

    private static String mbArtistQuery(String artist) {
        String preferred = searchArtist(artist);
        String original = "artist:" + quoted(artist);
        return preferred.equals(artist) ? original
                : "(" + original + " OR artist:" + quoted(preferred) + ")";
    }

    private static String searchArtist(String artist) {
        String normalized = normalize(artist);
        return normalized.equals("2pac") || normalized.equals("tupacshakur") ? "2Pac" : artist;
    }

    static boolean artistExact(String a, String b) {
        return exact(searchArtist(a), searchArtist(b));
    }

    private static boolean has(JSONObject o, String key) {
        if (o == null) return false;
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
                "itunesCollectionId", "discogsUrl", "itunesUrl", "musicBrainzUrl", "pressing", "barcode", "country"}) {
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

    private static JSONObject musicBrainz(String artist, String title, JSONObject existing, JSONObject previous,
            CatalogRequest request) throws IOException, JSONException {
        String q = "release:" + quoted(title) + " AND " + mbArtistQuery(artist);
        String known = previous == null ? "" : previous.optString("musicBrainzReleaseId");
        if (mbid(known) && !missingCore(existing, previous, null)) {
            // Previous partial data already identifies the release; only the cover is still missing.
            return album(artist, title, "MusicBrainz").put("musicBrainzReleaseId", known)
                    .put("musicBrainzReleaseGroupId", previous.optString("musicBrainzReleaseGroupId"));
        }
        JSONArray releases = array(request.read(MB + "release/?fmt=json&limit=35&query=" + encode(q), ""), "releases");
        JSONObject best = null;
        int bestScore = Integer.MIN_VALUE;
        boolean tieAcrossGroups = false;
        for (int i = 0; i < releases.length(); i++) {
            JSONObject r = releases.optJSONObject(i);
            if (r == null || !mbid(r.optString("id")) || !exact(title, r.optString("title"))) continue;
            JSONArray credits = r.optJSONArray("artist-credit");
            if (!artistExact(artist, credit(credits, true, false))
                    && !artistExact(artist, credit(credits, true, true))) continue;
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
        JSONObject summary = mbRelease(best, best, artist, title, false);
        if (!missingCore(existing, previous, summary)) return summary;
        String id = best.getString("id");
        boolean wantTracks = missingAcross("tracks", existing, previous, summary);
        try {
            JSONObject details = request.read(MB + "release/" + id + "?fmt=json&inc="
                    + (wantTracks ? "recordings+" : "") + "labels+release-groups", "");
            if (details != null) return mbRelease(details, best, artist, title, false);
        } catch (IOException | JSONException ignored) {
            summary.put("retry", true).put("detailFailure", safeFailure(ignored));
        }
        return summary;
    }

    private static JSONObject mbRelease(JSONObject details, JSONObject best, String artist, String title,
            boolean detailsRetry) throws JSONException {
        String id = best.getString("id");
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

    private static JSONObject coverArt(String entity, String id, CatalogRequest request) throws IOException, JSONException {
        if (!mbid(id)) return null;
        JSONArray list = array(request.read(CAA + entity + "/" + id, ""), "images");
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

    private static JSONObject discogs(String artist, String title, String token, CatalogRequest request)
            throws IOException, JSONException {
        JSONArray search = array(request.read(DISCOGS + "database/search?type=release&per_page=20&artist="
                + encode(searchArtist(artist)) + "&release_title=" + encode(title), token), "results");
        List<Long> candidates = new ArrayList<>();
        for (int i = 0; i < search.length() && candidates.size() < 4; i++) {
            JSONObject row = search.optJSONObject(i);
            if (row == null || row.optLong("id") <= 0) continue;
            String value = row.optString("title");
            int divider = value.indexOf(" - ");
            if (divider < 0 || !exact(title, value.substring(divider + 3))) continue;
            if (artistExact(artist, value.substring(0, divider).replaceFirst("\\s+\\(\\d+\\)$", ""))) {
                candidates.add(0, row.optLong("id"));
            } else {
                candidates.add(row.optLong("id"));
            }
        }
        for (Long id : candidates) {
            JSONObject details = request.read(DISCOGS + "releases/" + id, token);
            if (details == null || !exact(title, details.optString("title"))
                    || !artistExact(artist, credit(details.optJSONArray("artists"), false, false))) continue;
            return discogsRelease(details, artist, title, id);
        }
        return null;
    }

    private static JSONObject discogsRelease(JSONObject details, String artist, String title, long id)
            throws JSONException {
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

    private static void discogsTracks(JSONArray entries, JSONArray tracks, int depth) {
        if (depth > 4) return;
        for (int i = 0; i < entries.length(); i++) {
            JSONObject row = entries.optJSONObject(i);
            if (row == null) continue;
            if ("track".equals(row.optString("type_"))) track(tracks, row.optString("title"));
            else discogsTracks(array(row, "sub_tracks"), tracks, depth + 1);
        }
    }

    // Show clearly marked digital editions for manual confirmation, never import an
    // alternate digital track list in the unattended physical-album lookup.
    static boolean sameDigitalEditionFamily(String title, String candidate) {
        String base = candidate.replaceFirst(
                "(?i)\\s*[\\[(](?:bonus track version|deluxe (?:edition|version)|expanded edition)[\\])]\\s*$", "");
        return !base.equals(candidate) && exact(title, base);
    }

    private static JSONObject itunes(String artist, String title, boolean needTracks, CatalogRequest request)
            throws IOException, JSONException {
        String local = Locale.getDefault().getCountry().toUpperCase(Locale.ROOT);
        String[] countries = local.matches("[A-Z]{2}") && !"US".equals(local)
                ? new String[]{local, "US"} : new String[]{"US"};
        for (String country : countries) {
            JSONArray results = array(request.read(ITUNES + "search?media=music&entity=album&limit=25&country="
                    + country + "&term=" + encode(searchArtist(artist) + " " + title), ""), "results");
            for (int i = 0; i < results.length(); i++) {
                JSONObject row = results.optJSONObject(i);
                if (row == null || !artistExact(artist, row.optString("artistName"))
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
                        merge(result, itunesTracks(id, country, request));
                    } catch (IOException | JSONException e) {
                        result.put("retry", true).put("detailFailure", safeFailure(e));
                    }
                }
                return result;
            }
        }
        return null;
    }

    private static JSONObject itunesTracks(long id, String country, CatalogRequest request)
            throws IOException, JSONException {
        JSONArray lookup = array(request.read(ITUNES + "lookup?id=" + id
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
        JSONObject result = new JSONObject();
        if (tracks.length() > 0) result.put("tracks", tracks);
        return result;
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

    private static long nowMs() {
        return System.nanoTime() / 1_000_000;
    }

    private static void rateLimit(String host, boolean interactive, CancelToken cancel) throws IOException {
        long delay = host.equals("itunes.apple.com") ? 3300
                : host.equals("musicbrainz.org") || host.equals("api.discogs.com") ? 1100 : 0;
        // Don't reserve many future slots. A request that is waiting for its turn should
        // yield if a concurrent response pauses this host; interactive searches take
        // the next available slot rather than waiting behind a collection-wide job list.
        if (interactive) synchronized (NEXT_REQUEST) {
            WAITING_INTERACTIVE.put(host, WAITING_INTERACTIVE.getOrDefault(host, 0) + 1);
        }
        try {
            for (;;) {
                cancel.requireActive();
                long wait;
                synchronized (NEXT_REQUEST) {
                    long now = nowMs();
                    if (PAUSE_UNTIL.getOrDefault(host, now) > now)
                        throw new PausedCatalogException(PAUSE_STATUS.getOrDefault(host, 0));
                    wait = NEXT_REQUEST.getOrDefault(host, now) - now;
                    if (wait <= 0) {
                        if (interactive || WAITING_INTERACTIVE.getOrDefault(host, 0) == 0) {
                            if (delay > 0) NEXT_REQUEST.put(host, now + delay);
                            return;
                        }
                        wait = 100;
                    }
                }
                try {
                    Thread.sleep(Math.min(wait, 250));
                } catch (InterruptedException stopped) {
                    Thread.currentThread().interrupt();
                    throw new IOException("Katalogabfrage wurde unterbrochen.", stopped);
                }
            }
        } finally {
            if (interactive) synchronized (NEXT_REQUEST) {
                int remaining = WAITING_INTERACTIVE.getOrDefault(host, 1) - 1;
                if (remaining == 0) WAITING_INTERACTIVE.remove(host);
                else WAITING_INTERACTIVE.put(host, remaining);
            }
        }
    }

    private static void pause(String host, long delay, int status) {
        synchronized (NEXT_REQUEST) {
            long until = nowMs() + delay;
            if (until >= PAUSE_UNTIL.getOrDefault(host, until)) {
                PAUSE_UNTIL.put(host, until);
                PAUSE_STATUS.put(host, status);
            }
        }
    }

    static long cooldownMs(int status, String retryAfter) {
        long fallback = status == 429 || status == 503 ? 30_000 : 12_000;
        if (retryAfter == null) return fallback;
        // Numeric Retry-After is usual; also accept HTTP-date.
        try {
            long seconds = Long.parseLong(retryAfter.trim());
            return Math.max(fallback, Math.min(300, Math.max(0, seconds)) * 1000);
        } catch (NumberFormatException ignored) {
            try {
                long requested = java.time.ZonedDateTime.parse(retryAfter,
                        java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                        .toInstant().toEpochMilli() - System.currentTimeMillis();
                return Math.max(fallback, Math.min(300_000, requested));
            } catch (java.time.DateTimeException invalid) {
                return fallback;
            }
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
        return json(raw, token, false, new CancelToken());
    }

    private static JSONObject interactiveJson(String raw, String token) throws IOException, JSONException {
        return json(raw, token, true, new CancelToken());
    }

    private static JSONObject json(String raw, String token, boolean interactive, CancelToken cancel)
            throws IOException, JSONException {
        URL url = new URL(raw);
        for (int hop = 0; hop < 6; hop++) {
            String host = url.getHost();
            rateLimit(host, interactive, cancel);
            HttpURLConnection c = connect(url);
            boolean statusKnown = false;
            try {
                cancel.attach(c);
                c.setRequestProperty("Accept", "application/json");
                if (!token.isEmpty() && "api.discogs.com".equals(host)) {
                    if (!token.matches("[A-Za-z0-9_-]{1,200}")) throw new CredentialException();
                    c.setRequestProperty("Authorization", "Discogs token=" + token);
                }
                int status = c.getResponseCode();
                cancel.requireActive();
                statusKnown = status > 0;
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
                if (status != 200) {
                    if (status == 403)
                        pause(host, 120_000, status);
                    else if (status == 408 || status == 429 || status >= 500)
                        pause(host, cooldownMs(status, c.getHeaderField("Retry-After")), status);
                    throw new CatalogHttpException(status);
                }
                try (InputStream in = c.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buffer = new byte[8192];
                    int size;
                    while ((size = in.read(buffer)) != -1) {
                        cancel.requireActive();
                        if (out.size() + size > MAX_RESPONSE) throw new IOException("Katalogantwort ist zu groß.");
                        out.write(buffer, 0, size);
                    }
                    cancel.requireActive();
                    return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
                }
            } catch (IOException e) {
                cancel.requireActive();
                if ((!statusKnown && !(e instanceof CredentialException))
                        || e instanceof java.net.SocketTimeoutException) {
                    if (!Thread.currentThread().isInterrupted()) pause(host, cooldownMs(0, null), 0);
                }
                throw e;
            } finally {
                cancel.detach(c);
                c.disconnect();
            }
        }
        throw new IOException("Zu viele Weiterleitungen beim Musikkatalog.");
    }

    private static String safeFailure(Exception e) {
        if (e instanceof CatalogHttpException http && http.status > 0) return "HTTP " + http.status;
        if (e instanceof java.net.SocketTimeoutException) return "Zeitüberschreitung";
        if (e instanceof java.net.UnknownHostException) return "DNS";
        if (e instanceof javax.net.ssl.SSLException) return "TLS";
        return "";
    }

    private static class CatalogHttpException extends IOException {
        final int status;
        CatalogHttpException(int status) { super("Katalogantwort HTTP " + status); this.status = status; }
    }

    private static final class PausedCatalogException extends CatalogHttpException {
        PausedCatalogException(int status) { super(status); }
    }

    private static final class CredentialException extends IOException {
        private static final long serialVersionUID = 1L;
        CredentialException() { super("Discogs-Anmeldung fehlgeschlagen."); }
    }
}
