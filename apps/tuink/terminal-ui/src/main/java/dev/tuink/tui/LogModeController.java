package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.workbench.jvm.files.FollowedFile;
import dev.tuink.workbench.log.LogSnapshotState;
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
    private record Verified(Prepared prepared, LogFrame frame, boolean replacedPrefix) implements PreparationResult {}
    record ExitFailure(String message, NoSuchFileException missingAtPoll, boolean incompleteCharacter) implements PreparationResult {
        static ExitFailure refusal(String message) { return new ExitFailure(message, null, false); }
        static ExitFailure read(Throwable cause) {
            return new ExitFailure(cause.getMessage(), null, cause instanceof IncompleteLogCharacterException);
        }
        static ExitFailure missing(NoSuchFileException cause) { return new ExitFailure(pollMessage(cause), cause, false); }
    }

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
    private ExitFailure admissionFailure;
    final TextField query = new TextField(TextField.PastePolicy.PRESERVE_TABS);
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
    private int retryDelayMs;
    private static final int MAX_RETRY_MS = 2000;
    private boolean awaitingInitialPreparation;
    private boolean verifying;
    private boolean admitting;
    private boolean closed;
    boolean searchOpen;
    boolean history;
    private final LogSnapshotState snapshot = new LogSnapshotState();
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
        // A prompt or a pending read leaves the current view intact until a page is displayed.
        browser = new LogBrowser(wakeup, () -> { ranges.pause(); view.pause(); });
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
        if (!snapshot.liveAvailable() && !browser.browsing()) return TabContent.UNAVAILABLE;
        return activeRanges().content(browser.window());
    }

    void adoptOpening(dev.tuink.editor.session.document.PreparedDocumentOpen.LogOpening opening) {
        reader = opening.reader();
        browser.attach(reader);
        awaitingInitialPreparation = true;
        adoptPoll(opening.firstFrame());
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes) {
        preparedBase(loaded, generation, bytes, prepareContext == null ? null : prepareContext.readyRange());
    }

    void preparedBase(DocumentLoad loaded, long generation, long bytes, DocumentReadyRange supplied) {
        awaitingInitialPreparation = false;
        if (stale(generation)) return;
        if (view.latest() != null && generation > view.latest().generation()) refreshNow();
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
            if (sizeLimited() && verifying) {
                rejectExit(ExitFailure.refusal(blocked.message()));
                cancelExit();
            }
            ranges.historyBlocked(generation);
        }
        wakeup.run();
    }

    void admissionFailed(String message) {
        admissionFailure = ExitFailure.refusal(message);
        rejectExit(admissionFailure);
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
    private enum Retry {
        NONE(""), TAIL("F5 — повтор чтения"), HISTORY("F5 — повтор подготовки"), VERIFY("F5 — повтор проверки");
        final String label;
        Retry(String label) { this.label = label; }
    }

    private Retry retryAction() {
        if (closed || searchOpen || exiting() || browser.promptingOrReading()) return Retry.NONE;
        if (snapshot.needsVerification() && !sizeLimited()) return Retry.VERIFY;
        if (retryDelayMs > 0) return Retry.TAIL;
        return blocked != null && blocked.retryable() ? Retry.HISTORY : Retry.NONE;
    }

    boolean canRetry() { return retryAction() != Retry.NONE; }

    String status(String primary) {
        if (exiting()) primary = UiSymbols.label(verifying && publishEditor == null
            ? "Проверка лога · только чтение" : "Подготовка редактора · только чтение");
        primary = browser.status(primary, searchOpen);
        String separator = UiSymbols.label(" · ");
        if (!snapshot.liveAvailable()) primary += separator + snapshot.problem();
        if (admissionFailure != null && (snapshot.liveAvailable() || !admissionFailure.incompleteCharacter()))
            primary += separator + admissionFailure.message();
        var retry = retryAction();
        if (retry != Retry.NONE) primary += separator + UiSymbols.label(retry.label);
        if (sizeLimited()) {
            if (browser.browsing() || browser.promptingOrReading()) return primary;
            return primary + separator + (searchOpen ? "поиск по доступной части" : "частичная история");
        }
        if (blocked != null) primary += separator + blocked.message();
        return primary;
    }

    String sizeNotice() {
        long bytes = blocked.sizeLimit();
        String limit = (bytes % (1L << 30)) == 0 ? (bytes >> 30) + " ГиБ" : bytes + " Б";
        String keys = browser.available() ? " · Ctrl+L байт/% · Ctrl+T поиск" : "";
        return UiSymbols.label("Лог · только чтение" + keys + " · лимит редактирования ") + limit;
    }

    private static String pollMessage(Throwable failure) {
        return failure instanceof NoSuchFileException missing ? "Log file missing: " + missing.getFile()
            : failure.getMessage();
    }

    private void pollFailed(Throwable failure, long started, int intervalMs) {
        boolean missing = failure instanceof NoSuchFileException;
        snapshot.pollFailed(pollMessage(failure), missing);
        // A missing path is cheap to check. A damaged window can require a full bounded reread.
        retryDelayMs = missing ? intervalMs : Math.max(intervalMs, Math.min(MAX_RETRY_MS, retryDelayMs * 2));
        if (nextPoll != 0) nextPoll = started + retryDelayMs * 1_000_000L;
        wakeup.run();
    }

    private void adoptPoll(LogFrame frame) {
        retryDelayMs = 0;
        String problem = snapshot.problem();
        snapshot.polled(frame);
        if (blocked != null && frame.generation() > blocked.generation()) clearBlock();
        var previous = view.latest();
        if (previous != null && frame.generation() > previous.generation()) {
            admissionFailure = null;
            nextHistory = 0;
        } else if (admissionFailure != null && admissionFailure.incompleteCharacter() && previous != null
                && frame.endByteOffset() > previous.endByteOffset() && frame.endByteOffset() == frame.observedBytes()) {
            admissionFailure = null;
        }
        boolean changed = view.adopt(frame) | ranges.adoptLive(frame);
        if (changed || !Objects.equals(problem, snapshot.problem())) wakeup.run();
    }

    void cancelExit() {
        verifying = false;
        publishEditor = null;
        exitFailure = null;
        wakeup.run();
    }

    void disable(Consumer<DocumentLoad> publish) {
        disable(publish, null);
    }

    void disable(Consumer<DocumentLoad> publish, Consumer<ExitFailure> failure) {
        if (closed || exiting() || sizeLimited()) return;
        publishEditor = Objects.requireNonNull(publish);
        exitFailure = failure;
        requestVerification();
    }

    private void requestVerification() {
        admissionFailure = null;
        verifying = true;
        searchOpen = false;
        view.cancelDrag();
        nextPoll = 0;
        wakeup.run();
    }

    boolean exiting() { return verifying || admitting; }
    boolean baseReady() { return base != null; }

    /** A missing file can leave a complete draft, never a partial tail or a previous generation. */
    DocumentLoad lastCompleteDraft() {
        return blocked == null && snapshot.canRecoverDraft(view.latest(), baseRange) ? base.loaded() : null;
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
        if (!snapshot.liveAvailable()) return snapshot.problem();
        if (sizeLimited()) return "Log exceeds the editing limit";
        return blocked == null ? null : Objects.requireNonNullElse(blocked.message(), "Cannot prepare log history");
    }

    boolean previewBehind() {
        var latest = view.latest();
        return base == null || latest != null && (latest.generation() != base.generation()
            || latest.observedBytes() > base.bytes());
    }
    void onPreparedBase(Consumer<DocumentLoad> publish) { publishBase = Objects.requireNonNull(publish); }
    String failure() {
        if (!snapshot.liveAvailable()) return snapshot.problem();
        if (blocked != null && blocked.retryable()) return blocked.message();
        return admissionFailure == null ? null : admissionFailure.message();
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
        browser.collect(snapshot.liveAvailable() ? view.latest() : null, snapshot.prefixRevision());
        if (ranges.collect() | search.collect() | projection.collect()) wakeup.run();
        if (searchOpen) search.update(activeRanges().searchAvailable(), query.text(), search.options());
        search.tick();
        if (!verifying && prepareContext != null && adoptProgress(prepareContext.preview(), prepareContext.readyRange()))
            wakeup.run();
        if (closed) return;
        if (admitting) return;
        if (reader == null && !tail.busy() && now >= nextPoll) {
            if (!(resource.storage() instanceof LogDocumentStorage logs)) {
                snapshot.pollFailed("Это хранилище не поддерживает режим лога", false);
                nextPoll = now + 1_000_000_000L;
                return;
            }
            nextPoll = now + intervalMs * 1_000_000L;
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
                    adoptPoll(completion.value().frame());
                } else pollFailed(completion.failure(), now, intervalMs);
            }, abandoned -> closeReader(abandoned.reader()));
            return;
        }
        if (reader == null) return;
        if (verifying) {
            if (!tail.busy() && !preparation.busy() && !awaitingInitialPreparation) prepareEditor(true);
        } else {
            if (nanosUntilHistory(now) == 0L) {
                if (base != null) nextHistory = now + 500_000_000L;
                prepareEditor(false);
            }
            if (!tail.busy() && now >= nextPoll) {
                nextPoll = now + intervalMs * 1_000_000L;
                pollOperation = new StorageOperation(StorageOperation.Phase.STAGING);
                var operation = pollOperation;
                LogTailReader detached = reader;
                tail.submit(() -> detached.poll(operation), completion -> {
                    if (completion.succeeded()) adoptPoll(completion.value());
                    else pollFailed(completion.failure(), now, intervalMs);
                });
            }
        }
    }

    private long nanosUntilHistory(long now) {
        if (reader == null || admitting || verifying || blocked != null || snapshot.needsVerification()
            || preparation.busy() || awaitingInitialPreparation) return -1L;
        var latest = view.latest();
        if (latest == null) return -1L;
        if (base == null || latest.generation() > base.generation()) return 0L;
        if (latest.generation() != base.generation() || latest.endByteOffset() <= base.bytes()) return -1L;
        return nextHistory == 0L ? 0L : Math.max(0L, nextHistory - now);
    }

    private void prepareEditor(boolean verify) {
        LogTailReader detached = reader;
        boolean recapture = snapshot.needsVerification();
        Prepared previous = recapture ? null : base;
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
            if (verify) {
                // Only absence at the first poll allows recovery. A later failure can follow
                // a new observation that the previous snapshot no longer covers.
                try { latest = detached.poll(operation); }
                catch (NoSuchFileException missing) { return ExitFailure.missing(missing); }
                catch (IOException failed) { return ExitFailure.read(failed); }
            }
            context.generation(latest.generation());
            boolean resume = previous != null && latest.generation() == previous.generation();
            if (verify || resume) {
                if (resume && previousRange != null) context.resumeDecoding(previousRange);
                DocumentLoad prior = resume ? previous.loaded() : null;
                DocumentLoad loaded = verify ? detached.prepareForEditing(prior, mode, context)
                    : detached.extend(prior, mode, context);
                long bytes = context.readyRange() == null ? latest.endByteOffset() : context.readyRange().readyBytes();
                var prepared = new Prepared(loaded, context.readyRange() == null ? context.generation()
                    : context.readyRange().generation(), bytes);
                if (!verify) return prepared;
                boolean replaced = recapture || !detached.retainsPrefix(latest);
                return new Verified(prepared, replaced ? detached.poll(operation) : latest, replaced);
            }
            detached.preview(context);
            try (FrozenLogSnapshot frozen = detached.freeze(operation)) {
                context.generation(frozen.generation());
                DocumentLoad loaded = frozen.prepare(mode, context);
                return new Prepared(loaded, frozen.generation(), frozen.byteCount());
            }
        }, completion -> {
            if (verify) prepareContext = null;
            if (completion.value() instanceof Verified checked) {
                adoptPoll(checked.frame());
                snapshot.verified(checked.prepared().generation(), checked.replacedPrefix());
                acceptPreparation(checked.prepared(), context.readyRange(), true);
            } else if (completion.value() instanceof Prepared prepared) {
                acceptPreparation(prepared, context.readyRange(), false);
            } else if (completion.value() instanceof ExitFailure poll) {
                // Only the poll owns this warning. The same frame can confirm that the path is back.
                snapshot.pollFailed(poll.message(), poll.missingAtPoll() != null);
                rejectExit(poll);
                cancelExit();
            } else if (verify && !(completion.failure() instanceof DocumentSizeLimitException)) {
                var failure = ExitFailure.read(completion.failure());
                if (failure.incompleteCharacter()) {
                    snapshot.pollFailed(failure.message(), false);
                    admissionFailure = failure;
                } else snapshot.verificationFailed(context.generation(), failure.message());
                rejectExit(failure);
                cancelExit();
            } else {
                preparationFailed(context.generation(), completion.failure());
                if (verify && verifying) cancelExit();
            }
            wakeup.run();
        });
    }

    private void acceptPreparation(Prepared result, DocumentReadyRange ready, boolean verified) {
        if (stale(result.generation())) {
            prepareContext = null;
            return;
        }
        boolean first = base == null;
        preparedBase(result.loaded(), result.generation(), result.bytes(), ready);
        if (verified) {
            verifying = false;
            Consumer<DocumentLoad> publish = publishEditor;
            publishEditor = null;
            if (publish != null) {
                publish.accept(base.loaded());
                return;
            }
        }
        if (first) publishBase.accept(base.loaded());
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
    void retry() {
        switch (retryAction()) {
            case NONE -> { return; }
            case VERIFY -> { requestVerification(); return; }
            case TAIL -> refreshNow();
            case HISTORY -> clearBlock();
        }
        wakeup.run();
    }

    long nanosUntilWakeup(long now) {
        if (closed) return -1;
        if (tail.busy() || preparation.busy() || awaitingInitialPreparation || verifying) return 20_000_000L;
        long deadline = Math.max(0, nextPoll - now);
        deadline = TerminalEditorApp.earlierDeadline(deadline, nanosUntilHistory(now));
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
