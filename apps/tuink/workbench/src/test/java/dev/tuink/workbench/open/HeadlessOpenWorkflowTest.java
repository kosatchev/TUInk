package dev.tuink.workbench.open;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.*;
import dev.tuink.editor.format.DocumentEncoding;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.LineEndingPolicy;
import dev.tuink.editor.session.document.*;
import dev.tuink.editor.storage.*;
import dev.tuink.verification.MemoryDocumentStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** A frontend without windows uses the same open/reopen/range decisions and a memory provider. */
class HeadlessOpenWorkflowTest {
    private final MemoryDocumentStorage storage = new MemoryDocumentStorage();

    @Test void openingAnExistingDirtyOwnerDoesNotReadOrReplaceItsDraft() throws Exception {
        var document = live("file.txt", "saved");
        document.execute(document.defaultViewId(), new DocumentCommand.Input("draft "));
        int calls = storage.calls();
        var prepared = prepared("file.txt", DocumentOpenMode.DETECT);
        var result = DocumentOpenWorkflow.begin(prepared, (requested, observed) -> document.defaultViewId());
        assertEquals(document.defaultViewId(), assertInstanceOf(DocumentOpenWorkflow.Activate.class, result).view());
        assertEquals(calls, storage.calls());
        assertTrue(prepared.cancelled());
        assertEquals("draft saved", document.snapshot().line(0));
        assertTrue(document.status().dirty());
    }

    @Test void theWorkerReturnsBytesAndOnlyTheOwnerAdmitsTheMatchingLoad() throws Exception {
        storage.put("file.txt", "one\r\ntwo".getBytes(StandardCharsets.UTF_8));
        int calls = storage.calls();
        var request = request("file.txt", DocumentOpenMode.DETECT);
        assertEquals(calls, storage.calls());
        var loaded = worker(request::read);
        calls = storage.calls();
        var opened = assertInstanceOf(DocumentOpenWorkflow.Opened.class,
            DocumentOpenWorkflow.complete(request, loaded, null, DocumentOpenWorkflow.Existing.NONE));
        assertSame(loaded, opened.loaded());
        assertEquals(calls, storage.calls(), "admission never reads the provider again");
        var document = EditorDocumentSession.create(new DocumentId("opened"), List.of(""));
        document.openPrepared(opened.loaded());
        assertEquals(List.of("one", "two"), document.snapshot().lines());
        assertEquals("\r\n", document.metadata().defaultLineSeparator());
        assertFalse(document.status().dirty());
    }

    @Test void anOwnerAdmittedDuringTheReadTakesPrecedenceOverAnotherDocument() throws Exception {
        storage.put("file.txt", "disk".getBytes(StandardCharsets.UTF_8));
        var request = request("file.txt", DocumentOpenMode.DETECT);
        var loaded = worker(request::read);
        var admitted = live("file.txt", "disk");
        admitted.execute(admitted.defaultViewId(), new DocumentCommand.Input("unsaved "));
        var result = DocumentOpenWorkflow.complete(request, loaded, null, (requested, observed) -> {
            assertSame(loaded, observed, "alias resolution receives the resource actually read");
            return admitted.defaultViewId();
        });
        assertEquals(admitted.defaultViewId(), assertInstanceOf(DocumentOpenWorkflow.Activate.class, result).view());
        assertEquals("unsaved disk", admitted.snapshot().line(0));
        assertTrue(admitted.status().dirty());
    }

    @Test void cancellingAReadyReadCannotPublishItOrCancelTheNextOpen() throws Exception {
        storage.put("file.txt", "text".getBytes(StandardCharsets.UTF_8));
        var old = request("file.txt", DocumentOpenMode.DETECT);
        var loaded = worker(old::read);
        old.cancel();
        var fresh = request("file.txt", DocumentOpenMode.DETECT);
        assertInstanceOf(DocumentOpenWorkflow.Cancelled.class, DocumentOpenWorkflow.complete(old, loaded, null,
            (requested, observed) -> fail("cancelled reads cannot resolve or activate a view")));
        assertFalse(fresh.operation().cancelled());
        assertInstanceOf(DocumentOpenWorkflow.Opened.class,
            DocumentOpenWorkflow.complete(fresh, worker(fresh::read), null, DocumentOpenWorkflow.Existing.NONE));
    }

    @Test void aForeignOrDuplicateReadResultCannotBeAdmitted() throws Exception {
        storage.put("file.txt", "text".getBytes(StandardCharsets.UTF_8));
        var first = request("file.txt", DocumentOpenMode.DETECT);
        var second = request("file.txt", DocumentOpenMode.DETECT);
        var firstLoad = worker(first::read); var secondLoad = worker(second::read);
        assertThrows(IllegalArgumentException.class,
            () -> DocumentOpenWorkflow.complete(first, secondLoad, null, DocumentOpenWorkflow.Existing.NONE));
        assertInstanceOf(DocumentOpenWorkflow.Opened.class,
            DocumentOpenWorkflow.complete(first, firstLoad, null, DocumentOpenWorkflow.Existing.NONE));
        assertThrows(IllegalStateException.class,
            () -> DocumentOpenWorkflow.complete(first, firstLoad, null, DocumentOpenWorkflow.Existing.NONE));
        second.cancel();
    }

    @Test void ambiguousEncodingReturnsAResourceQuestionAndAnExplicitRetry() throws Exception {
        storage.put("ambiguous.txt", new byte[] {(byte) 0xff, (byte) 0xfe, 0, 0, 65, 0, 0, 0});
        var request = request("ambiguous.txt", DocumentOpenMode.DETECT);
        var failure = assertThrows(AmbiguousDocumentEncodingException.class, () -> worker(request::read));
        var choice = assertInstanceOf(DocumentOpenWorkflow.EncodingRequired.class,
            DocumentOpenWorkflow.complete(request, null, failure, DocumentOpenWorkflow.Existing.NONE));
        assertEquals(storage.resource("ambiguous.txt").id(), choice.resource().id());
        assertTrue(request.operation().cancelled());
        var retry = request("ambiguous.txt", choice.suggestedMode());
        var opened = assertInstanceOf(DocumentOpenWorkflow.Opened.class,
            DocumentOpenWorkflow.complete(retry, worker(retry::read), null, DocumentOpenWorkflow.Existing.NONE));
        assertEquals(StandardCharsets.UTF_16LE, opened.loaded().metadata().charset());
    }

    @Test void aFailedReadReportsItsCauseWithoutCreatingOrChangingADocument() throws Exception {
        var request = request("missing.txt", DocumentOpenMode.DETECT);
        var failure = assertThrows(IOException.class, () -> worker(request::read));
        assertSame(failure, assertInstanceOf(DocumentOpenWorkflow.Failed.class,
            DocumentOpenWorkflow.complete(request, null, failure, DocumentOpenWorkflow.Existing.NONE)).failure());
        assertNull(storage.bytes("missing.txt"));
    }

    @Test void startupCannotReplaceTextTypedWhileTheReadWasRunning() {
        var document = EditorDocumentSession.create(new DocumentId("placeholder"), List.of(""));
        var view = document.defaultViewId();
        long revision = document.commandTarget(view).revision();
        assertTrue(DocumentOpenWorkflow.canReplace(document, view, revision, false));
        document.execute(view, new DocumentCommand.Input("keep this"));
        assertFalse(DocumentOpenWorkflow.canReplace(document, view, revision, false));
        assertFalse(DocumentOpenWorkflow.canReplace(document, view, revision, true));
        assertEquals("keep this", document.snapshot().line(0));
    }

    @Test void reopenPublishesOnlyOnTheOwnerAfterTheDetachedRead() throws Exception {
        var document = live("file.txt", "original");
        storage.put("file.txt", "new disk".getBytes(StandardCharsets.UTF_8));
        int calls = storage.calls();
        var request = DocumentReopenWorkflow.prepare(document, document.defaultViewId(), DocumentOpenMode.DETECT, false, ResourceMode.MEMORY);
        assertEquals(calls, storage.calls());
        var loaded = worker(request::read);
        assertEquals("original", document.snapshot().line(0));
        assertEquals(DocumentReopenWorkflow.Outcome.REOPENED,
            DocumentReopenWorkflow.complete(request, loaded, null, true, observed -> true).outcome());
        assertEquals("new disk", document.snapshot().line(0));
        assertFalse(document.status().dirty());
    }

    @Test void reopenRequiresDiscardApprovalAndKeepsEditsMadeAfterCapture() throws Exception {
        var document = live("file.txt", "original");
        document.execute(document.defaultViewId(), new DocumentCommand.Input("draft "));
        assertThrows(IllegalStateException.class, () -> DocumentReopenWorkflow.prepare(document, document.defaultViewId(),
            DocumentOpenMode.DETECT, false, ResourceMode.MEMORY));
        var request = DocumentReopenWorkflow.prepare(document, document.defaultViewId(), DocumentOpenMode.DETECT, true, ResourceMode.MEMORY);
        var loaded = worker(request::read);
        document.execute(document.defaultViewId(), new DocumentCommand.Input("later "));
        assertEquals(DocumentReopenWorkflow.Outcome.STALE,
            DocumentReopenWorkflow.complete(request, loaded, null, true, observed -> true).outcome());
        assertEquals("draft later original", document.snapshot().line(0));
        document.execute(document.defaultViewId(), new DocumentCommand.Edit(DocumentCommand.EditAction.UNDO));
        assertEquals("original", document.snapshot().line(0));
        document.execute(document.defaultViewId(), new DocumentCommand.Edit(DocumentCommand.EditAction.REDO));
        assertEquals("draft later original", document.snapshot().line(0));
    }

    @Test void retiringAReopenViewPreservesTheDocumentAndOtherViews() throws Exception {
        var document = live("file.txt", "original"); var view = document.attachView();
        var request = DocumentReopenWorkflow.prepare(document, view, DocumentOpenMode.DETECT, false, ResourceMode.MEMORY);
        var loaded = worker(request::read); document.detachView(view);
        assertEquals(DocumentReopenWorkflow.Outcome.STALE,
            DocumentReopenWorkflow.complete(request, loaded, null, true, observed -> true).outcome());
        assertTrue(document.ownsView(document.defaultViewId()));
        assertEquals("original", document.snapshot().line(0));
    }

    @Test void aRetiredUiOrAnAliasConflictCannotPublishAReadyReopen() throws Exception {
        var document = live("file.txt", "original");
        storage.put("file.txt", "new disk".getBytes(StandardCharsets.UTF_8));
        var cancelled = DocumentReopenWorkflow.prepare(document, document.defaultViewId(), DocumentOpenMode.DETECT, false, ResourceMode.MEMORY);
        assertEquals(DocumentReopenWorkflow.Outcome.CANCELLED,
            DocumentReopenWorkflow.complete(cancelled, worker(cancelled::read), null, false,
                observed -> fail("a retired owner cannot run admission")).outcome());
        var conflict = DocumentReopenWorkflow.prepare(document, document.defaultViewId(), DocumentOpenMode.DETECT, false, ResourceMode.MEMORY);
        assertEquals(DocumentReopenWorkflow.Outcome.CONFLICT,
            DocumentReopenWorkflow.complete(conflict, worker(conflict::read), null, true, observed -> false).outcome());
        assertEquals("original", document.snapshot().line(0));
        assertTrue(conflict.operation().cancelled());
    }

    @Test void liveRangeResolutionReadsTheCapturedTextAndRejectsLaterEdits() throws Exception {
        var document = live("file.txt", "original");
        var snapshot = document.snapshot();
        var version = new ResourceRangeRequest.Version(document.documentId(), snapshot.revision(), document.status().recoveryRevision(),
            document.binding().version(), document.binding().resource().id());
        Thread owner = Thread.currentThread(); var resolves = new AtomicInteger();
        var request = new ResourceRangeRequest(document.binding().resource(), DocumentOpenMode.DETECT, version, (captured, operation) -> {
            assertNotSame(owner, Thread.currentThread());
            assertEquals("original", captured.line(0)); resolves.incrementAndGet(); return range();
        });
        int calls = storage.calls();
        var capture = request.capture(document, document.defaultViewId());
        assertNotNull(capture); assertTrue(capture.current()); assertEquals(0, resolves.get());
        document.execute(document.defaultViewId(), new DocumentCommand.Input("new "));
        var target = worker(() -> capture.resolve(StorageOperation.untracked()));
        assertEquals(snapshot.revision(), target.revision());
        assertEquals(document.documentId(), target.documentId());
        assertFalse(capture.current());
        assertEquals(calls, storage.calls(), "live range resolution uses no storage I/O");
        assertEquals("new original", document.snapshot().line(0));
    }

    @Test void aFormatChangeInvalidatesTheCapturedStateWithoutLosingText() throws Exception {
        var document = live("file.txt", "original");
        var snapshot = document.snapshot();
        var expected = new ResourceRangeRequest.Version(document.documentId(), snapshot.revision(), document.status().recoveryRevision(),
            document.binding().version(), document.binding().resource().id());
        var request = new ResourceRangeRequest(document.binding().resource(), DocumentOpenMode.DETECT, expected,
            (captured, operation) -> range());
        var capture = request.capture(document, document.defaultViewId());
        assertNotNull(capture);
        var format = document.prepareFormatChange(document.defaultViewId(), new DocumentFormatSpec(DocumentEncoding.UTF8_BOM, LineEndingPolicy.KEEP));
        document.completeFormatChange(format, worker(format::perform));
        assertEquals("original", document.snapshot().line(0));
        assertNotEquals(expected.stateRevision(), document.status().recoveryRevision());
        assertFalse(capture.current());
    }

    @Test void aDiskResultCannotUseADirtyLiveBufferOrFallBackForARetiredDocument() throws Exception {
        var document = live("file.txt", "original");
        var disk = new ResourceRangeRequest(document.binding().resource(), DocumentOpenMode.DETECT,
            ResourceRangeRequest.Version.disk(document.binding().version()), (snapshot, operation) -> range());
        document.execute(document.defaultViewId(), new DocumentCommand.Input("draft "));
        assertNull(disk.capture(document, document.defaultViewId()));
        var live = new ResourceRangeRequest(document.binding().resource(), DocumentOpenMode.DETECT,
            new ResourceRangeRequest.Version(document.documentId(), document.snapshot().revision(), -1, document.binding().version()),
            (snapshot, operation) -> range());
        var prepared = prepared("file.txt", DocumentOpenMode.DETECT);
        int calls = storage.calls();
        assertThrows(IOException.class, () -> worker(() -> live.read(prepared, StorageOperation.untracked())));
        assertEquals(calls, storage.calls()); prepared.cancel();
    }

    @Test void aDiskRangeCanOpenAnImmutableSourceWithoutCreatingAnEditingSession() throws Exception {
        storage.put("file.txt", "original".getBytes(StandardCharsets.UTF_8));
        var searched = worker(() -> storage.load(storage.resource("file.txt"), DocumentOpenMode.DETECT, false));
        var request = new ResourceRangeRequest(storage.resource("file.txt"), DocumentOpenMode.DETECT,
            ResourceRangeRequest.Version.disk(searched.baseline()), (snapshot, operation) -> range());
        var prepared = prepared("file.txt", DocumentOpenMode.DETECT);
        var read = worker(() -> request.read(prepared, StorageOperation.untracked()));
        assertEquals("original", read.source().text().line(0));
        assertEquals(read.source().text().documentId(), read.target().documentId());
        assertEquals(range(), read.target().range());
        assertInstanceOf(DocumentOpenWorkflow.Opened.class, DocumentOpenWorkflow.complete(
            new DocumentOpenWorkflow.Request(prepared), read.loaded(), null, DocumentOpenWorkflow.Existing.NONE));
    }

    @Test void anotherDecoderCannotReadTheCapturedResultsResource() throws Exception {
        storage.put("file.txt", "original".getBytes(StandardCharsets.UTF_8));
        var searched = worker(() -> storage.load(storage.resource("file.txt"), DocumentOpenMode.DETECT, false));
        var request = new ResourceRangeRequest(storage.resource("file.txt"), DocumentOpenMode.UTF_16LE,
            ResourceRangeRequest.Version.disk(searched.baseline()), (snapshot, operation) -> range());
        var prepared = prepared("file.txt", DocumentOpenMode.DETECT);
        int calls = storage.calls();
        assertThrows(IllegalArgumentException.class, () -> worker(() -> request.read(prepared, StorageOperation.untracked())));
        assertEquals(calls, storage.calls()); prepared.cancel();
    }

    @Test void changedDiskBytesCannotAdmitThePreviousResultsRange() throws Exception {
        storage.put("file.txt", "original".getBytes(StandardCharsets.UTF_8));
        var searched = worker(() -> storage.load(storage.resource("file.txt"), DocumentOpenMode.DETECT, false));
        var request = new ResourceRangeRequest(storage.resource("file.txt"), DocumentOpenMode.DETECT,
            ResourceRangeRequest.Version.disk(searched.baseline()), (snapshot, operation) -> fail("a stale read cannot resolve a range"));
        storage.put("file.txt", "changed".getBytes(StandardCharsets.UTF_8));
        var prepared = prepared("file.txt", DocumentOpenMode.DETECT);
        assertThrows(IOException.class, () -> worker(() -> request.read(prepared, StorageOperation.untracked())));
        prepared.cancel();
    }

    @Test void onlyAnUneditedIdleFrozenSourceWithTheRightDecoderCanBeReused() throws Exception {
        storage.put("file.txt", "original".getBytes(StandardCharsets.UTF_8));
        var loaded = worker(() -> storage.load(storage.resource("file.txt"), DocumentOpenMode.DETECT, false));
        var source = new FrozenDocumentSource(new DocumentSnapshot(new DocumentId("frozen"), 0, loaded.lines()), loaded.metadata(),
            new ResourceBinding(loaded.resource(), loaded.disposition(), loaded.baseline()), DocumentOpenMode.UTF_8);
        var frozen = FrozenDocumentSession.create(source);
        var request = new ResourceRangeRequest(storage.resource("file.txt"), DocumentOpenMode.DETECT,
            ResourceRangeRequest.Version.disk(loaded.baseline()), (snapshot, operation) -> range());
        assertTrue(request.canReuse(frozen));
        var wrongMode = new ResourceRangeRequest(request.resource(), DocumentOpenMode.WINDOWS_1251, request.version(), request.resolver());
        assertFalse(wrongMode.canReuse(frozen));
        var saving = frozen.io().beginSave(); assertFalse(request.canReuse(frozen)); frozen.io().cancel(saving);
        assertTrue(request.canReuse(frozen));
        assertTrue(frozen.replaceContent(source.text().revision(), ImmutableLineSources.fromStringBacked(List.of("draft")), loaded.metadata()));
        assertFalse(request.canReuse(frozen));
    }

    @Test void fingerprintsCompareExactBytesAcrossProviderSpecificVersionTypes() throws Exception {
        var first = new Fingerprinted(new Id("one", "file"), fingerprint("line\n"));
        var alias = new Fingerprinted(new Id("two", "alias"), fingerprint("line\n"));
        var version = ResourceRangeRequest.Version.disk(first);
        assertTrue(version.diskMatches(alias));
        assertFalse(version.diskMatches(new Fingerprinted(alias.resourceId(), fingerprint("line\r\n"))));
        assertFalse(version.diskMatches(new Fingerprinted(alias.resourceId(), fingerprint("\ufeffline\n"))));
    }

    @Test void cancellingRangeResolutionAfterTheResolverReturnsStillRejectsItsTarget() throws Exception {
        var operation = StorageOperation.untracked();
        var request = new ResourceRangeRequest(storage.resource("file.txt"), DocumentOpenMode.DETECT,
            ResourceRangeRequest.Version.disk(null), (snapshot, work) -> { work.requestCancellation(); return range(); });
        var snapshot = new DocumentSnapshot(new DocumentId("captured"), 0, List.of("original"));
        assertThrows(IOException.class, () -> worker(() -> request.resolve(snapshot, operation)));
    }

    private record Id(String provider, String key) implements ResourceId { }
    private record Fingerprinted(ResourceId resourceId, ContentFingerprint contentFingerprint) implements ResourceVersion { }
    private static ContentFingerprint fingerprint(String value) throws Exception {
        var bytes = value.getBytes(StandardCharsets.UTF_8);
        return new ContentFingerprint(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)), bytes.length);
    }
    private static TextRange range() { return new TextRange(new TextPosition(0, 1), new TextPosition(0, 4)); }
    private PreparedDocumentOpen prepared(String name, DocumentOpenMode mode) { return new PreparedDocumentOpen(storage.resource(name), mode, false); }
    private DocumentOpenWorkflow.Request request(String name, DocumentOpenMode mode) {
        return assertInstanceOf(DocumentOpenWorkflow.Read.class,
            DocumentOpenWorkflow.begin(prepared(name, mode), DocumentOpenWorkflow.Existing.NONE)).request();
    }
    private EditorDocumentSession live(String name, String text) throws Exception {
        storage.put(name, text.getBytes(StandardCharsets.UTF_8));
        var request = request(name, DocumentOpenMode.DETECT);
        var loaded = assertInstanceOf(DocumentOpenWorkflow.Opened.class,
            DocumentOpenWorkflow.complete(request, worker(request::read), null, DocumentOpenWorkflow.Existing.NONE)).loaded();
        var document = EditorDocumentSession.create(new DocumentId("live:" + name), List.of(""));
        document.openPrepared(loaded); return document;
    }
    private static <T> T worker(Callable<T> operation) throws Exception {
        var task = new FutureTask<>(operation); var thread = new Thread(task, "headless-open");
        thread.start(); thread.join(5_000L); assertFalse(thread.isAlive());
        try { return task.get(); }
        catch (ExecutionException failure) {
            if (failure.getCause() instanceof Exception exception) throw exception;
            throw (Error) failure.getCause();
        }
    }
}
