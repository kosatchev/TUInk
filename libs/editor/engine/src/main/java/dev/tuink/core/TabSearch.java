package dev.tuink.core;

import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.document.DocumentView;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.ViewSnapshot;

import java.util.List;
import java.util.Objects;

/**
 * Search utilities that work across tab sessions.
 */
public final class TabSearch {
    private TabSearch() {
    }

    /** Immutable selection returned by a detached search; publication remains with the owner. */
    public record ViewMatch(int tabIndex, TextPosition cursor, TextPosition anchor) {}

    /**
     * Traverses detached worker views with the same active-tail / other-tabs / active-head
     * ordering as interactive tab navigation. No editor, selection or history is mutated.
     */
    public static ViewMatch findAcrossViews(List<? extends DocumentView> documents, int activeIndex,
        ViewSnapshot activeView, String query, SearchOptions options, boolean next, SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (documents == null || documents.isEmpty() || query == null || query.isEmpty()) return null;
        activeIndex = Math.max(0, Math.min(activeIndex, documents.size() - 1));
        SearchMatcher matcher = SearchMatcher.compile(query, options, context);
        DocumentView active = documents.get(activeIndex);
        TextPosition from = activeView.cursor();
        TextPosition anchor = activeView.selectionAnchor();
        if (anchor != null) {
            TextPosition start = compare(anchor, from) <= 0 ? anchor : from;
            TextPosition end = compare(anchor, from) <= 0 ? from : anchor;
            if (start.line() == end.line() && matcher.matchesRange(active.lineText(start.line()),
                    start.utf16Offset(), end.utf16Offset(), context)) {
                from = next ? new TextPosition(end.line(), end.utf16Offset() + (start.equals(end) ? 1 : 0)) : start;
            }
        }
        ViewMatch match = scanView(active, activeIndex, matcher, from, next, false, context);
        if (match != null) return match;
        for (int step = 1; step < documents.size(); step++) {
            int index = Math.floorMod(activeIndex + (next ? step : -step), documents.size());
            DocumentView document = documents.get(index);
            TextPosition edge = next ? new TextPosition(0, 0)
                : new TextPosition(document.lineCount() - 1, Integer.MAX_VALUE);
            match = scanView(document, index, matcher, edge, next, false, context);
            if (match != null) return match;
        }
        return scanView(active, activeIndex, matcher, from, next, true, context);
    }

    /**
     * Reusable read-only navigation for one serialized worker. Snapshot keys
     * protect its one-line cache across owner-side view/engine recreation.
     */
    public static final class Navigator {
        private String query;
        private SearchOptions options;
        private SearchMatcher matcher;
        private DocumentId lineDocument;
        private Object lineSource;
        private long lineRevision = -1;
        private int lineIndex = -1;
        private SearchMatcher.LineNavigator line;
        private long completedSteps;

        public ViewMatch findAcrossSnapshots(List<DocumentSnapshot> documents, int activeIndex,
                ViewSnapshot activeView, String query, SearchOptions options, boolean next,
                TextReadOperation read, SearchOperationContext context) {
            return findAcrossSnapshots(documents, activeIndex, activeView, query, options, next, null, read, context);
        }

        /** Reuses only completed count hints for the exact source/query/options revision. */
        public ViewMatch findAcrossSnapshots(List<DocumentSnapshot> documents, int activeIndex,
                ViewSnapshot activeView, String query, SearchOptions options, boolean next,
                SearchLineIndex counted, TextReadOperation read, SearchOperationContext context) {
            Objects.requireNonNull(read, "read");
            Objects.requireNonNull(context, "context");
            if (documents == null || documents.isEmpty() || query == null || query.isEmpty()) return null;
            context.checkpoint();
            SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
            if (safe.matchMode() == null)
                safe = new SearchOptions(safe.caseInsensitive(), SearchOptions.MatchMode.SUBSTRING, safe.wholeWord());
            if (matcher == null || !query.equals(this.query) || !safe.equals(this.options)) {
                clearLine();
                matcher = SearchMatcher.compile(query, safe, context);
                this.query = query;
                this.options = safe;
            }
            if (line != null) {
                boolean retained = false;
                for (int index = 0; index < documents.size(); index++) {
                    var document = documents.get(index);
                    if (document.documentId().equals(lineDocument) && document.revision() == lineRevision
                            && document.source().contentIdentity() == lineSource) { retained = true; break; }
                }
                if (!retained) clearLine();
            }
            activeIndex = Math.max(0, Math.min(activeIndex, documents.size() - 1));
            DocumentSnapshot active = documents.get(activeIndex);
            SearchLineIndex.Lines activeHints = counted == null ? null : counted.source(active, query, safe);
            TextPosition from = activeView.cursor(), anchor = activeView.selectionAnchor();
            if (anchor != null) {
                TextPosition start = compare(anchor, from) <= 0 ? anchor : from;
                TextPosition end = compare(anchor, from) <= 0 ? from : anchor;
                if (start.line() == end.line() && (activeHints == null || activeHints.mayMatch(start.line()))) {
                    SearchMatcher.Match single = activeHints == null ? null : activeHints.singleMatch(start.line());
                    SearchMatcher.Match selected = single != null ? single
                        : line(active, start.line(), read).firstAtOrAfter(start.utf16Offset(), context);
                    if (selected != null && selected.startUtf16() == start.utf16Offset()
                        && selected.endUtf16() == end.utf16Offset())
                        from = next ? new TextPosition(end.line(), end.utf16Offset() + (start.equals(end) ? 1 : 0)) : start;
                }
            }
            ViewMatch match = scan(active, activeIndex, from, next, false, counted, read, context);
            if (match != null) return match;
            for (int step = 1; step < documents.size(); step++) {
                int index = Math.floorMod(activeIndex + (next ? step : -step), documents.size());
                DocumentSnapshot document = documents.get(index);
                TextPosition edge = next ? new TextPosition(0, 0)
                    : new TextPosition(document.lineCount() - 1, Integer.MAX_VALUE);
                match = scan(document, index, edge, next, false, counted, read, context);
                if (match != null) return match;
            }
            return scan(active, activeIndex, from, next, true, counted, read, context);
        }

        private ViewMatch scan(DocumentSnapshot document, int index, TextPosition from, boolean next,
                               boolean wrapped, SearchLineIndex counted, TextReadOperation read, SearchOperationContext context) {
            int first = wrapped ? next ? 0 : document.lineCount() - 1 : from.line();
            int last = wrapped ? from.line() : next ? document.lineCount() - 1 : 0;
            SearchLineIndex.Lines hints = counted == null ? null : counted.source(document, query, options);
            for (int at = hints == null ? first : hints.candidate(first, next);
                    at >= 0 && (next ? at <= last : at >= last);
                    at = hints == null ? at + (next ? 1 : -1) : hints.candidate(at + (next ? 1 : -1), next)) {
                context.checkpoint();
                int offset = !wrapped && at == from.line() ? from.utf16Offset() : next ? 0 : Integer.MAX_VALUE;
                SearchMatcher.Match single = hints == null ? null : hints.singleMatch(at);
                SearchMatcher.Match match;
                if (single != null) match = next ? single.startUtf16() >= offset ? single : null
                    : single.startUtf16() < offset ? single : null;
                else {
                    SearchMatcher.LineNavigator navigation = line(document, at, read);
                    match = next ? navigation.firstAtOrAfter(offset, context) : navigation.lastBefore(offset, context);
                }
                if (match != null && (!wrapped || at != from.line()
                    || (next ? match.startUtf16() < from.utf16Offset() : match.startUtf16() >= from.utf16Offset())))
                    return new ViewMatch(index, new TextPosition(at, match.endUtf16()), new TextPosition(at, match.startUtf16()));
            }
            return null;
        }

        private SearchMatcher.LineNavigator line(DocumentSnapshot document, int index, TextReadOperation read) {
            Object identity = document.source().contentIdentity();
            if (line == null || !document.documentId().equals(lineDocument) || document.revision() != lineRevision
                || identity != lineSource || index != lineIndex) {
                clearLine();
                line = matcher.lineNavigator(document.forRead(read).lineText(index));
                lineDocument = document.documentId();
                lineRevision = document.revision();
                lineSource = identity;
                lineIndex = index;
            }
            return line;
        }

        private void clearLine() {
            if (line != null) completedSteps += line.scanSteps();
            line = null;
            lineSource = null;
            lineDocument = null;
            lineRevision = lineIndex = -1;
        }

        /** Worker-only release when the owning source or window retires. */
        public void clear() { clearLine(); matcher = null; query = null; options = null; }
        public long scanSteps() { return completedSteps + (line == null ? 0 : line.scanSteps()); }
        public int retainedResults() { return line == null ? 0 : line.retainedResults(); }
        public int retainedCheckpoints() { return line == null ? 0 : line.retainedCheckpoints(); }
    }

    private static ViewMatch scanView(DocumentView document, int index, SearchMatcher matcher,
        TextPosition from, boolean next, boolean wrapped, SearchOperationContext context) {
        int first = wrapped ? next ? 0 : document.lineCount() - 1 : from.line();
        int last = wrapped ? from.line() : next ? document.lineCount() - 1 : 0;
        for (int line = first; next ? line <= last : line >= last; line += next ? 1 : -1) {
            context.checkpoint();
            CharSequence text = document.lineText(line);
            int offset = !wrapped && line == from.line() ? from.utf16Offset() : next ? 0 : text.length() + 1;
            SearchMatcher.Match match = next ? matcher.findFirstAtOrAfter(text, offset, context)
                : matcher.findLastBefore(text, offset, context);
            if (match != null && (!wrapped || line != from.line()
                || (next ? match.startUtf16() < from.utf16Offset() : match.startUtf16() >= from.utf16Offset()))) {
                return new ViewMatch(index, new TextPosition(line, match.endUtf16()), new TextPosition(line, match.startUtf16()));
            }
        }
        return null;
    }

    private static int compare(TextPosition left, TextPosition right) {
        return left.line() == right.line() ? Integer.compare(left.utf16Offset(), right.utf16Offset())
            : Integer.compare(left.line(), right.line());
    }

    /** Publishes a resolved match through the caller's registered document/view boundary. */
    @FunctionalInterface
    public interface SelectionSink {
        void select(TabSession tab, Position cursor, Position anchor);
    }

    private static final SelectionSink CORE_SELECTION = (tab, cursor, anchor) ->
        tab.engine().restoreSelection(cursor, anchor);

    public static int countMatches(List<TabSession> tabs, String query, SearchOptions options) {
        return countMatches(tabs, query, options, SearchWorkBudget.current());
    }

    public static int countMatches(List<TabSession> tabs, String query, SearchOptions options,
                                  SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (tabs == null || query == null || query.isEmpty()) {
            return 0;
        }
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        SearchMatcher matcher = SearchMatcher.compile(query, safe, context);
        int total = 0;
        for (TabSession tab : tabs) {
            TextModel model = tab.model();
            for (int i = 0; i < model.lineCount(); i++) {
                total += matcher.countMatches(model.lineText(i), context);
            }
        }
        return total;
    }

    public static int countMatchesInModel(TextModel model, String query, SearchOptions options) {
        return countMatchesInModel(model, query, options, SearchWorkBudget.current());
    }

    public static int countMatchesInModel(TextModel model, String query, SearchOptions options,
                                          SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (model == null || query == null || query.isEmpty()) {
            return 0;
        }
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        SearchMatcher matcher = SearchMatcher.compile(query, safe, context);
        int total = 0;
        for (int i = 0; i < model.lineCount(); i++) {
            total += matcher.countMatches(model.lineText(i), context);
        }
        return total;
    }

    /** Streaming 64-bit count; result storage is independent of the number of matches. */
    public static long countMatchesLong(List<TabSession> tabs, String query, SearchOptions options) {
        return countMatchesLong(tabs, query, options, SearchWorkBudget.current());
    }

    public static long countMatchesLong(List<TabSession> tabs, String query, SearchOptions options,
                                         SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (tabs == null || query == null || query.isEmpty()) return 0;
        SearchMatcher matcher = SearchMatcher.compile(query, options, context);
        long count = 0;
        for (TabSession tab : tabs) {
            TextModel model = tab.model();
            for (int line = 0; line < model.lineCount(); line++)
                count += matcher.countMatchesLong(model.lineText(line), context);
        }
        return count;
    }

    public static long countMatchesInModelLong(TextModel model, String query, SearchOptions options) {
        return countMatchesInModelLong(model, query, options, SearchWorkBudget.current());
    }

    public static long countMatchesInModelLong(TextModel model, String query, SearchOptions options,
                                                SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (model == null || query == null || query.isEmpty()) return 0;
        SearchMatcher matcher = SearchMatcher.compile(query, options, context);
        long count = 0;
        for (int line = 0; line < model.lineCount(); line++)
            count += matcher.countMatchesLong(model.lineText(line), context);
        return count;
    }

    public static int[] findMatchTabs(List<TabSession> tabs, String query, SearchOptions options) {
        return findMatchTabs(tabs, query, options, SearchWorkBudget.current());
    }

    public static int[] findMatchTabs(List<TabSession> tabs, String query, SearchOptions options,
                                      SearchOperationContext context) {
        Objects.requireNonNull(context, "context");
        if (tabs == null) {
            return new int[0];
        }
        int[] flags = new int[tabs.size()];
        if (query == null || query.isEmpty()) {
            return flags;
        }
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        SearchMatcher matcher = SearchMatcher.compile(query, safe, context);
        for (int tabIndex = 0; tabIndex < tabs.size(); tabIndex++) {
            TextModel model = tabs.get(tabIndex).model();
            for (int line = 0; line < model.lineCount(); line++) {
                if (matcher.findFirstAtOrAfter(model.lineText(line), 0, context) != null) {
                    flags[tabIndex] = 1;
                    break;
                }
            }
        }
        return flags;
    }

    public static int findNextAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options) {
        return findNextAcrossTabs(tabs, activeTabIndex, query, options, SearchWorkBudget.current());
    }

    public static int findNextAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options,
                                         SelectionSink selection) {
        return findNextAcrossTabs(tabs, activeTabIndex, query, options, SearchWorkBudget.current(), selection);
    }

    public static int findNextAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options,
                                         SearchOperationContext context) {
        return findNextAcrossTabs(tabs, activeTabIndex, query, options, context, CORE_SELECTION);
    }

    public static int findNextAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options,
                                         SearchOperationContext context, SelectionSink selection) {
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(context, "context");
        if (tabs == null || tabs.isEmpty() || query == null || query.isEmpty()) {
            return -1;
        }
        int safeActive = Math.max(0, Math.min(activeTabIndex, tabs.size() - 1));
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        TabSession active = tabs.get(safeActive);
        SearchNavigation navigation = active.engine().searchNavigation(query, safe, context);
        Position from = forwardOrigin(active, navigation, context);
        MatchPosition activeTail = firstAtOrAfter(active, navigation, from, context);
        if (activeTail != null) {
            select(selection, active, activeTail);
            return safeActive;
        }
        for (int step = 1; step < tabs.size(); step++) {
            int idx = Math.floorMod(safeActive + step, tabs.size());
            TabSession tab = tabs.get(idx);
            MatchPosition match = firstMatch(tab, navigation, context);
            if (match != null) {
                select(selection, tab, match);
                return idx;
            }
        }
        MatchPosition wrapped = firstBefore(active, navigation, from, context);
        if (wrapped != null) {
            select(selection, active, wrapped);
            return safeActive;
        }
        return -1;
    }

    public static int findPreviousAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options) {
        return findPreviousAcrossTabs(tabs, activeTabIndex, query, options, SearchWorkBudget.current());
    }

    public static int findPreviousAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options,
                                             SelectionSink selection) {
        return findPreviousAcrossTabs(tabs, activeTabIndex, query, options, SearchWorkBudget.current(), selection);
    }

    public static int findPreviousAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options,
                                             SearchOperationContext context) {
        return findPreviousAcrossTabs(tabs, activeTabIndex, query, options, context, CORE_SELECTION);
    }

    public static int findPreviousAcrossTabs(List<TabSession> tabs, int activeTabIndex, String query, SearchOptions options,
                                         SearchOperationContext context, SelectionSink selection) {
        Objects.requireNonNull(selection, "selection");
        Objects.requireNonNull(context, "context");
        if (tabs == null || tabs.isEmpty() || query == null || query.isEmpty()) {
            return -1;
        }
        int safeActive = Math.max(0, Math.min(activeTabIndex, tabs.size() - 1));
        SearchOptions safe = options == null ? SearchOptions.DEFAULT : options;
        TabSession active = tabs.get(safeActive);
        SearchNavigation navigation = active.engine().searchNavigation(query, safe, context);
        Position from = backwardOrigin(active, navigation, context);
        MatchPosition activeHead = lastBefore(active, navigation, from, context);
        if (activeHead != null) {
            select(selection, active, activeHead);
            return safeActive;
        }
        for (int step = 1; step < tabs.size(); step++) {
            int idx = Math.floorMod(safeActive - step, tabs.size());
            TabSession tab = tabs.get(idx);
            MatchPosition match = lastMatch(tab, navigation, context);
            if (match != null) {
                select(selection, tab, match);
                return idx;
            }
        }
        MatchPosition wrapped = lastAtOrAfter(active, navigation, from, context);
        if (wrapped != null) {
            select(selection, active, wrapped);
            return safeActive;
        }
        return -1;
    }

    private static Position forwardOrigin(TabSession tab, SearchNavigation navigation, SearchOperationContext context) {
        Selection selection = selection(tab.state());
        if (selection != null && matches(navigation, selection, context)) {
            return selection.start().equals(selection.end())
                ? new Position(selection.end().line(), selection.end().col() + 1) : selection.end();
        }
        return tab.model().clamp(tab.state().getCursor());
    }

    private static Position backwardOrigin(TabSession tab, SearchNavigation navigation, SearchOperationContext context) {
        Selection selection = selection(tab.state());
        if (selection != null && matches(navigation, selection, context)) {
            return selection.start();
        }
        return tab.model().clamp(tab.state().getCursor());
    }

    private static Selection selection(EditorState state) {
        Position anchor = state.getSelectionAnchor();
        if (anchor == null) {
            return null;
        }
        Position cursor = state.getCursor();
        return compare(anchor, cursor) <= 0
            ? new Selection(anchor, cursor)
            : new Selection(cursor, anchor);
    }

    private static boolean matches(
        SearchNavigation navigation,
        Selection selection,
        SearchOperationContext context
    ) {
        return selection.start().line() == selection.end().line()
            && navigation.matchesRange(
                selection.start().line(),
                selection.start().col(),
                selection.end().col(), context
            );
    }

    private static MatchPosition firstMatch(TabSession tab, SearchNavigation query, SearchOperationContext context) {
        TextModel model = tab.model();
        SearchNavigation navigation = tab.engine().searchNavigation(query);
        for (int line = 0; line < model.lineCount(); line++) {
            SearchMatcher.Match match = navigation.firstAtOrAfter(line, 0, context);
            if (match != null) {
                return new MatchPosition(line, match.startUtf16(), match.endUtf16());
            }
        }
        return null;
    }

    private static MatchPosition lastMatch(TabSession tab, SearchNavigation query, SearchOperationContext context) {
        TextModel model = tab.model();
        SearchNavigation navigation = tab.engine().searchNavigation(query);
        for (int line = model.lineCount() - 1; line >= 0; line--) {
            LineText text = model.lineText(line);
            SearchMatcher.Match match = navigation.lastBefore(line, text.length() + 1, context);
            if (match != null) {
                return new MatchPosition(line, match.startUtf16(), match.endUtf16());
            }
        }
        return null;
    }

    private static MatchPosition firstAtOrAfter(
        TabSession tab,
        SearchNavigation query,
        Position from,
        SearchOperationContext context
    ) {
        TextModel model = tab.model();
        SearchNavigation navigation = tab.engine().searchNavigation(query);
        for (int line = from.line(); line < model.lineCount(); line++) {
            SearchMatcher.Match match = navigation.firstAtOrAfter(
                line, line == from.line() ? from.col() : 0, context
            );
            if (match != null) {
                return new MatchPosition(line, match.startUtf16(), match.endUtf16());
            }
        }
        return null;
    }

    private static MatchPosition firstBefore(
        TabSession tab,
        SearchNavigation query,
        Position limit,
        SearchOperationContext context
    ) {
        SearchNavigation navigation = tab.engine().searchNavigation(query);
        for (int line = 0; line <= limit.line(); line++) {
            SearchMatcher.Match match = navigation.firstAtOrAfter(line, 0, context);
            if (match != null && (line < limit.line() || match.startUtf16() < limit.col())) {
                return new MatchPosition(line, match.startUtf16(), match.endUtf16());
            }
        }
        return null;
    }

    private static MatchPosition lastBefore(
        TabSession tab,
        SearchNavigation query,
        Position limit,
        SearchOperationContext context
    ) {
        TextModel model = tab.model();
        SearchNavigation navigation = tab.engine().searchNavigation(query);
        for (int line = limit.line(); line >= 0; line--) {
            LineText text = model.lineText(line);
            SearchMatcher.Match match = navigation.lastBefore(
                line, line == limit.line() ? limit.col() : text.length() + 1, context
            );
            if (match != null) {
                return new MatchPosition(line, match.startUtf16(), match.endUtf16());
            }
        }
        return null;
    }

    private static MatchPosition lastAtOrAfter(
        TabSession tab,
        SearchNavigation query,
        Position limit,
        SearchOperationContext context
    ) {
        TextModel model = tab.model();
        SearchNavigation navigation = tab.engine().searchNavigation(query);
        for (int line = model.lineCount() - 1; line >= limit.line(); line--) {
            LineText text = model.lineText(line);
            SearchMatcher.Match match = navigation.lastBefore(line, text.length() + 1, context);
            if (match != null && (line > limit.line() || match.startUtf16() >= limit.col())) {
                return new MatchPosition(line, match.startUtf16(), match.endUtf16());
            }
        }
        return null;
    }

    private static int compare(Position left, Position right) {
        return left.line() == right.line()
            ? Integer.compare(left.col(), right.col())
            : Integer.compare(left.line(), right.line());
    }

    private static void select(SelectionSink selection, TabSession tab, MatchPosition match) {
        selection.select(tab,
            new Position(match.line(), match.endUtf16()),
            new Position(match.line(), match.startUtf16())
        );
    }

    private record MatchPosition(int line, int startUtf16, int endUtf16) {
    }

    private record Selection(Position start, Position end) {
    }
}
