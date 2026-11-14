package dev.tuink.tui;

import dev.tuink.editor.search.SearchOptions;
import dev.tuink.core.SearchException;
import dev.tuink.core.SearchWorkBudget;
import dev.tuink.core.TabSearch;
import dev.tuink.core.TabSession;
import dev.tuink.core.TextModel;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import java.util.function.Supplier;

/** Derived search count and tab markers; the controls remain the owners of query values. */
final class SearchPresentation implements AutoCloseable {
    static final long INTERACTIVE_SEARCH_WORK_LIMIT = 8_000_000L;
    private final SearchMatchCountCache matchCountCache = new SearchMatchCountCache();
    private final TabMatchCache tabMatchCache = new TabMatchCache();
    private final long maximumWork;
    private FailureKey failedKey;
    private Snapshot failedSnapshot;
    private final Supplier<DocumentIoController> workerFactory;
    private DocumentIoController worker;
    private DetachedScan pending;
    private FailureKey detachedKey;
    private long detachedTabsRevision;
    private Snapshot detachedSnapshot;
    private long publishedLines;
    private Runnable wakeup = () -> {};

    SearchPresentation() {
        this(INTERACTIVE_SEARCH_WORK_LIMIT);
    }

    SearchPresentation(long maximumWork) {
        this(maximumWork, DocumentIoController::new);
    }

    SearchPresentation(long maximumWork, Supplier<DocumentIoController> workerFactory) {
        this.maximumWork = maximumWork;
        this.workerFactory = workerFactory;
    }

    void wakeup(Runnable wakeup) { this.wakeup = wakeup; }
    boolean busy() { return pending != null; }
    void cancel() { cancelDetached(); }

    /** Collect even while this tab is inactive, so completed scans release their captured roots. */
    boolean collect() {
        boolean changed = worker != null && worker.collect();
        if (pending != null && publishedLines != pending.linesDone) {
            publishedLines = pending.linesDone;
            changed = true;
        }
        return changed;
    }

    record Snapshot(String query, SearchOptions options, int matchCount, String summary, boolean[] tabMatchFlags,
        String error) {}

    private record FailureKey(String query, SearchOptions options, boolean allTabs, long sourceIdentity,
        long sourceRevision) {}

    Snapshot resolve(boolean active, String query, SearchController.SearchUiOptions ui,
        List<TabSession> tabs, int activeIndex) {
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
        FailureKey key = new FailureKey(query, options, allTabs, identity, revision);
        long tabsRevision = tabsRevision(tabs);
        if (key.equals(detachedKey) && detachedTabsRevision == tabsRevision) {
            collect();
            return pending == null ? detachedSnapshot : pending.snapshot();
        }
        cancelDetached();
        for (TabSession tab : tabs) {
            TextModel candidate = tab.model();
            if (!candidate.hasPersistentStorage()) continue;
            long units = candidate.captureLineSource().utf16Length();
            if (candidate.lineCount() > 10_000 || units < 0 || units > 1_000_000L) {
                return startDetached(key, tabsRevision, tabs, activeIndex);
            }
        }
        if (key.equals(failedKey)) {
            if (failedSnapshot.tabMatchFlags().length != tabs.size()) {
                failedSnapshot = new Snapshot("", options, -1, failedSnapshot.summary(), new boolean[tabs.size()],
                    failedSnapshot.error());
            }
            return failedSnapshot;
        }
        int count;
        boolean[] flags;
        try {
            count = SearchWorkBudget.run(maximumWork,
                () -> resolveCount(query, options, tabs, model, allTabs, identity, revision));
            failedKey = null;
            // Markers share the same detached fallback: a cache miss in an inactive
            // tab must never force the rendering owner to read its backing file.
            flags = tabMatchCache.resolve(tabs.size(), query, options, tabsRevision, maximumWork,
                allTabs ? -1 : activeIndex, count > 0, () -> findTabsWithMatches(tabs, query, options));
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

    private Snapshot startDetached(FailureKey key, long tabsRevision, List<TabSession> tabs, int activeIndex) {
        var snapshots = new java.util.ArrayList<DocumentSnapshot>(tabs.size());
        for (TabSession tab : tabs) {
            TextModel model = tab.model();
            snapshots.add(DocumentSnapshot.fromSource(new DocumentId("search-" + model.cacheIdentity()),
                model.revision(), model.captureLineSource()));
        }
        DetachedScan scan = new DetachedScan(key, List.copyOf(snapshots), activeIndex);
        detachedKey = key;
        detachedTabsRevision = tabsRevision;
        pending = scan;
        publishedLines = 0;
        Runnable signal = wakeup;
        try {
            if (worker == null) worker = workerFactory.get();
            worker.submit(() -> {
                try { return scan.perform(); }
                finally { signal.run(); }
            }, completion -> {
                if (pending != scan) return;
                pending = null;
                detachedSnapshot = completion.succeeded() ? completion.value()
                    : new Snapshot("", key.options, -1, "Search failed", new boolean[tabs.size()],
                        completion.failure().getMessage());
                wakeup.run();
            });
        } catch (RuntimeException | OutOfMemoryError unavailable) {
            pending = null;
            detachedSnapshot = new Snapshot("", key.options, -1, "Search failed", new boolean[tabs.size()],
                "Cannot start detached search preparation");
        }
        return pending == null ? detachedSnapshot : scan.snapshot();
    }

    private void cancelDetached() {
        if (pending != null) {
            pending.operation.requestCancellation();
            if (worker != null) worker.cancelRead();
            pending = null;
        }
        detachedKey = null;
        detachedSnapshot = null;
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

        private DetachedScan(FailureKey key, List<DocumentSnapshot> documents, int activeIndex) {
            this.key = key; this.documents = documents; this.activeIndex = activeIndex;
            long total = 0;
            for (var document : documents) total += document.lineCount();
            totalLines = total;
        }

        private Snapshot snapshot() {
            return new Snapshot(key.query, key.options, -1,
                "Searching… " + linesDone + "/" + totalLines + " lines", new boolean[documents.size()], "");
        }

        private Snapshot perform() throws java.io.IOException {
            SearchOperationContext context = SearchOperationContext.cancellable(Long.MAX_VALUE, operation::cancelled);
            try {
                SearchMatcher matcher = SearchMatcher.compile(key.query, key.options, context);
                boolean[] flags = new boolean[documents.size()];
                long count = 0;
                long bytes = 0;
                for (int tab = 0; tab < documents.size(); tab++) {
                    var document = documents.get(tab).forRead(operation);
                    boolean countTab = key.allTabs || tab == activeIndex;
                    for (int line = 0; line < document.lineCount(); line++) {
                        operation.checkCancelled();
                        CharSequence text = document.lineText(line);
                        int matches = countTab ? matcher.countMatches(text, context)
                            : matcher.findFirstAtOrAfter(text, 0, context) == null ? 0 : 1;
                        flags[tab] |= matches > 0;
                        if (countTab) count += matches;
                        linesDone++;
                        bytes += 2L * text.length();
                        operation.progress(StorageOperation.Phase.STAGING, bytes, -1);
                        if (!countTab && matches > 0) break;
                    }
                }
                String summary = "Find " + count + (key.allTabs && documents.size() > 1
                    ? " in " + documents.size() + " tabs" : "");
                return new Snapshot(key.query, key.options, count <= Integer.MAX_VALUE ? (int) count : -1,
                    summary, flags, "");
            } catch (SearchException limit) {
                return new Snapshot("", key.options, -1, limit.summary(), new boolean[documents.size()], limit.getMessage());
            } catch (java.io.UncheckedIOException failure) {
                throw failure.getCause();
            }
        }
    }

    private int resolveCount(String query, SearchOptions options, List<TabSession> tabs, TextModel model,
        boolean allTabs, long identity, long revision) {
        int count = matchCountCache.lookup(true, query, options, allTabs, identity, revision);
        if (count < 0) {
            count = allTabs ? TabSearch.countMatches(tabs, query, options)
                : TabSearch.countMatchesInModel(model, query, options);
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

    private static boolean[] findTabsWithMatches(List<TabSession> tabs, String query, SearchOptions options) {
        int[] matches = TabSearch.findMatchTabs(tabs, query, options);
        boolean[] flags = new boolean[tabs.size()];
        for (int index = 0; index < flags.length && index < matches.length; index++) {
            flags[index] = matches[index] != 0;
        }
        return flags;
    }

    /** Reuses markers across cursor-only frames and unchanged search options. */
    private static final class TabMatchCache {
        private String query;
        private SearchOptions options;
        private long tabsFingerprint = Long.MIN_VALUE;
        private boolean[] flags = new boolean[0];
        private boolean failed;
        private int fallbackActiveIndex = -1;
        private boolean[] fallbackFlags = new boolean[0];

        private boolean[] resolve(int tabCount, String query, SearchOptions options,
            long tabsFingerprint, long maximumWork, int activeIndex, boolean activeMatches, Supplier<boolean[]> compute) {
            boolean cached = this.query != null && this.query.equals(query)
                && this.options != null && this.options.equals(options)
                && this.tabsFingerprint == tabsFingerprint && this.flags.length == tabCount;
            if (!cached) {
                try {
                    flags = SearchWorkBudget.run(maximumWork, compute);
                    failed = false;
                } catch (SearchException limit) {
                    // Cache the failed scan as well: cursor-only frames must not
                    // repeatedly traverse a costly inactive document.
                    flags = new boolean[tabCount];
                    failed = true;
                }
                this.query = query;
                this.options = options;
                this.tabsFingerprint = tabsFingerprint;
                fallbackActiveIndex = -1;
            }
            if (failed && activeIndex >= 0) {
                if (fallbackActiveIndex != activeIndex || fallbackFlags[activeIndex] != activeMatches) {
                    fallbackFlags = new boolean[tabCount];
                    fallbackFlags[activeIndex] = activeMatches;
                    fallbackActiveIndex = activeIndex;
                }
                return fallbackFlags;
            }
            return flags;
        }
    }
}
