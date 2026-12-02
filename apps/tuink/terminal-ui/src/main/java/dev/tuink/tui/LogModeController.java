package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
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
    final OpeningPreviewView ranges = new OpeningPreviewView();
    final PartialSearchController search = new PartialSearchController();
    final SearchHitProjection projection = new SearchHitProjection();
    private DocumentOpenContext prepareContext;
    private DocumentReadyRange baseRange;
    private long nextHistory;
    private long failedHistoryGeneration = -1;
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
        ranges.logMode(); ranges.wakeup(wakeup); search.wakeup(wakeup); projection.wakeup(wakeup);
    }

    void adoptOpening(dev.tuink.editor.session.document.PreparedDocumentOpen.LogOpening opening) {
        reader = opening.reader();
        view.adopt(opening.firstFrame());
        ranges.adoptLive(opening.firstFrame());
        awaitingInitialPreparation = true;
        initialPreparationRequested = true;
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes) {
        preparedBase(loaded, generation, bytes, prepareContext == null ? null : prepareContext.readyRange());
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes, DocumentReadyRange supplied) {
        base = new Prepared(loaded, generation, bytes);
        failedHistoryGeneration = -1;
        var source = dev.tuink.editor.document.ImmutableLineSources.sourceOfStrings(loaded.lines());
        if (source == null) source = dev.tuink.editor.document.ImmutableLineSources.fromStringBacked(loaded.lines());
        baseRange = supplied != null && supplied.complete() && supplied.readyBytes() == bytes && supplied.generation() == generation ? supplied
            : new DocumentReadyRange(source, bytes, bytes, loaded.metadata().charset().name(), Math.max(1, generation), 1, true);
        ranges.adoptReady(baseRange);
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
        if (ranges.collect() | search.collect() | projection.collect()) wakeup.run();
        if (searchOpen) search.update(ranges.searchAvailable(), query.text(), search.options());
        search.tick();
        if (prepareContext != null) {
            if (ranges.adopt(prepareContext.preview()) | ranges.adoptReady(prepareContext.readyRange())) wakeup.run();
        }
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
                    ranges.adoptLive(completion.value().frame());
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
            var latest = view.latest();
            if (base != null && latest != null && !preparation.busy() && !awaitingInitialPreparation && now >= nextHistory
                && latest.generation() != failedHistoryGeneration
                && (latest.generation() != base.generation() || latest.endByteOffset() > base.bytes())) {
                nextHistory = now + 500_000_000L; prepareEditor(false);
            }
            if (base == null && latest != null && failedHistoryGeneration > 0 && latest.generation() != failedHistoryGeneration)
                initialPreparationRequested = false;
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
                        boolean changed = view.adopt(completion.value()) | ranges.adoptLive(completion.value());
                        changed |= readerFailure != null;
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
        prepareContext = new DocumentOpenContext(resourceMode, operation, true);
        prepareContext.previewPolicy(DocumentPreviewPolicy.LOG);
        var context = prepareContext;
        LogFrame observed = view.latest();
        DocumentReadyRange previousRange = baseRange;
        preparation.submit(() -> {
            LogFrame frame = forExit ? detached.poll(operation) : null;
            LogFrame latest = frame == null ? observed : frame;
            if (previous != null && latest.generation() == previous.generation()) {
                context.generation(previous.generation());
                if (previousRange != null) context.resumeDecoding(previousRange);
                DocumentLoad loaded = forExit ? detached.prepareForEditing(previous.loaded(), mode, context)
                    : detached.extend(previous.loaded(), mode, context);
                long bytes = context.readyRange() == null ? latest.endByteOffset() : context.readyRange().readyBytes();
                return new Prepared(loaded, context.readyRange() == null ? previous.generation()
                    : context.readyRange().generation(), bytes);
            }
            detached.preview(context);
            try (FrozenLogSnapshot frozen = detached.freeze(operation)) {
                context.generation(frozen.generation());
                DocumentLoad loaded = frozen.prepare(mode, context);
                return new Prepared(loaded, frozen.generation(), frozen.byteCount());
            }
        }, completion -> {
            if (completion.succeeded()) {
                boolean first = base == null;
                base = completion.value();
                preparedBase(base.loaded(), base.generation(), base.bytes());
                preparationFailure = null;
                if (forExit && !closed && exiting) {
                    exiting = false;
                    Consumer<DocumentLoad> publish = publishEditor;
                    publishEditor = null;
                    publish.accept(base.loaded());
                } else if (!forExit && first) publishBase.accept(base.loaded());
            } else {
                preparationFailure = "Подготовка редактора: " + completion.failure().getMessage();
                if (!forExit) failedHistoryGeneration = context.generation();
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
    void retryHistory() {
        failedHistoryGeneration = -1; nextHistory = 0; preparationFailure = null;
        if (base == null) initialPreparationRequested = false;
        wakeup.run();
    }

    long nanosUntilWakeup(long now) {
        if (closed) return -1;
        if (tail.busy() || preparation.busy() || awaitingInitialPreparation || exiting) return 20_000_000L;
        long deadline = Math.max(0, nextPoll - now);
        deadline = TerminalEditorApp.earlierDeadline(deadline, search.nanosUntilWakeup(now));
        if (ranges.busy() || ranges.pendingSearchWork() || projection.busy())
            deadline = TerminalEditorApp.earlierDeadline(deadline, 20_000_000L);
        return deadline;
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        if (pollOperation != null) pollOperation.requestCancellation();
        if (prepareOperation != null) prepareOperation.requestCancellation();
        tail.cancelRead();
        preparation.cancelRead();
        if (reader != null) tail.dispose(reader, LogModeController::closeReader);
        reader = null; base = null; baseRange = null; prepareContext = null; publishEditor = null;
        ranges.close(); search.close(); projection.close();
        tail.close();
        preparation.close();
    }

    private static void closeReader(LogTailReader reader) {
        try { reader.close(); } catch (IOException ignored) { }
    }
}
