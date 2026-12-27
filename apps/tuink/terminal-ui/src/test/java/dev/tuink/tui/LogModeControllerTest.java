package dev.tuink.tui;

import dev.tuink.workbench.concurrent.DocumentIoController;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.DocumentStorage;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.editor.storage.ResourceId;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.ResourceVersion;
import dev.tuink.editor.storage.SaveAuthorization;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.SaveTarget;
import dev.tuink.editor.storage.SavedDocument;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.FrozenLogSnapshot;
import dev.tuink.editor.storage.log.LogDocumentStorage;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import dev.tuink.editor.storage.log.LogTailReader;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class LogModeControllerTest {
    private static final long LATER = Long.MAX_VALUE / 4;

    @Test void pendingHistoryRefreshWakesBeforeTheNextTailPoll() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.openAndPrepare();
            var log = fixture.controller;
            fixture.storage.reader.next = frame(1, 2, 200);
            fixture.poll();
            fixture.runPreparation();
            log.tick(0, 250);

            fixture.storage.reader.next = frame(1, 3, 300);
            log.tick(250_000_000L, 1000);
            fixture.runTail();
            log.tick(250_000_000L, 1000);
            assertTrue(fixture.preparation.isEmpty());
            assertEquals(250_000_000L, log.nanosUntilWakeup(250_000_000L));
            log.tick(500_000_000L, 1000);
            assertEquals(1, fixture.preparation.size());
            assertTrue(fixture.tail.isEmpty());
        }
    }

    @Test void failedOpeningIsScopedToItsGenerationAndSearchOwnsF5() throws Exception {
        try (var f = new Fixture()) {
            var reader = f.storage.reader;
            var log = f.controller;
            log.adoptOpening(new dev.tuink.editor.session.document.PreparedDocumentOpen.LogOpening(reader, reader.next));
            log.preparationFailed(1, new IOException("unavailable"));
            assertTrue(log.status("live").contains("F5"));
            log.searchOpen = true;
            assertFalse(log.status("search").contains("F5"));
            log.retry();
            log.tick(0, 250);
            assertTrue(f.preparation.isEmpty());
            reader.next = frame(2, 1, 24);
            f.runTail();
            log.tick(0, 250);
            assertNull(log.failure());
            assertEquals(1, f.preparation.size());
            log.preparationFailed(1, new IOException("late error"));
            assertNull(log.failure());
            f.runPreparation();
            log.tick(0, 250);
            assertTrue(log.baseReady());
        }
    }

    @Test void growthPastTheLimitKeepsHistoryWithoutRetryingOrAdmittingAnOldBase() throws Exception {
        try (var f = new Fixture()) {
            f.openAndPrepare();
            var log = f.controller;
            log.preparationFailed(1, new dev.tuink.editor.storage.DocumentSizeLimitException(10L << 30, 1));
            assertTrue(log.sizeLimited());
            assertTrue(log.baseReady());
            assertNull(log.previewSource());
            assertTrue(log.previewProblem().contains("editing limit"));
            assertFalse(log.canRetry());
            assertFalse(log.status("live").contains("F5"));
            log.retry();
            log.disable(ignored -> fail("must not publish an incomplete file"));
            log.tick(LATER, 250);
            assertTrue(f.preparation.isEmpty());
            assertFalse(log.exiting());
        }
    }

    @Test void manualEnablePreparesTheBaseOnItsOwnWorkerAndSerializesTailPolls() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.controller.tick(0, 250);
            assertEquals(1, fixture.tail.size());
            assertEquals(0, fixture.storage.opens);
            assertNull(fixture.controller.view.snapshot());
            fixture.runTail();
            assertEquals(1, fixture.storage.opens);
            assertEquals(1, fixture.storage.reader.polls);
            assertNull(fixture.controller.view.snapshot(), "A worker must not publish directly into the owner view");

            fixture.controller.tick(0, 250);
            assertSame(fixture.storage.reader.next, fixture.controller.view.snapshot());
            assertEquals(1, fixture.preparation.size());
            assertEquals(0, fixture.storage.reader.freezes);
            assertNotNull(fixture.controller.progress());
            fixture.runPreparation();
            assertEquals(1, fixture.storage.reader.freezes);
            assertEquals(1, fixture.storage.reader.prepares);
            assertEquals(1, fixture.storage.reader.captureCloses);
            fixture.controller.tick(0, 250);
            assertFalse(fixture.controller.busy());
            assertNull(fixture.controller.progress());
            var preview = fixture.controller.previewSource();
            assertSame(preview, fixture.controller.previewSource());
            assertNull(preview.binding().resource(), "A read snapshot cannot authorize a save");

            var appended = frame(1, 2, 200);
            fixture.storage.reader.next = appended;
            fixture.controller.tick(LATER, 250);
            fixture.controller.tick(LATER, 250);
            assertEquals(1, fixture.tail.size(), "Only one tail poll may be in flight");
            assertEquals(1, fixture.storage.reader.polls);
            fixture.runTail();
            assertNotSame(appended, fixture.controller.view.snapshot());
            fixture.controller.tick(LATER, 250);
            assertSame(appended, fixture.controller.view.snapshot());
            assertTrue(fixture.controller.previewBehind());
            assertSame(preview, fixture.controller.previewSource());
            assertEquals(2, fixture.storage.reader.polls);
            assertEquals(1, fixture.storage.reader.freezes, "Following must not recopy the full base on every update");
        }
    }

    @Test void recoveryRequiresTheWholeLastObservedGenerationIncludingUndecodedBytes() throws Exception {
        for (var next : List.of(frame(1, 2, 200), frame(2, 1, 100),
                new LogFrame(1, 2, 0, 100, 101, List.of("tail"), false, true, false, LogFrame.Change.APPEND))) {
            try (var fixture = new Fixture()) {
                var original = fixture.openAndPrepare();
                var log = fixture.controller;
                assertSame(original, log.lastCompleteDraft());
                fixture.storage.reader.next = next;
                log.tick(LATER, 250);
                fixture.runTail();
                log.tick(LATER, 250);
                assertSame(next, log.view.latest());
                assertNull(log.lastCompleteDraft());
                assertTrue(log.previewBehind());
            }
        }
    }

    @Test void repeatedPollFailuresBackOffUntilManualRetryOrSuccessfulRead() throws Exception {
        try (var fixture = new Fixture()) {
            var base = fixture.openAndPrepare();
            var log = fixture.controller;
            var reader = fixture.storage.reader;
            reader.pollFailure = new IOException("invalid text");
            log.refreshNow();
            long now = 0;
            for (int delay : new int[] {250, 500, 1000, 2000, 2000}) {
                log.tick(now, 250);
                fixture.runTail();
                log.tick(now, 250);
                assertTrue(log.canRetry());
                assertEquals(delay * 1_000_000L, log.nanosUntilWakeup(now));
                now += delay * 1_000_000L;
                log.tick(now - 1, 250);
                assertTrue(fixture.tail.isEmpty());
            }
            now--;
            log.searchOpen = true;
            assertFalse(log.canRetry());
            log.retry();
            log.tick(now, 250);
            assertTrue(fixture.tail.isEmpty());
            log.searchOpen = false;
            reader.pollFailure = null;
            log.retry();
            log.tick(now, 250);
            fixture.runTail();
            log.tick(now, 250);
            assertNull(log.failure());
            assertFalse(log.canRetry());
            assertEquals(250_000_000L, log.nanosUntilWakeup(now));
            assertSame(base, log.lastCompleteDraft());
            assertEquals(1, reader.freezes);
            assertEquals(0, reader.editingChecks);
        }
    }

    @Test void aMissingFileCanOnlyRecoverAfterAnUnbrokenSequenceOfSuccessfulReads() throws Exception {
        try (var fixture = new Fixture()) {
            var original = fixture.openAndPrepare();
            var reader = fixture.storage.reader;
            var log = fixture.controller;
            reader.pollFailure = new java.nio.file.NoSuchFileException("log");
            fixture.poll();
            fixture.poll();
            assertSame(original, log.lastCompleteDraft(), "simple removal keeps the last full draft");
            reader.pollFailure = new IOException("invalid text");
            fixture.poll();
            assertNull(log.lastCompleteDraft());
            reader.pollFailure = new java.nio.file.NoSuchFileException("log");
            fixture.poll();
            assertNull(log.lastCompleteDraft(), "absence cannot make a rejected read safe");

            reader.pollFailure = null;
            fixture.poll();
            assertSame(original, log.lastCompleteDraft(), "a successful poll confirms the same frame again");
            assertNull(log.previewProblem());
        }
    }

    @Test void aFailedExitPollInvalidatesTheDraftEvenBeforeTheNextBackgroundPoll() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.openAndPrepare();
            var log = fixture.controller;
            fixture.storage.reader.pollFailure = new IOException("invalid text");
            log.disable(ignored -> fail("the last poll failed"));
            log.tick(0, 250);
            fixture.runPreparation();
            log.tick(0, 250);
            assertNull(log.lastCompleteDraft());
            assertFalse(log.exiting());
        }
    }

    @Test void theSameFrameClearsAMissingPathWarningWithoutRebuildingTheDraft() throws Exception {
        try (var fixture = new Fixture()) {
            var original = fixture.openAndPrepare();
            var log = fixture.controller;
            var before = log.view.latest();
            var missing = new java.nio.file.NoSuchFileException("missing.log");
            fixture.storage.reader.pollFailure = missing;
            var refusal = new AtomicReference<LogModeController.ExitFailure>();
            log.disable(ignored -> fail("file missing"), refusal::set);
            log.tick(0, 250);
            fixture.runPreparation();
            log.tick(0, 250);
            assertSame(missing, refusal.get().missingAtPoll());
            assertTrue(log.status("live").contains("missing.log"));
            fixture.runTail();
            log.tick(0, 250);
            assertNotNull(log.failure());
            fixture.storage.reader.pollFailure = null;
            fixture.poll();
            assertSame(before, log.view.latest());
            assertNull(log.failure());
            assertEquals("live", log.status("live"));
            assertSame(original, log.lastCompleteDraft());
            assertTrue(fixture.preparation.isEmpty());
        }
    }

    @Test void aCompletedCharacterDoesNotDismissAnUnrelatedAdmissionWarning() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.openAndPrepare();
            var log = fixture.controller;
            fixture.storage.reader.next = new LogFrame(1, 2, 0, 100, 101, List.of("tail"),
                false, true, false, LogFrame.Change.APPEND);
            fixture.poll();
            log.admissionFailed("already open");
            fixture.storage.reader.pollFailure = new java.nio.file.NoSuchFileException("log");
            fixture.poll();
            fixture.storage.reader.pollFailure = null;
            fixture.poll();
            assertEquals("already open", log.failure());
            fixture.storage.reader.next = frame(1, 3, 102);
            fixture.poll();
            assertEquals("already open", log.failure());
        }
    }

    @Test void disappearanceAfterTheExitPollCannotOfferTheOlderDraft() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.openAndPrepare();
            var log = fixture.controller;
            fixture.storage.reader.next = frame(1, 2, 200);
            fixture.storage.reader.missingDuringVerification = true;
            var failure = new AtomicReference<LogModeController.ExitFailure>();
            log.disable(ignored -> fail("the verified version was lost"), failure::set);
            log.tick(0, 250);
            fixture.runPreparation();
            log.tick(0, 250);
            assertNotNull(failure.get());
            assertNull(failure.get().missingAtPoll());
            assertNull(log.lastCompleteDraft(), "retrying after a failed verification must not recover older text");
            assertFalse(log.exiting());
        }
    }

    @Test void aRejectedSnapshotCannotBeExtendedOrRecoveredUntilExplicitlyVerified() throws Exception {
        try (var fixture = new Fixture()) {
            var original = fixture.openAndPrepare();
            var log = fixture.controller;
            var reader = fixture.storage.reader;
            reader.missingDuringVerification = true;
            log.disable(ignored -> fail("verification failed"));
            log.tick(0, 250);
            fixture.runPreparation();
            log.tick(0, 250);
            fixture.runTail();
            log.tick(0, 250);
            assertNull(log.previewSource());
            assertSame(TabContent.UNAVAILABLE, log.searchContent());
            assertNull(log.lastCompleteDraft());
            assertTrue(log.canRetry());
            log.searchOpen = true;
            assertFalse(log.canRetry());
            log.searchOpen = false;

            reader.next = frame(1, 2, 200);
            fixture.poll();
            reader.pollFailure = new java.nio.file.NoSuchFileException("log");
            fixture.poll();
            assertNull(log.lastCompleteDraft());
            assertTrue(fixture.preparation.isEmpty(), "no automatic retries or extensions of rejected text");
            assertEquals(1, reader.editingChecks);

            reader.pollFailure = null;
            reader.missingDuringVerification = false;
            log.retry();
            log.tick(0, 250);
            assertTrue(log.status("live").contains("Проверка лога"));
            fixture.runPreparation();
            log.tick(0, 250);
            assertEquals(2, reader.editingChecks);
            assertNotSame(original, reader.lastPrepared);
            assertSame(reader.lastPrepared, log.lastCompleteDraft());
            assertNotNull(log.previewSource());
            assertNotSame(TabContent.UNAVAILABLE, log.searchContent());
            assertNull(log.failure());
            assertFalse(log.canRetry());
        }
    }

    @Test void disablingAnUnchangedLogReusesItsValidatedBaseWithoutAnotherFreeze() throws Exception {
        try (var fixture = new Fixture()) {
            DocumentLoad original = fixture.openAndPrepare();
            AtomicReference<DocumentLoad> published = new AtomicReference<>();
            fixture.controller.disable(published::set);
            assertTrue(fixture.controller.exiting());
            fixture.controller.tick(0, 250);
            assertEquals(1, fixture.preparation.size());
            assertNull(published.get());
            fixture.runPreparation();
            assertEquals(1, fixture.storage.reader.freezes);
            assertEquals(1, fixture.storage.reader.prepares);
            assertNull(published.get(), "Admission belongs to the owner collection turn");
            fixture.controller.tick(0, 250);
            assertSame(original, published.get());
            assertEquals(1, fixture.storage.reader.editingChecks, "An unchanged size still requires provider verification");
            assertEquals(1, fixture.storage.reader.freezes);
        }
    }

    @Test void changedSizeOrGenerationRequiresANewFiniteCaptureBeforeEditorPublication() throws Exception {
        for (LogFrame changed : List.of(frame(1, 2, 200), frame(2, 1, 100))) {
            try (var fixture = new Fixture()) {
                DocumentLoad original = fixture.openAndPrepare();
                fixture.storage.reader.next = changed;
                AtomicReference<DocumentLoad> published = new AtomicReference<>();
                fixture.controller.disable(published::set);
                fixture.controller.tick(0, 250);
                fixture.runPreparation();
                assertEquals(2, fixture.storage.reader.freezes);
                assertEquals(2, fixture.storage.reader.prepares);
                assertEquals(1, fixture.storage.reader.editingChecks, "rotations also require an editable capture");
                assertNull(published.get());
                fixture.controller.tick(0, 250);
                assertNotNull(published.get());
                assertNotSame(original, published.get());
                assertEquals("capture-2", published.get().lines().getFirst());
            }
        }
    }

    @Test void disableRetriesAFailedInitialPreparationAndPublishesOnlyItsSuccessfulFreshCapture() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.storage.reader.failNextPrepare = true;
            fixture.controller.tick(0, 250);
            fixture.runTail();
            fixture.controller.tick(0, 250);
            fixture.runPreparation();
            fixture.controller.tick(0, 250);
            assertNotNull(fixture.controller.failure());
            assertTrue(fixture.controller.failure().contains("capture refused"));
            assertFalse(fixture.controller.busy());

            AtomicReference<DocumentLoad> published = new AtomicReference<>();
            fixture.controller.disable(published::set);
            fixture.controller.tick(0, 250);
            fixture.runPreparation();
            fixture.controller.tick(0, 250);
            assertNotNull(published.get());
            assertEquals("capture-2", published.get().lines().getFirst());
            assertEquals(2, fixture.storage.reader.captureCloses);
            assertNull(fixture.controller.failure());
        }
    }

    @Test void aRotationDetectedInsideExtensionKeepsTheActualGenerationForTheNextDecoderContinuation() throws Exception {
        try (var fixture = new Fixture()) {
            fixture.openAndPrepare();
            var reader = fixture.storage.reader;
            reader.syntheticExtensions = true;
            reader.rotateDuringNextExtension = true;
            reader.next = frame(1, 2, 200);
            fixture.controller.tick(LATER, 250);
            fixture.runTail();
            fixture.controller.tick(LATER, 250);
            fixture.runPreparation();
            fixture.controller.tick(LATER, 250);
            assertEquals(1, reader.extensions);
            assertNull(fixture.controller.failure());

            // The worker discovered generation 2 after the owner had captured generation 1.
            // Bring the live mailbox to that same generation before appending again.
            fixture.controller.refreshNow();
            fixture.controller.tick(LATER, 250);
            fixture.runTail();
            fixture.controller.tick(LATER, 250);
            assertEquals(2, fixture.controller.ranges.available().generation);

            reader.next = frame(2, 2, 400);
            long subsequent = LATER + 1_000_000_000L;
            fixture.controller.refreshNow();
            fixture.controller.tick(subsequent, 250);
            fixture.runTail();
            fixture.controller.tick(subsequent, 250);
            fixture.runPreparation();
            fixture.controller.tick(subsequent, 250);
            assertNull(fixture.controller.failure(), "a valid generation-2 range must resume its own decoder epoch");
            assertEquals(2, reader.extensions);
            assertEquals(List.of(1L, 1L), reader.extensionDecoderRevisions);
            assertEquals("extension-2", reader.lastPrepared.lines().getFirst());
            assertEquals(1, reader.freezes, "an extension-discovered rotation must not force another full capture afterwards");
        }
    }

    @Test void closeDisposesAnAdoptedReaderOnlyOnItsWorkerAndSuppressesQueuedWork() throws Exception {
        var fixture = new Fixture();
        try {
            fixture.openAndPrepare();
            fixture.controller.tick(LATER, 250);
            assertEquals(1, fixture.tail.size());
            fixture.controller.close();
            assertEquals(0, fixture.storage.reader.closes, "Owner close must not perform provider I/O");
            assertEquals(-1, fixture.controller.nanosUntilWakeup(0));
            fixture.drainTail();
            fixture.drainPreparation();
            assertEquals(1, fixture.storage.reader.closes);
            assertEquals(1, fixture.storage.reader.polls, "A queued cancelled poll must not run");
            fixture.controller.tick(LATER, 250);
            assertTrue(fixture.tail.isEmpty());
            assertTrue(fixture.preparation.isEmpty());
            fixture.controller.close();
            assertEquals(1, fixture.storage.reader.closes);
        } finally { fixture.close(); }
    }

    @Test void closeDisposesAReadyButUnadmittedOpenReceiptAndNeverPublishesItsFrame() throws Exception {
        var fixture = new Fixture();
        try {
            fixture.controller.tick(0, 250);
            fixture.runTail();
            assertEquals(1, fixture.storage.opens);
            assertNull(fixture.controller.view.snapshot());
            fixture.controller.close();
            assertEquals(0, fixture.storage.reader.closes);
            fixture.drainTail();
            assertEquals(1, fixture.storage.reader.closes);
            fixture.controller.tick(LATER, 250);
            assertNull(fixture.controller.view.snapshot());
            assertTrue(fixture.preparation.isEmpty());
        } finally { fixture.close(); }
    }

    @Test void closingBeforeTheQueuedOpenStartsNeverCreatesAReader() throws Exception {
        var fixture = new Fixture();
        try {
            fixture.controller.tick(0, 250);
            fixture.controller.close();
            fixture.drainTail();
            fixture.drainPreparation();
            assertEquals(0, fixture.storage.opens);
            assertEquals(0, fixture.storage.reader.closes);
            assertNull(fixture.controller.view.snapshot());
        } finally { fixture.close(); }
    }

    private static LogFrame frame(long generation, long sequence, long bytes) {
        return new LogFrame(generation, sequence, 0, bytes, bytes,
            List.of("tail-" + sequence), false, true, false, LogFrame.Change.APPEND);
    }

    private static final class Fixture implements AutoCloseable {
        final Queue<Runnable> tail = new ArrayDeque<>();
        final Queue<Runnable> preparation = new ArrayDeque<>();
        final FakeStorage storage = new FakeStorage(Thread.currentThread());
        final AtomicInteger wakeups = new AtomicInteger();
        final LogModeController controller = new LogModeController(storage.resource, DocumentOpenMode.UTF_8,
            ResourceMode.MEMORY, wakeups::incrementAndGet, new DocumentIoController(tail::add),
            new DocumentIoController(preparation::add));

        DocumentLoad openAndPrepare() throws Exception {
            controller.tick(0, 250);
            runTail();
            controller.tick(0, 250);
            runPreparation();
            controller.tick(0, 250);
            assertNull(controller.failure());
            assertNotNull(storage.reader.lastPrepared);
            return storage.reader.lastPrepared;
        }

        void poll() throws Exception {
            controller.refreshNow();
            controller.tick(0, 250);
            runTail();
            controller.tick(0, 250);
        }

        void runTail() throws Exception { run(tail); }
        void runPreparation() throws Exception { run(preparation); }
        void drainTail() throws Exception { while (!tail.isEmpty()) runTail(); }
        void drainPreparation() throws Exception { while (!preparation.isEmpty()) runPreparation(); }

        private static void run(Queue<Runnable> jobs) throws Exception {
            assertFalse(jobs.isEmpty(), "Expected one detached operation");
            AtomicReference<Throwable> failure = new AtomicReference<>();
            Thread worker = new Thread(jobs.remove(), "log-controller-test-worker");
            worker.setUncaughtExceptionHandler((thread, error) -> failure.set(error));
            worker.start();
            worker.join(5000);
            assertFalse(worker.isAlive(), "The finite test operation must finish");
            if (failure.get() != null) throw new AssertionError("Detached log operation failed", failure.get());
        }

        @Override public void close() throws Exception {
            controller.close();
            drainTail();
            drainPreparation();
        }
    }

    private static final class FakeStorage implements DocumentStorage, LogDocumentStorage {
        final Thread owner;
        final ResourceId id = () -> "log-controller-test";
        final DocumentResource resource = new DocumentResource() {
            @Override public ResourceId id() { return id; }
            @Override public String displayName() { return "test.log"; }
            @Override public String nameHint() { return "test.log"; }
            @Override public DocumentStorage storage() { return FakeStorage.this; }
        };
        final Reader reader = new Reader();
        int opens;

        FakeStorage(Thread owner) { this.owner = owner; }
        void workerOnly() { assertNotSame(owner, Thread.currentThread(), "Log provider I/O must stay off its UI owner"); }

        @Override public long size(DocumentResource resource, StorageOperation operation) throws IOException {
            workerOnly(); operation.checkCancelled(); return reader.next.observedBytes();
        }
        @Override public LogTailReader openLog(DocumentResource resource, LogReadOptions options, StorageOperation operation)
            throws IOException {
            workerOnly(); operation.checkCancelled();
            assertSame(this.resource, resource);
            assertEquals(DocumentOpenMode.UTF_8, options.openMode());
            opens++;
            return reader;
        }
        @Override public DocumentLoad load(DocumentResource resource, DocumentOpenMode mode, boolean allowMissing) {
            throw new AssertionError("Log preparation must use its finite frozen snapshot");
        }
        @Override public SaveTarget inspect(DocumentResource resource, ResourceBinding current) { throw new AssertionError("No saves"); }
        @Override public boolean isCurrentTarget(DocumentResource resource, ResourceBinding current) { throw new AssertionError("No owner inspection"); }
        @Override public SavedDocument write(DocumentSave request, SaveAuthorization authorization) { throw new AssertionError("Log is read-only"); }

        private final class Reader implements LogTailReader {
            LogFrame next = frame(1, 1, 100);
            IOException pollFailure;
            int polls, freezes, prepares, captureCloses, closes, editingChecks;
            long lastBytes, lastGeneration;
            boolean failNextPrepare, missingDuringVerification;
            boolean syntheticExtensions, rotateDuringNextExtension;
            int extensions;
            final java.util.List<Long> extensionDecoderRevisions = new java.util.ArrayList<>();
            DocumentLoad lastPrepared;

            @Override public DocumentResource resource() { return resource; }
            @Override public LogReadOptions options() { return LogReadOptions.DEFAULT.withOpenMode(DocumentOpenMode.UTF_8); }
            @Override public LogFrame poll(StorageOperation operation) throws IOException {
                workerOnly(); operation.checkCancelled();
                assertEquals(0, closes);
                polls++;
                if (pollFailure != null) throw pollFailure;
                return next;
            }
            @Override public FrozenLogSnapshot freeze(StorageOperation operation) throws IOException {
                workerOnly(); operation.checkCancelled();
                assertEquals(0, closes);
                LogFrame captured = next;
                int capture = ++freezes;
                return new FrozenLogSnapshot() {
                    @Override public DocumentResource resource() { return resource; }
                    @Override public long generation() { return captured.generation(); }
                    @Override public long byteCount() { return captured.observedBytes(); }
                    @Override public DocumentLoad prepare(DocumentOpenMode mode, DocumentOpenContext context) throws IOException {
                        workerOnly(); context.operation().checkCancelled();
                        assertEquals(DocumentOpenMode.UTF_8, mode);
                        assertEquals(ResourceMode.MEMORY, context.resourceMode());
                        prepares++; lastBytes = captured.observedBytes(); lastGeneration = captured.generation();
                        if (failNextPrepare) { failNextPrepare = false; throw new IOException("capture refused"); }
                        context.operation().progress(StorageOperation.Phase.STAGING, captured.observedBytes(), captured.observedBytes());
                        ResourceVersion version = () -> id;
                        lastPrepared = new DocumentLoad(resource, List.of("capture-" + capture),
                            DocumentFileMetadata.newDocument(1), version, SaveDisposition.REPLACE_EXISTING);
                        return lastPrepared;
                    }
                    @Override public void close() { workerOnly(); captureCloses++; }
                };
            }
            @Override public DocumentLoad prepareForEditing(DocumentLoad previous, DocumentOpenMode mode,
                DocumentOpenContext context) throws IOException {
                workerOnly(); context.operation().checkCancelled(); editingChecks++;
                if (missingDuringVerification) throw new java.nio.file.NoSuchFileException("log");
                if (previous != null && previous == lastPrepared && lastBytes == next.observedBytes()
                    && lastGeneration == next.generation()) return previous;
                return LogTailReader.super.prepareForEditing(previous, mode, context);
            }
            @Override public DocumentLoad extend(DocumentLoad previous, DocumentOpenMode mode,
                DocumentOpenContext context) throws IOException {
                if (!syntheticExtensions) return LogTailReader.super.extend(previous, mode, context);
                workerOnly(); context.operation().checkCancelled();
                if (rotateDuringNextExtension) {
                    rotateDuringNextExtension = false;
                    next = frame(2, 1, 300);
                }
                context.generation(next.generation());
                long revision = context.beginDecoding("UTF-8");
                extensionDecoderRevisions.add(revision);
                var source = dev.tuink.editor.document.ImmutableLineSources.fromStringBacked(
                    List.of("extension-" + ++extensions));
                ResourceVersion version = () -> id;
                lastPrepared = DocumentLoad.fromSource(resource, source, DocumentFileMetadata.newDocument(1),
                    version, SaveDisposition.REPLACE_EXISTING);
                lastBytes = next.observedBytes(); lastGeneration = next.generation();
                context.publishReadyRange(new DocumentReadyRange(source, lastBytes, lastBytes, "UTF-8",
                    lastGeneration, revision, true, 0));
                return lastPrepared;
            }
            @Override public void close() { workerOnly(); closes++; }
        }
    }
}
