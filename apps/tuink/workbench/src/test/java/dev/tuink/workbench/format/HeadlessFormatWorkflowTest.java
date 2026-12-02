package dev.tuink.workbench.format;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.command.DocumentCommand;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.format.DocumentFormatSpec;
import dev.tuink.editor.format.LineEndingPolicy;
import dev.tuink.editor.session.document.EditorDocumentSession;
import dev.tuink.workbench.concurrent.DocumentIoController;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class HeadlessFormatWorkflowTest {
    private static EditorDocumentSession document() { return EditorDocumentSession.create(new DocumentId("format"), List.of("one", "two")); }
    @Test void aPreparedConversionCannotReplaceNewerTextOrMetadata() {
        var jobs = new ArrayDeque<Runnable>(); var document = document();
        var outcomes = new ArrayList<DocumentFormatWorkflow.Outcome>(); var busy = new ArrayList<Boolean>();
        try (var io = new DocumentIoController(jobs::add)) {
            var workflow = new DocumentFormatWorkflow(io);
            workflow.format(document, document.defaultViewId(), new DocumentFormatSpec(null, LineEndingPolicy.CRLF), busy::add, () -> true, outcomes::add);
            jobs.remove().run();
            document.execute(document.defaultViewId(), new DocumentCommand.Input("typed "));
            io.collect();
            assertFalse(outcomes.get(0).succeeded()); assertEquals("typed one", document.snapshot().line(0));
            assertEquals("\n", document.metadata().defaultLineSeparator()); assertEquals(List.of(true, false), busy);
        }
    }
    @Test void cancellingARetiredConversionCannotCancelTheReplacementRead() {
        var jobs = new ArrayDeque<Runnable>(); var document = document(); var results = new ArrayList<String>();
        try (var io = new DocumentIoController(jobs::add)) {
            var workflow = new DocumentFormatWorkflow(io);
            workflow.format(document, document.defaultViewId(), new DocumentFormatSpec(null, LineEndingPolicy.CRLF), ignored -> {}, () -> true,
                ignored -> fail("The abandoned conversion cannot publish"));
            assertTrue(io.cancelRead());
            io.submit(() -> "next", completion -> results.add(completion.value())); var next = io.pendingOperation();
            workflow.cancel(); assertSame(next, io.pendingOperation()); assertFalse(workflow.affects(document));
            while (!jobs.isEmpty()) jobs.remove().run();
            assertTrue(io.collect(next)); assertEquals(List.of("next"), results);
        }
    }
    @Test void anAcceptedConversionChangesTheSharedDocumentWithoutAFrontend() {
        var document = document(); var outcomes = new ArrayList<DocumentFormatWorkflow.Outcome>();
        try (var io = new DocumentIoController(Runnable::run)) {
            var workflow = new DocumentFormatWorkflow(io);
            workflow.format(document, document.defaultViewId(), new DocumentFormatSpec(null, LineEndingPolicy.CRLF), ignored -> {}, () -> true, outcomes::add);
            assertTrue(workflow.affects(document)); io.collect();
            assertTrue(outcomes.get(0).succeeded()); assertEquals("\r\n", document.metadata().defaultLineSeparator());
            assertTrue(document.status().dirty()); assertFalse(workflow.affects(document));
        }
    }
}
