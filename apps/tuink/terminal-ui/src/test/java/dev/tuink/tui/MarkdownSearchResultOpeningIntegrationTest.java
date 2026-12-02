package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import dev.tuink.workbench.open.ResourceRangeRequest;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.core.Position;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class MarkdownSearchResultOpeningIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest @CsvSource({"false,false,false", "false,true,false", "false,false,true", "false,true,true",
        "true,false,false", "true,true,false", "true,false,true", "true,true,true"})
    void closedMarkdownResultHonorsOpeningPreferencesWithoutAHiddenEditingOwner(boolean notes, boolean both, boolean preview) throws Exception {
        Path workspace = directory;
        dev.tuink.notes.jvm.VaultConfiguration vault = null;
        if (notes) {
            workspace = Files.createDirectory(directory.resolve("vault"));
            vault = dev.tuink.notes.jvm.VaultConfiguration.defaults(workspace);
            dev.tuink.notes.jvm.VaultConfiguration.create(vault, dev.tuink.editor.storage.StorageOperation.untracked());
        }
        Path note = (vault == null ? workspace : vault.notesRoot()).resolve("closed.md");
        byte[] bytes = "\uFEFF# Header\r\nbefore **needle** after\r\n".getBytes(StandardCharsets.UTF_8);
        Files.write(note, bytes);
        try (var window = new EditorWindowFixture(workspace, "keep.txt", false, List.of("original"))) {
            var original = window.active(); window.event(new TextInput("dirty "));
            window.ui.markdownOpenBothTabsSetting = notes ? !both : both; window.ui.markdownOpenInPreviewSetting = notes ? !preview : preview;
            window.ui.notesMarkdownOpenBothTabsSetting = both; window.ui.notesMarkdownOpenInPreviewSetting = preview;
            window.controller.openFolder(workspace);
            if (notes) window.await(() -> window.ui.sidebar.notesMode() && window.ui.notesAvailable);
            search(window, "needle"); openHit(window, note);
            window.await(() -> note.equals(path(window)) && (preview ? window.preview() != null && window.preview().ready()
                && window.preview().resultProjection() != null : window.active().state().getSelectionAnchor() != null));
            assertEquals(preview, window.selected() instanceof PreviewTab);
            assertEquals(both ? 3 : 2, window.context.presentations().size());
            assertEquals(preview && !both ? 1 : 2, window.tabs.size());
            var range = new TextRange(new TextPosition(1, 9), new TextPosition(1, 15));
            if (preview) {
                assertEquals(range, window.preview().resultTarget().range());
                assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, window.preview().resultProjection().kind());
                assertFalse(window.preview().selection.snapshot().selected());
                assertEquals("", window.preview().searchQuery);
                if (!both) {
                    var frozen = assertInstanceOf(DocumentPreview.ClosedSnapshot.class, ((PreviewTab) window.selected()).source());
                    assertEquals(List.of("# Header", "before **needle** after", ""), frozen.source().text().lines());
                    assertEquals(BomKind.UTF_8, frozen.source().metadata().bomKind());
                    assertEquals(List.of("\r\n", "\r\n"), frozen.source().metadata().lineSeparators());
                }
            } else {
                assertEquals(new Position(1, 9), window.active().state().getSelectionAnchor());
                assertEquals(new Position(1, 15), window.active().state().getCursor());
            }
            assertSame(original.documentSession(), window.context.source(original.documentSession().viewId()).documentSession());
            assertTrue(original.state().isDirty()); assertEquals("dirty original", original.tabSession().model().getLine(0));
            assertArrayEquals(bytes, Files.readAllBytes(note));
        }
    }

    @Test void dirtyLiveSourceWinsAndItsExactResultTransfersThroughPairedAndSameSlotCtrlP() throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("# Heading", "before **needle** after"))) {
            var source = window.active(); var view = source.documentSession().viewId();
            window.event(new TextInput("dirty "));
            window.ui.markdownOpenInPreviewSetting = true;
            window.ui.markdownReplaceTabOnToggleSetting = true;
            window.controller.openFolder(directory); search(window, "needle"); openHit(window, window.document);
            window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready() && window.preview().resultProjection() != null);
            var first = assertInstanceOf(DocumentPreview.LiveSource.class, ((PreviewTab) window.selected()).source());
            assertEquals(view, first.viewId()); assertEquals(1, window.tabs.size());
            assertSame(source.documentSession(), window.context.source(view).documentSession());
            assertTrue(source.state().isDirty()); assertEquals("# Heading", Files.readAllLines(window.document).get(0));
            var target = window.preview().resultTarget();
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            assertInstanceOf(TerminalEditorApp.EditorTab.class, window.selected());
            assertEquals(new Position(1, 9), window.active().state().getSelectionAnchor());
            assertEquals(new Position(1, 15), window.active().state().getCursor());
            assertEquals(1, window.context.presentations().size());
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.preview().ready() && window.preview().resultProjection() != null);
            assertTrue(((PreviewTab) window.selected()).replacesSource()); assertEquals(target, window.preview().resultTarget());
            assertEquals(1, window.context.presentations().size()); assertSame(source.documentSession(), window.context.source(view).documentSession());
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.command(TuinkCommand.CURSOR_LEFT);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.preview().ready());
            assertNull(window.preview().resultTarget(), "Manual Source navigation revokes the result even if the same Preview is reused");
            assertTrue(source.state().isDirty());
        }
    }

    @Test void firstFrameOfANewPairSynchronizesLocalFindPreferencesWithoutCancellingTheResult() throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("# Heading", "before **needle** after"))) {
            var source = window.active();
            source.uiState().searchUi = new SearchController.SearchUiOptions(true,
                dev.tuink.editor.search.SearchOptions.MatchMode.REGEX, false, true);
            window.ui.markdownOpenInPreviewSetting = true;
            window.controller.openFolder(directory); search(window, "needle"); openHit(window, window.document);
            window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready() && window.preview().resultProjection() != null);
            assertEquals(source.uiState().searchUi, window.selected().uiState().searchUi);
            assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, window.preview().resultProjection().kind());
            assertEquals(new TextRange(new TextPosition(1, 9), new TextPosition(1, 15)), window.preview().resultTarget().range());
            window.frame(); assertNotNull(window.preview().resultTarget());
            assertEquals("", window.preview().searchQuery);
        }
    }

    @Test void hiddenDestinationHasNoInventedHighlightAndCtrlPSelectsItsOriginalRawRange() throws Exception {
        String raw = "[label](needle.md)";
        Path note = Files.writeString(directory.resolve("closed.md"), raw);
        try (var window = new EditorWindowFixture(directory, false, List.of("keep"))) {
            window.ui.markdownOpenInPreviewSetting = true; window.ui.markdownReplaceTabOnToggleSetting = true;
            window.controller.openFolder(directory); search(window, "needle.md"); openHit(window, note);
            window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready() && window.preview().resultProjection() != null);
            var id = window.selected().presentationId();
            assertEquals(MarkdownPreviewActions.ProjectionKind.HIDDEN, window.preview().resultProjection().kind());
            assertTrue(window.preview().resultProjection().ranges().isEmpty());
            assertFalse(window.preview().resultNotice().isEmpty());
            assertEquals(1, window.tabs.size());
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab && note.equals(path(window))
                && window.active().state().getSelectionAnchor() != null);
            assertEquals(id, window.selected().presentationId()); assertEquals(2, window.context.presentations().size());
            assertEquals(new Position(0, 8), window.active().state().getSelectionAnchor());
            assertEquals(new Position(0, 17), window.active().state().getCursor());
            assertEquals(raw, window.active().tabSession().model().getLine(0));
            assertEquals(raw, Files.readString(note));
        }
    }

    @Test void aFrozenViewWithTheSameBindingAndAnotherRetainedTextCannotStandInForTheSearchedDiskVersion() throws Exception {
        Path note = Files.writeString(directory.resolve("closed.md"), "# Disk\nneedle original");
        try (var window = new EditorWindowFixture(directory, false, List.of("keep"))) {
            var resource = JvmDocumentStorage.resource(note);
            var loaded = resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.DETECT, false);
            var retainedText = new dev.tuink.editor.document.DocumentSnapshot(new dev.tuink.editor.document.DocumentId("independent-retained"), 0,
                List.of("# Fake", "needle retained"));
            var captured = new dev.tuink.editor.storage.FrozenDocumentSource(retainedText, loaded.metadata(),
                new dev.tuink.editor.storage.ResourceBinding(resource, loaded.disposition(), loaded.baseline()),
                dev.tuink.editor.storage.DocumentOpenMode.forMetadata(loaded.metadata()));
            var retained = new PreviewTab(window.active()).freeze(captured);
            assertFalse(((DocumentPreview.ClosedSnapshot) retained.source()).subject().hasLocalEdits());
            assertFalse(retained.provesRead(captured));
            window.context.addStandalonePreview(retained);
            window.ui.markdownOpenInPreviewSetting = true;
            window.controller.openFolder(directory); search(window, "needle"); openHit(window, note);
            window.await(() -> window.selected() instanceof PreviewTab && window.selected() != retained
                && window.preview().ready() && window.preview().resultProjection() != null);
            var current = assertInstanceOf(DocumentPreview.ClosedSnapshot.class, ((PreviewTab) window.selected()).source());
            assertEquals(captured.binding(), current.source().binding());
            assertEquals(List.of("# Disk", "needle original"), current.source().text().lines());
            assertEquals(List.of("# Fake", "needle retained"), ((DocumentPreview.ClosedSnapshot) retained.source()).source().text().lines());
            assertEquals(1, window.tabs.size(), "Neither frozen view constructs a hidden editing owner");
        }
    }

    @Test void savingAsAnotherNameWithoutTextChangesRevokesTheOldBindingResult() throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("needle"))) {
            var source = window.active(); long revision = source.tabSession().model().revision();
            window.controller.openFolder(directory); search(window, "needle");
            var old = window.ui.sidebar.search.groups.values().iterator().next().matches.get(0);
            var expected = new ResourceRangeRequest.Version(old.target().documentId(), old.target().revision(), -1,
                old.target().readVersion().version(), old.target().resource().id());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            Path renamed = directory.resolve("renamed.md");
            SaveWorkflowIntegrationTest.submitFilename(window, renamed);
            window.await(() -> renamed.equals(JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding())) && !window.documentIo.busy());
            assertEquals(revision, source.tabSession().model().revision());
            assertFalse(expected.bindingMatches(source.documentSession().document().binding()));
            assertNull(source.uiState().searchResultTarget);
            assertEquals("needle", Files.readString(renamed));
            assertEquals("needle", Files.readString(window.document));
        }
    }

    private static void search(EditorWindowFixture window, String query) throws Exception {
        boolean notes = window.ui.sidebar.notesMode();
        var previous = window.ui.sidebar.search.finished;
        window.command(notes ? TuinkCommand.NOTES_SEARCH : TuinkCommand.PROJECT_SEARCH_OPEN);
        window.event(KeyStroke.of(KeyStroke.Key.A, KeyStroke.Modifier.CTRL)); window.event(new TextInput(query));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> notes ? window.ui.sidebar.notesSearch.completed()
                && window.ui.sidebar.notesSearch.finished.outcome() == dev.tuink.project.search.ProjectSearch.Outcome.COMPLETE
            : window.ui.sidebar.search.finished != null && window.ui.sidebar.search.finished != previous);
        if (!notes) assertNull(window.ui.sidebar.search.error);
    }
    private static void openHit(EditorWindowFixture window, Path path) {
        if (window.ui.sidebar.notesMode()) {
            var placed = window.ui.sidebar.placement.notesSearch(); int index = -1;
            for (int row = 0; row < placed.rows().size(); row++) {
                var hit = placed.rows().get(row).hit();
                if (hit != null && hit.id().equals(path.toString()) && hit.kind() == dev.tuink.notes.NotesSearch.Kind.BODY) { index = row; break; }
            }
            assertTrue(index >= 0); var content = placed.list().contentBounds();
            int physical = index - placed.list().state().firstVisibleIndex();
            assertTrue(physical >= 0 && physical < content.height());
            window.pointer(PointerEvent.Kind.PRESS, content.y() + physical, content.x() + 2);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); return;
        }
        var placed = window.ui.sidebar.placement.search(); int index = -1;
        for (int row = 0; row < placed.capturedRows().size(); row++) {
            var hit = placed.capturedRows().get(row).match();
            if (hit != null && path.equals(JvmDocumentStorage.pathOf(hit.target().resource()))) { index = row; break; }
        }
        assertTrue(index >= 0); var content = placed.list().contentBounds();
        int physical = index - placed.list().state().firstVisibleIndex();
        assertTrue(physical >= 0 && physical < content.height());
        window.pointer(PointerEvent.Kind.PRESS, content.y() + physical, content.x() + 2);
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    private static Path path(EditorWindowFixture window) {
        if (window.selected() instanceof TerminalEditorApp.EditorTab source)
            return JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding());
        var preview = (PreviewTab) window.selected();
        return preview.source() instanceof DocumentPreview.ClosedSnapshot frozen ? JvmDocumentStorage.boundPhysicalPath(frozen.source().binding())
            : JvmDocumentStorage.boundPhysicalPath(window.context.source(((DocumentPreview.LiveSource) preview.source()).viewId()).documentSession().document().binding());
    }
}
