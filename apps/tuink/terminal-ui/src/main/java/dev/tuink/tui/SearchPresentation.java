package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.core.SearchException;
import dev.tuink.core.SearchWorkBudget;
import dev.tuink.core.TabSearch;
import dev.tuink.core.TabSession;
import dev.tuink.core.TextModel;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.core.SearchLineIndex;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.StorageOperation;
import java.util.BitSet;
import java.util.List;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import java.util.function.LongSupplier;
import java.util.concurrent.CancellationException;

/** Derived search count and tab markers; the controls remain the owners of query values. */
final class SearchPresentation implements AutoCloseable {
    static final long INTERACTIVE_SEARCH_WORK_LIMIT = 8_000_000L;
    static final long IMMEDIATE_COUNT_MAX_UTF16 = 2L * 1024 * 1024;
    private static final int INTERACTIVE_LINES = 10_000;
    private static final long INTERACTIVE_UTF16 = 1_000_000L;
    private final SearchMatchCountCache matchCountCache = new SearchMatchCountCache();
    private final TabMatchCache tabMatchCache = new TabMatchCache();
    private final long maximumWork;
    private final LongSupplier clock;
    private final long debounceNanos;
    private long startAtNanos;
    private boolean submitted;
    private long sizeIdentity = Long.MIN_VALUE, sizeRevision = Long.MIN_VALUE;
    private boolean largeScope;
    private FailureKey failedKey;
    private Snapshot failedSnapshot;
    private final Supplier<DocumentIoController> workerFactory;
    private DocumentIoController worker;
    private DetachedScan pending;
    private TabSearchScope mixedScope;
    private FailureKey detachedKey;
    private long detachedTabsRevision;
    private Snapshot detachedSnapshot;
    private SearchLineIndex detachedLines;
    private long publishedLines;
    private Runnable wakeup = () -> {};

    SearchPresentation() {
        this(INTERACTIVE_SEARCH_WORK_LIMIT, DocumentIoController::new, System::nanoTime, 150_000_000L);
    }

    SearchPresentation(long maximumWork) {
        this(maximumWork, DocumentIoController::new, System::nanoTime, 150_000_000L);
    }

    /** Deterministic injected workers run without a wall-clock debounce. */
    SearchPresentation(long maximumWork, Supplier<DocumentIoController> workerFactory) {
        this(maximumWork, workerFactory, System::nanoTime, 0);
    }

    SearchPresentation(long maximumWork, Supplier<DocumentIoController> workerFactory,
                       LongSupplier clock, long debounceNanos) {
        if (debounceNanos < 0) throw new IllegalArgumentException("Negative search debounce");
        this.maximumWork = maximumWork;
        this.workerFactory = workerFactory;
        this.clock = clock;
        this.debounceNanos = debounceNanos;
    }

    long nanosUntilWakeup(long now) {
        if (pending == null) return -1;
        return submitted ? 100_000_000L : Math.max(0, startAtNanos - now);
    }

    void wakeup(Runnable wakeup) { this.wakeup = wakeup; }
    boolean busy() { return pending != null; }
    void cancel() { cancelDetached(); }
    void leaveTab() {
        // A fixed query must not pin old log generations in background tabs.
        if (mixedScope != null) cancelDetached();
    }

    TabSearchScope capturedScope() { return mixedScope; }

    /** Collect even while this tab is inactive, so completed scans release their captured roots. */
    boolean collect() {
        if (pending != null && !submitted && clock.getAsLong() - startAtNanos >= 0) submitPending();
        boolean changed = worker != null && worker.collect();
        if (pending != null && publishedLines != pending.linesDone) {
            publishedLines = pending.linesDone;
            changed = true;
        }
        return changed;
    }

    record Snapshot(String query, SearchOptions options, long matchCount, String summary, boolean[] tabMatchFlags,
        String error) {}

    /** Owner-side lookup; navigation receives only immutable metadata from a successful complete count. */
    SearchLineIndex navigationIndex(String query, SearchOptions options, boolean allTabs,
                                    List<TabSession> tabs, int activeIndex) {
        if (pending != null || detachedLines == null || detachedKey == null) return null;
        TextModel model = tabs.get(activeIndex).model();
        FailureKey current = new FailureKey(query, options, allTabs,
            allTabs ? tabsIdentity(tabs) : model.cacheIdentity(),
            allTabs ? tabsRevision(tabs) : model.revision(), allTabs ? -1 : activeIndex);
        return current.equals(detachedKey) ? detachedLines : null;
    }

    private record FailureKey(String query, SearchOptions options, boolean allTabs, long sourceIdentity,
        long sourceRevision, int activeIndex) {}

    Snapshot resolve(boolean active, String query, SearchController.SearchUiOptions ui,
        List<TabSession> tabs, int activeIndex) {
        return resolve(active, query, ui, tabs, activeIndex, null, index -> null);
    }

    Snapshot resolve(boolean active, String query, SearchController.SearchUiOptions ui,
        List<TabSession> tabs, int activeIndex, TabSearchScope scope, IntFunction<TabContent> logAt) {
        if (!active) {
            cancelDetached();
            failedKey = null;
            return new Snapshot("", SearchOptions.DEFAULT, 0, "", new boolean[tabs.size()], "");
        }
        SearchOptions options = SearchController.toSearchOptions(ui);
        if (query == null || query.isEmpty()) {
            cancelDetached();
            failedKey = null;
            return new Snapshot(query == null ? "" : query, options, 0, "", new boolean[tabs.size()], "");
        }
        boolean allTabs = ui.allTabs();
        TextModel model = tabs.get(activeIndex).model();
        long identity = allTabs ? tabsIdentity(tabs) : model.cacheIdentity();
        long revision = allTabs ? tabsRevision(tabs) : model.revision();
        FailureKey key = new FailureKey(query, options, allTabs, identity, revision, allTabs ? -1 : activeIndex);
        long tabsRevision = tabsRevision(tabs);
        if (key.equals(detachedKey) && (!allTabs || detachedTabsRevision == tabsRevision)
                && mixedScope == scope) {
            collect();
            if (pending != null) return pending.snapshot();
            boolean[] flags = detachedSnapshot.tabMatchFlags();
            if (!allTabs && detachedSnapshot.matchCount() >= 0) {
                // A log may change while this local count and its navigation index stay valid.
                flags = tabMatchCache.resolve(tabs, query, options, tabsRevision, maximumWork,
                    activeIndex, detachedSnapshot.matchCount() > 0, logAt);
            } else if (flags.length != tabs.size()) flags = new boolean[tabs.size()];
            if (flags != detachedSnapshot.tabMatchFlags())
                detachedSnapshot = new Snapshot(detachedSnapshot.query(), options, detachedSnapshot.matchCount(),
                    detachedSnapshot.summary(), flags, detachedSnapshot.error());
            return detachedSnapshot;
        }
        cancelDetached();
        if (scope != null) {
            mixedScope = scope;
            return startDetached(key, tabsRevision, mixedScope.snapshots(), activeIndex, mixedScope.label());
        }
        if (sizeIdentity != identity || sizeRevision != revision) {
            sizeIdentity = identity;
            sizeRevision = revision;
            largeScope = false;
            for (int index = 0; index < tabs.size(); index++) {
                if (!allTabs && index != activeIndex) continue;
                if (requiresDetachedModel(tabs.get(index).model())) { largeScope = true; break; }
            }
        }
        if (largeScope) return startDetached(key, tabsRevision, tabs, activeIndex);
        if (key.equals(failedKey)) {
            if (failedSnapshot.tabMatchFlags().length != tabs.size()) {
                failedSnapshot = new Snapshot("", options, -1, failedSnapshot.summary(), new boolean[tabs.size()],
                    failedSnapshot.error());
            }
            return failedSnapshot;
        }
        long count;
        boolean[] flags;
        try {
            count = SearchWorkBudget.run(maximumWork,
                () -> resolveCount(query, options, tabs, model, allTabs, identity, revision));
            failedKey = null;
            // Markers share the same detached fallback: a cache miss in an inactive
            // tab must never force the rendering owner to read its backing file.
            flags = tabMatchCache.resolve(tabs, query, options, tabsRevision, maximumWork,
                allTabs ? -1 : activeIndex, count > 0, logAt);
        } catch (TextReadPendingException missing) {
            return startDetached(key, tabsRevision, tabs, activeIndex);
        } catch (SearchException limit) {
            failedKey = key;
            // The input owns the original query. An empty render query prevents
            // another expensive scan and -1 never masquerades as zero matches.
            failedSnapshot = new Snapshot("", options, -1, limit.summary(), new boolean[tabs.size()],
                limit.getMessage());
            return failedSnapshot;
        }
        // Optional markers must not invalidate a completed search in its chosen
        // scope. They receive a separate budget, including for inactive tabs.
        String summary = "Find " + count + (allTabs && tabs.size() > 1 ? " in " + tabs.size() + " tabs" : "");
        return new Snapshot(query, options, count, summary, flags, "");
    }

    /** Metadata for provider-backed sources, bounded length inspection for resident buffers. */
    static boolean requiresDetachedModel(TextModel model) {
        if (model.lineCount() > INTERACTIVE_LINES) return true;
        if (model.hasPersistentStorage()) {
            long units = model.captureLineSource().utf16Length();
            return units < 0 || units > INTERACTIVE_UTF16;
        }
        long units = 0;
        for (int line = 0; line < model.lineCount(); line++) {
            units += model.lineLength(line);
            if (units > INTERACTIVE_UTF16) return true;
        }
        return false;
    }

    private Snapshot startDetached(FailureKey key, long tabsRevision, List<TabSession> tabs, int activeIndex) {
        var snapshots = new java.util.ArrayList<DocumentSnapshot>(tabs.size());
        for (int index = 0; index < tabs.size(); index++) {
            if (!key.allTabs && index != activeIndex) { snapshots.add(null); continue; }
            TextModel model = tabs.get(index).model();
            snapshots.add(DocumentSnapshot.fromSource(new DocumentId("search-" + model.cacheIdentity()),
                model.revision(), model.captureLineSource()));
        }
        return startDetached(key, tabsRevision, java.util.Collections.unmodifiableList(snapshots), activeIndex, "");
    }

    private Snapshot startDetached(FailureKey key, long tabsRevision, List<DocumentSnapshot> snapshots,
                                   int activeIndex, String scopeLabel) {
        DetachedScan scan = new DetachedScan(key, snapshots, activeIndex, maximumWork, scopeLabel);
        detachedKey = key;
        detachedTabsRevision = tabsRevision;
        pending = scan;
        publishedLines = 0;
        submitted = false;
        // Keep cheap, known scopes responsive while coalescing large or unknown
        // scans. The captured aggregate already has metadata for the chosen tabs;
        // choosing a delay must never read another document's text.
        long delay = scan.totalUnits >= 0 && scan.totalUnits <= IMMEDIATE_COUNT_MAX_UTF16 ? 0 : debounceNanos;
        startAtNanos = clock.getAsLong() + delay;
        if (delay == 0) submitPending();
        return pending == null ? detachedSnapshot : scan.snapshot();
    }

    private void submitPending() {
        DetachedScan scan = pending;
        if (scan == null || submitted) return;
        submitted = true;
        Runnable signal = wakeup;
        try {
            if (worker == null) worker = workerFactory.get();
            worker.submit(() -> {
                try { return scan.perform(); }
                finally { signal.run(); }
            }, completion -> {
                if (pending != scan) return;
                pending = null;
                detachedLines = completion.succeeded() ? completion.value().lines() : null;
                detachedSnapshot = completion.succeeded() ? completion.value().snapshot()
                    : new Snapshot("", scan.key.options, -1, "Search failed", new boolean[scan.documents.size()],
                        completion.failure().getMessage());
                wakeup.run();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            pending = null;
            detachedLines = null;
            detachedSnapshot = new Snapshot("", scan.key.options, -1, "Search failed", new boolean[scan.documents.size()],
                "Cannot start detached search preparation");
        }
    }

    private void cancelDetached() {
        if (pending != null) {
            pending.operation.requestCancellation();
            if (worker != null) worker.cancelRead();
            pending = null;
        }
        detachedKey = null;
        mixedScope = null;
        detachedSnapshot = null;
        detachedLines = null;
    }

    @Override public void close() {
        cancelDetached();
        if (worker != null) worker.close(0);
    }

    /** Worker-only traversal keeps no line or per-match collection beyond the current line. */
    private static final class DetachedScan {
        private final FailureKey key;
        private final List<DocumentSnapshot> documents;
        private final int activeIndex;
        private final StorageOperation operation = new StorageOperation(StorageOperation.Phase.STAGING);
        private volatile long linesDone;
        private final long totalLines;
        private final long totalUnits;
        private final String scopeLabel;
        private final long maximumWork;
        private final long requestId = SearchMetrics.nextRequestId();

        private DetachedScan(FailureKey key, List<DocumentSnapshot> documents, int activeIndex, long maximumWork,
                             String scopeLabel) {
            this.key = key; this.documents = documents; this.activeIndex = activeIndex;
            this.scopeLabel = scopeLabel;
            this.maximumWork = maximumWork;
            long total = 0, units = 0;
            for (int index = 0; index < documents.size(); index++) {
                if (!key.allTabs && index != activeIndex) continue;
                var document = documents.get(index);
                if (document == null) continue;
                total += document.lineCount();
                long length = document.source().utf16Length();
                if (length < 0 || units < 0) units = -1;
                else units += length;
            }
            totalLines = total;
            totalUnits = units;
        }

        private Snapshot snapshot() {
            return new Snapshot(key.query, key.options, -1,
                "Searching " + linesDone + "/" + totalLines + " lines" + scopeLabel, new boolean[documents.size()], "");
        }

        private ScanResult perform() throws java.io.IOException {
            SearchOperationContext context = SearchOperationContext.cancellable(maximumWork, operation::cancelled);
            long count = 0, units = 0;
            try {
                SearchMatcher matcher = SearchMatcher.compile(key.query, key.options, context);
                SearchMatcher.LineCounter counter = matcher.lineCounter();
                SearchLineIndex.Builder indexed = new SearchLineIndex.Builder(documents, key.query, key.options);
                boolean[] flags = new boolean[documents.size()];
                SearchMetrics.publish(requestId, key.query, "fixed", key.sourceRevision, "utf16",
                    totalUnits, totalUnits, 0, 0, false, false);
                for (int tab = 0; tab < documents.size(); tab++) {
                    if (!key.allTabs && tab != activeIndex) continue;
                    var document = documents.get(tab);
                    if (document == null) continue;
                    try (var lines = document.source().openLineCursor(0, document.lineCount(), operation)) {
                        while (lines.next()) {
                            operation.checkCancelled();
                            CharSequence text = lines.line();
                            long matches = counter.count(text, context);
                            indexed.recordLine(tab, lines.lineNumber(), matches,
                                counter.firstStartUtf16(), counter.firstEndUtf16());
                            flags[tab] |= matches > 0;
                            count += matches;
                            linesDone++;
                            units += text.length();
                            operation.progress(StorageOperation.Phase.STAGING, 2L * units, -1);
                            if ((linesDone & 255L) == 0)
                                SearchMetrics.publish(requestId, key.query, "fixed", key.sourceRevision, "utf16",
                                    totalUnits, totalUnits, units, count, false, false);
                        }
                    }
                }
                SearchLineIndex completedLines = indexed.build();
                SearchMetrics.publish(requestId, key.query, "fixed", key.sourceRevision, "utf16",
                    totalUnits, totalUnits, units, count, true, false);
                String summary = "Find " + count + (key.allTabs && documents.size() > 1
                    ? " in " + documents.size() + " tabs" : "") + scopeLabel;
                return new ScanResult(new Snapshot(key.query, key.options, count, summary, flags, ""), completedLines);
            } catch (CancellationException cancelled) {
                SearchMetrics.publish(requestId, key.query, "fixed", key.sourceRevision, "utf16",
                    totalUnits, totalUnits, units, count, false, true);
                throw cancelled;
            } catch (SearchException limit) {
                return new ScanResult(new Snapshot("", key.options, -1, limit.summary(),
                    new boolean[documents.size()], limit.getMessage()), null);
            } catch (java.io.UncheckedIOException failure) {
                throw failure.getCause();
            }
        }
    }

    private record ScanResult(Snapshot snapshot, SearchLineIndex lines) {}

    private long resolveCount(String query, SearchOptions options, List<TabSession> tabs, TextModel model,
        boolean allTabs, long identity, long revision) {
        long count = matchCountCache.lookup(true, query, options, allTabs, identity, revision);
        if (count < 0) {
            count = allTabs ? TabSearch.countMatchesLong(tabs, query, options)
                : TabSearch.countMatchesInModelLong(model, query, options);
            matchCountCache.store(query, options, allTabs, identity, revision, count);
        }
        return count;
    }

    private static long tabsIdentity(List<TabSession> tabs) {
        long hash = 1469598103934665603L;
        for (TabSession tab : tabs) {
            hash ^= tab.model().cacheIdentity();
            hash *= 1099511628211L;
        }
        return hash ^ tabs.size();
    }

    private static long tabsRevision(List<TabSession> tabs) {
        long hash = 1469598103934665603L;
        for (TabSession tab : tabs) {
            hash ^= tab.model().cacheIdentity();
            hash *= 1099511628211L;
            hash ^= tab.model().revision();
            hash *= 1099511628211L;
        }
        return hash ^ tabs.size();
    }

    private static ImmutableLineSource markerText(TabContent log) {
        var source = log.residentLogText();
        if (source == null || source.lineCount() > INTERACTIVE_LINES) return null;
        long length = source.utf16Length();
        return length >= 0 && length <= INTERACTIVE_UTF16 ? source : null;
    }

    private static boolean containsMatch(SearchMatcher matcher, int count, IntFunction<? extends CharSequence> lines) {
        for (int line = 0; line < count; line++)
            if (matcher.findFirstAtOrAfter(lines.apply(line), 0) != null) return true;
        return false;
    }

    private static boolean[] findTabsWithMatches(List<TabSession> tabs, String query, SearchOptions options,
        int activeIndex, IntFunction<TabContent> logAt, boolean[] previous, BitSet changed) {
        boolean[] flags = previous == null ? new boolean[tabs.size()] : previous.clone();
        SearchMatcher matcher = SearchMatcher.compile(query, options);
        for (int index = 0; index < tabs.size(); index++) {
            if (index == activeIndex || previous != null && !changed.get(index)) continue;
            var log = logAt.apply(index);
            if (log != null) {
                var text = markerText(log);
                flags[index] = text != null && containsMatch(matcher, text.lineCount(), text::lineText);
                continue;
            }
            TextModel candidate = tabs.get(index).model();
            // Inactive disk-backed documents are optional decoration. Reading
            // them would turn one local query into unrelated file-wide I/O.
            boolean eligible = activeIndex < 0
                || !candidate.hasPersistentStorage() && !requiresDetachedModel(candidate);
            flags[index] = eligible && containsMatch(matcher, candidate.lineCount(), candidate::lineText);
        }
        return flags;
    }

    /** Reuses markers across cursor-only frames and unchanged search options. */
    private static final class TabMatchCache {
        private String query;
        private SearchOptions options;
        private long tabsFingerprint = Long.MIN_VALUE;
        private LogRevision[] logs = new LogRevision[0];
        private boolean[] flags = new boolean[0];
        private boolean failed;
        private int countedTab = -1;

        /** Keep only identity and revision. Background searches must not pin old log text. */
        private record LogRevision(DocumentId id, long revision) {
            static final LogRevision UNAVAILABLE = new LogRevision(null, 0);

            static LogRevision current(TabContent log, LogRevision previous) {
                if (log == null) return null;
                if (markerText(log) == null) return UNAVAILABLE;
                var text = log.snapshot();
                if (previous != null && text.documentId().equals(previous.id) && text.revision() == previous.revision)
                    return previous;
                return new LogRevision(text.documentId(), text.revision());
            }
        }

        private BitSet changedLogs(int tabCount, IntFunction<TabContent> logAt) {
            if (logs.length != tabCount) logs = new LogRevision[tabCount];
            BitSet changed = null;
            for (int i = 0; i < tabCount; i++) {
                var revision = LogRevision.current(logAt.apply(i), logs[i]);
                if (logs[i] == revision) continue;
                logs[i] = revision;
                if (changed == null) changed = new BitSet(tabCount);
                changed.set(i);
            }
            return changed;
        }

        private boolean[] resolve(List<TabSession> tabs, String query, SearchOptions options,
            long tabsFingerprint, long maximumWork, int activeIndex, boolean activeMatches, IntFunction<TabContent> logAt) {
            int tabCount = tabs.size();
            var changed = changedLogs(tabCount, logAt);
            boolean cached = this.query != null && this.query.equals(query)
                && this.options != null && this.options.equals(options)
                && this.tabsFingerprint == tabsFingerprint && this.flags.length == tabCount && countedTab == activeIndex;
            if (!cached || changed != null) {
                boolean[] previous = cached && !failed ? flags : null;
                try {
                    flags = SearchWorkBudget.run(maximumWork,
                        () -> findTabsWithMatches(tabs, query, options, activeIndex, logAt, previous, changed));
                    failed = false;
                } catch (SearchException limit) {
                    // Cache the failed scan as well: cursor-only frames must not
                    // repeatedly traverse a costly inactive document.
                    flags = new boolean[tabCount];
                    failed = true;
                }
                // The exact count already answers this question, even for worker-only text.
                if (activeIndex >= 0) flags[activeIndex] = activeMatches;
                countedTab = activeIndex;
                this.query = query;
                this.options = options;
                this.tabsFingerprint = tabsFingerprint;
            }
            return flags;
        }
    }
}
