package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class EditorEngineHistoryRetentionTest {
    @Test void localCheckpointsSurviveUndoPruningAndBranchingWithoutLoadingText() {
        TextModel model = new TextModel(new SimpleLineBuffer());
        EditorEngine engine = new EditorEngine(model, new EditorState(), new LogicalEditorTextLayout(model));
        var history = engine.document().history.checkpoints;
        history.enabled(true);
        var original = model.captureLineSource();
        history.capture(original, model.fileMetadata(), dev.tuink.editor.storage.ResourceBinding.unbound(),
            dev.tuink.editor.storage.DocumentCheckpoints.Kind.OPENED);
        for (int step = 0; step < 505; step++) { engine.moveDocumentEnd(false); engine.insertInput("x"); }
        for (int step = 0; step < 500; step++) assertTrue(engine.undo());
        assertFalse(engine.undo()); engine.insertInput("branch"); assertFalse(engine.redo());
        assertEquals("", history.entries().getFirst().text().lineText(0).toString());
        assertSame(original, history.entries().getFirst().text());
    }
    @Test
    void growingHistoryRetainsFiveHundredStepsAcrossReplayAndBranching() {
        TextModel model = new TextModel(new SimpleLineBuffer());
        EditorEngine engine = new EditorEngine(model, new EditorState(), new LogicalEditorTextLayout(model));
        engine.setGutterDiffMode(GutterDiffMode.DISABLED);
        engine.setAutoIndentEnabled(false);
        engine.setAutoPairsEnabled(false);
        engine.setAutoListEnabled(false);

        for (int step = 0; step < 505; step++) {
            engine.moveDocumentEnd(false); // Keep each edit in its own undo group.
            engine.insertInput("x");
        }
        assertEquals("x".repeat(505), model.getLine(0));
        undoAllRetainedSteps(engine);
        assertEquals("xxxxx", model.getLine(0));
        assertTrue(engine.state().isDirty(), "The discarded initial savepoint must not be manufactured");
        redoAllRetainedSteps(engine);
        assertEquals("x".repeat(505), model.getLine(0));

        assertTrue(engine.undo());
        engine.moveDocumentEnd(false);
        engine.insertInput("y");
        assertFalse(engine.redo(), "A new branch discards only the old redo branch");
        undoAllRetainedSteps(engine);
        assertEquals("xxxxx", model.getLine(0));
        redoAllRetainedSteps(engine);
        assertEquals("x".repeat(504) + "y", model.getLine(0));
        assertEquals(new Position(0, 505), engine.state().getCursor());
    }

    private static void undoAllRetainedSteps(EditorEngine engine) {
        for (int step = 0; step < 500; step++) assertTrue(engine.undo(), "Missing undo step " + step);
        assertFalse(engine.undo(), "History must retain its existing five-hundred-step limit");
    }

    private static void redoAllRetainedSteps(EditorEngine engine) {
        for (int step = 0; step < 500; step++) assertTrue(engine.redo(), "Missing redo step " + step);
        assertFalse(engine.redo());
    }
}
