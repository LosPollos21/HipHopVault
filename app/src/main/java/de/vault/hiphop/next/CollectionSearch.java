package de.vault.hiphop.next;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** In-memory search over the albums supplied by the collection screen. Does not change identity keys. */
final class CollectionSearch {
    private static final int MAX_QUERY = 240;
    private static final int MAX_WORDS = 24;
    private static final int TITLE = 30;
    private static final int ARTIST = 28;
    private static final Pattern TWO_PAC = Pattern.compile("(?<![\\p{L}\\p{N}])(?:2 +pac|tupac)(?![\\p{L}\\p{N}])");

    private CollectionSearch() {}

    static List<JSONObject> search(List<JSONObject> albums, String query) {
        return index(albums).search(query);
    }

    /** Rebuild when the underlying album list changes, not for every keystroke. */
    static Index index(List<JSONObject> albums) {
        return new Index(albums);
    }

    static final class Index {
        private final List<JSONObject> albums;
        private final List<Entry> entries = new ArrayList<>();

        private Index(List<JSONObject> albums) {
            this.albums = new ArrayList<>(albums);
            for (JSONObject album : albums) if (album != null) entries.add(new Entry(album));
        }

        List<JSONObject> search(String query) {
            return search(query, album -> true);
        }

        List<JSONObject> search(String query, Predicate<JSONObject> visible) {
            return search(query, visible, null);
        }

        // Restrict exact and typo matching to the current shelf; sorting only breaks relevance ties.
        List<JSONObject> search(String query, Predicate<JSONObject> visible, Comparator<JSONObject> tieBreaker) {
            if (query == null || query.trim().isEmpty()) return visibleAlbums(visible, tieBreaker);
            if (query.length() > MAX_QUERY) return Collections.emptyList();
            String phrase = key(query);
            if (phrase.isEmpty()) return visibleAlbums(visible, tieBreaker);
            String[] words = phrase.split(" ");
            if (words.length > MAX_WORDS) return Collections.emptyList();
            Query q = new Query(phrase, words);
            List<Hit> hits = hits(q, visible, false);
            if (hits.isEmpty()) hits = hits(q, visible, true);
            hits.sort((a, b) -> {
                int relevance = Integer.compare(b.score, a.score);
                return relevance != 0 || tieBreaker == null
                        ? relevance : tieBreaker.compare(a.album, b.album);
            });
            List<JSONObject> result = new ArrayList<>(hits.size());
            for (Hit hit : hits) result.add(hit.album);
            return result;
        }

        private List<JSONObject> visibleAlbums(Predicate<JSONObject> visible, Comparator<JSONObject> sort) {
            List<JSONObject> result = new ArrayList<>();
            for (JSONObject album : albums) if (album != null && visible.test(album)) result.add(album);
            if (sort != null) result.sort(sort);
            return result;
        }

        private List<Hit> hits(Query query, Predicate<JSONObject> visible, boolean allowTypo) {
            List<Hit> hits = new ArrayList<>();
            for (Entry entry : entries) {
                if (!visible.test(entry.album)) continue;
                int score = entry.match(query, allowTypo);
                if (score > 0) hits.add(new Hit(entry.album, score));
            }
            return hits;
        }
    }

    private record Hit(JSONObject album, int score) {}

    private static final class Query {
        final String phrase, compact;
        final String[] words;
        final String[][] segments;

        Query(String phrase, String[] words) {
            this.phrase = phrase;
            this.compact = phrase.replace(" ", "");
            this.words = words;
            this.segments = new String[words.length][];
            for (int i = 0; i < words.length; i++) {
                segments[i] = new String[Math.min(words.length - i, 3)];
                String joined = "";
                for (int j = 0; j < segments[i].length; j++) {
                    joined += words[i + j];
                    segments[i][j] = joined;
                }
            }
        }
    }

    private static final class Entry {
        final JSONObject album;
        final String artist, title, compactArtist, compactTitle;
        final Map<String, Integer> words = new HashMap<>();
        final Map<String, Integer> joined = new HashMap<>();
        final Map<String, Integer> typoWords = new HashMap<>();

        Entry(JSONObject album) {
            this.album = album;
            artist = field(album, "artist");
            title = field(album, "title");
            compactArtist = artist.replace(" ", "");
            compactTitle = title.replace(" ", "");
            add(artist, ARTIST, true);
            add(title, TITLE, true);
            add(field(album, "year"), 21, false);
            add(field(album, "label"), 15, false);
            add(field(album, "pressing"), 16, false);
            addFormat(album.optString("format", ""));
            addBarcode(album.optString("barcode", ""));

            JSONArray tracks = album.optJSONArray("tracks");
            if (tracks == null) add(field(album, "tracks"), 12, false);
            else for (int i = 0; i < Math.min(500, tracks.length()); i++)
                add(key(limit(tracks.optString(i, ""), 320)), 12, false);
        }

        private static String field(JSONObject album, String key) {
            return key(limit(album.optString(key, ""), 4000));
        }

        private void addFormat(String raw) {
            add(key(limit(raw, 120)), 20, false);
            switch (Identity.medium(limit(raw, 120))) {
                case "vinyl":
                    add("vinyl lp schallplatte", 20, false);
                    break;
                case "cd":
                    add("cd compact disc", 20, false);
                    break;
                case "tape":
                    add("tape kassette cassette", 20, false);
                    break;
                default:
                    break;
            }
        }

        private void addBarcode(String raw) {
            String digits = limit(raw, 30).replaceAll("[^0-9]", "");
            if (digits.isEmpty()) return;
            add(digits, 35, false);
            if (digits.length() == 12) add("0" + digits, 34, false);
            else if (digits.length() == 13 && digits.startsWith("0")) add(digits.substring(1), 34, false);
        }

        private void add(String value, int weight, boolean typoEligible) {
            if (value.isEmpty()) return;
            String[] tokens = value.split(" ");
            for (int i = 0; i < tokens.length; i++) {
                String word = tokens[i];
                words.merge(word, weight + 15, Math::max);
                if (typoEligible && canBeTypo(word)) typoWords.merge(word, weight - 5, Math::max);
                String compact = word;
                for (int j = i + 1; j < Math.min(tokens.length, i + 3); j++) {
                    compact += tokens[j];
                    // Don't concatenate whole neighboring words into noisy or oversized tokens.
                    if (compact.length() > 28) break;
                    joined.merge(compact, weight + 9, Math::max);
                }
            }
        }

        private int match(Query q, boolean allowTypo) {
            int[] strong = new int[q.words.length + 1];
            int[] fuzzy = allowTypo ? new int[q.words.length + 1] : null;
            // Keep 1 to distinguish a complete query from an unreachable position.
            strong[0] = 1;
            for (int i = 0; i < q.words.length; i++) {
                if (strong[i] == 0 && (!allowTypo || fuzzy[i] == 0)) continue;
                String[] groups = q.segments[i];
                for (int j = 0; j < groups.length; j++) {
                    boolean partial = j == 0 && (q.words.length == 1 || !numeric(groups[j]));
                    int score = direct(groups[j], partial);
                    if (score == 0) continue;
                    score *= j + 1;
                    score -= j * 6;
                    int end = i + j + 1;
                    if (strong[i] != 0) strong[end] = Math.max(strong[end], strong[i] + score);
                    if (allowTypo && fuzzy[i] != 0) fuzzy[end] = Math.max(fuzzy[end], fuzzy[i] + score);
                }
                if (allowTypo && strong[i] != 0) {
                    int estimate = typo(q.words[i]);
                    if (estimate > 0) fuzzy[i + 1] = Math.max(fuzzy[i + 1], strong[i] + estimate);
                }
            }
            int score = allowTypo ? fuzzy[q.words.length] : strong[q.words.length];
            if (score == 0 || allowTypo) return score;
            if (q.phrase.equals(title) || q.compact.equals(compactTitle)) return score + 110;
            if (q.phrase.equals(artist) || q.compact.equals(compactArtist)) return score + 105;
            if (!artist.isEmpty() && !title.isEmpty()
                    && (q.compact.equals(compactArtist + compactTitle)
                    || q.compact.equals(compactTitle + compactArtist))) return score + 130;
            if (title.startsWith(q.phrase) || artist.startsWith(q.phrase)) return score + 24;
            return score;
        }

        private int direct(String term, boolean permitPartial) {
            int score = Math.max(words.getOrDefault(term, 0), joined.getOrDefault(term, 0));
            if (!permitPartial || term.length() < 2) return score;
            boolean number = numeric(term);
            for (Map.Entry<String, Integer> token : words.entrySet()) {
                int weight = token.getValue();
                String value = token.getKey();
                if (weight - 8 > score && value.startsWith(term)) score = weight - 8;
                else if (!number && term.length() >= 3 && weight - 17 > score && value.contains(term))
                    score = weight - 17;
            }
            if (!number && term.length() >= 3) for (Map.Entry<String, Integer> token : joined.entrySet()) {
                if (token.getValue() - 8 > score && token.getKey().startsWith(term))
                    score = token.getValue() - 8;
            }
            return score;
        }

        private int typo(String term) {
            if (!canBeTypo(term)) return 0;
            int score = 0;
            for (Map.Entry<String, Integer> token : typoWords.entrySet())
                if (token.getValue() > score && oneEdit(term, token.getKey())) score = token.getValue();
            return score;
        }
    }

    private static String limit(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }

    private static String key(String value) {
        return TWO_PAC.matcher(Identity.normalize(value).replace("ß", "ss")).replaceAll("2pac");
    }

    private static boolean numeric(String value) {
        for (int i = 0; i < value.length(); i++) if (!Character.isDigit(value.charAt(i))) return false;
        return true;
    }

    private static boolean canBeTypo(String value) {
        if (value.length() < 4 || value.length() > 28) return false;
        for (int i = 0; i < value.length(); i++) if (!Character.isLetter(value.charAt(i))) return false;
        return true;
    }

    private static boolean oneEdit(String a, String b) {
        int n = a.length(), m = b.length();
        if (Math.abs(n - m) > 1 || a.equals(b)) return false;
        if (n > m) return oneEdit(b, a);
        int i = 0;
        while (i < n && a.charAt(i) == b.charAt(i)) i++;
        if (m > n) return a.regionMatches(i, b, i + 1, n - i);
        if (a.regionMatches(i + 1, b, i + 1, n - i - 1)) return true;
        return i + 1 < n && a.charAt(i) == b.charAt(i + 1)
                && a.charAt(i + 1) == b.charAt(i)
                && a.regionMatches(i + 2, b, i + 2, n - i - 2);
    }
}
