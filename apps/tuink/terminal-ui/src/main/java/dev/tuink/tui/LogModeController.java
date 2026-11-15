package dev.tuink.tui;

import dev.tuiframe.widget.TextField;
import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.*;
import java.io.IOException;
import java.util.Objects;
import java.util.function.Consumer;

/** One view's live reader and immutable editor preparation; all provider work stays on workers. */
final class LogModeController implements AutoCloseable {
    private record Opened(LogTailReader reader, LogFrame frame) {}
    private record Prepared(DocumentLoad loaded, long generation, long bytes) {}

    final LogTailView view = new LogTailView();
    final TextField query = new TextField();
    final DocumentResource resource;
    private final DocumentOpenMode mode;
    private final ResourceMode resourceMode;
    private final Runnable wakeup;
    private final DocumentIoController tail;
    private final DocumentIoController preparation;
    private LogTailReader reader;
    private StorageOperation pollOperation;
    private StorageOperation prepareOperation;
    private Prepared base;
    private long nextPoll;
    private boolean awaitingInitialPreparation;
    private boolean exiting;
    private boolean admitting;
    private boolean closed;
    private boolean initialPreparationRequested;
    boolean searchOpen;
    boolean history;
    dev.tuiframe.geometry.Rect disableBounds = new dev.tuiframe.geometry.Rect(0, 0, 0, 0);
    private String readerFailure;
    private String preparationFailure;
    private Consumer<DocumentLoad> publishEditor;
    private Consumer<DocumentLoad> publishBase = ignored -> {};

    LogModeController(DocumentResource resource, DocumentOpenMode mode, ResourceMode resourceMode, Runnable wakeup) {
        this(resource, mode, resourceMode, wakeup, new DocumentIoController(), new DocumentIoController());
    }

    LogModeController(DocumentResource resource, DocumentOpenMode mode, ResourceMode resourceMode, Runnable wakeup,
                      DocumentIoController tail, DocumentIoController preparation) {
        this.resource = Objects.requireNonNull(resource);
        this.mode = Objects.requireNonNull(mode);
        this.resourceMode = Objects.requireNonNull(resourceMode);
        this.wakeup = Objects.requireNonNull(wakeup);
        this.tail = tail; this.preparation = preparation;
    }

    void adoptOpening(dev.tuink.editor.session.document.PreparedDocumentOpen.LogOpening opening) {
        reader = opening.reader();
        view.adopt(opening.firstFrame());
        awaitingInitialPreparation = true;
        initialPreparationRequested = true;
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes) {
        base = new Prepared(loaded, generation, bytes);
        awaitingInitialPreparation = false;
        wakeup.run();
    }

    void preparationFailed(String message) {
        awaitingInitialPreparation = false;
        preparationFailure = "Подготовка редактора: " + message;
        wakeup.run();
    }

    void disable(Consumer<DocumentLoad> publish) {
        if (closed || exiting) return;
        exiting = true;
        searchOpen = false;
        view.cancelDrag();
        publishEditor = Objects.requireNonNull(publish);
        nextPoll = 0;
        wakeup.run();
    }

    boolean exiting() { return exiting || admitting; }
    boolean baseReady() { return base != null; }
    void onPreparedBase(Consumer<DocumentLoad> publish) { publishBase = Objects.requireNonNull(publish); }
    String failure() { return preparationFailure != null ? preparationFailure : readerFailure; }
    boolean busy() { return tail.busy() || preparation.busy() || awaitingInitialPreparation; }

    void tick(long now, int intervalMs) {
        if (closed) return;
        tail.collect();
        if (closed) return;
        preparation.collect();
        if (closed) return;
        if (admitting) return;
        if (reader == null && !tail.busy() && now >= nextPoll) {
            if (!(resource.storage() instanceof LogDocumentStorage logs)) {
                readerFailure = "Это хранилище не поддерживает режим лога";
                nextPoll = now + 1_000_000_000L;
                return;
            }
            pollOperation = new StorageOperation(StorageOperation.Phase.STAGING);
            var operation = pollOperation;
            tail.submit(() -> {
                LogTailReader opened = logs.openLog(resource, LogReadOptions.DEFAULT.withOpenMode(mode), operation);
                try { return new Opened(opened, opened.poll(operation)); }
                catch (IOException | RuntimeException | Error failed) {
                    try { opened.close(); } catch (IOException close) { failed.addSuppressed(close); }
                    throw failed;
                }
            }, completion -> {
                if (completion.succeeded()) {
                    reader = completion.value().reader();
                    view.adopt(completion.value().frame());
                    readerFailure = null;
                } else readerFailure = completion.failure().getMessage();
                nextPoll = System.nanoTime() + intervalMs * 1_000_000L;
                wakeup.run();
            }, abandoned -> closeReader(abandoned.reader()));
            return;
        }
        if (reader == null) return;
        if (exiting) {
            if (!tail.busy() && !preparation.busy() && !awaitingInitialPreparation) prepareEditor(true);
        } else {
            if (!initialPreparationRequested && !preparation.busy()) {
                initialPreparationRequested = true;
                prepareEditor(false);
            }
            if (!tail.busy() && now >= nextPoll) {
                nextPoll = now + intervalMs * 1_000_000L;
                pollOperation = new StorageOperation(StorageOperation.Phase.STAGING);
                var operation = pollOperation;
                LogTailReader detached = reader;
                tail.submit(() -> detached.poll(operation), completion -> {
                    if (completion.succeeded()) {
                        boolean changed = view.adopt(completion.value()) || readerFailure != null;
                        readerFailure = null;
                        if (changed) wakeup.run();
                    } else { readerFailure = completion.failure().getMessage(); wakeup.run(); }
                });
            }
        }
    }

    private void prepareEditor(boolean forExit) {
        LogTailReader detached = reader;
        Prepared previous = base;
        prepareOperation = new StorageOperation(StorageOperation.Phase.STAGING);
        var operation = prepareOperation;
        preparation.submit(() -> {
            LogFrame frame = forExit ? detached.poll(operation) : null;
            if (forExit && previous != null && frame.generation() == previous.generation()
                && frame.observedBytes() == previous.bytes() && !frame.moreAvailable()) return previous;
            try (FrozenLogSnapshot frozen = detached.freeze(operation)) {
                DocumentLoad loaded = frozen.prepare(mode, new DocumentOpenContext(resourceMode, operation));
                return new Prepared(loaded, frozen.generation(), frozen.byteCount());
            }
        }, completion -> {
            if (completion.succeeded()) {
                base = completion.value();
                preparationFailure = null;
                if (forExit && !closed && exiting) {
                    exiting = false;
                    Consumer<DocumentLoad> publish = publishEditor;
                    publishEditor = null;
                    publish.accept(base.loaded());
                } else if (!forExit) publishBase.accept(base.loaded());
            } else {
                preparationFailure = "Подготовка редактора: " + completion.failure().getMessage();
                if (forExit) { exiting = false; publishEditor = null; }
            }
            wakeup.run();
        });
    }

    StorageOperation.Progress progress() {
        return prepareOperation != null && preparation.busy() ? prepareOperation.snapshot() : null;
    }

    void compareForAdmission(PreparedExternalDocument prepared, DocumentLoad loaded, boolean finalAdmission,
                             Consumer<PreparedExternalDocument.Comparison> accept) {
        admitting = finalAdmission;
        prepareOperation = new StorageOperation(StorageOperation.Phase.STAGING);
        var operation = prepareOperation;
        preparation.submit(() -> prepared.compare(loaded, operation), completion -> {
            admitting = false;
            if (completion.succeeded()) accept.accept(completion.value());
            else preparationFailed(completion.failure().getMessage());
            wakeup.run();
        });
    }

    void refreshNow() { nextPoll = 0; }

    long nanosUntilWakeup(long now) {
        if (closed) return -1;
        if (tail.busy() || preparation.busy() || awaitingInitialPreparation || exiting) return 20_000_000L;
        return Math.max(0, nextPoll - now);
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (pollOperation != null) pollOperation.requestCancellation();
        if (prepareOperation != null) prepareOperation.requestCancellation();
        tail.cancelRead();
        preparation.cancelRead();
        if (reader != null) tail.dispose(reader, LogModeController::closeReader);
        reader = null;
        tail.close();
        preparation.close();
    }

    private static void closeReader(LogTailReader reader) {
        try { reader.close(); } catch (IOException ignored) { }
    }
}
