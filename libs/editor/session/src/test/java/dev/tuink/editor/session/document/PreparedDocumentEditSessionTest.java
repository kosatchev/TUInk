package dev.tuink.editor.session.document;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.backend.PreparedDocumentEdit;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.Test;

class PreparedDocumentEditSessionTest {
    @Test void detachedReplacementPublishesOnOwnerAndUndoesAsOneTransaction() throws Exception {
        var session = EditorDocumentSession.create(new DocumentId("prepared"), List.of("one one", "one"));
        var view = session.defaultViewId();
        var prepared = session.prepareDocumentEdit(session.commandTarget(view), replacement());
        var completed = perform(prepared, StorageOperation.untracked());
        assertEquals(List.of("one one", "one"), session.snapshot().lines());

        var applied = assertInstanceOf(DocumentCommandResult.Applied.class, session.acceptDocumentEdit(prepared, completed));
        assertTrue(applied.textChanged());
        assertEquals(3, applied.affectedCount());
        assertEquals(List.of("two two", "two"), session.snapshot().lines());
        assertTrue(session.undo());
        assertEquals(List.of("one one", "one"), session.snapshot().lines());
        assertFalse(session.undo());
    }

    @Test void movedOrRetiredViewCannotAcceptAnOldWorkerResult() throws Exception {
        var session = EditorDocumentSession.create(new DocumentId("prepared"), List.of("one one"));
        var view = session.attachView();
        var prepared = session.prepareDocumentEdit(session.commandTarget(view), replacement());
        var completed = perform(prepared, StorageOperation.untracked());
        session.execute(view, new DocumentCommand.MoveTo(new TextPosition(0, 1), false));
        var rejected = assertInstanceOf(DocumentCommandResult.Rejected.class, session.acceptDocumentEdit(prepared, completed));
        assertEquals(DocumentCommandResult.RejectionReason.STALE_VIEW, rejected.reason());
        session.detachView(view);
        rejected = assertInstanceOf(DocumentCommandResult.Rejected.class, session.acceptDocumentEdit(prepared, completed));
        assertEquals(DocumentCommandResult.RejectionReason.UNKNOWN_VIEW, rejected.reason());
        assertEquals(List.of("one one"), session.snapshot().lines());
        assertFalse(session.undo());
    }

    @Test void cancellationAfterPreparationRevokesOwnerPublication() throws Exception {
        var session = EditorDocumentSession.create(new DocumentId("prepared"), List.of("one"));
        var prepared = session.prepareDocumentEdit(session.commandTarget(session.defaultViewId()), replacement());
        var operation = StorageOperation.untracked();
        var completed = perform(prepared, operation);
        assertTrue(operation.requestCancellation());
        var rejected = assertInstanceOf(DocumentCommandResult.Rejected.class, session.acceptDocumentEdit(prepared, completed));
        assertEquals(DocumentCommandResult.RejectionReason.CANCELLED, rejected.reason());
        assertEquals(List.of("one"), session.snapshot().lines());
        assertFalse(session.undo());
    }

    private static DocumentCommand.Search replacement() {
        return new DocumentCommand.Search(DocumentCommand.SearchAction.REPLACE_ALL, "one", "two", SearchOptions.DEFAULT);
    }

    private static PreparedDocumentEdit.Completion perform(PreparedDocumentEdit prepared, StorageOperation operation)
        throws Exception {
        var task = new FutureTask<>(() -> prepared.perform(operation));
        var worker = new Thread(task, "test-prepared-command");
        worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
        return task.get();
    }
}
