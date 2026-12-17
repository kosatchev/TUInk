package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.SearchFocus;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class RejectedFieldSubmissionTest {
    @TempDir Path directory;

    private static final PasteEvent TRUNCATED = new PasteEvent("partial", true);
    private static final KeyStroke ENTER = KeyStroke.of(KeyStroke.Key.ENTER);
    private static final KeyStroke SELECT_ALL = KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL);

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void rejectedFilenameCannotOverwriteTheSourceOrCreateTheOldTarget(boolean useDefault) throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            var target = directory.resolve("wrong.txt");
            var corrected = directory.resolve("corrected.txt");
            window.event(new TextInput("edit "));
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            if (!useDefault) {
                window.event(SELECT_ALL);
                window.event(new TextInput(target.toString()));
            }
            window.event(SELECT_ALL);
            window.event(TRUNCATED);
            window.event(ENTER);
            assertTrue(window.selected().uiState().modalState.isSaveAs());
            int row = window.rowStartingWith("Save As:");
            int column = window.screenRow(row).indexOf("[Save]") + 2;
            assertTrue(column >= 2);
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            window.pointer(PointerEvent.Kind.RELEASE, row, column);
            assertTrue(window.selected().uiState().modalState.isSaveAs());
            assertEquals("original", Files.readString(window.document));
            assertFalse(Files.exists(target));
            assertTrue(window.active().state().isDirty());

            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            SaveWorkflowIntegrationTest.submitFilename(window, corrected);
            assertEquals("edit original", Files.readString(corrected));
        }
    }

    @Test void correctionInTheSameDialogAllowsSavingAgain() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            var target = directory.resolve("copy.txt");
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            window.event(SELECT_ALL);
            window.event(TRUNCATED);
            window.event(new TextInput(target.toString()));
            window.event(ENTER);
            assertEquals("original", Files.readString(target));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void sourceStepRejectionSurvivesNavigationAndCopyUntilCorrected(boolean clipboard) throws Exception {
        var original = List.of("void f() {", "    before();", "    after();", "}");
        try (var window = new EditorWindowFixture(directory, "f.c", false, original)) {
            window.command(TuinkCommand.DOCUMENT_FORMAT);
            var draft = window.active().uiState().formatDialog;
            var tab = KeyStroke.of(KeyStroke.Key.TAB);
            window.event(tab); window.event(tab);
            window.event(KeyStroke.of(KeyStroke.Key.END));
            window.event(tab);
            assertEquals(DocumentFormatDialogView.Target.SOURCE_STEP, draft.focus.focused().orElseThrow());
            window.event(new TextInput("4"));
            window.event(SELECT_ALL);
            paste(window, "9".repeat(17), clipboard);
            assertNotNull(draft.error);
            window.command(TuinkCommand.EDIT_COPY);
            window.event(ENTER);
            window.command(TuinkCommand.DOCUMENT_FORMAT_APPLY);
            assertSame(draft, window.active().uiState().formatDialog);
            assertEquals(DocumentFormatDialogView.Target.SOURCE_STEP, draft.focus.focused().orElseThrow());
            assertFalse(window.active().state().isDirty());
            window.event(SELECT_ALL);
            window.event(KeyStroke.of(KeyStroke.Key.BACKSPACE));
            window.command(TuinkCommand.DOCUMENT_FORMAT_APPLY);
            window.await(() -> window.active().uiState().formatDialog == null);
            assertEquals("        before();", window.active().tabSession().model().getLine(1));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void searchDefaultsKeepTheOriginalPreferencesUntilTheRejectedFieldIsEdited(boolean clipboard) throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            var original = window.ui.searchPreferences;
            window.command(TuinkCommand.PROJECT_SEARCH_SETTINGS);
            var draft = window.ui.searchSettingsDialog;
            var tab = KeyStroke.of(KeyStroke.Key.TAB);
            for (int i = 0; i < 3; i++) window.event(tab);
            window.event(SELECT_ALL);
            window.event(new TextInput("*.stale"));
            window.event(SELECT_ALL);
            paste(window, "x".repeat(4097), clipboard);
            assertNotNull(draft.error);
            window.event(tab); window.event(tab);
            window.event(SELECT_ALL);
            window.event(new TextInput("4"));
            window.event(tab); window.event(tab); window.event(ENTER);
            assertSame(draft, window.ui.searchSettingsDialog);
            assertEquals(original, window.ui.searchPreferences);
            assertEquals(ProjectSearchSettingsDialog.Target.EXCLUSIONS, draft.focus.focused().orElseThrow());
            window.event(SELECT_ALL);
            paste(window, "*.ok", !clipboard);
            for (int i = 0; i < 4; i++) window.event(tab);
            window.event(ENTER);
            assertNull(window.ui.searchSettingsDialog);
            assertEquals("*.ok", window.ui.searchPreferences.exclusions());
            assertEquals(4, window.ui.searchPreferences.maximumFileMiB());
        }
    }

    private static void paste(EditorWindowFixture window, String text, boolean clipboard) {
        if (clipboard) {
            window.host.clipboard.setText(text);
            window.command(TuinkCommand.EDIT_PASTE);
        } else window.event(new PasteEvent(text, false));
    }

    @Test void bothSearchFieldsMustBeCorrectedBeforeReplacementButFindUsesOnlyTheQuery() throws Exception {
        try (var window = new EditorWindowFixture(directory, false, List.of("one one"))) {
            window.command(TuinkCommand.SEARCH_OPEN);
            window.event(new TextInput("one"));
            window.event(SELECT_ALL);
            window.event(TRUNCATED);
            window.focusSearch(SearchFocus.ALL_BUTTON);
            window.event(ENTER);
            assertEquals("one one", window.active().tabSession().model().getLine(0));

            window.focusSearch(SearchFocus.REPLACE);
            window.event(TRUNCATED);
            window.focusSearch(SearchFocus.FIND);
            window.event(SELECT_ALL);
            window.event(new TextInput("one"));
            window.event(ENTER);
            assertEquals(3, window.active().state().getCursor().col());
            window.command(TuinkCommand.SEARCH_REPLACE);
            int row = window.rowStartingWith("Replace:");
            int column = window.screenRow(row).indexOf("[Replace all]") + 2;
            assertTrue(column >= 2);
            window.pointer(PointerEvent.Kind.PRESS, row, column);
            window.pointer(PointerEvent.Kind.RELEASE, row, column);
            assertFalse(window.active().state().isDirty());
            window.focusSearch(SearchFocus.REPLACE);
            window.event(new TextInput("two"));
            window.command(TuinkCommand.SEARCH_REPLACE_ALL);
            assertEquals("two two", window.active().tabSession().model().getLine(0));
        }
    }
}
