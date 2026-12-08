package de.vault.hiphop.next;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.List;

public final class CatalogSearchTest {
    private static final String RELEASE_A = "00000000-0000-0000-0000-000000000001";
    private static final String RELEASE_B = "00000000-0000-0000-0000-000000000002";
    private static final String RELEASE_C = "00000000-0000-0000-0000-000000000003";
    private static final String RELEASE_GROUP = "01000000-0000-0000-0000-000000000001";
    private static final String UPC = "012345678905";

    @Test public void barcodeSearchChecksExactUpcAndKeepsBothPressings() throws Exception {
        List<JSONObject> choices = Metadata.searchCandidates("", "", UPC, "example-token", (url, token) -> {
            if (url.startsWith("https://musicbrainz.org/")) {
                assertEquals("", token);
                String query = URLDecoder.decode(url, StandardCharsets.UTF_8);
                assertTrue(query.contains("barcode:\"" + UPC + "\""));
                assertTrue(query.contains("barcode:\"0" + UPC + "\""));
                return releases(
                        release(RELEASE_A, "2Pac", "Album", "0" + UPC, "US", "CD"),
                        release(RELEASE_B, "2Pac", "Album", UPC, "DE", "Vinyl"),
                        release(RELEASE_C, "Other", "Album", "4006381333931", "DE", "CD"));
            }
            assertTrue(url.contains("api.discogs.com/database/search?type=release"));
            assertEquals("example-token", token);
            return new JSONObject().put("results", new JSONArray()
                    .put(discogs(123, UPC, "2Pac - Album"))
                    .put(discogs(463, "4006381333931", "Incorrect - Album")));
        });
        assertEquals(3, choices.size());
        assertTrue(choices.stream().anyMatch(x -> RELEASE_A.equals(x.optString("musicBrainzReleaseId"))));
        assertTrue(choices.stream().anyMatch(x -> "Vinyl".equals(x.optString("format"))));
        assertTrue(choices.stream().anyMatch(x -> "Germany · CAT# 123".equals(x.optString("pressing"))));
        for (JSONObject choice : choices) {
            assertEquals(UPC, choice.getString("barcode"));
            assertEquals("2Pac", choice.getString("artist"));
            assertFalse(choice.has("cover"));
        }
    }

    @Test public void barcodeSearchTriesEquivalentCodeAfterUnrelatedRowsAndVerifiesMissingSummaryBarcode()
            throws Exception {
        List<String> calls = new java.util.ArrayList<>();
        List<JSONObject> results = Metadata.searchCandidates("", "", UPC, "example-token", (url, token) -> {
            calls.add(url);
            if (url.startsWith("https://musicbrainz.org/"))
                throw new java.net.SocketTimeoutException("Not a public diagnostic");
            if (url.endsWith("barcode=" + UPC)) return new JSONObject().put("results",
                    new JSONArray().put(discogs(70, "4006381333931", "Other - Album")));
            if (url.endsWith("barcode=0" + UPC)) {
                JSONObject summary = discogs(71, UPC, "2Pac - Album");
                summary.remove("barcode");
                return new JSONObject().put("results", new JSONArray().put(summary));
            }
            assertTrue(url.endsWith("/releases/71"));
            return new JSONObject().put("id", 71).put("identifiers", new JSONArray()
                    .put(new JSONObject().put("type", "Barcode").put("value", "0 " + UPC)));
        });
        assertEquals(4, calls.size());
        assertEquals(1, results.size());
        assertEquals(71, results.get(0).getLong("discogsReleaseId"));
        assertEquals(UPC, results.get(0).getString("barcode"));
        assertFalse(results.get(0).has("cover"));
    }

    @Test public void missingSummaryBarcodeCannotMatchAnUnverifiedPressing() throws Exception {
        assertTrue(Metadata.searchCandidates("", "", "4006381333931", "example-token", (url, token) -> {
            if (url.startsWith("https://musicbrainz.org/")) return releases();
            if (url.contains("/database/search")) {
                JSONObject summary = discogs(71, UPC, "2Pac - Album");
                summary.remove("barcode");
                return new JSONObject().put("results", new JSONArray().put(summary));
            }
            return new JSONObject().put("id", 71).put("identifiers", new JSONArray()
                    .put(new JSONObject().put("type", "Barcode").put("value", UPC)));
        }).isEmpty());
    }

    @Test public void barcodeOutageNamesTheSourceWithoutExposingExceptionDetails() {
        Metadata.CatalogUnavailable failure = assertThrows(Metadata.CatalogUnavailable.class,
                () -> Metadata.searchCandidates("", "", UPC, "", (url, token) -> {
                    assertTrue(url.startsWith("https://musicbrainz.org/"));
                    throw new java.net.SocketTimeoutException("Private diagnostic detail");
                }));
        assertEquals("MusicBrainz (Zeitüberschreitung)", failure.sources);
    }

    @Test public void onlyOneValidatedBarcodeResultCanBeAutomaticallyAdded() throws Exception {
        JSONObject one = new JSONObject().put("artist", "2Pac").put("title", "Album")
                .put("barcode", "0" + UPC).put("musicBrainzReleaseId", RELEASE_A);
        JSONObject other = new JSONObject(one.toString()).put("musicBrainzReleaseId", RELEASE_B);
        assertSame(one, Metadata.singleBarcodeCandidate(List.of(one), UPC));
        assertNull(Metadata.singleBarcodeCandidate(List.of(one, other), UPC));
        assertNull(Metadata.singleBarcodeCandidate(List.of(one), "4006381333931"));
        assertNull(Metadata.singleBarcodeCandidate(List.of(), UPC));
    }

    @Test public void scannedEditionFetchesOnlyItsValidatedBarcodeAndExactCover() throws Exception {
        JSONObject album = new JSONObject().put("artist", "2Pac").put("title", "Album")
                .put("barcode", UPC).put("musicBrainzReleaseId", RELEASE_A);
        album.put("_scanEdition", Metadata.scannedEditionIdentity(album));
        JSONObject mismatch = Metadata.scannedEditionDetails(album, "", (url, token) -> {
            assertTrue(url.contains("/release/" + RELEASE_A + "?"));
            return release(RELEASE_A, "2Pac", "Album", "4006381333931", "US", "CD");
        });
        assertFalse(mismatch.has("cover"));
        assertFalse(mismatch.has("tracks"));
        var result = Metadata.scannedEditionDetails(album, "", (url, token) -> {
            if (url.contains("/release/" + RELEASE_A + "?"))
                return release(RELEASE_A, "2Pac", "Album", UPC, "US", "CD");
            assertEquals("https://coverartarchive.org/release/" + RELEASE_A, url);
            return null;
        });
        assertEquals("1998", result.getString("year"));
        assertFalse(result.has("cover"));
        assertFalse(result.optBoolean("retry"));
    }

    @Test public void scannedEditionKeepsOtherDetailsWhileExactCoverWillRetry() throws Exception {
        JSONObject album = new JSONObject().put("artist", "2Pac").put("title", "Album")
                .put("barcode", UPC).put("musicBrainzReleaseId", RELEASE_A);
        album.put("_scanEdition", Metadata.scannedEditionIdentity(album));
        JSONObject result = Metadata.scannedEditionDetails(album, "", (url, token) -> {
            if (url.startsWith("https://coverartarchive.org/release/"))
                throw new java.net.SocketTimeoutException("fixture");
            JSONObject release = release(RELEASE_A, "2Pac", "Album", UPC, "US", "CD");
            release.getJSONArray("media").getJSONObject(0).put("tracks",
                    new JSONArray().put(new JSONObject().put("title", "Matching track")));
            return release;
        });
        assertTrue(result.optBoolean("retry"));
        assertEquals("Cover Art Archive (Zeitüberschreitung)", result.getString("retrySources"));
        assertEquals("Matching track", result.getJSONArray("tracks").getString(0));
        album.put("barcode", "4006381333931");
        assertNull(Metadata.scannedEditionDetails(album, "", (url, token) -> {
            fail("Edited barcode must not trigger a request");
            return null;
        }));
    }

    @Test public void titleSearchKeepsOnlyExactMatchesButAcceptsArtistSpelling() throws Exception {
        List<JSONObject> choices = Metadata.searchCandidates("2 Pac", "Album", null, "", (url, token) -> {
            assertTrue(URLDecoder.decode(url, StandardCharsets.UTF_8).contains("artist:\"2Pac\""));
            return releases(release(RELEASE_A, "2Pac", "Album", UPC, "US", "CD"),
                    release(RELEASE_B, "2Pac", "Album deluxe", UPC, "US", "CD"),
                    release(RELEASE_C, "Other", "Album", UPC, "US", "CD"));
        });
        assertEquals(1, choices.size());
        assertEquals("2Pac", choices.get(0).getString("artist"));
        assertTrue(Metadata.artistExact("Tupac Shakur", "2Pac"));
        assertFalse(Metadata.artistExact("2Pac feat. Dr. Dre", "2Pac"));
    }

    @Test public void candidateSearchUsesOtherCatalogDuringAnOutageButDoesNotReportFalseNegative()
            throws Exception {
        List<JSONObject> choices = Metadata.searchCandidates("", "", UPC, "example-token", (url, token) -> {
            if (url.startsWith("https://musicbrainz.org/")) throw new IOException("Fixture unavailable");
            return new JSONObject().put("results", new JSONArray().put(discogs(23, UPC, "2Pac - Album")));
        });
        assertEquals(1, choices.size());
        assertEquals(23, choices.get(0).getLong("discogsReleaseId"));
        assertThrows(IOException.class, () -> Metadata.searchCandidates("", "", UPC, "",
                (url, token) -> { throw new IOException("Fixture unavailable"); }));
        assertEquals(0, Metadata.searchCandidates("", "", UPC, "", (url, token) -> releases()).size());
    }

    @Test public void itunesIsOnlyADigitalFallbackAndArtworkIsNotImported() throws Exception {
        List<JSONObject> choices = Metadata.searchCandidates("Nas", "Illmatic", null, "", (url, token) -> {
            if (url.startsWith("https://musicbrainz.org/")) return releases();
            assertTrue(url.contains("itunes.apple.com/search?"));
            return new JSONObject().put("results", new JSONArray().put(new JSONObject()
                    .put("artistName", "Nas").put("collectionName", "Illmatic")
                    .put("collectionId", 42).put("collectionViewUrl", "https://music.apple.com/album/42")
                    .put("releaseDate", "1994-04-19T07:00:00Z")
                    .put("artworkUrl100", "https://example.test/cover.jpg")));
        });
        assertEquals(1, choices.size());
        assertEquals("Digital", choices.get(0).getString("format"));
        assertEquals("iTunes", choices.get(0).getString("source"));
        assertFalse(choices.get(0).has("cover"));
        assertFalse(choices.get(0).has("barcode"));
        assertEquals("1994", choices.get(0).getString("year"));
    }

    @Test public void selectedExactEditionKeepsTracksIfItsArtworkSourceIsDown() throws Exception {
        JSONObject candidate = new JSONObject().put("artist", "2Pac").put("title", "Album")
                .put("format", "Vinyl").put("musicBrainzReleaseId", RELEASE_B);
        JSONObject details = Metadata.editionDetails(candidate, "", (url, token) -> {
            if (url.startsWith("https://coverartarchive.org/")) throw new IOException("Fixture unavailable");
            assertTrue(url.contains("/release/" + RELEASE_B + "?"));
            JSONObject row = release(RELEASE_B, "2Pac", "Album", UPC, "US", "CD");
            row.getJSONArray("media").getJSONObject(0)
                    .put("tracks", new JSONArray().put(new JSONObject().put("title", "Intro")));
            return row;
        });
        assertEquals("Vinyl", details.getString("format"));
        assertEquals("Intro", details.getJSONArray("tracks").getString(0));
        assertFalse(candidate.has("tracks"));
        assertEquals(RELEASE_B, details.getString("musicBrainzReleaseId"));
    }

    @Test public void previewShowsLabeledDigitalEditionWithoutClaimingAnExactPhysicalMatch() throws Exception {
        assertTrue(Metadata.sameDigitalEditionFamily("Curtis", "Curtis (Bonus Track Version)"));
        assertTrue(Metadata.sameDigitalEditionFamily("Curtis", "Curtis [Deluxe Edition]"));
        assertFalse(Metadata.sameDigitalEditionFamily("Curtis", "Curtis (Tribute)"));
        assertFalse(Metadata.sameDigitalEditionFamily("Curtis", "Other Curtis (Bonus Track Version)"));
        List<JSONObject> choices = Metadata.searchCandidates("50 Cent", "Curtis", null, "", (url, token) -> {
            if (url.startsWith("https://musicbrainz.org")) return releases();
            return new JSONObject().put("results", new JSONArray().put(new JSONObject()
                    .put("artistName", "50 Cent").put("collectionName", "Curtis (Bonus Track Version)")
                    .put("collectionId", 42)));
        });
        assertEquals(1, choices.size());
        assertEquals("Digital", choices.get(0).getString("format"));
        assertEquals("Curtis (Bonus Track Version)", choices.get(0).getString("title"));
    }

    @Test public void coverOnlyLookupDoesNotRepeatTrackRequestsOrContactOtherStores() throws Exception {
        JSONObject existing = new JSONObject().put("year", "1994").put("label", "Fixture")
                .put("format", "CD").put("tracks", new JSONArray().put("Original"));
        var calls = new java.util.ArrayList<String>();
        JSONObject found = Metadata.lookup("2Pac", "Album", "example-token", existing, null, (url, token) -> {
            calls.add(url);
            if (url.contains("/release/?")) return releases(release(RELEASE_A, "2Pac", "Album", UPC, "US", "CD"));
            assertEquals("https://coverartarchive.org/release/" + RELEASE_A, url);
            return new JSONObject().put("images", new JSONArray().put(new JSONObject().put("front", true)
                    .put("thumbnails", new JSONObject().put("1200", "https://archive.org/example.jpg"))));
        });
        assertEquals(2, calls.size());
        assertEquals(1200, found.getInt("coverPixels"));
        assertFalse(found.optBoolean("retry"));
        assertEquals("Original", existing.getJSONArray("tracks").getString(0));
    }

    @Test public void completeAlbumDoesNotUseTheNetworkAndAProviderOutageIsNamed() throws Exception {
        JSONObject album = new JSONObject().put("year", "1994").put("label", "Fixture")
                .put("format", "CD").put("tracks", "Original").put("cover", "data:image/jpeg;base64,xxx");
        assertNotNull(Metadata.lookup("2Pac", "Album", "", album, null, (url, token) -> {
            fail("Already complete, no requests needed"); return null;
        }));
        Metadata.CatalogUnavailable failure = assertThrows(Metadata.CatalogUnavailable.class,
                () -> Metadata.lookup("2Pac", "Album", "", null, null, (url, token) -> {
                    if (url.startsWith("https://musicbrainz.org")) throw new IOException("Fixture unavailable");
                    return new JSONObject().put("results", new JSONArray());
                }));
        assertEquals("MusicBrainz", failure.sources);
    }

    @Test public void diagnosticNamesTimeoutWithoutLeakingNetworkDetails() {
        Metadata.CatalogUnavailable failure = assertThrows(Metadata.CatalogUnavailable.class,
                () -> Metadata.lookup("Artist", "Album", "", null, null, (url, token) -> {
                    if (url.startsWith("https://musicbrainz.org"))
                        throw new java.net.SocketTimeoutException("Connection to private diagnostic fixture");
                    return new JSONObject().put("results", new JSONArray());
                }));
        assertEquals("MusicBrainz (Zeitüberschreitung)", failure.sources);
    }

    @Test public void abortDisconnectsCurrentRequestAndPreventsAnotherConnection() throws Exception {
        var gate = new Metadata.CancelToken();
        var disconnected = new java.util.concurrent.CountDownLatch(1);
        java.net.HttpURLConnection connection = new java.net.HttpURLConnection(new java.net.URL("https://example.test/")) {
            @Override public void disconnect() { disconnected.countDown(); }
            @Override public boolean usingProxy() { return false; }
            @Override public void connect() { fail("Unexpected connection"); }
        };
        gate.attach(connection);
        gate.cancel();
        assertTrue(disconnected.await(3, java.util.concurrent.TimeUnit.SECONDS));
        assertThrows(java.io.InterruptedIOException.class,
                () -> gate.request(true).read("https://example.test/another", ""));
        assertTrue(gate.cancelled());
    }

    @Test public void verifiedExistingEditionFindsCoverWithoutAnotherMusicBrainzSearch() throws Exception {
        JSONObject album = new JSONObject().put("artist", "2Pac").put("title", "Album")
                .put("year", "1994").put("label", "Fixture").put("format", "CD").put("tracks", "Intro")
                .put("musicBrainzReleaseId", RELEASE_A).put("musicBrainzReleaseGroupId", RELEASE_GROUP);
        album.put("_mbIdentity", Metadata.coverIdentity(album));
        var calls = new java.util.ArrayList<String>();
        Metadata.CatalogRequest catalog = (url, token) -> {
            calls.add(url);
            if (url.contains("/release-group/" + RELEASE_GROUP))
                return new JSONObject().put("images", new JSONArray().put(new JSONObject().put("front", true)
                        .put("thumbnails", new JSONObject().put("1200", "https://archive.org/example.jpg"))));
            if (url.equals("https://coverartarchive.org/release/" + RELEASE_A)) return null;
            throw new java.net.SocketTimeoutException("Fixture unavailable");
        };
        JSONObject result = Metadata.lookup("2Pac", "Album", "", album, null, catalog);
        assertEquals(1200, result.getInt("coverPixels"));
        assertEquals(List.of("https://coverartarchive.org/release/" + RELEASE_A,
                "https://coverartarchive.org/release-group/" + RELEASE_GROUP), calls);

        album.put("title", "Different album");
        calls.clear();
        assertThrows(Metadata.CatalogUnavailable.class,
                () -> Metadata.lookup("2Pac", "Different album", "", album, null, catalog));
        assertEquals(1, calls.size());
        assertTrue(calls.get(0).startsWith("https://musicbrainz.org"));
    }

    @Test public void validatesBarcodesAndBoundsCooldown() throws Exception {
        assertEquals("4006381333931", Metadata.normalizeBarcode("4 006381 333931"));
        assertEquals("96385074", Metadata.normalizeBarcode("96385074"));
        assertEquals("", Metadata.normalizeBarcode("4006381333932"));
        assertEquals("", Metadata.normalizeBarcode("00000000"));
        assertThrows(IllegalArgumentException.class, () -> Metadata.searchCandidates("", "", "123", "",
                (url, token) -> { fail("Unexpected network request"); return null; }));
        assertEquals(30_000, Metadata.cooldownMs(429, "-10"));
        assertEquals(30_000, Metadata.cooldownMs(503, null));
        assertEquals(120_000, Metadata.cooldownMs(429, "120"));
        assertEquals(300_000, Metadata.cooldownMs(429, Long.toString(Long.MAX_VALUE)));
    }

    private static JSONObject releases(JSONObject... rows) throws JSONException {
        JSONArray array = new JSONArray();
        for (JSONObject row : rows) array.put(row);
        return new JSONObject().put("releases", array);
    }

    private static JSONObject release(String id, String artist, String title, String barcode,
            String country, String format) throws JSONException {
        return new JSONObject().put("id", id).put("title", title).put("barcode", barcode)
                .put("artist-credit", new JSONArray().put(new JSONObject().put("name", artist)))
                .put("status", "Official").put("date", "1998-06-15").put("country", country)
                .put("media", new JSONArray().put(new JSONObject().put("format", format)))
                .put("release-group", new JSONObject().put("id", RELEASE_GROUP)
                        .put("first-release-date", "1995").put("primary-type", "Album"));
    }

    private static JSONObject discogs(long id, String barcode, String title) throws JSONException {
        return new JSONObject().put("id", id).put("barcode", new JSONArray().put(barcode))
                .put("title", title).put("format", new JSONArray().put("Vinyl"))
                .put("year", "1998").put("country", "Germany").put("catno", "CAT# 123");
    }
}
