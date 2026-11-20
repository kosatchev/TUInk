package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.command.CommandInvocation;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProjectionCommandIntegrationTest {
    @TempDir Path directory;

    @Test void closedSourceSearchDoesNotNavigateAStoredQuery() throws Exception {
        try (var window = new EditorWindowFixture(directory, "source.txt", false, List.of("first needle", "second needle"))) {
            window.selected().uiState().searchQueryInput.set("needle");
            var cursor = window.active().state().getCursor();
            var selection = window.active().state().getSelectionAnchor();
            assertFalse(window.selected().uiState().searchMode);
            window.command(TuinkCommand.SEARCH_NEXT);
            window.command(TuinkCommand.SEARCH_PREVIOUS);
            assertEquals(cursor, window.active().state().getCursor());
            assertEquals(selection, window.active().state().getSelectionAnchor());
            window.command(TuinkCommand.SEARCH_OPEN);
            window.command(TuinkCommand.SEARCH_NEXT);
            assertNotEquals(cursor, window.active().state().getCursor());
        }
    }

    @Test void windowRoutesSupportedProjectionCommandsAndRefusesDocumentAndMarkdownOperations() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# Source"))) {
            var calls = new ArrayList<String>();
            var projection = new PresentationCommandsTest.Projection(PresentationCommandsTest.projectionCommands(calls));
            window.context.addProjection(projection);
            window.context.activatePresentation(projection.presentationId());
            window.ui.showDocumentPathSetting = true;
            window.controller.prepareTurn();
            assertEquals(ActiveSurface.Kind.PROJECTION, window.controller.activeSurface().kind());
            assertFalse(window.controller.activeSurface().preview());
            var recipient = UiRecipient.presentation(projection, UiRecipient.Flow.LOCAL);
            for (var command : List.of(TuinkCommand.EDIT_COPY, TuinkCommand.EDIT_SELECT_ALL, TuinkCommand.SEARCH_OPEN,
                TuinkCommand.SEARCH_NEXT, TuinkCommand.SEARCH_PREVIOUS, TuinkCommand.SEARCH_CLOSE, TuinkCommand.DOCUMENT_SAVE_AS,
                TuinkCommand.DOCUMENT_SAVE, TuinkCommand.EDIT_PASTE, TuinkCommand.SEARCH_REPLACE,
                TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW, TuinkCommand.VIEW_PREVIEW_COPY_SOURCE, TuinkCommand.EDIT_UNDO))
                window.controller.invokeCommand(CommandInvocation.of(command.id()), recipient);
            assertEquals(List.of("copy:COPY", "copy:SELECT_ALL", "search:OPEN", "search:NEXT",
                "search:PREVIOUS", "search:CLOSE", "export"), calls);
            assertSame(projection, window.selected());
            assertEquals(1, window.context.tabs().size());
            assertFalse(projection.uiState().preview.active);
            assertFalse(projection.uiState().modalState.isSaveAs());
            assertEquals("# Source", java.nio.file.Files.readString(window.document));
        }
    }
}
