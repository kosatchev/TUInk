package dev.tuink.editor.session.document;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.verification.MemoryDocumentStorage;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.FutureTask;
import org.junit.jupiter.api.Test;

class PreparedExternalDocumentSessionTest {
    @Test void externalProofRejectsAChangedOwnerThenPublishesFreshWorkWithoutCallingStorage() throws Exception {
        var storage = new MemoryDocumentStorage();
        DocumentLoad original = put(storage, "original");
        var session = EditorDocumentSession.create(new DocumentId("external"), List.of(""));
        session.openPrepared(original);
        var prepared = session.prepareExternal(session.binding());
        DocumentLoad disk = put(storage, "external");
        var task = new FutureTask<>(() -> prepared.compare(disk, StorageOperation.untracked()));
        Thread worker = new Thread(task); worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
        var comparison = task.get();
        session.execute(session.defaultViewId(), new DocumentCommand.Input("local "));
        assertFalse(session.acceptExternal(prepared, comparison, true));
        assertEquals(List.of("local original"), session.snapshot().lines());

        var fresh = session.prepareExternal(session.binding());
        var freshTask = new FutureTask<>(() -> fresh.compare(disk, StorageOperation.untracked()));
        worker = new Thread(freshTask); worker.start(); worker.join(5000);
        assertFalse(worker.isAlive());
        int calls = storage.calls();
        assertTrue(session.acceptExternal(fresh, freshTask.get(), true));
        assertEquals(calls, storage.calls());
        assertEquals(List.of("external"), session.snapshot().lines());
        assertTrue(session.undo());
        assertEquals(List.of("local original"), session.snapshot().lines());
    }

    private static DocumentLoad put(MemoryDocumentStorage storage, String text) throws Exception {
        storage.put("document.txt", text.getBytes(StandardCharsets.UTF_8));
        return storage.load(storage.resource("document.txt"), DocumentOpenMode.DETECT, false);
    }
}
