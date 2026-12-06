package de.vault.hiphop.next;

import static org.junit.Assert.*;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class MetadataTest {
    @Test public void exactMatchAcceptsCosmeticDifferencesButRejectsOtherEditions() {
        assertTrue(Metadata.exact("Beyoncé", "BEYONCE"));
        assertTrue(Metadata.exact("Eric B. & Rakim", "Eric B and Rakim"));
        assertTrue(Metadata.exact("36 Chambers", "36-Chambers"));
        assertFalse(Metadata.exact("Illmatic", "Illmatic XX"));
        assertFalse(Metadata.exact("The Roots", "Roots Manuva"));
        assertFalse(Metadata.exact("  ", ""));
        assertFalse(Metadata.exact("Dr. Dre", "Dr Dre & Eminem"));
    }

    @Test public void assetAllowListRejectsCredentialsSpoofingAndCleartext() {
        assertEquals("https://ia801.example.archive.org/front.jpg",
                Metadata.safeAsset("http://ia801.example.archive.org/front.jpg", "archive.org"));
        assertNull(Metadata.safeAsset("https://archive.org.not-archive.example/a", "archive.org"));
        assertNull(Metadata.safeAsset("https://notarchive.org/a", "archive.org"));
        assertNull(Metadata.safeAsset("https://evil@archive.org/a", "archive.org"));
        assertNull(Metadata.safeAsset("https://archive.org:444/a", "archive.org"));
        assertNull(Metadata.safeAsset("file:///data/local/tmp/a", "archive.org"));
    }

    @Test public void sourcesOnlyFillMissingFieldsAndPromoteBetterCover() throws Exception {
        JSONObject target = new JSONObject().put("title", "Illmatic")
                .put("year", "1994").put("source", "MusicBrainz")
                .put("cover", "https://archive.org/500.jpg").put("coverPixels", 500)
                .put("coverSource", "Cover Art Archive").put("providerLink", "https://coverartarchive.org/release/a");
        JSONObject source = new JSONObject().put("title", "Another value")
                .put("year", "2024").put("source", "Discogs").put("label", "Columbia")
                .put("tracks", new JSONArray().put("N.Y. State of Mind"))
                .put("cover", "https://archive.org/1200.jpg").put("coverPixels", 1200)
                .put("coverSource", "Cover Art Archive").put("providerLink", "https://coverartarchive.org/release/b")
                .put("retry", true);
        Metadata.merge(target, source);
        assertEquals("Illmatic", target.getString("title"));
        assertEquals("1994", target.getString("year"));
        assertEquals("Columbia", target.getString("label"));
        assertEquals("N.Y. State of Mind", target.getJSONArray("tracks").getString(0));
        assertEquals("MusicBrainz · Discogs", target.getString("source"));
        assertEquals("https://archive.org/1200.jpg", target.getString("cover"));
        assertEquals("https://coverartarchive.org/release/b", target.getString("providerLink"));
        assertTrue(target.getBoolean("retry"));
    }
}
