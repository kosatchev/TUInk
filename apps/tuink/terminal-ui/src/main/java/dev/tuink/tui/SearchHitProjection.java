package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.ByteIndexedLineSource;
import dev.tuink.editor.storage.StorageOperation;

/** Resolves a captured result into a newer prefix without provider access on the owner. */
final class SearchHitProjection implements AutoCloseable {
    record Projection(AvailableText text, int row, int start, int end) {}
    private record Key(AvailableText current, AvailableText captured, PartialSearchController.Hit hit,
                       String query, SearchOptions options) {}
    private final DocumentIoController worker = new DocumentIoController();
    private StorageOperation operation;
    private Key key;
    private Projection result;
    private Runnable wakeup = () -> {};

    void wakeup(Runnable signal) { wakeup = signal; }
    boolean collect() { return worker.collect(); }
    boolean busy() { return worker.busy(); }

    Projection resolve(AvailableText current, AvailableText captured, PartialSearchController.Hit hit,
                       String query, SearchOptions options) {
        if (hit == null || captured == null) { clear(); return null; }
        int capturedRow = hit.tail() ? captured.tailFirst() + hit.line() - captured.tailSkip : hit.line();
        Projection fallback = new Projection(captured, capturedRow, hit.start(), hit.end());
        if (!captured.sameDecoding(current)) { clear(); return fallback; }
        if (!hit.tail() && hit.line() < current.headCount()
            && !(hit.line() + 1 == captured.headCount()
                && (!captured.samePrefix(current) || current.readyBytes > captured.readyBytes)))
            return new Projection(current, hit.line(), hit.start(), hit.end());
        if (hit.tail() && current.sameTail(captured) && hit.line() >= current.tailSkip)
            return new Projection(current, current.tailFirst() + hit.line() - current.tailSkip, hit.start(), hit.end());
        var next = new Key(current, captured, hit, query, options);
        if (next.equals(key)) return result == null ? fallback : result;
        clear(); key = next; result = fallback;
        operation = new StorageOperation(StorageOperation.Phase.STAGING);
        var work = operation; Runnable signal = wakeup;
        worker.submit(() -> {
            try {
                if (!captured.sameDecoding(current)) return fallback;
                long raw = -1;
                if (hit.tail() && !captured.tailOffsets.isEmpty()) raw = captured.tailOffsets.get(hit.line());
                else if (!hit.tail() && captured.indexedPrefix instanceof ByteIndexedLineSource indexed)
                    raw = indexed.lineStartByteOffset(hit.line(), work);
                var context = SearchOperationContext.cancellable(8_000_000L, work::cancelled);
                var matcher = SearchMatcher.compile(query, options, context);
                if (raw < 0) {
                    // Sampled heads have stable row numbers but no byte index. Their last
                    // physical line may have been clipped, so verify its complete context here.
                    if (!hit.tail() && hit.line() < current.headCount()) {
                        var line = current.prefix.readLine(hit.line(), work);
                        if (matcher.matchesRange(line, hit.start(), hit.end(), context))
                            return new Projection(current, hit.line(), hit.start(), hit.end());
                    }
                    return fallback;
                }
                if (current.indexedPrefix instanceof ByteIndexedLineSource indexed && raw <= current.readyBytes) {
                    var position = indexed.positionAtByteOffset(raw, work);
                    if (position != null && position.line() < current.headCount()) {
                        int from = position.utf16Offset() + hit.start(), to = position.utf16Offset() + hit.end();
                        var line = current.prefix.readLine(position.line(), work);
                        if (matcher.matchesRange(line, from, to, context))
                            return new Projection(current, position.line(), from, to);
                    }
                }
                for (int line = current.tailSkip; line < current.tailOffsets.size(); line++) {
                    if (current.tailOffsets.get(line) != raw) continue;
                    var text = current.tail.readLine(line, work);
                    if (matcher.matchesRange(text, hit.start(), hit.end(), context))
                        return new Projection(current, current.tailFirst() + line - current.tailSkip, hit.start(), hit.end());
                }
                return fallback;
            } finally { signal.run(); }
        }, receipt -> {
            if (next.equals(key) && receipt.succeeded()) result = receipt.value();
            wakeup.run();
        });
        return fallback;
    }

    void cancel() { clear(); }
    private void clear() {
        if (operation != null) operation.requestCancellation();
        worker.cancelRead(); operation = null; key = null; result = null;
    }
    @Override public void close() { clear(); worker.close(0); }
}
