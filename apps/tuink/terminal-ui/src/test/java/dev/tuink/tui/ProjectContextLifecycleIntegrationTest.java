package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.widget.ToolPalette;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class ProjectContextLifecycleIntegrationTest {
    @TempDir Path directory;

    @Test
    void hidingCollapsingReorderingResizingAndRebuildingFilesPreserveTheProjectSearch() throws Exception {
        Path scope = Files.createDirectory(directory.resolve("nested"));
        Path target = Files.writeString(scope.resolve("match.txt"), "before needle after");
        try (var window = new EditorWindowFixture(directory, false, List.of("original"))) {
            window.controller.openFolder(directory);
            window.await(() -> !window.ui.sidebar.tree.loading());
            var sidebar = window.ui.sidebar;
            var panel = sidebar.search;
            panel.scope = scope;
            window.command(TuinkCommand.PROJECT_SEARCH_OPEN);
            window.event(new TextInput("needle"));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            long projectGeneration = window.ui.project.generation();
            long searchGeneration = panel.resultGeneration;

            window.command(TuinkCommand.EXPLORER_TOGGLE);
            assertFalse(sidebar.visible);
            assertSearchLifetime(window, scope, projectGeneration, searchGeneration);
            window.command(TuinkCommand.EXPLORER_TOGGLE);
            sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.TOGGLE));
            sidebar.adopt(SidebarState.Content.SEARCH, change(ToolPalette.Action.MOVE_UP));
            sidebar.adopt(SidebarState.Content.FOLDERS, change(ToolPalette.Action.WIDER));
            window.resize(31, 112);
            assertFalse(sidebar.expanded(SidebarState.Content.SEARCH));
            assertEquals(SidebarState.Content.SEARCH, sidebar.order().getFirst());
            assertSearchLifetime(window, scope, projectGeneration, searchGeneration);
            window.await(() -> panel.finished != null);
            assertNull(panel.error);
            assertEquals(1, panel.matches());
            var finished = panel.finished;
            var rows = panel.rows;
            var oldTree = sidebar.tree;

            sidebar.close();
            window.frame();
            assertNull(sidebar.tree);
            assertSearchLifetime(window, scope, projectGeneration, searchGeneration);
            sidebar.open();
            window.await(() -> !sidebar.tree.loading());
            assertNotSame(oldTree, sidebar.tree);
            assertSearchLifetime(window, scope, projectGeneration, searchGeneration);
            assertSame(finished, panel.finished);
            assertSame(rows, panel.rows);

            window.command(TuinkCommand.PROJECT_SEARCH_OPEN);
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.documentIo.busy() && target.equals(
                JvmDocumentStorage.pathOf(window.active().state().getCurrentResource())));
            assertEquals(2, window.tabs.size(), "Search results must remain navigable after the Files tree is replaced");
        }
    }

    @Test
    void openingChangingAndClosingFoldersPreserveTheDirtySourceItsUndoAndItsLivePreview() throws Exception {
        Path first = Files.createDirectory(directory.resolve("first"));
        Path second = Files.createDirectory(directory.resolve("second"));
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# original"))) {
            window.event(new TextInput("draft "));
            var source = window.active();
            var document = source.documentSession().document();
            var view = source.documentSession().viewId();
            long revision = source.tabSession().model().revision();
            List<String> draft = source.tabSession().model().snapshotLines();
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.preview().ready());
            var preview = assertInstanceOf(PreviewTab.class, window.selected());
            var live = assertInstanceOf(DocumentPreview.LiveSource.class, preview.source());
            assertEquals(view, live.viewId());

            window.controller.openFolder(first);
            window.await(() -> !window.ui.sidebar.tree.loading());
            long firstGeneration = window.ui.project.generation();
            window.controller.openFolder(second);
            window.await(() -> !window.ui.sidebar.tree.loading());
            assertEquals(second, window.ui.project.root());
            assertEquals(firstGeneration + 1, window.ui.project.generation());
            window.command(TuinkCommand.FOLDER_CLOSE);

            assertNull(window.ui.project.root());
            assertEquals(firstGeneration + 2, window.ui.project.generation());
            assertSame(preview, window.selected());
            assertSame(source, window.context.source(view));
            assertSame(document, source.documentSession().document());
            assertTrue(document.ownsView(view));
            assertSame(preview, window.context.previewFor(view));
            assertEquals(2, window.context.presentations().size());
            assertEquals(revision, source.tabSession().model().revision());
            assertEquals(draft, source.tabSession().model().snapshotLines());
            assertTrue(source.state().isDirty());
            assertEquals("# original", Files.readString(window.document));

            window.command(TuinkCommand.TAB_PREVIOUS);
            window.command(TuinkCommand.EDIT_UNDO);
            assertSame(source, window.selected());
            assertEquals(List.of("# original"), source.tabSession().model().snapshotLines());
            window.command(TuinkCommand.EDIT_REDO);
            assertEquals(draft, source.tabSession().model().snapshotLines());
            window.command(TuinkCommand.TAB_NEXT);
            window.command(TuinkCommand.DOCUMENT_SAVE);
            window.await(() -> !window.documentIo.busy() && !source.state().isDirty());
            assertEquals(String.join("\n", draft), Files.readString(window.document));
            assertEquals(preview.presentationId(), window.selected().presentationId());
            assertNull(window.ui.project.root());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aQueuedMoveReceiptUpdatesTheDocumentWithoutTakingOverTheReplacementFolderPicker(boolean closeRoot) throws Exception {
        Path destination = Files.createDirectory(directory.resolve("destination"));
        Path nextRoot = Files.createDirectory(directory.resolve("next-root"));
        var tasks = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, false, List.of("original"), tasks::addLast)) {
            window.event(new TextInput("draft "));
            var source = window.active();
            var session = source.documentSession();
            window.controller.openFolder(directory);
            window.await(() -> !window.ui.sidebar.tree.loading());
            assertTrue(window.ui.sidebar.tree.select(window.document));
            window.frame();
            window.command(TuinkCommand.EXPLORER_MOVE);
            completeNext(tasks, window);
            window.await(() -> window.controller.explorerFileDialog().inspected != null
                && !window.controller.explorerFileDialog().tree.loading());
            window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL));
            window.event(new PasteEvent(destination.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.controller.explorerFileDialog().tree.loading());
            var dialog = window.controller.explorerFileDialog();
            assertEquals(destination, dialog.destinationFolder());
            for (int step = 0; step < 5 && dialog.focus.focused().orElse(null) != ExplorerFileDialogView.Target.APPLY; step++)
                window.event(KeyStroke.of(KeyStroke.Key.TAB));
            assertEquals(ExplorerFileDialogView.Target.APPLY, dialog.focus.focused().orElseThrow());
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            completeNext(tasks, window);
            assertNull(window.controller.explorerFileDialog());
            Path moved = destination.resolve(window.document.getFileName());
            assertEquals(moved, JvmDocumentStorage.pathOf(source.state().getCurrentResource()));
            assertTrue(window.ui.sidebar.canUndo());

            window.command(TuinkCommand.EXPLORER_UNDO);
            assertTrue(window.documentIo.busy());
            assertEquals(1, tasks.size());
            var mutation = window.documentIo.pendingOperation();
            if (closeRoot) window.command(TuinkCommand.FOLDER_CLOSE);
            else { window.controller.openFolder(nextRoot); window.frame(); }
            Path retainedRoot = window.ui.project.root();
            long retainedGeneration = window.ui.project.generation();
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.FOLDER_OPEN);
            window.await(() -> !source.uiState().openFileTree.loading());
            window.event(KeyStroke.of(KeyStroke.Key.L, KeyStroke.Modifier.CTRL));
            window.event(new PasteEvent(nextRoot.toString()));
            var picker = source.uiState().openFileTree;
            Path pickerRoot = picker.root();
            var location = source.uiState().openFileFocusState.location().text();
            assertTrue(source.uiState().openFileMode);
            assertTrue(source.uiState().choosingFolder);
            assertFalse(window.ui.sidebar.focused);
            assertEquals(OpenFileInputRouter.Focus.LOCATION, source.uiState().openFileFocusState.focus());
            assertSame(mutation, window.documentIo.pendingOperation());

            completeNext(tasks, window);

            assertFalse(window.documentIo.busy());
            assertFalse(Files.exists(moved));
            assertEquals("original", Files.readString(window.document));
            assertEquals(window.document, JvmDocumentStorage.pathOf(source.state().getCurrentResource()),
                "A completed mutation must apply its binding receipt after its old tree has been disposed");
            assertEquals(source.presentationId(), window.selected().presentationId());
            assertSame(session, window.active().documentSession());
            assertEquals(1, window.context.presentations().size());
            assertTrue(source.state().isDirty());
            assertEquals(List.of("draft original"), source.tabSession().model().snapshotLines());
            assertEquals(retainedRoot, window.ui.project.root());
            assertEquals(retainedGeneration, window.ui.project.generation());
            assertTrue(source.uiState().modalState.isNone());
            assertTrue(source.uiState().openFileMode);
            assertTrue(source.uiState().choosingFolder);
            assertSame(picker, source.uiState().openFileTree);
            assertEquals(pickerRoot, picker.root());
            assertEquals(location, source.uiState().openFileFocusState.location().text());
            assertEquals(OpenFileInputRouter.Focus.LOCATION, source.uiState().openFileFocusState.focus());
            assertFalse(window.ui.sidebar.focused, "An obsolete tree's success must not steal focus from the new picker");
        }
    }

    private void assertSearchLifetime(EditorWindowFixture window, Path scope, long projectGeneration, long searchGeneration) {
        assertEquals(directory, window.ui.project.root());
        assertEquals(projectGeneration, window.ui.project.generation());
        assertEquals(scope, window.ui.sidebar.search.scope);
        assertEquals("needle", window.ui.sidebar.search.query.text());
        assertEquals(searchGeneration, window.ui.sidebar.search.resultGeneration);
    }

    private static ToolPalette.Change change(ToolPalette.Action action) {
        return new ToolPalette.Change(action, ToolPalette.State.initial(), 0, 0);
    }

    private static void completeNext(ArrayDeque<Runnable> tasks, EditorWindowFixture window) {
        assertEquals(1, tasks.size());
        tasks.removeFirst().run();
        window.frame();
    }
}
