package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.ByteIndexedLineSource;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogFrame;

/** Resolves the history preceding a frozen tail, without reading its provider on the owner. */
final class PausedLogPrefix implements AutoCloseable {
    private record Key(LogFrame frame, long generation, long decoderRevision, String encoding) {}
    private final DocumentIoController worker = new DocumentIoController();
    private Key key;
    private DocumentReadyRange result;
    private StorageOperation operation;
    private Runnable wakeup = () -> {};

    void wakeup(Runnable signal) { wakeup = signal; }
    boolean busy() { return worker.busy(); }
    boolean collect() { return worker.collect(); }

    /** A complete snapshot already owns every line, including the part outside a clipped tail. */
    AvailableText extend(AvailableText shown, LogFrame frozen, DocumentOpenPreview preview, DocumentReadyRange ready) {
        if (shown.complete) return shown;
        if (ready != null && !compatible(ready, frozen)) {
            clear();
            return shown;
        }
        var prefix = ready;
        if (ready != null && ready.readyBytes() > frozen.endByteOffset()) {
            if (!shown.gap) return shown;
            prefix = resolve(ready, frozen);
            if (prefix == null) return shown;
        } else clear();
        var next = AvailableText.capture(preview, prefix, frozen);
        if (next.readyBytes > frozen.endByteOffset() || next.coveredBytes < shown.coveredBytes) return shown;
        return next;
    }

    private static boolean compatible(DocumentReadyRange ready, LogFrame frozen) {
        return ready.generation() == frozen.generation()
            && !AvailableText.incompatibleEncoding(ready.encodingName(), frozen.encodingName());
    }

    DocumentReadyRange resolve(DocumentReadyRange ready, LogFrame frozen) {
        if (!compatible(ready, frozen)) {
            clear(); return null;
        }
        var next = new Key(frozen, ready.generation(), ready.decoderRevision(), ready.encodingName());
        if (next.equals(key)) return result;
        clear(); key = next;
        if (!(ready.source() instanceof ByteIndexedLineSource indexed) || frozen.lineByteOffsets().isEmpty()) return null;
        operation = new StorageOperation(StorageOperation.Phase.STAGING);
        var work = operation;
        Runnable signal = wakeup;
        worker.submit(() -> {
            try {
                work.checkCancelled();
                var position = indexed.positionAtByteOffset(frozen.lineByteOffsets().getFirst(), work);
                if (position == null) return null;
                long end = indexed.lineStartByteOffset(position.line(), work);
                if (end > frozen.observedBytes()) return null;
                // A clipped tail starts inside its physical line. Leave that missing fragment as a gap.
                return new DocumentReadyRange(ImmutableLineSources.slice(ready.source(), 0, position.line()),
                    end, frozen.observedBytes(), ready.encodingName(), ready.generation(), ready.decoderRevision(), false);
            } finally { signal.run(); }
        }, receipt -> {
            if (next.equals(key) && receipt.succeeded()) result = receipt.value();
            wakeup.run();
        });
        return null;
    }

    void clear() {
        if (operation != null) operation.requestCancellation();
        worker.cancelRead(); operation = null; key = null; result = null;
    }
    @Override public void close() { clear(); worker.close(0); }
}
