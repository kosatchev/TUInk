package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.StorageOperation;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Set;

/** Bounded shared-text references and worker-prepared geometry. No provider I/O on the owner. */
final class PreviewReadCache implements AutoCloseable {
    private static final int MAX_UNITS = 32 << 20;
    private static final int BOOTSTRAP_UNITS = 8192;
    private static final int MAX_PREFIX_UNITS = 1 << 20;
    private record Key(Object source, int line) {}
    private record Entry(ImmutableText text, boolean complete, LogTailView.LineGeometry geometry, int left, int width,
                         int targetOffset, int originLeft, int sourceLength) {
        Entry(ImmutableText text, boolean complete, LogTailView.LineGeometry geometry, int left, int width,
              int targetOffset, int originLeft) {
            this(text, complete, geometry, left, width, targetOffset, originLeft, complete ? text.length() : -1);
        }
        boolean covers(int requestedLeft, int requestedWidth) {
            return left == requestedLeft && width >= requestedWidth;
        }
        // A wider rendering can cover a smaller viewport, but its chosen horizontal position cannot.
        boolean positions(int offset, int requestedLeft, int requestedWidth) {
            return offset >= 0 && targetOffset == offset && width == requestedWidth
                && (originLeft == requestedLeft || left == requestedLeft);
        }
    }
    private record Request(Key key, ImmutableLineSource source, int line, ImmutableText text, boolean complete,
                           LogTailView.LineGeometry geometry, int targetOffset, int sourceLength) {
        boolean targetsEnd() {
            return targetOffset == Integer.MAX_VALUE || sourceLength >= 0 && targetOffset == sourceLength;
        }
    }
    private record RequestPlan(int first, int count, int left, int width, int targetRow, int targetOffset,
        boolean fullLines, int lookAhead, long generation, long decoderRevision) {}
    private final Map<Key, Entry> lines = new LinkedHashMap<>(64, .75f, true);
    // Each cache belongs to one tab's partial/log view. Keep current snapshots,
    // so small suffix entries cannot pin the indices of obsolete log revisions.
    private final Set<Object> currentSources = Collections.newSetFromMap(new IdentityHashMap<>());
    private final DocumentIoController worker = new DocumentIoController();
    private StorageOperation operation;
    private RequestPlan pendingPlan;
    private Runnable wakeup = () -> {};
    private long units;
    private boolean closed;
    private String failure;

    void wakeup(Runnable signal) { wakeup = signal; }
    String failure() { return failure; }
    boolean busy() { return worker.busy(); }
    boolean collect() { return worker.collect(); }

    /** Both cursors use the same UI owner. Share prepared entries, but keep the pending read with its copy. */
    PreviewReadCache fork() {
        var next = new PreviewReadCache();
        next.lines.putAll(lines);
        next.units = units;
        next.wakeup = wakeup;
        return next;
    }

    int retainedSourceCount() {
        Set<Object> sources = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Key key : lines.keySet()) sources.add(key.source());
        return sources.size();
    }
    long retainedUtf16Units() { return units; }

    private void retainCurrentSources(AvailableText text, int first, int count) {
        currentSources.clear();
        if (text.count() > 0) {
            retainSource(text, 0);
            retainSource(text, text.count() - 1);
            int end = (int) Math.min(text.count(), (long) Math.max(0, first) + Math.max(1, count));
            for (int row = Math.max(0, first); row < end; row++) retainSource(text, row);
        }
        var cached = lines.entrySet().iterator();
        while (cached.hasNext()) {
            var entry = cached.next();
            if (!currentSources.contains(entry.getKey().source())) {
                units -= entry.getValue().text().length();
                cached.remove();
            }
        }
    }

    private void retainSource(AvailableText text, int row) {
        if (!text.isGap(row)) currentSources.add(text.source(row).contentIdentity());
    }

    private Key key(AvailableText text, int row) {
        return new Key(text.source(row).contentIdentity(), text.sourceLine(row));
    }

    ImmutableText line(AvailableText text, int row) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return null;
        Key key = key(text, row);
        Entry entry = lines.get(key);
        if (entry != null) return entry.text();
        // lineText is I/O-free, but a resident String adapter may still have to
        // import and validate its whole line. Use a cheap exact resident-row
        // hint, or a strict source-wide upper bound; never a per-row average.
        var source = text.source(row);
        int sourceLine = text.sourceLine(row);
        int residentUnits = dev.tuink.editor.document.ImmutableLineSources.residentLineLength(source, sourceLine);
        long maximumUnits = residentUnits < 0 ? source.utf16Length() : residentUnits;
        if (maximumUnits < 0 || maximumUnits > BOOTSTRAP_UNITS) return null;
        try {
            var resident = source.lineText(sourceLine);
            // Small resident first pages render immediately without another text copy.
            if (resident.length() <= BOOTSTRAP_UNITS) {
                Entry candidate = null;
                Key candidateKey = null;
                for (var cached : lines.entrySet()) {
                    Entry previous = cached.getValue();
                    if (cached.getKey().line() == sourceLine && previous.complete()
                        && previous.text().length() == resident.length()) {
                        candidate = previous; candidateKey = cached.getKey();
                    }
                }
                // Opaque providers may replace their root after appending. Reuse geometry only
                // after comparing the actual bounded resident row, including a possibly changed final line.
                if (candidate != null && candidate.text().contentEquals(resident)) {
                    lines.remove(candidateKey);
                    units -= candidate.text().length();
                    put(key, candidate); return candidate.text();
                }
                put(key, new Entry(resident, true, new LogTailView.LineGeometry(resident), 0, 0, -1, -1));
                return resident;
            }
        } catch (dev.tuink.editor.document.TextReadPendingException pending) { }
        return null;
    }

    LogTailView.LineGeometry geometry(AvailableText text, int row, int left, int width) {
        if (line(text, row) == null) return null;
        Key key = key(text, row);
        Entry entry = lines.get(key);
        if (entry.covers(left, width)) return entry.geometry();
        if (entry.complete() && entry.text().length() <= BOOTSTRAP_UNITS) {
            entry.geometry().visible(left, width);
            put(key, new Entry(entry.text(), entry.complete(), entry.geometry(), left, width, -1, -1));
            return entry.geometry();
        }
        return null;
    }

    boolean complete(AvailableText text, int row) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return false;
        Entry entry = lines.get(key(text, row));
        return entry != null && entry.complete();
    }

    boolean endKnown(AvailableText text, int row) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return false;
        Entry entry = lines.get(key(text, row));
        return entry != null && entry.sourceLength() >= 0;
    }

    int sourceLength(AvailableText text, int row) {
        Entry entry = lines.get(key(text, row));
        // An unknown line exposes only the prepared absolute bound, never an invented EOF.
        return entry == null ? 0 : entry.sourceLength() >= 0 ? entry.sourceLength()
            : Math.addExact(entry.geometry().sourceOffset(), entry.text().length());
    }

    boolean hasOffset(AvailableText text, int row, int offset) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return false;
        Entry entry = lines.get(key(text, row));
        return entry != null && (entry.complete()
            || entry.sourceLength() >= 0 && offset == Integer.MAX_VALUE
            || entry.sourceLength() >= 0 && offset > entry.geometry().sourceOffset() && offset <= entry.sourceLength()
            || (offset > entry.geometry().sourceOffset() || offset == 0 && entry.geometry().sourceOffset() == 0)
                && (long) offset < (long) entry.geometry().sourceOffset() + entry.text().length() - 2);
    }

    boolean highlightSafe(AvailableText text, int row, int lastVisibleOffset, int lookAhead, boolean fullLine) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return false;
        Entry entry = lines.get(key(text, row));
        return entry != null && (entry.complete()
            || entry.geometry().sourceOffset() == 0 && !fullLine
                && (long) entry.text().length() - lastVisibleOffset >= lookAhead);
    }

    int suggestedLeft(AvailableText text, int row, int offset, int left, int width) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return -1;
        Entry entry = lines.get(key(text, row));
        return entry != null && entry.positions(offset, left, width) ? entry.left() : -1;
    }

    void prepare(AvailableText text, int first, int count) {
        prepare(text, first, count, 0, 80, -1, -1);
    }

    void prepare(AvailableText text, int first, int count, int left, int width, int targetRow, int targetOffset) {
        prepare(text, first, count, left, width, targetRow, targetOffset, false, 0);
    }

    void prepare(AvailableText text, int first, int count, int left, int width, int targetRow, int targetOffset,
                 boolean fullLines, int lookAhead) {
        if (closed) return;
        retainCurrentSources(text, first, count);
        var requested = new RequestPlan(first, count, left, width, targetRow, targetOffset,
            fullLines, lookAhead, text.generation, text.decoderRevision);
        if (worker.busy()) {
            if (!requested.equals(pendingPlan) && operation != null) operation.requestCancellation();
            // Let the active reader reach its own cancellation boundary. Interrupting a
            // shared file channel can close the immutable source for other consumers.
            return;
        }
        var requests = new ArrayList<Request>();
        operation = new StorageOperation(StorageOperation.Phase.STAGING);
        var work = operation;
        Runnable check = () -> {
            try { work.checkCancelled(); }
            catch (java.io.IOException cancelled) { throw new UncheckedIOException(cancelled); }
        };
        // Limit requests to the viewport. Long working rows should not cause speculative large reads.
        for (int row = first; row < Math.min(text.count(), first + Math.max(1, count)); row++) {
            if (text.isGap(row)) continue;
            line(text, row);
            Key key = key(text, row);
            Entry old = lines.get(key);
            int target = row == targetRow ? targetOffset : -1;
            if (old != null && old.complete() && old.text().length() <= BOOTSTRAP_UNITS && target < 0) {
                geometry(text, row, left, width);
                old = lines.get(key);
            }
            if (old != null && old.covers(left, width) && (!fullLines || old.complete())
                && (old.complete() || lookAhead == 0 && (old.sourceLength() >= 0 || old.geometry().sourceOffset() > 0)
                    || old.geometry().sourceOffset() == 0 && old.text().length() - lastVisibleOffset(old) >= lookAhead)
                && (target < 0 || old.positions(target, left, width))) continue;
            var geometry = old == null ? null : old.geometry().copy(check);
            requests.add(new Request(key, text.source(row), text.sourceLine(row), old == null ? null : old.text(),
                old != null && old.complete(),
                geometry, target, old == null ? -1 : old.sourceLength()));
        }
        if (requests.isEmpty()) return;
        pendingPlan = requested;
        Runnable signal = wakeup;
        worker.submit(() -> {
            try {
                Map<Key, Entry> result = new LinkedHashMap<>();
                long remaining = MAX_UNITS;
                for (Request request : requests) {
                    work.checkCancelled();
                    boolean plain = !fullLines && lookAhead == 0;
                    if (plain && request.targetsEnd() && !request.complete()) {
                        var window = endWindow(request, width, work);
                        if (window != null) {
                            int preparedLeft = Math.max(0, window.visualWidth() - Math.max(1, width) + 1);
                            var geometry = new LogTailView.LineGeometry(window.text(), window.sourceOffset(),
                                window.sourceColumn()).copy(check);
                            geometry.visible(preparedLeft, width); geometry.prepared();
                            result.put(request.key(), new Entry(window.text(), window.sourceOffset() == 0, geometry,
                                preparedLeft, width, request.targetOffset(), left, window.sourceLength()));
                            remaining -= window.text().length();
                            if (remaining <= 0) break;
                            continue;
                        }
                    }
                    // Horizontal movement inside the retained End suffix needs geometry only.
                    if (plain && request.geometry() != null && request.geometry().sourceOffset() > 0
                        && left >= request.geometry().sourceColumn() && request.targetOffset() != Integer.MAX_VALUE
                        && (request.sourceLength() >= 0 || (long) left + width < request.geometry().visualWidth())
                        && (request.targetOffset() < 0 || request.targetOffset() > request.geometry().sourceOffset()
                            && request.targetOffset() <= request.sourceLength())) {
                        var geometry = request.geometry();
                        int preparedLeft = left;
                        if (request.targetOffset() >= 0) {
                            int column = geometry.visualColumnAt(request.targetOffset());
                            if (column < left || column >= (long) left + width)
                                preparedLeft = Math.max(geometry.sourceColumn(), column - width / 3);
                        }
                        geometry.visible(preparedLeft, width); geometry.prepared();
                        result.put(request.key(), new Entry(request.text(), false, geometry, preparedLeft, width,
                            request.targetOffset(), left, request.sourceLength()));
                        remaining -= request.text().length();
                        if (remaining <= 0) break;
                        continue;
                    }
                    if (plain && request.targetOffset() < 0 && prefixLimit(left, width, -1, 0) > MAX_PREFIX_UNITS) {
                        EndLineWindow.Window window;
                        try (var chunks = request.source().openLineChunks(request.line(), BOOTSTRAP_UNITS, work)) {
                            window = EndLineWindow.readViewport(chunks, left, width, 4, work);
                        }
                        if (window != null) {
                            var geometry = new LogTailView.LineGeometry(window.text(), window.sourceOffset(),
                                window.sourceColumn()).copy(check);
                            geometry.visible(left, width); geometry.prepared();
                            result.put(request.key(), new Entry(window.text(), window.sourceOffset() == 0
                                && window.sourceLength() >= 0, geometry, left, width, -1, -1, window.sourceLength()));
                            remaining -= window.text().length();
                            if (remaining <= 0) break;
                            continue;
                        }
                    }
                    boolean whole = fullLines || request.targetOffset() == Integer.MAX_VALUE;
                    if (lookAhead > 0 && request.geometry() != null && request.geometry().sourceOffset() > 0) whole = true;
                    int wanted = prefixLimit(left, width, request.targetOffset(), lookAhead);
                    if (wanted > MAX_PREFIX_UNITS) whole = true;
                    var prefix = request.text() != null && request.complete()
                        ? new PrefixLineSource.LinePrefix(request.text(), true)
                        : whole ? new PrefixLineSource.LinePrefix(request.source().readLine(request.line(), work), true)
                        : readPrefix(request.source(), request.line(), wanted, work);
                    var value = prefix.text();
                    if (!result.isEmpty() && value.length() > remaining) break;
                    var geometry = request.geometry() == null || value != request.text()
                        ? new LogTailView.LineGeometry(value).copy(check) : request.geometry();
                    int preparedLeft = left;
                    if (request.targetOffset() >= 0) {
                        int column = geometry.visualColumnAt(Math.min(request.targetOffset(), value.length()));
                        if (request.targetOffset() == Integer.MAX_VALUE)
                            preparedLeft = Math.max(0, column - Math.max(1, width) + 1);
                        else if (column < left || column >= (long) left + width)
                            preparedLeft = Math.max(0, column - width / 3);
                    }
                    var visible = geometry.visible(preparedLeft, width);
                    // A prefix ending in the visible grapheme is not a complete
                    // terminal cell. Extend it before publishing; an unusually
                    // long combining cluster can use the existing full-line path.
                    while (!prefix.complete() && (visible.endColumn() >= 0
                        || value.length() - lastVisibleOffset(visible) < Math.max(2, lookAhead))) {
                        work.checkCancelled();
                        wanted = Math.max(wanted + 1, wanted > MAX_PREFIX_UNITS / 2 ? MAX_PREFIX_UNITS + 1 : wanted * 2);
                        prefix = wanted > MAX_PREFIX_UNITS
                            ? new PrefixLineSource.LinePrefix(request.source().readLine(request.line(), work), true)
                            : readPrefix(request.source(), request.line(), wanted, work);
                        value = prefix.text();
                        geometry = new LogTailView.LineGeometry(value).copy(check);
                        if (request.targetOffset() >= 0) {
                            int column = geometry.visualColumnAt(Math.min(request.targetOffset(), value.length()));
                            if (request.targetOffset() == Integer.MAX_VALUE)
                                preparedLeft = Math.max(0, column - Math.max(1, width) + 1);
                            else if (column < left || column >= (long) left + width)
                                preparedLeft = Math.max(0, column - width / 3);
                        }
                        visible = geometry.visible(preparedLeft, width);
                    }
                    geometry.prepared();
                    result.put(request.key(), new Entry(value, prefix.complete(), geometry, preparedLeft, width,
                        request.targetOffset(), left));
                    remaining -= value.length();
                    if (remaining <= 0) break;
                }
                return result;
            } finally { signal.run(); }
        }, result -> {
            if (work.cancelled()) { wakeup.run(); return; }
            if (result.succeeded()) {
                result.value().forEach((key, entry) -> {
                    if (currentSources.contains(key.source())) put(key, entry);
                });
                failure = null;
            }
            else failure = result.failure().getMessage();
            wakeup.run();
        });
    }

    private static EndLineWindow.Window endWindow(Request request, int width, StorageOperation work)
        throws java.io.IOException {
        var geometry = request.geometry();
        if (geometry != null && request.sourceLength() >= 0 && !request.text().isEmpty()) {
            int end = geometry.visualWidth();
            if (end - Math.max(1, width) + 1 >= geometry.sourceColumn())
                return new EndLineWindow.Window(request.text(), geometry.sourceOffset(), geometry.sourceColumn(),
                    request.sourceLength(), end);
        }
        try (var chunks = request.source().openLineChunks(request.line(), BOOTSTRAP_UNITS, work)) {
            return EndLineWindow.read(chunks, width, 4, work);
        }
    }

    private static int prefixLimit(int left, int width, int target, int lookAhead) {
        long last = Math.max((long) Math.max(0, left) + Math.max(1, width), Math.max(0, target));
        return (int) Math.min(Integer.MAX_VALUE, last + Math.max(BOOTSTRAP_UNITS, (long) lookAhead + 2));
    }

    private static int lastVisibleOffset(Entry entry) {
        return lastVisibleOffset(entry.geometry().visible(entry.left(), entry.width()));
    }

    private static int lastVisibleOffset(LogTailView.VisibleLine visible) {
        return visible.glyphs().isEmpty() ? 0 : visible.glyphs().getLast().to();
    }

    static PrefixLineSource.LinePrefix readPrefix(ImmutableLineSource source, int line, int maximum,
                                                 TextReadOperation operation) throws java.io.IOException {
        ImmutableLineSource current = source;
        int at = line;
        for (int depth = 0; depth < 64; depth++) {
            if (current instanceof PrefixLineSource prefixes) return prefixes.readLinePrefix(at, maximum, operation);
            int before = 0;
            ImmutableLineSource next = null;
            for (var span : current.spans()) {
                if (at - before < span.lineCount()) {
                    if (span.source() != current) { next = span.source(); at = span.firstLine() + at - before; }
                    break;
                }
                before += span.lineCount();
            }
            if (next == null) break;
            current = next;
        }
        var value = current.readLine(at, operation);
        if (value.length() <= maximum) return new PrefixLineSource.LinePrefix(value, true);
        int end = maximum;
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end++;
        return new PrefixLineSource.LinePrefix(value.subSequence(0, end), false);
    }

    private void put(Key key, Entry value) {
        Entry old = lines.put(key, value);
        if (old != null) units -= old.text().length();
        units += value.text().length();
        // One provider-approved oversized working line may coexist with the bounded small-row cache.
        while (true) {
            long largest = 0;
            int oversized = 0;
            for (Entry entry : lines.values()) if (entry.text().length() > MAX_UNITS) {
                oversized++; largest = Math.max(largest, entry.text().length());
            }
            if (lines.size() <= 256 && oversized <= 1 && units - largest <= MAX_UNITS) break;
            var it = lines.entrySet().iterator();
            var first = it.next(); units -= first.getValue().text().length(); it.remove();
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (operation != null) operation.requestCancellation();
        worker.close(0); lines.clear(); currentSources.clear(); units = 0;
    }
}
