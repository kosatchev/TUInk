package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.PresentationGroupId;
import dev.tuink.editor.document.PresentationId;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class PresentationCommandsTest {
    @Test void selectionActivationIsIndependentOfSourceNavigationAndDocumentEditing() {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var commands = new PresentationCommands(null, null, null, null, null, calls::incrementAndGet, null);
        var surface = TestSurfaces.source(false).withKind(ActiveSurface.Kind.PROJECTION).withCapabilities(commands.capabilities());
        assertTrue(surface.allows(TuinkCommand.EDIT_INSERT_NEWLINE)); assertFalse(surface.allows(TuinkCommand.VIEW_REVEAL_SOURCE));
        assertTrue(commands.dispatch(TuinkCommand.EDIT_INSERT_NEWLINE)); assertEquals(1, calls.get());
        assertFalse(commands.dispatch(TuinkCommand.VIEW_REVEAL_SOURCE)); assertFalse(commands.dispatch(TuinkCommand.DOCUMENT_SAVE));
        assertFalse(commands.dispatch(TuinkCommand.EDIT_UNDO));
    }
    @Test void aProjectionCanCopySearchExportAndRevealWithoutAMarkdownOrDocumentOwner() {
        var calls = new ArrayList<String>();
        var commands = projectionCommands(calls);
        var surface = TestSurfaces.source(false).withKind(ActiveSurface.Kind.PROJECTION)
            .withCapabilities(commands.capabilities());
        assertFalse(surface.preview());
        for (var command : List.of(TuinkCommand.EDIT_COPY, TuinkCommand.EDIT_SELECT_ALL,
            TuinkCommand.SEARCH_OPEN, TuinkCommand.SEARCH_NEXT, TuinkCommand.SEARCH_PREVIOUS,
            TuinkCommand.SEARCH_CLOSE, TuinkCommand.DOCUMENT_SAVE_AS)) {
            assertTrue(surface.allows(command), command.name());
            assertTrue(commands.dispatch(command));
        }
        commands.revealSource().execute();
        assertEquals(List.of("copy:COPY", "copy:SELECT_ALL", "search:OPEN", "search:NEXT",
            "search:PREVIOUS", "search:CLOSE", "export", "source"), calls);
        for (var command : List.of(TuinkCommand.DOCUMENT_SAVE, TuinkCommand.DOCUMENT_FORMAT,
            TuinkCommand.DOCUMENT_REOPEN_ENCODING, TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW,
            TuinkCommand.VIEW_PREVIEW_COPY_SOURCE, TuinkCommand.VIEW_PREVIEW_COPY_TABLE_TSV,
            TuinkCommand.VIEW_PREVIEW_FOLLOW_LINK, TuinkCommand.VIEW_PREVIEW_NEXT_HEADING,
            TuinkCommand.VIEW_PREVIEW_PREVIOUS_HEADING, TuinkCommand.EDIT_UNDO, TuinkCommand.EDIT_REDO,
            TuinkCommand.EDIT_CUT, TuinkCommand.EDIT_PASTE, TuinkCommand.SEARCH_REPLACE))
            assertFalse(surface.allows(command), command.name());
        assertFalse(commands.dispatch(TuinkCommand.DOCUMENT_SAVE));
        assertFalse(commands.dispatch(TuinkCommand.EDIT_UNDO));
    }

    @Test void unsupportedContentDoesNotDisableEditingAnApplicationField() {
        var content = TestSurfaces.source(false).withKind(ActiveSurface.Kind.PROJECTION);
        assertFalse(content.allows(TuinkCommand.EDIT_COPY));
        assertFalse(content.allows(TuinkCommand.SEARCH_OPEN));
        assertFalse(content.allows(TuinkCommand.DOCUMENT_SAVE_AS));
        for (var command : List.of(TuinkCommand.EDIT_COPY, TuinkCommand.EDIT_SELECT_ALL,
            TuinkCommand.EDIT_CUT, TuinkCommand.EDIT_PASTE))
            assertTrue(content.withFocus(ActiveSurface.Focus.EDITABLE_TEXT).allows(command), command.name());
    }

    @Test void capabilityObservationDoesNotExecuteOperationsOrReadHistory() {
        var commands = new PresentationCommands(action -> fail(), action -> fail(), action -> fail(),
            () -> fail(), () -> fail(), new PresentationCommands.History(PresentationCommands.HistoryOwner.FROZEN_SUBJECT,
                () -> fail(), () -> fail(), action -> fail()));
        var capabilities = commands.capabilities();
        assertTrue(capabilities.copy()); assertTrue(capabilities.search()); assertTrue(capabilities.save());
        assertTrue(capabilities.export()); assertTrue(capabilities.revealSource());
        assertEquals(PresentationCommands.HistoryOwner.FROZEN_SUBJECT, capabilities.history());
    }

    @Test void historyCommandsUseOnlyTheirDeclaredOwnerAndCurrentDirection() {
        var calls = new ArrayList<PresentationCommands.HistoryAction>();
        var commands = new PresentationCommands(null, null, null, null, null,
            new PresentationCommands.History(PresentationCommands.HistoryOwner.FROZEN_SUBJECT,
                () -> true, () -> false, calls::add));
        assertTrue(commands.dispatch(TuinkCommand.EDIT_UNDO));
        assertTrue(commands.dispatch(TuinkCommand.EDIT_REDO));
        assertEquals(List.of(PresentationCommands.HistoryAction.UNDO), calls);
        assertFalse(PresentationCommands.NONE.dispatch(TuinkCommand.EDIT_UNDO));
        assertThrows(IllegalArgumentException.class, () -> new PresentationCommands.History(
            PresentationCommands.HistoryOwner.NONE, () -> true, () -> true, calls::add));
    }

    @Test void presentationMembershipAndLateCommandsSurviveReorderWithoutAcquiringAnEditingView() {
        var host = host();
        var source = host.newEditorTab();
        var calls = new ArrayList<String>();
        var projection = new Projection(projectionCommands(calls));
        var context = new TerminalEditorApp.SessionContext(List.of(source), 0);
        try {
            context.addProjection(projection); context.activatePresentation(projection.presentationId());
            var target = new PresentationCommands.Target(UiRecipient.presentation(projection, UiRecipient.Flow.LOCAL), projection.commands());
            assertNull(context.active()); assertNull(context.activeViewId());
            assertNull(TerminalEditorApp.documentId(projection));
            assertEquals(List.of(source), context.tabs());
            assertEquals("View", host.toPresentationTabItems(context, null).get(1).qualifier());
            assertTrue(context.movePresentation(projection.presentationId(), 0));
            assertEquals(0, context.activePresentationIndex());
            assertTrue(target.dispatch(TuinkCommand.EDIT_COPY, context, null));
            target.revealSource(context, null);
            assertEquals(List.of("copy:COPY", "source"), calls);
        } finally { projection.uiState().close(); source.uiState().close(); }
    }

    @Test void lateOperationsCannotFollowSelectionRebindingRetirementOrAReusedDisplayIndex() {
        var host = host();
        var source = host.newEditorTab();
        var calls = new ArrayList<String>();
        var projection = new Projection(projectionCommands(calls));
        var replacement = new Projection(projectionCommands(calls));
        var context = new TerminalEditorApp.SessionContext(List.of(source), 0);
        try {
            context.addProjection(projection); context.activatePresentation(projection.presentationId());
            var recipient = UiRecipient.presentation(projection, UiRecipient.Flow.LOCAL);
            var target = new PresentationCommands.Target(recipient, projection.commands());
            context.activatePresentation(source.presentationId());
            assertTrue(recipient.current(context, null));
            assertTrue(target.dispatch(TuinkCommand.DOCUMENT_SAVE_AS, context, null));
            target.revealSource(context, null);
            assertTrue(calls.isEmpty());
            context.activatePresentation(projection.presentationId());
            projection.uiState().presentationGeneration++;
            assertFalse(recipient.current(context, null));
            assertTrue(target.dispatch(TuinkCommand.EDIT_COPY, context, null));
            target.revealSource(context, null);
            context.removePresentation(projection.presentationId());
            context.addProjection(replacement); context.activatePresentation(replacement.presentationId());
            assertEquals(1, context.activePresentationIndex());
            assertTrue(target.dispatch(TuinkCommand.DOCUMENT_SAVE_AS, context, null));
            target.revealSource(context, null);
            assertTrue(calls.isEmpty());
        } finally { projection.uiState().close(); replacement.uiState().close(); source.uiState().close(); }
    }

    static PresentationCommands projectionCommands(List<String> calls) {
        return new PresentationCommands(action -> calls.add("copy:" + action), action -> calls.add("search:" + action),
            null, () -> calls.add("export"), () -> calls.add("source"), null);
    }

    static final class Projection implements WindowTab {
        private final PresentationId id = PresentationId.create();
        private final PresentationGroupId group = PresentationGroupId.create();
        private final TabUiState ui = new TabUiState();
        private final PresentationCommands commands;
        Projection(PresentationCommands commands) { this.commands = commands; }
        @Override public PresentationId presentationId() { return id; }
        @Override public PresentationGroupId groupId() { return group; }
        @Override public TabUiState uiState() { return ui; }
        @Override public PresentationCommands commands() { return commands; }
    }

    private static TerminalEditorApp host() {
        var host = new TerminalEditorApp(); host.styles = UiStyles.forTheme(UiStyles.Theme.CYAN); return host;
    }
}
