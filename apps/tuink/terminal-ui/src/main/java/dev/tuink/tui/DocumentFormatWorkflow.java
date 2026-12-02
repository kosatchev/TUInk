package dev.tuink.tui;

import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.workbench.concurrent.DocumentIoController;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** Captures terminal form values for the shared format/reopen workflow. */
final class DocumentFormatWorkflow extends dev.tuink.workbench.format.DocumentFormatWorkflow {
    DocumentFormatWorkflow(DocumentIoController io) { super(io); }
    boolean affects(TuiDocumentSession session) { return super.affects(session.document()); }
    void autoformat(TuiDocumentSession session, BooleanSupplier live, Consumer<Outcome> complete) {
        super.autoformat(session.document(), session.viewId(), live, complete);
    }
    void apply(TuiDocumentSession session, DocumentFormatDialogView.State state, BooleanSupplier live,
        Predicate<DocumentLoad> reopenAllowed, Consumer<Outcome> complete) {
        apply(session, state, ResourceMode.AUTO, live, reopenAllowed, complete);
    }
    void apply(TuiDocumentSession session, DocumentFormatDialogView.State state, ResourceMode resourceMode,
        BooleanSupplier live, Predicate<DocumentLoad> reopenAllowed, Consumer<Outcome> complete) {
        Question question = busy -> { state.busy = busy; if (busy) state.error = null; };
        if (state.purpose == DocumentFormatDialogView.Purpose.FORMAT)
            super.format(session.document(), session.viewId(), state.specification(), question, live, complete);
        else super.reopen(session.document(), session.viewId(), state.openMode(), state.confirmDiscard,
            resourceMode, question, live, reopenAllowed, complete);
    }
}
