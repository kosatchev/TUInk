package dev.tuink.core;

import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.search.SearchOptions;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/**
 * Bounded navigation hints from one completed count. It retains line numbers and
 * weak immutable-root identities, never document views, line text or per-match lists.
 */
public final class SearchLineIndex {
    public static final int LINES_PER_DOCUMENT = 64;
    private static final int EDGE_LINES = LINES_PER_DOCUMENT / 2;
    private final String query;
    private final SearchOptions options;
    private final Lines[] sources;

    private SearchLineIndex(String query, SearchOptions options, Lines[] sources) {
        this.query = query;
        this.options = options;
        this.sources = sources;
    }

    /** Number of retained line numbers, independent of the number of individual matches. */
    public int retainedLines() {
        int count = 0;
        for (Lines source : sources) if (source != null) count += source.lines.length;
        return count;
    }

    Lines source(DocumentSnapshot document, String query, SearchOptions options) {
        if (!this.query.equals(query) || !this.options.equals(normalize(options))) return null;
        Object identity = document.source().contentIdentity();
        if (identity == null) return null;
        for (Lines source : sources)
            if (source != null && source.identity.get() == identity && source.revision == document.revision()
                && source.lineCount == document.lineCount()) return source;
        return null;
    }

    private static SearchOptions normalize(SearchOptions options) {
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        return safe.matchMode() == null
            ? new SearchOptions(safe.caseInsensitive(), SearchOptions.MatchMode.SUBSTRING, safe.wholeWord()) : safe;
    }

    /** Worker-confined builder; every selected line must be reported in order before publication. */
    public static final class Builder {
        private final String query;
        private final SearchOptions options;
        private final SourceBuilder[] sources;

        /** Null entries represent documents outside this count's chosen scope. */
        public Builder(List<DocumentSnapshot> documents, String query, SearchOptions options) {
            this.query = Objects.requireNonNull(query, "query");
            if (query.isEmpty()) throw new IllegalArgumentException("Empty search query");
            this.options = normalize(options);
            sources = new SourceBuilder[documents.size()];
            for (int index = 0; index < sources.length; index++) {
                DocumentSnapshot document = documents.get(index);
                if (document != null) sources[index] = new SourceBuilder(document);
            }
        }

        public void recordLine(int document, int line, long matches) {
            recordLine(document, line, matches, -1, -1);
        }

        /** A single canonical match can be reused without reopening even its containing line. */
        public void recordLine(int document, int line, long matches, int firstStartUtf16, int firstEndUtf16) {
            SourceBuilder source = sources[Objects.checkIndex(document, sources.length)];
            if (source == null) throw new IllegalArgumentException("Document is outside the counted scope");
            source.record(line, matches, firstStartUtf16, firstEndUtf16);
        }

        public SearchLineIndex build() {
            Lines[] completed = new Lines[sources.length];
            for (int index = 0; index < sources.length; index++)
                if (sources[index] != null) completed[index] = sources[index].build();
            return new SearchLineIndex(query, options, completed);
        }
    }

    private static final class SourceBuilder {
        private final Object identity;
        private final long revision;
        private final int lineCount;
        private int[] first, last, firstStart, firstEnd, lastStart, lastEnd;
        private int scanned, matching, tailSize, tailNext;

        SourceBuilder(DocumentSnapshot document) {
            identity = document.source().contentIdentity();
            revision = document.revision();
            lineCount = document.lineCount();
        }

        void record(int line, long matches, int start, int end) {
            if (line != scanned || line >= lineCount || matches < 0)
                throw new IllegalArgumentException("Counted lines must be complete and ordered");
            if ((start < 0) != (end < 0) || start >= 0 && (end < start || matches == 0))
                throw new IllegalArgumentException("Invalid counted match range");
            scanned++;
            if (matches == 0) return;
            if (matching < EDGE_LINES) {
                if (first == null) {
                    first = new int[EDGE_LINES]; firstStart = new int[EDGE_LINES]; firstEnd = new int[EDGE_LINES];
                }
                first[matching] = line;
                firstStart[matching] = matches == 1 ? start : -1;
                firstEnd[matching] = matches == 1 ? end : -1;
            }
            else {
                if (last == null) {
                    last = new int[EDGE_LINES]; lastStart = new int[EDGE_LINES]; lastEnd = new int[EDGE_LINES];
                }
                last[tailNext] = line;
                lastStart[tailNext] = matches == 1 ? start : -1;
                lastEnd[tailNext] = matches == 1 ? end : -1;
                tailNext = (tailNext + 1) % EDGE_LINES;
                tailSize = Math.min(EDGE_LINES, tailSize + 1);
            }
            matching++;
        }

        Lines build() {
            if (scanned != lineCount) throw new IllegalStateException("A partial count cannot guide navigation");
            int headSize = Math.min(matching, EDGE_LINES);
            int[] lines = new int[headSize + tailSize];
            int[] starts = new int[lines.length], ends = new int[lines.length];
            if (headSize > 0) {
                System.arraycopy(first, 0, lines, 0, headSize);
                System.arraycopy(firstStart, 0, starts, 0, headSize);
                System.arraycopy(firstEnd, 0, ends, 0, headSize);
            }
            int tailStart = Math.floorMod(tailNext - tailSize, EDGE_LINES);
            for (int index = 0; index < tailSize; index++) {
                int tailAt = (tailStart + index) % EDGE_LINES;
                lines[headSize + index] = last[tailAt];
                starts[headSize + index] = lastStart[tailAt];
                ends[headSize + index] = lastEnd[tailAt];
            }
            return new Lines(identity, revision, lineCount, lines, starts, ends, matching <= LINES_PER_DOCUMENT);
        }
    }

    static final class Lines {
        private final WeakReference<Object> identity;
        private final long revision;
        private final int lineCount;
        private final int[] lines;
        private final int[] starts, ends;
        private final boolean complete;

        Lines(Object identity, long revision, int lineCount, int[] lines, int[] starts, int[] ends, boolean complete) {
            this.identity = new WeakReference<>(identity); this.revision = revision; this.lineCount = lineCount;
            this.lines = lines; this.starts = starts; this.ends = ends; this.complete = complete;
        }

        /** Unknown middle intervals retain ordinary traversal; known empty intervals are skipped. */
        int candidate(int from, boolean next) {
            if (!complete && from > lines[EDGE_LINES - 1] && from < lines[EDGE_LINES]) return from;
            int found = Arrays.binarySearch(lines, from);
            int at = found >= 0 ? found : next ? -found - 1 : -found - 2;
            return at < 0 || at >= lines.length ? -1 : lines[at];
        }

        boolean mayMatch(int line) {
            return !complete && line > lines[EDGE_LINES - 1] && line < lines[EDGE_LINES]
                || Arrays.binarySearch(lines, line) >= 0;
        }

        SearchMatcher.Match singleMatch(int line) {
            int at = Arrays.binarySearch(lines, line);
            return at < 0 || starts[at] < 0 ? null : new SearchMatcher.Match(starts[at], ends[at]);
        }
    }
}
