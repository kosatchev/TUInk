package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class NotesModeMutationLifetimeTest {
    @TempDir Path directory;

    @Test void aQueuedMoveUndoAppliesItsBindingAfterANotesRoundTripWithoutTakingOverTheNewPicker() throws Exception {
        Path root = Files.createDirectory(directory.resolve("vault"));
        var vault = new VaultConfiguration(root, "notes", "attachments", false);
        VaultConfiguration.create(vault, StorageOperation.untracked());
        Files.createDirectories(vault.notesRoot());
        Path destination = Files.createDirectory(root.resolve("destination"));
        var tasks = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(root, "document.md", false, List.of("original"), tasks::addLast)) {
            window.event(new TextInput("draft "));
            var source = window.active();
            var session = source.documentSession();
            List<String> draft = source.tabSession().model().snapshotLines();
            long textRevision = source.tabSession().model().revision();
            window.controller.openFolder(root);
            window.await(() -> window.ui.notesAvailable && !window.ui.sidebar.tree.loading());
            assertTrue(window.ui.sidebar.notesMode());
            assertFalse(window.ui.sidebar.expanded(SidebarState.Content.NOTES));
            assertEquals(SidebarState.Content.FOLDERS, window.ui.sidebar.content);
            var tree = window.ui.sidebar.tree;
            var operations = tree.operations();
            long projectGeneration = window.ui.project.generation();
            assertTrue(tree.select(window.document));
            window.frame();

            window.command(TuinkCommand.EXPLORER_MOVE);
            completeNext(tasks, window);
            window.await(() -> window.controller.explorerFileDialog().inspected != null
                && !window.controller.explorerFileDialog().tree.loading());
            window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL));
            window.event(new PasteEvent(destination.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.controller.explorerFileDialog().tree.loading());
            var moveDialog = window.controller.explorerFileDialog();
            assertEquals(destination, moveDialog.destinationFolder());
            for (int step = 0; step < 5 && moveDialog.focus.focused().orElse(null) != ExplorerFileDialogView.Target.APPLY; step++)
                window.event(KeyStroke.of(KeyStroke.Key.TAB));
            assertEquals(ExplorerFileDialogView.Target.APPLY, moveDialog.focus.focused().orElseThrow());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            completeNext(tasks, window);
            Path moved = destination.resolve(window.document.getFileName());
            assertNull(window.controller.explorerFileDialog());
            assertEquals(moved, JvmDocumentStorage.pathOf(source.state().getCurrentResource()));
            assertTrue(window.ui.sidebar.canUndo());
            var beforeRecovery = source.tabSession().engine().captureRecoverySnapshot();
            assertEquals(moved, JvmDocumentStorage.pathOf(beforeRecovery.currentResource()));
            assertTrue(beforeRecovery.dirty());

            // History mutations have no blocking Files dialog, so mode commands remain real user input.
            window.command(TuinkCommand.EXPLORER_UNDO);
            assertTrue(window.documentIo.busy()); assertEquals(1, tasks.size());
            var mutation = window.documentIo.pendingOperation();
            window.command(TuinkCommand.NOTES_OVERVIEW);
            assertTrue(window.ui.sidebar.notesMode());
            window.command(TuinkCommand.NOTES_EXIT_MODE);
            assertTrue(window.ui.sidebar.notesMode());
            assertEquals(SidebarState.Content.FOLDERS, window.ui.sidebar.content);
            assertSame(tree, window.ui.sidebar.tree);
            assertSame(operations, window.ui.sidebar.tree.operations(), "Tree/operations identity cannot detect a Files→Notes→Files lifetime change");
            assertEquals(root, window.ui.project.root()); assertEquals(projectGeneration, window.ui.project.generation());
            assertSame(mutation, window.documentIo.pendingOperation());

            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.FOLDER_OPEN);
            window.await(() -> !source.uiState().openFileTree.loading());
            window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL));
            window.event(new PasteEvent(root.resolve("unsubmitted picker draft").toString()));
            var picker = source.uiState().openFileTree;
            Path pickerRoot = picker.root();
            var location = source.uiState().openFileFocusState.location();
            String locationText = location.text();
            int locationCursor = location.cursor(), selectionStart = location.selectionStart(), selectionEnd = location.selectionEnd();
            assertTrue(source.uiState().openFileMode); assertTrue(source.uiState().choosingFolder);
            assertFalse(window.ui.sidebar.focused);
            assertEquals(OpenFileInputRouter.Focus.LOCATION, source.uiState().openFileFocusState.focus());
            assertSame(mutation, window.documentIo.pendingOperation());

            completeNext(tasks, window);

            assertFalse(window.documentIo.busy()); assertTrue(tasks.isEmpty());
            assertFalse(Files.exists(moved)); assertEquals("original", Files.readString(window.document));
            assertEquals(window.document, JvmDocumentStorage.pathOf(source.state().getCurrentResource()),
                "The actual move receipt must update the document even after its mode owner was revoked");
            assertSame(session, window.active().documentSession());
            assertEquals(source.presentationId(), window.selected().presentationId());
            assertEquals(1, window.tabs.size()); assertEquals(1, window.context.presentations().size());
            assertTrue(source.state().isDirty()); assertEquals(draft, source.tabSession().model().snapshotLines());
            assertEquals(textRevision, source.tabSession().model().revision());
            var recovery = source.tabSession().engine().captureRecoverySnapshot();
            assertTrue(recovery.dirty()); assertEquals(draft, recovery.lines());
            assertEquals(window.document, JvmDocumentStorage.pathOf(recovery.currentResource()));
            assertEquals(beforeRecovery.fileMetadata(), recovery.fileMetadata());
            assertEquals(beforeRecovery.saveDisposition(), recovery.saveDisposition());
            assertNotNull(recovery.fileBaseline());
            assertSame(tree, window.ui.sidebar.tree); assertSame(operations, window.ui.sidebar.tree.operations());
            assertEquals(root, window.ui.project.root()); assertEquals(projectGeneration, window.ui.project.generation());
            assertTrue(window.ui.sidebar.notesMode());
            assertEquals(SidebarState.Content.FOLDERS, window.ui.sidebar.content); assertTrue(source.uiState().modalState.isNone());
            assertTrue(source.uiState().openFileMode); assertTrue(source.uiState().choosingFolder);
            assertSame(picker, source.uiState().openFileTree); assertEquals(pickerRoot, picker.root());
            assertSame(location, source.uiState().openFileFocusState.location());
            assertEquals(locationText, location.text()); assertEquals(locationCursor, location.cursor());
            assertEquals(selectionStart, location.selectionStart()); assertEquals(selectionEnd, location.selectionEnd());
            assertEquals(OpenFileInputRouter.Focus.LOCATION, source.uiState().openFileFocusState.focus());
            assertFalse(window.ui.sidebar.focused, "A revoked Files mode must not steal the replacement picker's focus");
        }
    }

    private static void completeNext(ArrayDeque<Runnable> tasks, EditorWindowFixture window) {
        assertEquals(1, tasks.size()); tasks.removeFirst().run(); window.frame();
    }
}
