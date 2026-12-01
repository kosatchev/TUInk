package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.format.*;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class IndentationFormatControlsTest {
    @TempDir Path directory;
    private static final List<String> ORIGINAL = List.of("void f() {", "    before();", "    after();", "}");

    @Test void sourceStepIsAnEditableAutoFieldUnderTheShortIndentationList() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.c", false, ORIGINAL)) {
            assertTrue(window.screenRow(window.height - 1).contains("TAB:4Sp"));
            window.command(TuinkCommand.DOCUMENT_FORMAT);
            var draft = window.active().uiState().formatDialog;
            assertEquals(5, draft.indentChoices.size());
            var placed = DocumentFormatDialogView.place(draft, new Rect(0, 0, 80, 24), true);
            assertEquals(placed.indentation().bounds().x(), placed.sourceStep().bounds().x());
            assertEquals(5, placed.indentation().bounds().height());
            assertTrue(window.screenRow(placed.sourceStep().bounds().y() + 1)
                .substring(placed.bounds().x() + 1, placed.bounds().rightExclusive() - 1).isBlank(),
                "blank content row before Current");
            assertEquals(placed.bounds().bottomExclusive() - 1,
                placed.scope().target(DocumentFormatDialogView.Target.APPLY).orElseThrow().placement().bounds().y());
            assertEquals(placed.indentation().bounds().bottomExclusive() + 2, placed.sourceStep().bounds().y());
            assertEquals(List.of(DocumentFormatDialogView.Target.ENCODING, DocumentFormatDialogView.Target.EOL,
                DocumentFormatDialogView.Target.INDENTATION, DocumentFormatDialogView.Target.SOURCE_STEP,
                DocumentFormatDialogView.Target.APPLY, DocumentFormatDialogView.Target.CANCEL), placed.scope().tabOrder());
            for (int i = 0; i < 2; i++) window.event(KeyStroke.of(KeyStroke.Key.TAB));
            for (int i = 0; i < 3; i++) window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.event(KeyStroke.of(KeyStroke.Key.TAB));
            assertEquals(DocumentFormatDialogView.Target.SOURCE_STEP, draft.focus.focused().orElseThrow());
            assertEquals(0, draft.specification().sourceIndentStep());
            assertTrue(screen(window).contains("4 (auto)"));
            window.event(new TextInput("3"));
            assertEquals(3, draft.specification().sourceIndentStep());
            assertTrue(DocumentFormatDialogView.place(draft, new Rect(0, 0, 80, 24), true).cursor().isPresent());
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.event(new TextInput("99"));
            window.command(TuinkCommand.DOCUMENT_FORMAT_APPLY);
            assertNotNull(draft.error); assertTrue(draft.error.contains("1..32"));
            assertEquals(ORIGINAL, window.active().tabSession().model().snapshotLines());
            window.command(TuinkCommand.EDIT_SELECT_ALL); window.event(KeyStroke.of(KeyStroke.Key.BACKSPACE));
            assertEquals(0, draft.specification().sourceIndentStep());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(window.active().state().isDirty());
        }
    }
    @Test void spacePresetsKeepTheirLayoutAndTabsConvertWholeLevels() throws Exception {
        try (var window = new EditorWindowFixture(directory, "f.c", false, ORIGINAL)) {
            window.ui.mouseModeSetting = true;
            window.mouseAvailable = true;
            window.command(TuinkCommand.DOCUMENT_FORMAT);
            var draft = window.active().uiState().formatDialog;
            var before = DocumentFormatDialogView.place(draft, new Rect(0, 0, 80, 24), true);
            for (int index : List.of(4, 2)) {
                int row = before.indentation().bounds().y() + index;
                int column = before.indentation().bounds().x() + 1;
                window.pointer(PointerEvent.Kind.PRESS, row, column);
                window.pointer(PointerEvent.Kind.RELEASE, row, column);
                assertEquals(index == 4 ? 8 : 2, draft.specification().targetIndentStep());
                var after = DocumentFormatDialogView.place(draft, new Rect(0, 0, 80, 24), true);
                assertEquals(before.indentation().bounds(), after.indentation().bounds());
                assertEquals(before.sourceStep().bounds(), after.sourceStep().bounds());
            }
            window.event(KeyStroke.of(KeyStroke.Key.TAB));
            assertEquals(DocumentFormatDialogView.Target.SOURCE_STEP, draft.focus.focused().orElseThrow());
            window.event(new TextInput("4"));
            window.command(TuinkCommand.DOCUMENT_FORMAT_APPLY);
            window.await(() -> window.active().uiState().formatDialog == null);
            assertEquals("  before();", window.active().tabSession().model().getLine(1));
            assertTrue(window.screenRow(window.height - 1).contains("TAB:2Sp"));
            window.command(TuinkCommand.EDIT_UNDO); assertEquals(ORIGINAL, window.active().tabSession().model().snapshotLines());
        }
        try (var window = new EditorWindowFixture(directory, "f.py", false, List.of("if True:", "    pass"))) {
            window.command(TuinkCommand.DOCUMENT_FORMAT);
            window.event(KeyStroke.of(KeyStroke.Key.TAB)); window.event(KeyStroke.of(KeyStroke.Key.TAB));
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            var spec = window.active().uiState().formatDialog.specification();
            assertEquals(IndentationAction.CHANGE_LEVELS, spec.indentationAction());
            window.command(TuinkCommand.DOCUMENT_FORMAT_APPLY);
            window.await(() -> window.active().uiState().formatDialog == null);
            assertEquals("\tpass", window.active().tabSession().model().getLine(1));
        }
    }
    @Test void anUnknownSourceStepHasAnExplicitPlaceholder() throws Exception {
        try (var window = new EditorWindowFixture(directory, "notes.txt", false, List.of("    text"))) {
            window.command(TuinkCommand.DOCUMENT_FORMAT);
            assertTrue(screen(window).contains("Unknown"));
        }
    }
    private static String screen(EditorWindowFixture window) {
        return java.util.stream.IntStream.range(0, window.height).mapToObj(window::screenRow).collect(java.util.stream.Collectors.joining("\n"));
    }
}
