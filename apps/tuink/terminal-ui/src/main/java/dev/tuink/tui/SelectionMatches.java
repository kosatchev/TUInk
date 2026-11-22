package dev.tuink.tui;

import dev.tuink.core.SearchException;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.search.SearchOptions;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Small projection-local cache over the same literal matcher used by the editor. */
final class SelectionMatches {
    private record Key(Object source, int line, int from, int to, boolean all) {
        @Override public int hashCode() { return 31 * (31 * (31 * System.identityHashCode(source) + line) + from) + to + (all ? 1 : 0); }
        @Override public boolean equals(Object value) {
            return value instanceof Key other && source == other.source && line == other.line && from == other.from && to == other.to && all == other.all;
        }
    }
    private final LinkedHashMap<Key, List<SearchMatcher.Match>> rows = new LinkedHashMap<>(16, .75f, true);
    private String query;
    private SearchMatcher matcher;
    private long bytes;

    void query(String value) {
        value = SearchSelection.highlightQuery(value);
        if (Objects.equals(query, value)) return;
        query = value; rows.clear(); bytes = 0;
        matcher = value == null ? null : SearchMatcher.compile(value, SearchOptions.DEFAULT);
    }
    List<SearchMatcher.Match> matches(Object source, int line, CharSequence text, int from, int to, boolean all) {
        if (matcher == null) return List.of();
        var key = new Key(source, line, from, to, all);
        var cached = rows.get(key); if (cached != null) return cached;
        List<SearchMatcher.Match> result;
        try {
            var operation = SearchOperationContext.bounded(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT);
            result = all ? matcher.findAll(text, 10_000, operation) : matcher.findIntersecting(text, from, to, operation);
        } catch (SearchException refused) { result = List.of(); }
        long weight = 64L + 32L * result.size();
        if (weight <= 512 * 1024) {
            while (!rows.isEmpty() && (rows.size() >= 128 || bytes + weight > 512 * 1024)) {
                var oldest = rows.pollFirstEntry(); bytes -= 64L + 32L * oldest.getValue().size();
            }
            rows.put(key, result); bytes += weight;
        }
        return result;
    }
    static boolean intersects(List<SearchMatcher.Match> matches, int from, int to) {
        int low = 0, high = matches.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (matches.get(middle).endUtf16() <= from) low = middle + 1; else high = middle;
        }
        return low < matches.size() && matches.get(low).startUtf16() < to;
    }
    void clear() { query(null); }
}
