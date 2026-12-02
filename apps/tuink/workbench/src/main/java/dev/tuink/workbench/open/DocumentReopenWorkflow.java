package dev.tuink.workbench.open;

import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.PreparedDocumentReopen;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import java.io.IOException;
import java.util.Objects;
import java.util.function.Predicate;

/** Reopen capture and admission; the session retains revision, discard and view-lifetime fences. */
public final class DocumentReopenWorkflow {
    private DocumentReopenWorkflow() { }

    public record Request(EditorDocumentSession document, PreparedDocumentReopen operation) {
        public Request { Objects.requireNonNull(document); Objects.requireNonNull(operation); }
        public DocumentLoad read() throws IOException { return operation.read(); }
        public boolean cancel() { return operation.cancel(); }
    }
    public enum Outcome { REOPENED, CONFLICT, STALE, CANCELLED, FAILED }
    public record Result(Outcome outcome, IOException failure) {
        public Result {
            Objects.requireNonNull(outcome);
            if ((outcome == Outcome.FAILED) != (failure != null)) throw new IllegalArgumentException("Only a failed read has an I/O failure");
        }
    }

    public static Request prepare(EditorDocumentSession document, ViewId view, DocumentOpenMode mode,
        boolean discardUnsaved, ResourceMode resourceMode) {
        return new Request(document, document.prepareReopen(view, mode, discardUnsaved, resourceMode));
    }

    public static Result complete(Request request, DocumentLoad loaded, IOException failure, boolean current,
        Predicate<DocumentLoad> admissionAllowed) {
        Objects.requireNonNull(request); Objects.requireNonNull(admissionAllowed);
        if (!current) { request.cancel(); return new Result(Outcome.CANCELLED, null); }
        if (failure != null) return new Result(Outcome.FAILED, failure);
        Objects.requireNonNull(loaded, "Reopen requires a loaded document or a failure");
        if (!admissionAllowed.test(loaded)) { request.cancel(); return new Result(Outcome.CONFLICT, null); }
        return new Result(request.document().completeReopen(request.operation(), loaded) ? Outcome.REOPENED : Outcome.STALE, null);
    }
}
