package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.workbench.jvm.files.FollowedFile;
import dev.tuiframe.widget.TextField;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.*;
import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.util.Objects;
import java.util.function.Consumer;

/** One view's live reader and immutable editor preparation; all provider work stays on workers. */
final class LogModeController implements AutoCloseable {
    private record Opened(LogTailReader reader, LogFrame frame) {}
    private sealed interface PreparationResult {}
    private record Prepared(DocumentLoad loaded, long generation, long bytes) implements PreparationResult {}
    record ExitFailure(String message, NoSuchFileException missingAtPoll) implements PreparationResult {}

    final LogTailView view = new LogTailView();
    final LogBrowser browser;
    final OpeningPreviewView ranges = new OpeningPreviewView();
    final PartialSearchController search = new PartialSearchController();
    final SearchHitProjection projection = new SearchHitProjection();
    private DocumentOpenContext prepareContext;
    private DocumentReadyRange baseRange;
    private DocumentId previewId;
    private long previewRevision;
    private FrozenDocumentSource previewSource;
    private long nextHistory;
    private record HistoryBlock(long generation, String message, long sizeLimit) {
        boolean retryable() { return sizeLimit == 0; }
    }
    private HistoryBlock blocked;
    private String admissionFailure;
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
    boolean searchOpen;
    boolean history;
    private String readerFailure;
    private Consumer<DocumentLoad> publishEditor;
    private Consumer<ExitFailure> exitFailure;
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
        browser = new LogBrowser(wakeup);
        this.tail = tail; this.preparation = preparation;
        ranges.logMode(); ranges.wakeup(wakeup); search.wakeup(wakeup); projection.wakeup(wakeup);
    }

    /** A new path starts a new reader lifetime, including navigation and pending searches. */
    LogModeController relocated(DocumentResource destination) {
        return new LogModeController(destination, mode, resourceMode, wakeup);
    }

    FollowedFile followedFile() {
        return new FollowedFile(resource, mode, resourceMode);
    }

    OpeningPreviewView activeRanges() { return browser.viewOr(ranges); }

    /** A deliberately opened byte window remains searchable as a labelled snapshot. */
    TabContent searchContent() {
        if (readerFailure != null && !browser.browsing()) return TabContent.UNAVAILABLE;
        return activeRanges().content(browser.window());
    }

    void adoptOpening(dev.tuink.editor.session.document.PreparedDocumentOpen.LogOpening opening) {
        reader = opening.reader();
        browser.attach(reader);
        view.adopt(opening.firstFrame());
        ranges.adoptLive(opening.firstFrame());
        awaitingInitialPreparation = true;
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes) {
        preparedBase(loaded, generation, bytes, prepareContext == null ? null : prepareContext.readyRange());
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes, DocumentReadyRange supplied) {
        awaitingInitialPreparation = false;
        if (stale(generation)) return;
        base = new Prepared(loaded, generation, bytes);
        previewSource = null;
        if (blocked != null) clearBlock();
        var source = dev.tuink.editor.document.ImmutableLineSources.sourceOfStrings(loaded.lines());
        if (source == null) source = dev.tuink.editor.document.ImmutableLineSources.fromStringBacked(loaded.lines());
        baseRange = supplied != null && supplied.complete() && supplied.readyBytes() == bytes && supplied.generation() == generation ? supplied
            : new DocumentReadyRange(source, bytes, bytes, loaded.metadata().charset().name(), Math.max(1, generation), 1, true);
        ranges.adoptReady(baseRange);
        wakeup.run();
    }

    boolean stale(long generation) {
        return view.latest() != null && generation < view.latest().generation();
    }

    void abandonOpening() {
        awaitingInitialPreparation = false;
        wakeup.run();
    }

    void preparationFailed(long generation, Throwable cause) {
        awaitingInitialPreparation = false;
        long limit = 0;
        if (cause instanceof DocumentSizeLimitException size) {
            limit = size.limitBytes();
            if (size.generation() > 0) generation = size.generation();
        }
        if (!stale(generation)) {
            blocked = new HistoryBlock(generation, cause.getMessage(), limit);
            if (sizeLimited() && exiting) {
                rejectExit(new ExitFailure(blocked.message(), null));
                cancelExit();
            }
            ranges.historyBlocked(generation);
        }
        wakeup.run();
    }

    void admissionFailed(String message) {
        admissionFailed(new ExitFailure(message, null));
    }

    private void admissionFailed(ExitFailure failure) {
        admissionFailure = failure.message();
        rejectExit(failure);
        wakeup.run();
    }

    private void rejectExit(ExitFailure failure) {
        var recipient = exitFailure;
        exitFailure = null;
        if (recipient != null) recipient.accept(failure);
    }

    private void clearBlock() {
        blocked = null;
        ranges.historyBlocked(-1);
        nextHistory = 0;
    }

    boolean sizeLimited() { return blocked != null && !blocked.retryable(); }
    boolean canRetry() {
        return blocked != null && blocked.retryable() && !searchOpen && !exiting()
            && !browser.promptingOrReading();
    }

    String status(String primary) {
        primary = browser.status(primary, searchOpen);
        String separator = UiSymbols.label(" · ");
        if (readerFailure != null) primary += separator + readerFailure;
        if (admissionFailure != null) primary += separator + admissionFailure;
        if (sizeLimited()) {
            if (browser.browsing() || browser.promptingOrReading()) return primary;
            return primary + separator + (searchOpen ? "поиск по доступной части" : "частичная история");
        }
        if (blocked != null) {
            if (canRetry()) primary += separator + UiSymbols.label("F5 — повтор подготовки");
            primary += separator + blocked.message();
        }
        return primary;
    }

    String sizeNotice() {
        long bytes = blocked.sizeLimit();
        String limit = (bytes % (1L << 30)) == 0 ? (bytes >> 30) + " ГиБ" : bytes + " Б";
        String keys = browser.available() ? " · Ctrl+L байт/% · Ctrl+T поиск" : "";
        return UiSymbols.label("Лог · только чтение" + keys + " · лимит редактирования ") + limit;
    }

    private void trackGeneration(LogFrame frame) {
        if (blocked != null && frame.generation() > blocked.generation()) clearBlock();
        if (view.latest() != null && frame.generation() > view.latest().generation()) {
            admissionFailure = null;
            nextHistory = 0;
        }
    }

    void cancelExit() {
        exiting = false;
        publishEditor = null;
        exitFailure = null;
        wakeup.run();
    }

    void disable(Consumer<DocumentLoad> publish) {
        disable(publish, null);
    }

    void disable(Consumer<DocumentLoad> publish, Consumer<ExitFailure> failure) {
        if (closed || exiting() || sizeLimited()) return;
        admissionFailure = null;
        exiting = true;
        searchOpen = false;
        view.cancelDrag();
        publishEditor = Objects.requireNonNull(publish);
        exitFailure = failure;
        nextPoll = 0;
        wakeup.run();
    }

    boolean exiting() { return exiting || admitting; }
    boolean baseReady() { return base != null; }

    /** A missing file can leave a complete draft, never a partial tail or a previous generation. */
    DocumentLoad lastCompleteDraft() {
        var latest = view.latest();
        if (base == null || latest == null || blocked != null || latest.generation() != base.generation()
            || latest.observedBytes() > base.bytes() || latest.moreAvailable()
            || AvailableText.incompatibleEncoding(baseRange.encodingName(), latest.encodingName())) return null;
        return base.loaded();
    }

    /** Rendering never authorizes saving. Only the verified exit can publish an editable binding. */
    FrozenDocumentSource previewSource() {
        if (base == null || stale(base.generation()) || previewProblem() != null) return null;
        var latest = view.latest();
        if (latest != null && AvailableText.incompatibleEncoding(baseRange.encodingName(), latest.encodingName())) return null;
        if (previewSource == null) {
            if (previewId == null) previewId = new DocumentId(java.util.UUID.randomUUID().toString());
            var prepared = TabContent.capture(previewId, ++previewRevision, AvailableText.capture(null, baseRange, null));
            previewSource = new FrozenDocumentSource(prepared.snapshot(), base.loaded().metadata(), ResourceBinding.unbound(), mode);
        }
        return previewSource;
    }

    String previewProblem() {
        if (readerFailure != null) return readerFailure;
        if (sizeLimited()) return "Log exceeds the editing limit";
        return blocked == null ? null : Objects.requireNonNullElse(blocked.message(), "Cannot prepare log history");
    }

    boolean previewBehind() {
        var latest = view.latest();
        return base == null || latest != null && (latest.generation() != base.generation()
            || latest.endByteOffset() > base.bytes());
    }
    void onPreparedBase(Consumer<DocumentLoad> publish) { publishBase = Objects.requireNonNull(publish); }
    String failure() {
        if (readerFailure != null) return readerFailure;
        return blocked != null && blocked.retryable() ? blocked.message() : admissionFailure;
    }
    boolean busy() { return tail.busy() || preparation.busy() || awaitingInitialPreparation; }

    boolean adoptProgress(DocumentOpenPreview preview, DocumentReadyRange ready) {
        boolean changed = preview != null && !stale(preview.sourceGeneration()) && ranges.adopt(preview);
        if (ready != null && !stale(ready.generation())) changed |= ranges.adoptReady(ready);
        return changed;
    }

    void tick(long now, int intervalMs) {
        if (closed) return;
        tail.collect();
        if (closed) return;
        preparation.collect();
        browser.collect(readerFailure == null ? view.latest() : null);
        if (ranges.collect() | search.collect() | projection.collect()) wakeup.run();
        if (searchOpen) search.update(activeRanges().searchAvailable(), query.text(), search.options());
        search.tick();
        if (prepareContext != null && adoptProgress(prepareContext.preview(), prepareContext.readyRange())) wakeup.run();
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
                    browser.attach(reader);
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
            if (latest != null && blocked == null && !preparation.busy() && !awaitingInitialPreparation
                && (base == null || latest.generation() > base.generation()
                    || latest.generation() == base.generation() && latest.endByteOffset() > base.bytes() && now >= nextHistory)) {
                if (base != null) nextHistory = now + 500_000_000L;
                prepareEditor(false);
            }
            if (!tail.busy() && now >= nextPoll) {
                nextPoll = now + intervalMs * 1_000_000L;
                pollOperation = new StorageOperation(StorageOperation.Phase.STAGING);
                var operation = pollOperation;
                LogTailReader detached = reader;
                tail.submit(() -> detached.poll(operation), completion -> {
                    if (completion.succeeded()) {
                        trackGeneration(completion.value());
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
        context.generation(observed.generation());
        DocumentReadyRange previousRange = baseRange;
        preparation.<PreparationResult>submit(() -> {
            LogFrame latest = observed;
            if (forExit) {
                // Only absence at the first poll allows recovery. A later failure can follow
                // a new observation that the previous snapshot no longer covers.
                try { latest = detached.poll(operation); }
                catch (NoSuchFileException missing) { return new ExitFailure(missing.getMessage(), missing); }
            }
            context.generation(latest.generation());
            if (previous != null && latest.generation() == previous.generation()) {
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
            if (completion.value() instanceof Prepared result) {
                boolean first = base == null;
                if (stale(result.generation())) {
                    prepareContext = null;
                    wakeup.run();
                    return;
                }
                preparedBase(result.loaded(), result.generation(), result.bytes());
                if (forExit && !closed && exiting) {
                    exiting = false;
                    Consumer<DocumentLoad> publish = publishEditor;
                    publishEditor = null;
                    publish.accept(base.loaded());
                } else if (!forExit && first) publishBase.accept(base.loaded());
            } else {
                if (completion.value() instanceof ExitFailure failure) admissionFailed(failure);
                else if (forExit && !(completion.failure() instanceof DocumentSizeLimitException))
                    admissionFailed(completion.failure().getMessage());
                else preparationFailed(context.generation(), completion.failure());
                if (forExit && exiting) cancelExit();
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
            else admissionFailed(completion.failure().getMessage());
            wakeup.run();
        });
    }

    void refreshNow() { nextPoll = 0; }
    void retryHistory() {
        if (!canRetry()) return;
        clearBlock();
        wakeup.run();
    }

    long nanosUntilWakeup(long now) {
        if (closed) return -1;
        if (tail.busy() || preparation.busy() || awaitingInitialPreparation || exiting) return 20_000_000L;
        long deadline = Math.max(0, nextPoll - now);
        deadline = TerminalEditorApp.earlierDeadline(deadline, search.nanosUntilWakeup(now));
        if (browser.busy() || ranges.busy() || ranges.pendingSearchWork() || projection.busy())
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
        reader = null; base = null; baseRange = null; previewSource = null;
        prepareContext = null; publishEditor = null; exitFailure = null;
        browser.close(); ranges.close(); search.close(); projection.close();
        tail.close();
        preparation.close();
    }

    private static void closeReader(LogTailReader reader) {
        try { reader.close(); } catch (IOException ignored) { }
    }
}
