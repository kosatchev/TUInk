package dev.tuink.workbench.format;

import dev.tuink.editor.command.DocumentChangeLimitException;
import dev.tuink.editor.command.DocumentCommandResult;
import dev.tuink.editor.document.ViewId;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.editor.session.document.PreparedDocumentFormat;
import dev.tuink.editor.storage.DocumentEncodingException;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.workbench.open.DocumentReopenWorkflow;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** One cancellable conversion or re-read; immutable work is admitted by its captured session owner. */
public class DocumentFormatWorkflow {
    /** Owner-thread feedback for the captured question; the frontend supplies its presentation. */
    public interface Question { void preparing(boolean busy); }
    public record Outcome(boolean succeeded, String message) {}
    private final DocumentIoController io;
    private EditorDocumentSession owner;
    private Question question;
    private PreparedDocumentFormat format;
    private DocumentReopenWorkflow.Request reopen;
    private DocumentIoController.Operation operation;

    public DocumentFormatWorkflow(DocumentIoController io) { this.io = io; }
    public boolean affects(EditorDocumentSession document) { return owner != null && owner == document; }
    public boolean autoformatting() { return owner != null && question == null && format != null; }

    public void autoformat(EditorDocumentSession document, ViewId view, BooleanSupplier live, Consumer<Outcome> complete) {
        if (io.busy()) { complete.accept(new Outcome(false, "A file operation is already in progress")); return; }
        try {
            startFormat(document, null, document.prepareFormatChange(view, DocumentFormatSpec.autoIndentation()), live, complete, true);
        } catch (DocumentChangeLimitException | IllegalStateException | IllegalArgumentException failure) {
            clear(); complete.accept(new Outcome(false, error(failure)));
        }
    }
    public void format(EditorDocumentSession document, ViewId view, DocumentFormatSpec specification, Question question,
        BooleanSupplier live, Consumer<Outcome> complete) {
        if (io.busy()) { complete.accept(new Outcome(false, "A file operation is already in progress")); return; }
        try { startFormat(document, question, document.prepareFormatChange(view, specification), live, complete, false); }
        catch (DocumentChangeLimitException | IllegalStateException | IllegalArgumentException failure) {
            clear(); complete.accept(new Outcome(false, failure.getMessage()));
        }
    }
    private void startFormat(EditorDocumentSession document, Question question, PreparedDocumentFormat prepared,
        BooleanSupplier live, Consumer<Outcome> complete, boolean inferred) {
        begin(document, question); format = prepared;
        io.submit(prepared::perform, result -> {
            clear();
            if (!live.getAsBoolean()) { prepared.cancel(); return; }
            if (result.failure() != null) complete.accept(new Outcome(false, error(result.failure())));
            else publish(complete, () -> {
                var accepted = document.completeFormatChange(prepared, result.value());
                if (!(accepted instanceof DocumentCommandResult.Applied applied))
                    return new Outcome(false, "Document changed; review the indentation and try again");
                String message = inferred
                    ? applied.performed() ? "Indentation formatted: " + result.value().description() + "; save to write the file"
                        : "Indentation already matches " + result.value().description()
                    : applied.performed() ? "Document format changed; save to write the file" : "Document format is unchanged";
                return new Outcome(true, message);
            });
        });
        if (owner == document && format == prepared) operation = io.pendingOperation();
    }
    public void reopen(EditorDocumentSession document, ViewId view, DocumentOpenMode mode, boolean confirmDiscard,
        ResourceMode resourceMode, Question question, BooleanSupplier live, Predicate<DocumentLoad> reopenAllowed, Consumer<Outcome> complete) {
        if (io.busy()) { complete.accept(new Outcome(false, "A file operation is already in progress")); return; }
        try {
            var prepared = DocumentReopenWorkflow.prepare(document, view, mode, confirmDiscard, resourceMode);
            begin(document, question); reopen = prepared;
            io.submit(prepared::read, result -> {
                clear();
                if (!live.getAsBoolean()) {
                    DocumentReopenWorkflow.complete(prepared, result.value(), result.failure(), false, reopenAllowed); return;
                }
                publish(complete, () -> {
                    var decision = DocumentReopenWorkflow.complete(prepared, result.value(), result.failure(), true, reopenAllowed);
                    return switch (decision.outcome()) {
                        case REOPENED -> new Outcome(true, "Document reopened with the selected encoding");
                        case CONFLICT -> new Outcome(false, "File is owned by another tab; the draft is kept");
                        case STALE -> new Outcome(false, "Document changed; review the encoding and try again");
                        case FAILED -> new Outcome(false, error(decision.failure()));
                        case CANCELLED -> throw new IllegalStateException("A current reopen was cancelled during admission");
                    };
                });
            });
            if (owner == document && reopen == prepared) operation = io.pendingOperation();
        } catch (DocumentChangeLimitException | IllegalStateException | IllegalArgumentException failure) {
            clear(); complete.accept(new Outcome(false, failure.getMessage()));
        }
    }
    public void cancel() {
        if (owner == null) return;
        if (format != null) format.cancel();
        if (reopen != null) reopen.cancel();
        if (operation != null && io.pendingOperation() == operation) io.cancelRead();
        clear();
    }
    private void begin(EditorDocumentSession document, Question question) {
        owner = document; this.question = question;
        if (question != null) question.preparing(true);
    }
    private void clear() {
        if (question != null) question.preparing(false);
        owner = null; question = null; format = null; reopen = null; operation = null;
    }
    private static String error(Throwable failure) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause())
            if (cause instanceof DocumentEncodingException encoding)
                return String.format(Locale.ROOT, "U+%04X cannot encode: %s", encoding.codePoint(), encoding.charsetName());
        return failure.getMessage() == null ? "File operation failed; the draft is kept" : failure.getMessage();
    }
    private static void publish(Consumer<Outcome> complete, Supplier<Outcome> admission) {
        Outcome result;
        try { result = admission.get(); }
        catch (DocumentChangeLimitException | IllegalStateException | IllegalArgumentException failure) { result = new Outcome(false, error(failure)); }
        complete.accept(result);
    }
}
