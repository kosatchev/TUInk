package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.workbench.notes.NotesSaveWorkflow;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Adapts terminal source ownership and local filenames to the shared Notes save preparation. */
final class NotesSavePolicy implements SaveWorkflow.PrepareSave {
    private final NotesSaveWorkflow<TuiDocumentSession> workflow;
    NotesSavePolicy(Predicate<TuiDocumentSession> eligible, Function<TuiDocumentSession, Path> path, Consumer<String> notice) {
        this(eligible, path, notice, Instant::now);
    }
    NotesSavePolicy(Predicate<TuiDocumentSession> eligible, Function<TuiDocumentSession, Path> path,
        Consumer<String> notice, Supplier<Instant> clock) {
        workflow = new NotesSaveWorkflow<>(TuiDocumentSession::document, eligible, session -> {
            Path value = path.apply(session); return value == null ? null : value.getFileName().toString();
        }, notice, clock);
    }
    void beginIntent() { workflow.beginIntent(); }
    void beginIntent(Object identity) { workflow.beginIntent(identity); }
    String warning(DocumentId document) { return workflow.warning(document); }
    void retainDocuments(Set<DocumentId> documents) { workflow.retainDocuments(documents); }
    @Override public void prepare(TuiDocumentSession session) throws IOException { workflow.prepare(session); }
}
