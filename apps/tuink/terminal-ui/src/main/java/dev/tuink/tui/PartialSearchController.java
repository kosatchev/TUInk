package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuiframe.text.UiSymbols;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.StorageOperation;
import java.util.Objects;

/** Search owns a captured range set independently of the growing available document. */
final class PartialSearchController implements AutoCloseable {
    static final int QUERY_MAX_UTF16 = 4096;
    enum Policy { FIXED, EXPANDING }
    record Hit(boolean tail, int line, int start, int end) {}
    private record Result(long count, long prefixCount, long lastPrefixCount, int prefixLines,
                          Hit first, AvailableText scope) {}
    private final DocumentIoController countWorker;
    private final DocumentIoController navigationWorker;
    private final java.util.function.LongSupplier clock;
    private final long debounceNanos;

    PartialSearchController() { this(new DocumentIoController(), new DocumentIoController(), System::nanoTime, 150_000_000L); }
    PartialSearchController(DocumentIoController countWorker, DocumentIoController navigationWorker,
            java.util.function.LongSupplier clock, long debounceNanos) {
        this.countWorker = countWorker; this.navigationWorker = navigationWorker;
        this.clock = clock; this.debounceNanos = debounceNanos;
    }
    private StorageOperation countOperation, navigationOperation;
    private Runnable wakeup = () -> {};
    private AvailableText available, scope;
    private String query = "";
    private SearchOptions options = SearchOptions.DEFAULT;
    private Policy policy = "expanding".equals(System.getProperty("tuink.search.scope")) ? Policy.EXPANDING : Policy.FIXED;
    private volatile long request;
    private long queryEpoch, navigationEpoch;
    private long due, count;
    private boolean complete, closed, changed;
    record Progress(long request, long count, Hit first) {}
    /** One atomic publication; an old producer can never become a new request's result. */
    static final class ProgressChannel {
        private volatile Progress latest = new Progress(0, 0, null);
        void publish(long token, long count, Hit first) { latest = new Progress(token, count, first); }
        Progress read(long token) { Progress value = latest; return value.request() == token ? value : null; }
    }
    private final ProgressChannel progress = new ProgressChannel();
    private Hit selected;
    private AvailableText selectedScope;
    private Result previous;
    private String failure;
    // Navigation-worker owned. At most one immutable line and bounded canonical checkpoints.
    private dev.tuink.core.SearchMatcher.LineNavigator lineNavigator;
    private Object navigationSource;
    private int navigationLine = -1;
    private int navigationLength;
    private String navigationQuery;
    private SearchOptions navigationOptions;
    private volatile boolean navigationCached;
    private final java.util.concurrent.atomic.AtomicBoolean navigationCleanup = new java.util.concurrent.atomic.AtomicBoolean();


    private final class Counter implements SearchMatcher.FirstMatchListener {
        Hit first;
        boolean tail;
        int line;
        long token, base;
        @Override public void found(int start, int end) {
            if (first == null) {
                first = new Hit(tail, line, start, end);
                progress.publish(token, base + 1, first);
            }
        }
    }

    void wakeup(Runnable callback) { wakeup = callback; }
    Policy policy() { return policy; }
    AvailableText scope() { return scope; }
    String query() { return query; }
    SearchOptions options() { return options; }
    Hit selected() { return selected; }
    AvailableText selectedScope() { return selectedScope; }
    boolean busy() { return countWorker.busy() || navigationWorker.busy() || due != 0; }

    void update(AvailableText text, String value, SearchOptions settings) {
        available = Objects.requireNonNull(text);
        if (value.isEmpty()) {
            if (!query.isEmpty() || scope != null || busy()) cancel();
            options = settings;
            return;
        }
        boolean newQuery = !query.equals(value) || !options.equals(settings);
        boolean newGeneration = scope != null && !scope.sameDecoding(text);
        if (newQuery || newGeneration || scope == null) {
            query = value; options = settings; previous = null; selected = null; selectedScope = null;
            capture(text, false);
        } else if (policy == Policy.EXPANDING && failure == null && !scope.sameContent(text) && !countWorker.busy())
            capture(text, true);
        if (scope != null) SearchMetrics.scope(request, text.coveredBytes, scope.coveredBytes);
        tick();
    }

    /** Enter the same captured scope as the cross-tab navigator, including a backward hit. */
    void select(AvailableText captured, Hit hit, String value, SearchOptions settings) {
        cancel();
        update(captured, value, settings);
        selected = hit;
        selectedScope = captured;
    }

    void refresh() {
        if (available != null && !query.isEmpty()) {
            invalidateNavigation();
            selected = null; selectedScope = null;
            capture(available, true);
        }
    }
    void togglePolicy() { policy = policy == Policy.FIXED ? Policy.EXPANDING : Policy.FIXED; refresh(); }

    private void capture(AvailableText text, boolean growth) {
        long originalDue = due;
        long known = growth && previous != null && previous.scope.sameContent(text) ? previous.count
            : growth && canReuse(previous, text) ? previous.prefixCount - previous.lastPrefixCount : 0;
        cancelCountWork();
        if (!growth) invalidateNavigation();
        scope = text; request = SearchMetrics.nextRequestId();
        count = Math.max(0, known); progress.publish(request, count, null); complete = query.isEmpty(); failure = null;
        due = complete ? 0 : growth && originalDue != 0 ? originalDue
            : Math.max(1, clock.getAsLong() + (growth && previous != null ? 0 : debounceNanos));
        SearchMetrics.scope(request, available.coveredBytes, scope.coveredBytes);
        changed = true; wakeup.run();
    }

    private static boolean canReuse(Result result, AvailableText next) {
        return result != null && result.scope.sameDecoding(next)
            && (result.scope.readyBytes <= next.readyBytes
                || result.scope.headIdentity == next.headIdentity && result.prefixLines == next.headCount() + 1)
            && result.prefixLines <= next.headCount() + 1;
    }

    void tick() {
        collect();
        if (!closed && due != 0 && clock.getAsLong() >= due && !countWorker.busy()) startCount();
    }

    boolean collect() {
        boolean result = countWorker.collect() | navigationWorker.collect();
        Progress current = progress.read(request);
        if (countWorker.busy() && current != null && (count != current.count() || selected == null && current.first() != null)) {
            count = current.count();
            if (selected == null && current.first() != null) { selected = current.first(); selectedScope = scope; }
            changed = true;
        }
        result |= changed; changed = false; return result;
    }

    private void startCount() {
        due = 0;
        final AvailableText captured = scope;
        final String text = query;
        final SearchOptions settings = options;
        final long token = request;
        final Result reuse = previous;
        final String capturedPolicy = policyName();
        countOperation = new StorageOperation(StorageOperation.Phase.STAGING);
        var operation = countOperation;
        countWorker.submit(() -> {
            if (reuse != null && reuse.scope.sameContent(captured)) {
                operation.checkCancelled();
                progress.publish(token, reuse.count, reuse.first);
                SearchMetrics.publish(token, text, capturedPolicy, captured.generation, "utf16",
                    -1, -1, 0, reuse.count, true, false);
                wakeup.run();
                return new Result(reuse.count, reuse.prefixCount, reuse.lastPrefixCount, reuse.prefixLines, reuse.first, captured);
            }
            long total = 0, prefix = 0, last = 0, scanned = 0;
            int prefixLines = captured.headCount();
            Hit first = null;
            var context = SearchOperationContext.cancellable(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, operation::cancelled);
            SearchMatcher matcher = SearchMatcher.compile(text, settings, context);
            Counter counter = new Counter(); counter.token = token;
            var lineCounter = matcher.lineCounter();
            SearchMetrics.publish(token, text, capturedPolicy, captured.generation, "utf16", -1, -1, 0, 0, false, false);
            try {
                for (var part : captured.parts()) {
                    int begin = part.first();
                    if (!part.tail() && canReuse(reuse, captured)) {
                        begin = Math.max(0, Math.min(prefixLines, reuse.prefixLines - 1));
                        total = prefix = reuse.prefixCount - reuse.lastPrefixCount;
                        first = reuse.first != null && !reuse.first.tail && reuse.first.line < begin ? reuse.first : null;
                        progress.publish(token, total, first);
                    }
                    if (!part.tail() && begin == prefixLines && prefixLines > 0) {
                        try (var lines = part.source().openLineCursor(prefixLines - 1, 1, operation)) {
                            if (lines.next()) {
                                var lastLine = lines.line();
                                last = lineCounter.count(lastLine, context);
                                scanned += lastLine.length();
                            }
                        }
                    }
                    try (var lines = part.source().openLineCursor(begin, part.first() + part.count() - begin, operation)) {
                        while (lines.next()) {
                            operation.checkCancelled();
                            int line = lines.lineNumber();
                            var source = lines.line();
                            counter.base = total;
                            counter.tail = part.tail(); counter.line = line; counter.first = first;
                            long matches = lineCounter.count(source, context, first == null ? counter : null);
                            first = counter.first;
                            total = Math.addExact(total, matches);
                            if (!part.tail()) { prefix += matches; last = matches; }
                            scanned += source.length();
                            if ((line & 255) == 0) {
                                progress.publish(token, total, first);
                                SearchMetrics.publish(token, text, capturedPolicy, captured.generation, "utf16",
                                    -1, -1, scanned, total, false, false);
                            }
                        }
                    }
                }
                progress.publish(token, total, first);
                SearchMetrics.publish(token, text, capturedPolicy, captured.generation, "utf16",
                    -1, -1, scanned, total, true, false);
                return new Result(total, prefix, last, prefixLines, first, captured);
            } finally {
                if (operation.cancelled()) SearchMetrics.publish(token, text, capturedPolicy, captured.generation,
                    "utf16", -1, -1, scanned, total, false, true);
                wakeup.run();
            }
        }, receipt -> {
            if (request != token) return;
            complete = true;
            if (receipt.succeeded()) {
                previous = receipt.value(); count = previous.count;
                if (count == 0) { selected = null; selectedScope = null; }
                else if (selected == null && previous.first != null) { selected = previous.first; selectedScope = captured; }
            } else failure = receipt.failure().getMessage();
            changed = true;
            if (receipt.succeeded() && policy == Policy.EXPANDING && available != null && !captured.sameContent(available))
                capture(available, true);
            wakeup.run();
        });
    }

    void navigate(boolean backward) {
        if (scope == null || query.isEmpty() || navigationWorker.busy()) return;
        var captured = scope; var priorHit = selected; var priorScope = selectedScope;
        var text = query; var settings = options;
        long queryToken = queryEpoch, navigationToken = ++navigationEpoch;
        navigationOperation = new StorageOperation(StorageOperation.Phase.STAGING);
        var operation = navigationOperation;
        navigationWorker.submit(() -> {
            try {
                var context = SearchOperationContext.cancellable(SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT, operation::cancelled);
                var matcher = SearchMatcher.compile(text, settings, context);
                var from = projectHit(priorScope, priorHit, captured, operation);
                int total = captured.headCount() + captured.tailCount();
                if (total == 0) return null;
                int start = from == null ? backward ? total - 1 : 0
                    : from.tail() ? captured.headCount() + from.line() - captured.tailSkip : from.line();
                start = Math.max(0, Math.min(total - 1, start));
                for (int step = 0; step <= total; step++) {
                    operation.checkCancelled();
                    int ordinal = Math.floorMod(start + (backward ? -step : step), total);
                    boolean tail = ordinal >= captured.headCount();
                    int line = tail ? captured.tailSkip + ordinal - captured.headCount() : ordinal;
                    var source = tail ? captured.tail : captured.prefix;
                    Object identity = source.contentIdentity();
                    if (lineNavigator == null || navigationSource != identity || navigationLine != line
                        || !text.equals(navigationQuery) || !settings.equals(navigationOptions)) {
                        var value = source.readLine(line, operation);
                        lineNavigator = matcher.lineNavigator(value);
                        navigationSource = identity; navigationLine = line; navigationLength = value.length();
                        navigationQuery = text; navigationOptions = settings; navigationCached = true;
                    }
                    int offset = step == 0 && from != null ? from.start() + (backward ? 0 : 1)
                        : backward ? navigationLength + 1 : 0;
                    var match = backward ? lineNavigator.lastBefore(offset, context)
                        : lineNavigator.firstAtOrAfter(offset, context);
                    if (match != null) return new Hit(tail, line, match.startUtf16(), match.endUtf16());
                }
                return null;
            } finally {
                if (operation.cancelled()) discardNavigationLine();
                wakeup.run();
            }
        }, result -> {
            if (queryEpoch == queryToken && navigationEpoch == navigationToken && result.succeeded()) {
                selected = result.value(); selectedScope = selected == null ? null : captured; changed = true;
            }
            wakeup.run();
        });
    }

    /** Detached mapping between immutable range sets; unresolved hits keep their original scope for display. */
    static Hit projectHit(AvailableText from, Hit hit, AvailableText to, StorageOperation operation) throws java.io.IOException {
        if (from == null || hit == null || !from.sameDecoding(to)) return null;
        if (from == to) return hit;
        long raw = -1;
        if (hit.tail()) {
            if (hit.line() >= 0 && hit.line() < from.tailOffsets.size()) raw = from.tailOffsets.get(hit.line());
            else if (from.sameTail(to) && hit.line() >= to.tailSkip && hit.line() < to.tail.lineCount())
                return hit;
        } else {
            if (hit.line() >= 0 && hit.line() < from.headCount()
                && from.indexedPrefix instanceof dev.tuink.editor.storage.ByteIndexedLineSource indexed)
                raw = indexed.lineStartByteOffset(hit.line(), operation);
            else if (hit.line() >= 0 && hit.line() < to.headCount()) return hit;
        }
        if (raw < 0) return null;
        if (to.indexedPrefix instanceof dev.tuink.editor.storage.ByteIndexedLineSource indexed) {
            var point = indexed.positionAtByteOffset(raw, operation);
            if (point != null && point.line() < to.headCount()) {
                long start = (long) point.utf16Offset() + hit.start(), end = (long) point.utf16Offset() + hit.end();
                if (end <= Integer.MAX_VALUE) return new Hit(false, point.line(), (int) start, (int) end);
            }
        }
        for (int line = to.tailSkip; line < to.tailOffsets.size(); line++)
            if (to.tailOffsets.get(line) == raw) return new Hit(true, line, hit.start(), hit.end());
        return null;
    }

    String status() {
        if (query.isEmpty()) return "";
        if (failure != null) return "Поиск: " + failure;
        boolean partial = scope == null || !scope.complete || available != null && scope.observedBytes < available.observedBytes;
        return "Найдено: " + count + (complete ? "" : "+") + (partial ? UiSymbols.label(" · частично") : "")
            + (policy == Policy.FIXED ? UiSymbols.label(" · фикс.") : UiSymbols.label(" · расшир."));
    }

    String policyName() { return policy == Policy.FIXED ? "fixed" : "expanding"; }
    long nanosUntilWakeup(long now) { return due != 0 ? Math.max(0, due - now) : busy() ? 20_000_000L : -1; }
    private void cancelCountWork() {
        if (countOperation != null) countOperation.requestCancellation();
        countWorker.cancelRead();
        due = 0;
    }

    /** Automatic range publication has its own count request and leaves a finite navigation alive. */
    private void invalidateNavigation() {
        queryEpoch++;
        navigationEpoch++;
        if (navigationOperation != null) navigationOperation.requestCancellation();
        navigationWorker.cancelRead();
        clearNavigationCache();
    }

    private void cancelWork() {
        cancelCountWork();
        invalidateNavigation();
    }
    private void clearNavigationCache() {
        if (navigationCached && navigationCleanup.compareAndSet(false, true))
            navigationWorker.dispose(Boolean.TRUE, ignored -> {
                discardNavigationLine(); navigationCleanup.set(false);
            });
    }

    private void discardNavigationLine() {
        lineNavigator = null; navigationSource = null; navigationQuery = null; navigationOptions = null;
        navigationLine = -1; navigationLength = 0; navigationCached = false;
    }

    void cancel() {
        cancelWork(); previous = null; selected = null; selectedScope = null; scope = null; available = null; query = "";
        clearNavigationCache();
        count = 0;
        request = SearchMetrics.nextRequestId();
        progress.publish(request, 0, null);
    }
    @Override public void close() { closed = true; cancel(); countWorker.close(0); navigationWorker.close(0); }
}
