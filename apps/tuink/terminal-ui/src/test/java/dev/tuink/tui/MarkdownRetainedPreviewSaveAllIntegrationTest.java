package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** Deleted-origin recovery through the last live Preview's window-close continuation. */
class MarkdownRetainedPreviewSaveAllIntegrationTest {
    @TempDir Path directory;

    @Test void cancellingQuitSaveAsKeepsTheDeletedDraftOwnerAndAnExplicitRetryRetainsUndo() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# Original"))) {
            var source = window.active(); var session = source.documentSession(); var id = session.document().documentId();
            window.event(new TextInput("draft "));
            window.controller.openFolder(directory);
            window.await(() -> window.ui.sidebar.tree != null && !window.ui.sidebar.tree.loading());
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready());
            window.command(TuinkCommand.TAB_PREVIOUS);
            window.command(TuinkCommand.TAB_CLOSE);
            window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready());
            assertInstanceOf(DocumentPreview.LiveSource.class, ((PreviewTab) window.selected()).source());
            assertEquals(1, window.context.presentations().size());
            assertSame(session, window.context.source(session.viewId()).documentSession());

            Files.delete(window.document);
            window.command(TuinkCommand.EXPLORER_REFRESH);
            window.await(() -> window.host.deletedNotices.hasUnsavedRemoval(id));
            assertNull(session.document().binding().resource());
            assertTrue(source.state().isDirty());
            assertEquals(List.of("draft # Original"), source.tabSession().model().snapshotLines());

            window.command(TuinkCommand.APP_QUIT);
            window.await(() -> screenContains(window, "Unsaved (1)"));
            window.event(new TextInput("y"));
            window.await(() -> window.selected().uiState().modalState.isSaveAs() && !window.documentIo.busy());
            Path cancelled = directory.resolve("cancelled.md");
            window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput(cancelled.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertTrue(window.controller.running());
            assertTrue(window.selected().uiState().modalState.isNone());
            assertSame(session, window.context.source(session.viewId()).documentSession());
            assertEquals(id, TerminalEditorApp.documentId(window.selected()));
            assertEquals(1, window.context.presentations().size());
            assertTrue(source.state().isDirty()); assertNull(session.document().binding().resource());
            assertTrue(window.host.deletedNotices.hasUnsavedRemoval(id));
            assertEquals(List.of("draft # Original"), source.tabSession().model().snapshotLines());
            assertFalse(Files.exists(cancelled)); assertFalse(Files.exists(window.document));

            Path recovered = directory.resolve("recovered.md");
            window.command(TuinkCommand.DOCUMENT_SAVE);
            window.await(() -> window.selected().uiState().modalState.isSaveAs());
            window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput(recovered.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.documentIo.busy() && !source.state().isDirty() && Files.exists(recovered));
            assertTrue(window.controller.running(), "Cancelling Quit prevents a later explicit Save from exiting the window");
            assertSame(session, window.context.source(session.viewId()).documentSession());
            assertEquals(recovered, JvmDocumentStorage.pathOf(session.document().binding().resource()));
            assertEquals("draft # Original", Files.readString(recovered));
            assertFalse(Files.exists(window.document)); assertFalse(Files.exists(cancelled));
            assertFalse(window.host.deletedNotices.hasUnsavedRemoval(id));
            window.event(ctrl(KeyStroke.Key.P));
            window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab);
            assertSame(session, window.active().documentSession(), "Returning to Source must retain the saved document and its history");
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(window.ui.sidebar.focused, "Undo must target the document rather than the Files operation history");
            assertEquals(ActiveSurface.Focus.CONTENT, window.controller.activeSurface().focus());
            window.command(TuinkCommand.EDIT_UNDO);
            assertEquals(List.of("# Original"), source.tabSession().model().snapshotLines());
            assertTrue(source.state().isDirty());
            assertEquals("draft # Original", Files.readString(recovered));
        }
    }

    private static boolean screenContains(EditorWindowFixture window, String text) {
        for (int row = 0; row < window.height; row++) if (window.screenRow(row).contains(text)) return true;
        return false;
    }
    private static KeyStroke ctrl(KeyStroke.Key key) { return KeyStroke.of(key, KeyStroke.Modifier.CTRL); }
}
