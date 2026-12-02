package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NotesSearch;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Notes opening preferences belong to normal overview admission, independently of source workflows. */
class NotesMarkdownOpenIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @CsvSource({"false,false", "true,false", "false,true", "true,true"})
    void normalNotesOpeningUsesItsOwnPreferencesAndPreservesAnExistingDirtyDocument(boolean both, boolean preview) throws Exception {
        var vault = vault();
        List<String> raw = lines("Closed note", "Body text");
        Path note = Files.writeString(vault.notesRoot().resolve("closed.md"), String.join("\n", raw));
        try (var window = new EditorWindowFixture(vault.root(), "keep.txt", false, List.of("original"))) {
            var original = window.active(); window.event(new TextInput("dirty "));
            ordinaryPreferences(window, !both, !preview);
            openVault(window, vault); notesPreferences(window, both, preview);
            selectOverviewNote(window, note); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.documentIo.busy() && note.equals(selectedPath(window)));

            var opened = window.context.presentations().subList(1, window.context.presentations().size());
            assertEquals(both ? 2 : 1, opened.size());
            assertEquals(preview, window.selected() instanceof PreviewTab);
            assertEquals(preview && !both ? 1 : 2, window.tabs.size());
            if (both) {
                var source = assertInstanceOf(TerminalEditorApp.EditorTab.class, opened.getFirst());
                var projection = assertInstanceOf(PreviewTab.class, opened.getLast());
                assertEquals(source.groupId(), projection.groupId());
                var live = assertInstanceOf(DocumentPreview.LiveSource.class, projection.source());
                assertEquals(source.documentSession().viewId(), live.viewId());
                assertEquals(raw, source.tabSession().model().snapshotLines());
            } else if (preview) {
                var frozen = assertInstanceOf(DocumentPreview.ClosedSnapshot.class, ((PreviewTab) opened.getFirst()).source());
                assertEquals(raw, frozen.source().text().lines(), "Preview-only admission retains the complete raw frontmatter snapshot");
            } else assertInstanceOf(TerminalEditorApp.EditorTab.class, opened.getFirst());
            assertSame(original, window.context.source(original.documentSession().viewId()));
            assertEquals(List.of("dirty original"), original.tabSession().model().snapshotLines()); assertTrue(original.state().isDirty());
            assertEquals("original", Files.readString(window.document));
            assertEquals(String.join("\n", raw), Files.readString(note));
            assertEquals(!both, window.ui.markdownOpenBothTabsSetting); assertEquals(!preview, window.ui.markdownOpenInPreviewSetting);
        }
    }

    @Test void closedPropertiesUseSourceAndBodyHitsHonorPreviewOnlyWithExactRawCoordinates() throws Exception {
        var vault = vault();
        Path properties = Files.writeString(vault.notesRoot().resolve("properties.md"), String.join("\n", lines("Metadata title", "Properties body")));
        List<String> searchRaw = lines("Search title", "body prefix\nbefore needle after");
        Path searched = Files.writeString(vault.notesRoot().resolve("search.md"), String.join("\n", searchRaw));
        try (var window = new EditorWindowFixture(vault.root(), "keep.txt", false, List.of("original"))) {
            var original = window.active(); window.event(new TextInput("dirty "));
            ordinaryPreferences(window, true, true);
            openVault(window, vault); notesPreferences(window, false, true);
            selectOverviewNote(window, properties);
            window.command(TuinkCommand.NOTES_PROPERTIES);
            window.await(() -> window.ui.notesDialog != null && properties.equals(selectedPath(window)));
            assertInstanceOf(TerminalEditorApp.EditorTab.class, window.selected());
            assertEquals("Metadata title", window.ui.notesDialog.title.text());
            assertTrue(window.context.presentations().stream().noneMatch(PreviewTab.class::isInstance));
            assertFalse(window.active().state().isDirty());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.await(() -> window.ui.notesDialog == null);

            search(window, "needle"); openBodyHit(window, searched);
            window.await(() -> searched.equals(selectedPath(window)) && window.selected() instanceof PreviewTab
                && window.preview().ready() && window.preview().resultTarget() != null && window.preview().resultProjection() != null);
            var preview = assertInstanceOf(PreviewTab.class, window.selected());
            var frozen = assertInstanceOf(DocumentPreview.ClosedSnapshot.class, preview.source());
            assertEquals(searchRaw, frozen.source().text().lines());
            assertFalse(frozen.subject().unsavedExternalChanges()); assertFalse(window.ui.sidebar.focused);
            var target = window.preview().resultTarget();
            assertTrue(target.matches(frozen.source().text().documentId(), frozen.source().text().revision()));
            assertEquals(new TextRange(new TextPosition(8, 7), new TextPosition(8, 13)), target.range());
            assertEquals("needle", target.query());
            assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, window.preview().resultProjection().kind());
            assertEquals(2, window.tabs.size(), "Preview-only search admission must not create a hidden editing owner");
            assertEquals(3, window.context.presentations().size());
            assertTrue(window.tabs.stream().noneMatch(tab -> searched.equals(JvmDocumentStorage.pathOf(tab.state().getCurrentResource()))));
            assertEquals(List.of("dirty original"), original.tabSession().model().snapshotLines()); assertTrue(original.state().isDirty());
            assertEquals(String.join("\n", searchRaw), Files.readString(searched));
        }
    }

    @Test void creatingANoteKeepsItsSourceDespitePreviewOnlyFutureOpeningPreferences() throws Exception {
        var vault = vault();
        try (var window = new EditorWindowFixture(vault.root(), "keep.txt", false, List.of("original"))) {
            ordinaryPreferences(window, true, true);
            openVault(window, vault); notesPreferences(window, false, true);
            window.command(TuinkCommand.NOTES_OVERVIEW);
            window.event(ctrl(KeyStroke.Key.N));
            window.await(() -> window.ui.notesDialog != null && window.ui.notesDialog.mode == NotesDialogs.Mode.NEW);
            window.event(new TextInput("Created source"));
            for (int step = 0; step < NotesDialogs.Target.values().length
                && window.ui.notesDialog.focus.focused().orElse(null) != NotesDialogs.Target.APPLY; step++)
                window.event(KeyStroke.of(KeyStroke.Key.TAB));
            assertEquals(NotesDialogs.Target.APPLY, window.ui.notesDialog.focus.focused().orElse(null));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.ui.notesDialog == null && window.selected() instanceof TerminalEditorApp.EditorTab
                && selectedPath(window) != null && selectedPath(window).startsWith(vault.notesRoot()));
            assertEquals("Created source", NoteDocument.parse(String.join("\n", window.active().tabSession().model().snapshotLines()),
                selectedPath(window).getFileName().toString()).metadata().title());
            assertFalse(window.active().state().isDirty()); assertEquals(2, window.tabs.size());
            assertTrue(window.context.presentations().stream().noneMatch(PreviewTab.class::isInstance));
        }
    }

    @Test void aFileOutsideTheVaultStillUsesOrdinaryMarkdownPreferencesWhileNotesIsActive() throws Exception {
        var vault = vault();
        Path outside = Files.writeString(directory.resolve("outside.md"), "# Ordinary outside\nbody");
        try (var window = new EditorWindowFixture(vault.root(), "keep.txt", false, List.of("original"))) {
            ordinaryPreferences(window, false, true);
            openVault(window, vault); notesPreferences(window, false, false);
            window.command(TuinkCommand.DOCUMENT_OPEN);
            window.await(() -> !window.tree.loading());
            window.tree.setRoot(directory); window.await(() -> !window.tree.loading());
            assertTrue(window.tree.select(outside)); window.frame();
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> !window.documentIo.busy() && outside.equals(selectedPath(window)));
            var preview = assertInstanceOf(PreviewTab.class, window.selected());
            assertInstanceOf(DocumentPreview.ClosedSnapshot.class, preview.source());
            assertEquals(1, window.tabs.size()); assertEquals(2, window.context.presentations().size());
            assertTrue(window.ui.sidebar.notesMode(), "The opened vault remains the workspace context");
            assertFalse(window.ui.notesMarkdownOpenBothTabsSetting); assertFalse(window.ui.notesMarkdownOpenInPreviewSetting);
        }
    }

    @Test void togglesDoNotRetireAnExistingDirtyNoteAndManualCtrlPKeepsItsLiveSource() throws Exception {
        var vault = vault();
        try (var window = new EditorWindowFixture(vault.notesRoot(), "current.md", false, lines("Current", "body"))) {
            var source = window.active();
            window.command(TuinkCommand.CURSOR_DOCUMENT_END); window.event(new TextInput(" dirty"));
            openVault(window, vault);
            notesPreferences(window, false, true);
            assertSame(source, window.selected()); assertEquals(1, window.context.presentations().size()); assertTrue(source.state().isDirty());
            window.command(TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_OPEN_BOTH_TABS);
            window.command(TuinkCommand.SETTINGS_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW);
            assertTrue(window.ui.markdownOpenBothTabsSetting); assertTrue(window.ui.markdownOpenInPreviewSetting);
            selectOverviewNote(window, window.document); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertSame(source, window.selected()); assertEquals(1, window.context.presentations().size());

            window.event(ctrl(KeyStroke.Key.P));
            window.await(() -> window.selected() instanceof PreviewTab);
            var projection = assertInstanceOf(PreviewTab.class, window.selected());
            var live = assertInstanceOf(DocumentPreview.LiveSource.class, projection.source());
            assertEquals(source.documentSession().viewId(), live.viewId());
            assertSame(source, window.context.source(live.viewId())); assertTrue(source.state().isDirty());
            notesPreferences(window, true, false);
            assertEquals(projection.presentationId(), window.selected().presentationId());
            assertEquals(2, window.context.presentations().size());
            window.event(ctrl(KeyStroke.Key.P));
            assertSame(source, window.selected()); assertTrue(source.state().isDirty());
        }
    }

    private VaultConfiguration vault() throws Exception {
        Path root = Files.createDirectory(directory.resolve("vault"));
        var config = VaultConfiguration.defaults(root);
        VaultConfiguration.create(config, StorageOperation.untracked());
        return config;
    }
    private static List<String> lines(String title, String body) {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of("---", "title: '" + title + "'", "tags: [Topic]",
            "favorited: false", "---", "# Heading", ""), body.lines()).toList();
    }
    private static void ordinaryPreferences(EditorWindowFixture window, boolean both, boolean preview) {
        window.ui.markdownOpenBothTabsSetting = both; window.ui.markdownOpenInPreviewSetting = preview;
    }
    private static void notesPreferences(EditorWindowFixture window, boolean both, boolean preview) {
        if (window.ui.notesMarkdownOpenBothTabsSetting != both) window.command(TuinkCommand.NOTES_TOGGLE_MARKDOWN_OPEN_BOTH_TABS);
        if (window.ui.notesMarkdownOpenInPreviewSetting != preview) window.command(TuinkCommand.NOTES_TOGGLE_MARKDOWN_OPEN_IN_PREVIEW);
        assertEquals(both, window.ui.notesMarkdownOpenBothTabsSetting); assertEquals(preview, window.ui.notesMarkdownOpenInPreviewSetting);
    }
    private static void openVault(EditorWindowFixture window, VaultConfiguration vault) throws Exception {
        window.resize(40, 110); window.controller.openFolder(vault.root());
        window.await(() -> window.ui.sidebar.notesMode() && window.ui.notesAvailable);
    }
    private static void selectOverviewNote(EditorWindowFixture window, Path path) throws Exception {
        window.await(() -> window.ui.sidebar.notes.rows().stream().anyMatch(row -> row.value().note() != null && row.value().note().path().equals(path)));
        window.command(TuinkCommand.NOTES_OVERVIEW); window.event(KeyStroke.of(KeyStroke.Key.HOME));
        for (int step = 0; step <= window.ui.sidebar.notes.rows().size()
            && (window.ui.sidebar.notes.selectedNote() == null || !path.equals(window.ui.sidebar.notes.selectedNote().path())); step++)
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertNotNull(window.ui.sidebar.notes.selectedNote()); assertEquals(path, window.ui.sidebar.notes.selectedNote().path());
    }
    private static void search(EditorWindowFixture window, String query) throws Exception {
        window.command(TuinkCommand.NOTES_SEARCH);
        window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput(query)); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> window.ui.sidebar.notesSearch.completed()
            && window.ui.sidebar.notesSearch.searchStatus().state() == ProjectSearchPresentation.State.COMPLETE);
    }
    private static void openBodyHit(EditorWindowFixture window, Path path) {
        var placed = window.ui.sidebar.placement.notesSearch(); int index = -1;
        for (int row = 0; row < placed.rows().size(); row++) {
            var hit = placed.rows().get(row).hit();
            if (hit != null && hit.id().equals(path.toString()) && hit.kind() == NotesSearch.Kind.BODY) { index = row; break; }
        }
        assertTrue(index >= 0);
        var content = placed.list().contentBounds(); int physical = index - placed.list().state().firstVisibleIndex();
        assertTrue(physical >= 0 && physical < content.height());
        window.pointer(PointerEvent.Kind.PRESS, content.y() + physical, content.x() + 2);
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    private static Path selectedPath(EditorWindowFixture window) {
        if (window.selected() instanceof TerminalEditorApp.EditorTab source) return JvmDocumentStorage.pathOf(source.state().getCurrentResource());
        if (window.selected() instanceof PreviewTab preview) {
            if (preview.source() instanceof DocumentPreview.ClosedSnapshot frozen) return JvmDocumentStorage.pathOf(frozen.source().binding().resource());
            var source = window.context.source(((DocumentPreview.LiveSource) preview.source()).viewId());
            return source == null ? null : JvmDocumentStorage.pathOf(source.state().getCurrentResource());
        }
        return null;
    }
    private static KeyStroke ctrl(KeyStroke.Key key) { return KeyStroke.of(key, KeyStroke.Modifier.CTRL); }
}
