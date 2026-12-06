package de.vault.hiphop.next;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.util.Comparator;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public final class CollectionSearchTest {
    @Test public void searchesMultipleFieldsAndUnicodeWithStableBlankOrder() throws Exception {
        JSONObject samy = album("Samy Deluxe", "Baus Kinskis Late Night Sessions")
                .put("year", "2024").put("format", "Vinyl").put("pressing", "Rote Edition")
                .put("label", "Deluxe Records").put("tracks", new JSONArray().put("Nachtfahrt"));
        JSONObject other = album("Mädness", "Test").put("year", "1994");
        JSONObject berlin = album("Zwang", "Die Straßen der Hauptstadt");
        List<JSONObject> source = List.of(other, berlin, samy);
        CollectionSearch.Index index = CollectionSearch.index(source);
        assertEquals(source, index.search("    "));
        assertEquals(List.of(samy), index.search("late samy 2024 nachtfa"));
        assertEquals(List.of(samy), index.search("schallplatte rote deluxe"));
        assertEquals(List.of(other), index.search("madness TEST"));
        assertTrue(index.search("madness 994").isEmpty());
        assertEquals(List.of(berlin), index.search("STRASSEN zwang"));
        assertTrue(index.search("samy berlin").isEmpty());
    }

    @Test public void matchesCommonFormattingAndArtistSpellingVariants() throws Exception {
        JSONObject pac = album("2 Pac", "All Eyez On Me");
        JSONObject wu = album("Wu‑Tang Clan", "Enter the Wu-Tang (36 Chambers)");
        JSONObject jay = album("JayZ", "Reasonable Doubt");
        List<JSONObject> source = List.of(pac, wu, jay);
        assertEquals(List.of(pac), CollectionSearch.search(source, "2pac eyez"));
        assertEquals(List.of(pac), CollectionSearch.search(source, "Tupac"));
        assertEquals(List.of(wu), CollectionSearch.search(source, "wutang 36 chamb"));
        assertEquals(List.of(jay), CollectionSearch.search(source, "Jay Z reasonable"));
    }

    @Test public void ranksExactTitleBeforeAFieldOrPrefixMatch() throws Exception {
        JSONObject exact = album("Nas", "Illmatic");
        JSONObject deluxe = album("Nas", "Illmatic Deluxe");
        JSONObject track = album("Different Artist", "Different Album").put("tracks", "Intro\nIllmatic");
        JSONObject tiedA = album("A", "Same");
        JSONObject tiedB = album("B", "Same");
        List<JSONObject> source = List.of(track, deluxe, exact, tiedB, tiedA);
        assertEquals(List.of(exact, deluxe, track), CollectionSearch.search(source, "illmatic"));
        assertEquals(List.of(exact, deluxe), CollectionSearch.search(source, "illmatic nas"));
        assertEquals(List.of(tiedB, tiedA), CollectionSearch.search(source, "same"));
    }

    @Test public void appliesExplicitSortOnlyWithinRelevanceTiers() throws Exception {
        JSONObject exact = album("Z Artist", "Illmatic");
        JSONObject anotherExact = album("B Artist", "Illmatic");
        JSONObject deluxe = album("A Artist", "Illmatic Deluxe");
        CollectionSearch.Index index = CollectionSearch.index(List.of(exact, deluxe, anotherExact));
        Comparator<JSONObject> artistOrder = Comparator.comparing(album -> album.optString("artist"));
        assertEquals(List.of(deluxe, anotherExact, exact), index.search("", album -> true, artistOrder));
        assertEquals(List.of(anotherExact, exact, deluxe), index.search("illmatic", album -> true, artistOrder));
        assertEquals(List.of(exact, deluxe), index.search("illmatic", album -> album != anotherExact, artistOrder));
    }

    @Test public void onlyFallsBackToOneTypoWhenNoDirectMatchExists() throws Exception {
        JSONObject original = album("Nas", "Illmatic");
        JSONObject exactlyAsTyped = album("Other Artist", "Illmaitc");
        JSONObject twoMisspellings = album("Mobb Deep", "Infamous");
        assertEquals(List.of(original), CollectionSearch.search(List.of(original), "nas illmaitc"));
        assertEquals(List.of(original), CollectionSearch.search(List.of(original), "illmatkc nas"));
        assertEquals(List.of(exactlyAsTyped), CollectionSearch.search(List.of(original, exactlyAsTyped), "illmaitc"));
        assertEquals(List.of(original), CollectionSearch.index(List.of(original, exactlyAsTyped))
                .search("illmaitc", album -> "Nas".equals(album.optString("artist"))));
        assertTrue(CollectionSearch.search(List.of(twoMisspellings), "mobb depp infamouz").isEmpty());
        assertTrue(CollectionSearch.search(List.of(original), "nas xxxx").isEmpty());
    }

    @Test public void matchesBarcodeAndEquivalentLeadingZeroWithoutFuzzyNumericMatches() throws Exception {
        JSONObject vinyl = album("Fixture", "Blue").put("barcode", "012345678905");
        JSONObject wrong = album("Fixture", "Red").put("barcode", "012345678906");
        List<JSONObject> source = List.of(wrong, vinyl);
        assertEquals(List.of(vinyl), CollectionSearch.search(source, "0012345678905"));
        assertEquals(List.of(vinyl), CollectionSearch.search(source, "012345678905"));
        assertTrue(CollectionSearch.search(source, "012345678904").isEmpty());
    }

    private static JSONObject album(String artist, String title) throws Exception {
        return new JSONObject().put("artist", artist).put("title", title);
    }
}
