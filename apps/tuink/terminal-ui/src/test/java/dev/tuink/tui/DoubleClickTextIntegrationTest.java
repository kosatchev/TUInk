package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DoubleClickTextIntegrationTest {
    @TempDir Path directory;

    @Test void doubleClickCopiesTheSameWordThroughSourceMarkdownAndSearchFieldRouting() throws Exception {
        var lines = List.of("one **слово_42** three", "another line");
        try (var window = new EditorWindowFixture(directory, "words.md", false, lines)) {
            var source = window.active(); long revision = source.tabSession().model().revision();
            doubleClick(window, "слово_42");
            window.command(TuinkCommand.EDIT_COPY); assertEquals("слово_42", window.host.clipboard.text());

            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.preview() != null && window.preview().ready());
            doubleClick(window, "слово_42");
            window.command(TuinkCommand.EDIT_COPY); assertEquals("слово_42", window.host.clipboard.text());

            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new dev.tuiframe.input.TextInput("one needle_42 three"));
            doubleClick(window, "needle_42");
            window.command(TuinkCommand.EDIT_COPY); assertEquals("needle_42", window.host.clipboard.text());
            assertEquals(revision, source.tabSession().model().revision());
            assertEquals(lines, source.tabSession().model().snapshotLines());
            assertFalse(source.state().isDirty());
        }
    }
    private static void doubleClick(EditorWindowFixture window, String word) {
        for (int row = 1; row < window.height - 1; row++) {
            int column = window.screenRow(row).indexOf(word);
            if (column < 0) continue;
            for (int click = 0; click < 2; click++) {
                window.pointer(PointerEvent.Kind.PRESS, row, column + 2);
                window.pointer(PointerEvent.Kind.RELEASE, row, column + 2);
            }
            return;
        }
        fail("Missing displayed word: " + word);
    }
}
