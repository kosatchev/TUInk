package dev.tuink.core;

import dev.tuink.editor.search.SearchOptions;

import java.util.Objects;

/**
 * One view's compiled query and bounded navigation state. Only the current line
 * retains a scanner, a recent result block and sparse accepted-match checkpoints.
 * Moving forward continues that scanner; moving outside the block restarts from
 * a canonical checkpoint, never from an arbitrary user offset. Backward scans
 * can repeat work after eviction; memory does not grow with the number of hits.
 */
final class SearchNavigation {
    static final int RESULT_CAPACITY = 256;
    static final int CHECKPOINT_CAPACITY = 64;
    private final TextModel model;
    private String query;
    private SearchOptions options;
    private SearchMatcher matcher;
    private long revision = Long.MIN_VALUE;
    private long epoch = Long.MIN_VALUE;
    private LineNavigation line;
    private long completedScanSteps;

    SearchNavigation(TextModel model) {
        this.model = model;
    }

    SearchMatcher configure(String query, SearchOptions options) {
        return configure(query, options, SearchWorkBudget.current());
    }

    SearchMatcher configure(String query, SearchOptions options, SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        if (safe.matchMode() == null) safe = new SearchOptions(safe.caseInsensitive(), SearchOptions.MatchMode.SUBSTRING, safe.wholeWord());
        if (matcher == null || !query.equals(this.query) || !safe.equals(this.options)) {
            SearchMatcher compiled = SearchMatcher.compile(query, safe, context);
            discardLine();
            this.query = query;
            this.options = safe;
            matcher = compiled;
        }
        return matcher;
    }

    void configureLike(SearchNavigation other) {
        if (matcher == null || !other.query.equals(query) || !other.options.equals(options)) {
            discardLine();
            query = other.query;
            options = other.options;
            matcher = other.matcher;
        }
    }

    SearchMatcher.Match firstAtOrAfter(int lineIndex, int from) {
        return firstAtOrAfter(lineIndex, from, SearchWorkBudget.current());
    }

    SearchMatcher.Match firstAtOrAfter(int lineIndex, int from, SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        try {
            return line(lineIndex).firstAtOrAfter(from, context);
        } catch (SearchLimitException refused) {
            // An interrupted Shift-And word update cannot be resumed safely.
            discardLine();
            throw refused;
        } catch (OutOfMemoryError exhausted) {
            discardLine();
            throw SearchLimitException.memory();
        }
    }

    SearchMatcher.Match lastBefore(int lineIndex, int before) {
        return lastBefore(lineIndex, before, SearchWorkBudget.current());
    }

    SearchMatcher.Match lastBefore(int lineIndex, int before, SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        try {
            return line(lineIndex).lastBefore(before, context);
        } catch (SearchLimitException refused) {
            discardLine();
            throw refused;
        } catch (OutOfMemoryError exhausted) {
            discardLine();
            throw SearchLimitException.memory();
        }
    }

    boolean matchesRange(int lineIndex, int start, int end) {
        return matchesRange(lineIndex, start, end, SearchWorkBudget.current());
    }

    boolean matchesRange(int lineIndex, int start, int end, SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (start < 0 || end < start || end > model.lineLength(lineIndex)) return false;
        SearchMatcher.Match match = firstAtOrAfter(lineIndex, start, context);
        return match != null && match.startUtf16() == start && match.endUtf16() == end;
    }

    private LineNavigation line(int lineIndex) {
        CharSequence source = model.lineText(lineIndex);
        if (revision != model.revision() || epoch != model.contentEpoch()
            || line == null || line.index != lineIndex || line.source != source) {
            discardLine();
            line = new LineNavigation(lineIndex, source);
            revision = model.revision();
            epoch = model.contentEpoch();
        }
        return line;
    }

    private void discardLine() {
        if (line != null) completedScanSteps += line.scanSteps();
        line = null;
    }

    // Deterministic work/space observations for navigation regression tests.
    long scanSteps() {
        return completedScanSteps + (line == null ? 0 : line.scanSteps());
    }

    int retainedResults() { return line == null ? 0 : line.navigation.retainedResults(); }
    int retainedCheckpoints() { return line == null ? 0 : line.navigation.retainedCheckpoints(); }

    private final class LineNavigation {
        private final int index;
        private final CharSequence source;
        private final SearchMatcher.LineNavigator navigation;

        private LineNavigation(int index, CharSequence source) {
            this.index = index;
            this.source = source;
            navigation = matcher.lineNavigator(source);
        }

        private SearchMatcher.Match firstAtOrAfter(int from, SearchOperationContext context) {
            return navigation.firstAtOrAfter(from, context);
        }

        private SearchMatcher.Match lastBefore(int before, SearchOperationContext context) {
            return navigation.lastBefore(before, context);
        }

        private long scanSteps() { return navigation.scanSteps(); }
    }

}
