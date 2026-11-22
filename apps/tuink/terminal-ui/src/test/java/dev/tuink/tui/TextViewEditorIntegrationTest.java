package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.flow.TextViewPreferences.Feature.*;
import static dev.tuink.tui.flow.TextViewPreferences.View.EDITOR;
import dev.tuink.core.Position;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class TextViewEditorIntegrationTest {
    @TempDir Path directory;
    @Test void numberGutterCanBeHiddenAndTheOptionalColumnFollowsTheTextCaret() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("abc", "def"))) {
            assertFalse(window.ui.textOptions(EDITOR).cursorColumn());
            window.ui.toggleTextOption(EDITOR, ACTIVE_LINE_NUMBER);
            window.ui.toggleTextOption(EDITOR, LINE_NUMBERS);
            window.frame();
            int first = window.rowStartingWith(" abc");
            int second = window.rowStartingWith(" def");
            assertFalse(window.screenStyle(second, 2).underline());
            window.ui.toggleTextOption(EDITOR, CURSOR_COLUMN);
            window.active().state().setCursor(new Position(0, 1));
            window.frame();
            assertTrue(window.screenStyle(first, 2).inverse());
            assertTrue(window.screenStyle(second, 2).underline());
            assertFalse(window.screenStyle(second, 1).underline());
            window.ui.toggleTextOption(EDITOR, CURSOR_COLUMN);
            window.frame();
            assertFalse(window.screenStyle(second, 2).underline());
        }
    }
}
