package dev.tuink.tui;

import dev.tuink.workbench.jvm.files.FileOperationWorkflow;
import dev.tuink.workbench.jvm.files.FileOperationWorkflow.*;
import dev.tuink.workbench.concurrent.DocumentIoController;
import dev.tuink.editor.session.document.DocumentSaveSubject;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuiframe.explorer.file.ExplorerFileService;
import dev.tuiframe.explorer.file.ExplorerOperations;
import java.util.concurrent.Callable;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Window-owned file actions with separate read inspection and durable mutation lifetimes. */
final class ExplorerFileController implements AutoCloseable {

    private final DocumentIoController io;
    private final Supplier<ExplorerOperations> operationsSource;
    private final Supplier<List<Binding>> bindings;
    private final Consumer<Outcome> accepted;
    private final Runnable invalidate;
    private ExplorerFileDialogView.State dialog;
    private DocumentIoController.Operation inspection;
    private boolean mutating;
    private record Inspection(ExplorerFileService.Target target, String unavailable) {}

    ExplorerFileController(DocumentIoController io, Supplier<ExplorerOperations> operationsSource, Supplier<List<Binding>> bindings,
        Consumer<Outcome> accepted, Runnable invalidate) {
        this.io = io; this.operationsSource = operationsSource; this.bindings = bindings; this.accepted = accepted; this.invalidate = invalidate;
    }

    ExplorerFileDialogView.State dialog() { return dialog; }
    boolean mutating() { return mutating; }

    void open(ExplorerFileService.Action action, Path source, Path parent) {
        open(action, source, parent, parent);
    }

    void open(ExplorerFileService.Action action, Path source, Path parent, Path root) {
        if (io.busy()) throw new IllegalStateException("A file operation is already in progress");
        close();
        var next = new ExplorerFileDialogView.State(action, source, parent, root);
        dialog = next;
        if (!next.creating()) {
            var operations = operationsSource.get();
            if (operations == null) return;
            io.submit(() -> {
                var target = operations.inspect(source);
                var availability = action == ExplorerFileService.Action.TRASH ? operations.trashAvailability(source) : null;
                return new Inspection(target, availability != null && !availability.available() ? availability.reason() : null);
            }, completion -> {
                inspection = null;
                if (dialog != next) return;
                if (completion.succeeded()) {
                    next.inspected = completion.value().target();
                    next.operationAvailable = completion.value().unavailable() == null;
                    next.error = completion.value().unavailable();
                }
                else next.error = completion.failure().getMessage();
                invalidate.run();
            });
            inspection = io.pendingOperation();
        }
        invalidate.run();
    }

    void confirm() {
        var draft = dialog;
        if (draft == null || mutating || io.busy()) return;
        if (!draft.operationAvailable || !draft.creating() && draft.inspected == null || !draft.destinationAllowed()) return;
        if (draft.naming() && draft.field.text().isBlank()) { draft.error = "Enter a name"; invalidate.run(); return; }
        var operations = operationsSource.get();
        if (operations == null) return;
        Path destination = draft.destinationFolder();
        String name = draft.naming() ? draft.field.text() : "";
        var target = draft.inspected;
        start(operations, draft.action, draft.source, draft, null,
            () -> operations.perform(draft.action, target, destination, name));
    }

    void move(ExplorerFileService.Target source, Path destination) {
        var operations = operationsSource.get();
        if (operations == null || mutating || io.busy()) return;
        start(operations, ExplorerFileService.Action.MOVE, source.path(), null, null,
            () -> operations.perform(ExplorerFileService.Action.MOVE, source, destination, ""));
    }

    void history(boolean redo) {
        var operations = operationsSource.get();
        if (operations == null || mutating || io.busy()) return;
        var entry = redo ? operations.redoEntry() : operations.undoEntry();
        if (entry == null) return;
        Path source = entry.source();
        start(operations, entry.action(), source, null, redo ? operations.redoLabel() : operations.undoLabel(),
            redo ? operations::redo : operations::undo);
    }

    private void start(ExplorerOperations operations, ExplorerFileService.Action action, Path source, ExplorerFileDialogView.State draft,
        String historyAction, Callable<ExplorerFileService.Result> mutation) {
        List<Binding> captured = bindings.get();
        if (captured.stream().anyMatch(binding -> binding.subject().io().busy())) {
            if (draft != null) draft.error = "Wait for document operations to finish";
            invalidate.run(); return;
        }
        mutating = true;
        if (draft != null) { draft.busy = true; draft.error = null; }
        io.submitMutation(() -> perform(operations, source, mutation, captured, historyAction), completion -> {
            mutating = false;
            if (draft != null) draft.busy = false;
            if (completion.succeeded()) {
                accepted.accept(completion.value());
                if (completion.value().result().succeeded()) {
                    if (draft != null && dialog == draft) { dialog = null; draft.close(); }
                } else if (draft != null && dialog == draft) draft.error = completion.value().result().failure().getMessage();
            } else {
                if (draft != null && dialog == draft) draft.error = completion.failure().getMessage();
                var failure = completion.failure() instanceof IOException problem ? problem
                    : new IOException("File operation failed", completion.failure());
                accepted.accept(new Outcome(new ExplorerFileService.Result(action,
                    source, null, false, false, failure), List.of(), operations, historyAction));
            }
            invalidate.run();
        });
        invalidate.run();
    }

    private Outcome perform(ExplorerOperations operations, Path source, Callable<ExplorerFileService.Result> mutation,
        List<Binding> captured, String historyAction) throws Exception {
        return FileOperationWorkflow.reconcile(operations, source, mutation, captured, historyAction);
    }


    @Override public void close() {
        if (mutating) return;
        if (inspection != null && io.pendingOperation() == inspection) io.cancelRead();
        inspection = null;
        if (dialog != null) dialog.close();
        dialog = null;
    }
}
