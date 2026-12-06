package de.vault.hiphop.next;

import java.text.Normalizer;
import java.util.Locale;

final class Identity {
    private Identity() {}

    static String normalize(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFKD).toLowerCase(Locale.ROOT)
                .replaceAll("\\p{M}+", "").replace("&", " and ")
                .replaceAll("[’']", "").replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    static String medium(String s) {
        switch (normalize(s)) {
            case "cassette": case "kassette": return "tape";
            case "compact disc": return "cd";
            case "lp": case "schallplatte": return "vinyl";
            default: return normalize(s);
        }
    }

    static String albumKey(String artist, String title) {
        return normalize(artist) + "\u001f" + normalize(title);
    }

    static String editionKey(String artist, String title, String medium, String pressing, boolean wish) {
        return albumKey(artist, title) + "\u001f" + medium(medium) + "\u001f"
                + normalize(pressing) + "\u001f" + wish;
    }
}
