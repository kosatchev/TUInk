package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.TextReadPendingException;
import java.util.List;
import org.junit.jupiter.api.Test;

class EditorEnginePendingViewActionTest {
    @Test
    void aSuspendedViewActionRestoresPositionNavigationAndClipboard() {
        TextModel model = new TextModel(new SimpleLineBuffer());
        model.replaceLines(List.of("first", "second"));
        EditorState state = new EditorState();
        EditorClipboard clipboard = new EditorClipboard();
        clipboard.setText("original");
        EditorEngine engine = new EditorEngine(model, state, new LogicalEditorTextLayout(model), clipboard);
        EditorViewMemento before = state.viewMemento();
        long navigation = engine.navigationRevision();
        long clipboardRevision = clipboard.revision();

        assertThrows(TextReadPendingException.class, () -> engine.runViewAction(() -> {
            engine.moveCursorTo(new Position(1, 3));
            clipboard.setText("unpublished");
            throw new TextReadPendingException(operation -> {});
        }));

        assertEquals(before, state.viewMemento());
        assertEquals(navigation, engine.navigationRevision());
        assertEquals("original", clipboard.text());
        assertEquals(clipboardRevision, clipboard.revision());
    }

    @Test
    void aLaterSuspensionDoesNotRollbackAnAlreadyPublishedEdit() {
        TextModel model = new TextModel(new SimpleLineBuffer());
        EditorState state = new EditorState();
        EditorEngine engine = new EditorEngine(model, state, new LogicalEditorTextLayout(model));
        assertThrows(TextReadPendingException.class, () -> engine.runViewAction(() -> {
            engine.insertInput("X");
            throw new TextReadPendingException(operation -> {});
        }));
        assertEquals("X", model.getLine(0));
        assertEquals(new Position(0, 1), state.getCursor());
        assertTrue(engine.undo());
        assertEquals("", model.getLine(0));
    }
}
