package dev.tuink.workbench.save;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.*;
import dev.tuink.editor.session.application.ApplicationCloseWorkflow;
import dev.tuink.editor.session.document.*;
import dev.tuink.editor.storage.*;
import dev.tuink.verification.MemoryDocumentStorage;
import dev.tuink.workbench.save.DocumentSaveWorkflow.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.Test;

/** A second frontend exercises the production workflows using only sessions and a memory provider. */
class HeadlessSaveCloseTest {
    private final MemoryDocumentStorage storage = new MemoryDocumentStorage();
    private final Services services = new Services() {
        public void prepare(Document document) { }
        public boolean requiresTarget(DocumentResource resource) { return resource == null; }
        public boolean readOnly(DocumentResource resource) { return false; }
        public String conflict(DocumentSaveSubject subject, DocumentResource target) { return null; }
        public String suggest(Document document, boolean copy) { return document.subject().binding().resource() == null ? "untitled.md" : "copy.md"; }
        public String suggestCopy(Document document, DocumentResource source) { return "copy.md"; }
        public void remember(Document document, String name, Remember kind) { }
        public String name(DocumentResource resource) { return resource.displayName(); }
        public String error(IOException failure) { return "Save failed: " + failure.getMessage(); }
        public String saved(DocumentSaveSubject subject) { return "Saved " + subject.binding().resource().displayName(); }
    };

    @Test void quitAsksForAnUnboundTargetAndWaitsForAllReceipts() throws Exception {
        var named = live("named.md");
        var draft = EditorDocumentSession.create(new DocumentId("draft"), List.of(""));
        draft.execute(draft.defaultViewId(), new DocumentCommand.Input("new draft"));
        var documents = List.of(document(named), document(draft));
        var context = context(documents, 0);
        var close = closing();
        int calls = storage.calls();
        var result = DocumentSaveWorkflow.quit(context, Choice.SAVE);
        assertTrue(result.question().isTarget());
        assertEquals(document(draft).id(), result.activate());
        assertEquals(calls, storage.calls(), "asking for a target performs no I/O");
        close.saveProgress("window", result);
        assertTrue(close.running());

        result = DocumentSaveWorkflow.saveAs(context.at(1), result.question(), storage.resource("draft.md"), SaveDisposition.REPLACE_EXISTING);
        assertEquals(calls, storage.calls(), "capturing inspection performs no I/O");
        for (int phase = 0; result.pendingSave() != null && phase < 5; phase++) {
            assertTrue(close.running());
            result = complete(context, result.pendingSave());
            close.saveProgress("window", result);
        }
        assertNull(result.pendingSave());
        assertFalse(close.running());
        assertFalse(named.status().dirty());
        assertFalse(draft.status().dirty());
        assertEquals("new draft", text("draft.md"));
        assertEquals("draft original", text("named.md"));
    }

    @Test void cancellingTheTargetQuestionDoesNotReviveQuitOnALaterSave() throws Exception {
        var draft = EditorDocumentSession.create(new DocumentId("draft"), List.of("draft"));
        draft.execute(draft.defaultViewId(), new DocumentCommand.Input("new "));
        var context = context(List.of(document(draft)), 0);
        var close = closing();
        var question = DocumentSaveWorkflow.quit(context, Choice.SAVE);
        close.saveProgress("window", question);
        close.saveProgress("window", DocumentSaveWorkflow.quit(context, Choice.CANCEL));
        assertEquals(ApplicationCloseWorkflow.Phase.OPEN, close.state().phase());
        var result = DocumentSaveWorkflow.saveAs(context, SaveQuestion.targetName(), storage.resource("later.md"), SaveDisposition.REPLACE_EXISTING);
        while (result.pendingSave() != null) result = complete(context, result.pendingSave());
        assertTrue(result.running());
        assertTrue(close.running());
        assertEquals("new draft", text("later.md"));
    }

    @Test void overwriteUsesTheInspectedResourceAndCancellationPreservesItsBytes() throws Exception {
        var live = live("source.md");
        storage.put("target.md", "keep".getBytes(StandardCharsets.UTF_8));
        var context = context(List.of(document(live)), 0);
        var inspection = DocumentSaveWorkflow.saveAs(context, SaveQuestion.targetName(), storage.resource("target.md"), SaveDisposition.REPLACE_EXISTING);
        var result = complete(context, inspection.pendingSave());
        assertTrue(result.question().isOverwrite());
        assertEquals(storage.resource("target.md").id(), result.question().overwrite().id());
        var approval = result.overwriteApproval();
        var approvedContext = new Context(context.documents(), 0, services, approval);
        var cancelled = DocumentSaveWorkflow.overwrite(approvedContext, result.question(), Choice.CANCEL);
        assertTrue(cancelled.question().isNone());
        assertEquals("keep", text("target.md"));
        assertFalse(live.io().busy());
        assertTrue(live.status().dirty());
    }

    @Test void aTargetAnswerUsesTheCapturedOwnerAfterSelectionChanges() throws Exception {
        var first = live("first.md"); var second = live("second.md");
        var context = context(List.of(document(first), document(second)), 1);
        var question = SaveQuestion.targetName().bindTo(document(first).id());
        var result = DocumentSaveWorkflow.saveAs(context, question, storage.resource("copy.md"), SaveDisposition.REPLACE_EXISTING);
        assertEquals(document(first).id(), result.pendingSave().document().id());
        while (result.pendingSave() != null) result = complete(context, result.pendingSave());
        assertEquals("draft original", text("copy.md"));
        assertFalse(first.status().dirty());
        assertTrue(second.status().dirty());
        assertEquals(storage.resource("second.md").id(), second.binding().resource().id());
    }

    @Test void overwriteApprovalCannotBeAnsweredByAnotherOwner() throws Exception {
        var first = live("first.md"); var second = live("second.md");
        storage.put("target.md", "keep".getBytes(StandardCharsets.UTF_8));
        var context = context(List.of(document(first), document(second)), 0);
        var pending = DocumentSaveWorkflow.saveAs(context, SaveQuestion.targetName().bindTo(document(first).id()),
            storage.resource("target.md"), SaveDisposition.REPLACE_EXISTING);
        var waiting = complete(context, pending.pendingSave());
        var approval = waiting.overwriteApproval();
        var stale = SaveQuestion.targetName().bindTo(document(second).id()).confirmOverwrite(storage.resource("target.md"));
        var result = DocumentSaveWorkflow.overwrite(new Context(context.documents(), 1, services, approval), stale, Choice.SAVE);
        assertSame(approval, result.overwriteApproval());
        assertNull(result.pendingSave());
        assertTrue(first.io().busy());
        assertEquals("keep", text("target.md"));
        first.io().cancel(approval.inspection());
    }

    @Test void aLateCloseReceiptCanSaveTheDocumentWithoutClosingItsSurvivingView() throws Exception {
        var live = live("source.md");
        var original = document(live);
        var context = context(List.of(original), 0);
        var pending = DocumentSaveWorkflow.closeDocument(context, SaveQuestion.closeConfirm(original.id()).bindTo(original.id()), Choice.SAVE).pendingSave();
        var receipt = worker(pending::perform);
        var transition = pending.accept(receipt, null);
        var surviving = new Document(new View(new ViewId(Long.MAX_VALUE)), live);
        var result = DocumentSaveWorkflow.complete(context(List.of(surviving), 0), pending, transition);
        assertNull(result.close());
        assertNull(result.pendingSave());
        assertFalse(live.status().dirty());
        assertEquals("draft original", text("source.md"));
    }

    @Test void frozenEncodingApprovalAndSaveAsRequireNoEditingView() throws Exception {
        var frozen = frozen("frozen.md");
        assertTrue(frozen.replaceContent(frozen.source().text().revision(), ImmutableLineSources.fromStringBacked(List.of("текст")),
            DocumentFileMetadata.canonical(StandardCharsets.US_ASCII, BomKind.NONE, "\n", 1)));
        var document = new Document(new Presentation(new PresentationId("frozen-preview")), frozen);
        var context = context(List.of(document), 0);
        var pending = DocumentSaveWorkflow.saveCurrent(context).pendingSave();
        var result = complete(context, pending);
        assertTrue(result.question().isEncoding());
        assertTrue(frozen.unsavedExternalChanges());
        result = DocumentSaveWorkflow.encodingChoice(result.question(), Choice.SAVE);
        assertEquals(SaveQuestion.Format.UTF8, result.question().format());
        result = DocumentSaveWorkflow.saveAs(context, result.question(), storage.resource("unicode.md"), SaveDisposition.REPLACE_EXISTING);
        while (result.pendingSave() != null) result = complete(context, result.pendingSave());
        assertEquals("текст", text("unicode.md"));
        assertFalse(frozen.unsavedExternalChanges());
        assertEquals(StandardCharsets.UTF_8, frozen.metadata().charset());
        assertInstanceOf(Presentation.class, document.id());
    }

    @Test void saveAllProcessesTheFrozenSubjectBeforeTheLiveFilenameQuestion() throws Exception {
        var frozen = frozen("frozen.md");
        assertTrue(frozen.replaceContent(frozen.source().text().revision(), ImmutableLineSources.fromStringBacked(List.of("frozen draft")), frozen.metadata()));
        var detached = new Document(new Presentation(new PresentationId("preview")), frozen);
        var live = EditorDocumentSession.create(new DocumentId("unbound"), List.of(""));
        live.execute(live.defaultViewId(), new DocumentCommand.Input("live draft"));
        var context = context(List.of(detached, document(live)), 1);
        var close = closing();
        var result = DocumentSaveWorkflow.quit(context, Choice.SAVE);
        assertEquals(detached.id(), result.pendingSave().document().id());
        result = complete(context, result.pendingSave());
        close.saveProgress("window", result);
        assertTrue(close.running());
        assertEquals("frozen draft", text("frozen.md"));
        assertTrue(result.question().isTarget());
        assertEquals(document(live).id(), result.activate());
        result = DocumentSaveWorkflow.saveAs(context.at(1), result.question(), storage.resource("live.md"), SaveDisposition.REPLACE_EXISTING);
        while (result.pendingSave() != null) result = complete(context, result.pendingSave());
        close.saveProgress("window", result);
        assertFalse(close.running());
        assertEquals("live draft", text("live.md"));
        assertFalse(frozen.unsavedExternalChanges());
        assertFalse(live.status().dirty());
    }

    @Test void anUnknownPublicationKeepsTheWindowAndDraftAvailable() throws Exception {
        var live = live("source.md");
        var context = context(List.of(document(live)), 0);
        var close = closing();
        var pending = DocumentSaveWorkflow.quit(context, Choice.SAVE).pendingSave();
        close.apply(close.publishing(pending.operation(), 100L));
        storage.failNextWrite(MemoryDocumentStorage.WriteFailure.AFTER_COMMIT);
        var receipt = worker(pending::perform);
        var failure = assertInstanceOf(DocumentIoCoordinator.Failed.class, pending.accept(receipt, null));
        assertEquals(DocumentIoCoordinator.FailureKind.UNKNOWN, failure.kind());
        close.apply(close.completed(pending.operation(), ApplicationCloseWorkflow.Outcome.FAILED, true));
        var result = DocumentSaveWorkflow.complete(context, pending, failure);
        close.saveProgress("window", result);
        assertTrue(close.running());
        assertTrue(live.status().dirty());
        assertEquals("draft original", text("source.md"), "possible disk publication does not authorize dropping the draft");
    }

    private SaveCloseWorkflow<String, DocumentIoCoordinator.Work> closing() {
        var close = new SaveCloseWorkflow<String, DocumentIoCoordinator.Work>();
        close.apply(close.request("window", null));
        close.apply(close.prepared(null, ApplicationCloseWorkflow.Policy.LIVE_RECOVERY,
            ApplicationCloseWorkflow.Continuation.RECHECK_DOCUMENTS, 0L, true));
        close.apply(close.choose(ApplicationCloseWorkflow.Choice.SAVE));
        return close;
    }
    private Context context(List<Document> documents, int active) { return new Context(documents, active, services, null); }
    private Document document(EditorDocumentSession live) { return new Document(new View(live.defaultViewId()), live); }
    private Result complete(Context context, SaveRequest request) throws Exception {
        return DocumentSaveWorkflow.complete(context, request, worker(request::perform), null);
    }
    private EditorDocumentSession live(String name) throws Exception {
        storage.put(name, "original".getBytes(StandardCharsets.UTF_8));
        var live = EditorDocumentSession.create(new DocumentId(name), List.of(""));
        var open = new PreparedDocumentOpen(storage.resource(name), DocumentOpenMode.DETECT, false);
        live.openPrepared(open.accept(worker(open::read)));
        live.execute(live.defaultViewId(), new DocumentCommand.Input("draft "));
        return live;
    }
    private FrozenDocumentSession frozen(String name) throws Exception {
        storage.put(name, "original".getBytes(StandardCharsets.UTF_8));
        var loaded = worker(() -> storage.load(storage.resource(name), DocumentOpenMode.DETECT, false));
        return FrozenDocumentSession.create(new FrozenDocumentSource(new DocumentSnapshot(new DocumentId(name), 0L, loaded.lines()),
            loaded.metadata(), new ResourceBinding(loaded.resource(), loaded.disposition(), loaded.baseline())));
    }
    private String text(String name) { return new String(storage.bytes(name), StandardCharsets.UTF_8); }
    private static <T> T worker(Callable<T> operation) throws Exception {
        var task = new FutureTask<>(operation);
        var thread = new Thread(task, "headless-save");
        thread.start(); thread.join(5_000L);
        assertFalse(thread.isAlive());
        return task.get();
    }
}
