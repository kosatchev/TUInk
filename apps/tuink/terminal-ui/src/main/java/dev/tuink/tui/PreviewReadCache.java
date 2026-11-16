package dev.tuink.tui;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.StorageOperation;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Map;

/** Bounded shared-text references and worker-prepared geometry. No provider I/O on the owner. */
final class PreviewReadCache implements AutoCloseable {
    private static final int MAX_UNITS = 32 << 20;
    private static final int BOOTSTRAP_UNITS = 8192;
    private record Key(Object source, int line) {}
    private record Entry(ImmutableText text, LogTailView.LineGeometry geometry, int left, int width,
                         int targetOffset, int suggestedLeft) {
        boolean covers(int requestedLeft, int requestedWidth) {
            return left == requestedLeft && width >= requestedWidth;
        }
    }
    private record Request(Key key, ImmutableLineSource source, int line, ImmutableText text,
                           LogTailView.LineGeometry geometry, int targetOffset) {}
    private final Map<Key, Entry> lines = new LinkedHashMap<>(64, .75f, true);
    private final DocumentIoController worker = new DocumentIoController();
    private StorageOperation operation;
    private Runnable wakeup = () -> {};
    private long units;
    private boolean closed;
    private String failure;

    void wakeup(Runnable signal) { wakeup = signal; }
    String failure() { return failure; }
    boolean busy() { return worker.busy(); }
    boolean collect() { return worker.collect(); }

    private Key key(AvailableText text, int row) {
        return new Key(text.source(row).contentIdentity(), text.sourceLine(row));
    }

    ImmutableText line(AvailableText text, int row) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return null;
        Key key = key(text, row);
        Entry entry = lines.get(key);
        if (entry != null) return entry.text();
        try {
            var resident = text.source(row).lineText(text.sourceLine(row));
            // Small resident first pages render immediately without another text copy.
            if (resident.length() <= BOOTSTRAP_UNITS) {
                put(key, new Entry(resident, new LogTailView.LineGeometry(resident), 0, 0, -1, -1));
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
        if (entry.text().length() <= BOOTSTRAP_UNITS) {
            entry.geometry().visible(left, width);
            put(key, new Entry(entry.text(), entry.geometry(), left, width, -1, -1));
            return entry.geometry();
        }
        return null;
    }

    int suggestedLeft(AvailableText text, int row, int offset) {
        if (row < 0 || row >= text.count() || text.isGap(row)) return -1;
        Entry entry = lines.get(key(text, row));
        return entry != null && entry.targetOffset() == offset ? entry.suggestedLeft() : -1;
    }

    void prepare(AvailableText text, int first, int count) {
        prepare(text, first, count, 0, 80, -1, -1);
    }

    void prepare(AvailableText text, int first, int count, int left, int width, int targetRow, int targetOffset) {
        if (closed || worker.busy()) return;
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
            if (old != null && old.text().length() <= BOOTSTRAP_UNITS && target < 0) {
                geometry(text, row, left, width);
                old = lines.get(key);
            }
            if (old != null && old.covers(left, width)
                && (target < 0 || old.targetOffset() == target)) continue;
            var geometry = old == null ? null : old.geometry().copy(check);
            requests.add(new Request(key, text.source(row), text.sourceLine(row), old == null ? null : old.text(),
                geometry, target));
        }
        if (requests.isEmpty()) return;
        Runnable signal = wakeup;
        worker.submit(() -> {
            try {
                Map<Key, Entry> result = new LinkedHashMap<>();
                long remaining = MAX_UNITS;
                for (Request request : requests) {
                    work.checkCancelled();
                    var value = request.text() == null ? request.source().readLine(request.line(), work) : request.text();
                    if (!result.isEmpty() && value.length() > remaining) break;
                    var geometry = request.geometry() == null
                        ? new LogTailView.LineGeometry(value).copy(check) : request.geometry();
                    int preparedLeft = left;
                    if (request.targetOffset() >= 0) {
                        int column = geometry.visualColumnAt(Math.min(request.targetOffset(), value.length()));
                        if (request.targetOffset() == Integer.MAX_VALUE)
                            preparedLeft = Math.max(0, column - Math.max(1, width) + 1);
                        else if (column < left || column >= (long) left + width)
                            preparedLeft = Math.max(0, column - width / 3);
                    }
                    geometry.visible(preparedLeft, width);
                    geometry.prepared();
                    result.put(request.key(), new Entry(value, geometry, preparedLeft, width,
                        request.targetOffset(), request.targetOffset() < 0 ? -1 : preparedLeft));
                    remaining -= value.length();
                    if (remaining <= 0) break;
                }
                return result;
            } finally { signal.run(); }
        }, result -> {
            if (result.succeeded()) { result.value().forEach(this::put); failure = null; }
            else failure = result.failure().getMessage();
            wakeup.run();
        });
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
        worker.close(0); lines.clear(); units = 0;
    }
}
