package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PasteEvent;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuink.core.Position;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.notes.NotesSearch;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The real input/frame/save pipeline with canonical vault files and independently running workers. */
class NotesWindowIntegrationTest {
    @TempDir Path directory;
    private static final Instant CREATED = Instant.parse("2019-11-03T19:34:20.783Z");
    private static final Instant OLD = Instant.parse("2020-01-26T11:00:40.328Z");

    @Test void creatingANoteRequiresCorrectingEachRejectedField() throws Exception {
        var vault = vault();
        try (var window = window(vault, "existing.md", "Disk title", "body")) {
            openVault(window, vault);
            window.event(ctrl(KeyStroke.Key.N));
            window.await(() -> window.ui.notesDialog != null);
            var draft = window.ui.notesDialog;
            window.event(new TextInput("StaleTitle"));
            window.event(ctrl(KeyStroke.Key.A));
            window.host.clipboard.setText("x".repeat(16_385));
            window.command(TuinkCommand.EDIT_PASTE);
            assertNotNull(draft.error);
            dialogFocus(window, NotesDialogs.Target.TAGS);
            window.event(new PasteEvent("partial", true));
            submitDialog(window);
            assertSame(draft, window.ui.notesDialog);
            assertFalse(draft.busy);
            assertEquals(NotesDialogs.Target.TITLE, draft.focus.focused().orElseThrow());
            window.event(ctrl(KeyStroke.Key.A));
            window.event(new TextInput("Corrected"));
            submitDialog(window);
            assertFalse(draft.busy);
            assertEquals(NotesDialogs.Target.TAGS, draft.focus.focused().orElseThrow());
            window.host.clipboard.setText("Work");
            window.command(TuinkCommand.EDIT_PASTE);
            submitDialog(window);
            Path created = vault.notesRoot().resolve("Corrected.md");
            window.await(() -> window.ui.notesDialog == null && Files.exists(created));
            assertEquals(List.of("Work"), read(created).metadata().tags());
            assertFalse(Files.exists(vault.notesRoot().resolve("StaleTitle.md")));
        }
    }

    @Test void canonicalVaultActivatesShortcutsAndCreationPreservesTheAuthoritativeDirtySource() throws Exception {
        VaultConfiguration vault = vault();
        try (var window = window(vault, "existing.md", "Disk title", "body")) {
            var original = window.active();
            openVault(window, vault);
            window.command(TuinkCommand.NOTES_OVERVIEW);
            assertEquals(SidebarState.Content.NOTES, window.ui.sidebar.content);
            assertTrue(window.ui.sidebar.focused);
            assertNotNull(window.ui.sidebar.placement.notes());
            assertNotNull(window.ui.sidebar.tree);

            window.command(TuinkCommand.NOTES_PROPERTIES);
            window.await(() -> window.ui.notesDialog != null);
            window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput("Live title"));
            dialogFocus(window, NotesDialogs.Target.TAGS);
            window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput("Work/Java"));
            submitDialog(window);
            window.await(() -> window.ui.notesDialog == null && row(window, window.document) != null
                && row(window, window.document).title().equals("Live title"));
            assertSame(original, window.active());
            assertTrue(original.state().isDirty());
            assertEquals(List.of("Work/Java"), row(window, window.document).tags());
            assertEquals("Disk title", read(window.document).metadata().title());

            search(window, "Live title");
            assertEquals(SidebarState.Content.NOTE_SEARCH, window.ui.sidebar.content);
            assertEquals(ProjectSearchPresentation.State.COMPLETE, window.ui.sidebar.notesSearch.searchStatus().state());
            assertEquals(1, window.ui.sidebar.notesSearch.groups.size());
            assertTrue(window.ui.sidebar.placement.notesSearch().rows().stream()
                .anyMatch(result -> result.hit() != null && result.hit().kind() == NotesSearch.Kind.TITLE));

            window.event(ctrl(KeyStroke.Key.N));
            window.await(() -> window.ui.notesDialog != null && window.ui.notesDialog.mode == NotesDialogs.Mode.NEW);
            window.event(new TextInput("Created UI")); submitDialog(window);
            window.await(() -> window.ui.notesDialog == null && window.selected() instanceof TerminalEditorApp.EditorTab
                && path(window.active()) != null && !path(window.active()).equals(window.document));
            var created = window.active();
            Path createdPath = path(created);
            assertEquals(vault.notesRoot(), createdPath.getParent());
            NoteMetadata metadata = read(createdPath).metadata();
            assertEquals("Created UI", metadata.title());
            assertNotNull(metadata.created());
            assertEquals(metadata.created(), metadata.modified(), "Initialization captures one timestamp before CREATE_NEW");
            assertFalse(created.state().isDirty());
            assertInstanceOf(FileBaseline.class, created.documentSession().document().binding().version());
            assertTrue(window.tabs.contains(original));
            assertTrue(original.state().isDirty());
            window.await(() -> row(window, window.document) != null && row(window, window.document).dirty()
                && row(window, window.document).title().equals("Live title"));
            assertEquals("Disk title", read(window.document).metadata().title());
        }
    }

    @Test void sourceSaveAddsOnlyTheDateUndoEntryAndCleanSaveKeepsTheYamlDate() throws Exception {
        VaultConfiguration vault = vault();
        try (var window = window(vault, "note.md", "Title", "body")) {
            openVault(window, vault);
            var source = window.active();
            append(window, " draft");
            List<String> draft = source.tabSession().model().snapshotLines();
            window.event(ctrl(KeyStroke.Key.S));
            window.await(() -> !source.state().isDirty() && !window.documentIo.busy());
            Instant savedDate = read(window.document).metadata().modified();
            assertNotEquals(OLD, savedDate);
            assertEquals(CREATED, read(window.document).metadata().created());
            assertTrue(Files.readString(window.document).endsWith("body draft"));

            window.command(TuinkCommand.EDIT_UNDO);
            window.await(() -> source.state().isDirty() && parsed(source).metadata().modified().equals(OLD));
            assertEquals(draft, source.tabSession().model().snapshotLines(), "Undo date retains the previous body edit");
            window.command(TuinkCommand.EDIT_REDO);
            window.await(() -> !source.state().isDirty());
            byte[] beforeCleanSave = Files.readAllBytes(window.document);
            window.event(ctrl(KeyStroke.Key.S));
            window.await(() -> !window.documentIo.busy());
            assertEquals(savedDate, read(window.document).metadata().modified());
            assertArrayEquals(beforeCleanSave, Files.readAllBytes(window.document));
        }
    }

    @Test void livePreviewSaveUsesTheSourceAndClosingItsSourcePresentationKeepsTheSameOwner() throws Exception {
        VaultConfiguration vault = vault();
        try (var window = window(vault, "note.md", "Title", "body")) {
            openVault(window, vault);
            var source = window.active();
            append(window, " live draft");
            window.event(ctrl(KeyStroke.Key.P));
            window.await(() -> window.selected() instanceof PreviewTab && window.preview().ready());
            assertTrue(window.preview().result.document().projection().text().contains("body live draft"));
            assertFalse(window.preview().result.document().projection().text().contains("modified:"));
            List<String> draft = source.tabSession().model().snapshotLines();
            window.event(new TextInput("must not edit Preview"));
            assertEquals(draft, source.tabSession().model().snapshotLines());

            window.event(ctrl(KeyStroke.Key.S));
            window.await(() -> !source.state().isDirty() && !window.documentIo.busy());
            Instant liveDate = read(window.document).metadata().modified();
            assertNotEquals(OLD, liveDate);
            assertInstanceOf(PreviewTab.class, window.selected());
            window.await(() -> window.preview().ready()
                && window.preview().sourceForFreeze().text().revision() == source.tabSession().model().revision());
            assertEquals("---", window.preview().sourceForFreeze().text().line(0));

            var view = source.documentSession().viewId();
            var session = source.documentSession();
            var previewId = window.selected().presentationId();
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertSame(source, window.selected());
            window.command(TuinkCommand.TAB_CLOSE);
            window.await(() -> window.selected() instanceof PreviewTab && window.context.presentations().size() == 1);
            assertInstanceOf(DocumentPreview.LiveSource.class, ((PreviewTab) window.selected()).source());
            assertEquals(previewId, window.selected().presentationId());
            assertSame(session, window.context.source(view).documentSession());
            assertTrue(session.document().ownsView(view));
            assertTrue(window.selected().uiState().modalState.isNone());
            assertEquals(liveDate, read(window.document).metadata().modified());
            assertTrue(Files.readString(window.document).endsWith("body live draft"));
        }
    }

    @Test void truePreviewOnlySaveKeepsItsExactRawDatesAndFullFrontmatterWithoutCreatingASource() throws Exception {
        VaultConfiguration vault = vault();
        var defaults = AppSettings.defaults(); var ui = UiSessionState.from(defaults);
        ui.markdownOpenBothTabsSetting = false; ui.markdownOpenInPreviewSetting = true;
        ui.notesMarkdownOpenBothTabsSetting = false; ui.notesMarkdownOpenInPreviewSetting = true;
        var settings = new AppSettingsSession(ui.settingsSnapshot(defaults.theme()), TuiCliOptions.parse(new String[0]));
        try (var window = new EditorWindowFixture(vault.notesRoot(), "note.md", lines("Title", "body"), settings)) {
            assertTrue(window.tabs.isEmpty());
            var frozen = assertInstanceOf(DocumentPreview.ClosedSnapshot.class, ((PreviewTab) window.selected()).source()).subject();
            openVault(window, vault);
            window.await(() -> window.preview().ready());
            String raw = String.join("\n", frozen.source().text().lines());
            assertTrue(raw.startsWith("---\n"));
            assertEquals(OLD, NoteDocument.parse(raw, "note.md").metadata().modified());
            assertFalse(window.preview().result.document().projection().text().contains("modified:"));
            String external = raw.replace("body", "external body");
            Files.writeString(window.document, external);
            window.await(() -> frozen.source().text().lines().contains("external body"));
            if (window.ui.sidebar.focused) window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertFalse(window.ui.sidebar.focused);
            assertEquals(ActiveSurface.Kind.FROZEN_PREVIEW, window.controller.activeSurface().kind());
            assertEquals(ActiveSurface.Focus.CONTENT, window.controller.activeSurface().focus());
            assertSame(frozen, ((DocumentPreview.ClosedSnapshot) ((PreviewTab) window.selected()).source()).subject());
            assertTrue(frozen.canUndoExternal(), "The external update must retain snapshot history for the content owner");
            window.event(ctrl(KeyStroke.Key.Z));
            window.await(frozen::unsavedExternalChanges);
            assertEquals(raw, String.join("\n", frozen.source().text().lines()));
            window.event(ctrl(KeyStroke.Key.S));
            window.await(() -> !window.documentIo.busy() && !frozen.io().busy() && !frozen.unsavedExternalChanges());
            assertEquals(raw, Files.readString(window.document));
            assertEquals(OLD, read(window.document).metadata().modified());
            assertEquals(CREATED, read(window.document).metadata().created());
            assertTrue(window.tabs.isEmpty(), "A true preview-only Save must not create a hidden editing owner");
            assertEquals(1, window.context.presentations().size());
        }
    }

    @Test void saveAsOverwriteContinuationRetainsItsPreparedDateAndPreservesTheOriginalFile() throws Exception {
        VaultConfiguration vault = vault();
        try (var window = window(vault, "note.md", "Title", "body")) {
            openVault(window, vault);
            var source = window.active();
            append(window, " copied draft");
            Path target = Files.writeString(vault.notesRoot().resolve("copy.md"), "occupied");
            window.command(TuinkCommand.DOCUMENT_SAVE_AS);
            window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput(target.toString()));
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> source.uiState().modalState.isSaveOverwriteConfirm());
            Instant preparedDate = parsed(source).metadata().modified();
            assertNotEquals(OLD, preparedDate);
            assertEquals("occupied", Files.readString(target));
            assertEquals(OLD, read(window.document).metadata().modified());
            window.event(new TextInput("y"));
            window.await(() -> !source.state().isDirty() && !window.documentIo.busy() && path(source).equals(target));
            assertEquals(preparedDate, read(target).metadata().modified());
            assertTrue(Files.readString(target).endsWith("body copied draft"));
            assertEquals(OLD, read(window.document).metadata().modified());
            assertEquals(1, window.tabs.size());
        }
    }

    @Test void closeSavePreparesTheDateBeforeRetiringTheSource() throws Exception {
        VaultConfiguration vault = vault();
        try (var window = window(vault, "note.md", "Title", "body")) {
            openVault(window, vault); window.ui.confirmOnCloseSetting = true;
            var source = window.active();
            append(window, " close draft");
            window.command(TuinkCommand.TAB_CLOSE);
            assertTrue(source.uiState().modalState.isCloseTabConfirm());
            window.event(new TextInput("y"));
            window.await(() -> !window.tabs.contains(source) && !window.documentIo.busy());
            NoteMetadata saved = read(window.document).metadata();
            assertNotEquals(OLD, saved.modified());
            assertEquals(CREATED, saved.created());
            assertTrue(Files.readString(window.document).endsWith("body close draft"));
            window.await(() -> row(window, window.document) != null && !row(window, window.document).dirty()
                && saved.modified().equals(row(window, window.document).modified()));
            assertEquals(vault.root(), window.ui.project.root());
        }
    }

    @Test void quitSaveAllPreparesTwoDirtyNotesOnceAndFinishesBothReceiptContinuations() throws Exception {
        VaultConfiguration vault = vault();
        Path other = Files.writeString(vault.notesRoot().resolve("second.md"), String.join("\n", lines("Second", "second body")));
        try (var window = window(vault, "first.md", "First", "first body")) {
            openVault(window, vault);
            var first = window.active(); append(window, " draft one");
            openOverviewNote(window, other);
            var second = window.active(); append(window, " draft two");
            assertNotSame(first, second);
            long firstRevision = first.tabSession().model().revision(), secondRevision = second.tabSession().model().revision();
            assertTrue(first.state().isDirty()); assertTrue(second.state().isDirty());

            window.ui.confirmOnCloseSetting = true;
            window.command(TuinkCommand.APP_QUIT);
            assertTrue(window.screenRow(window.rowStartingWith("Unsaved (2)")).contains("Save"));
            window.event(new TextInput("y"));
            window.await(() -> !window.controller.running());
            assertFalse(first.state().isDirty()); assertFalse(second.state().isDirty());
            NoteMetadata firstSaved = read(window.document).metadata(), secondSaved = read(other).metadata();
            assertNotEquals(OLD, firstSaved.modified());
            assertEquals(firstSaved.modified(), secondSaved.modified(), "One Save All intent captures one timestamp for both notes");
            assertEquals(firstRevision + 1, first.tabSession().model().revision());
            assertEquals(secondRevision + 1, second.tabSession().model().revision());
            assertEquals(CREATED, firstSaved.created()); assertEquals(CREATED, secondSaved.created());
            assertTrue(Files.readString(window.document).endsWith("first body draft one"));
            assertTrue(Files.readString(other).endsWith("second body draft two"));
        }
    }

    @Test void aClosedTitleHitNavigatesToTheBodyAfterItsOwnLiveSourceAdmission() throws Exception {
        assertClosedSearchNavigation(NotesSearch.Kind.TITLE);
    }

    @Test void aClosedBodyHitSelectsItsRawRangeAfterItsOwnLiveSourceAdmission() throws Exception {
        assertClosedSearchNavigation(NotesSearch.Kind.BODY);
    }

    private void assertClosedSearchNavigation(NotesSearch.Kind kind) throws Exception {
        VaultConfiguration vault = vault();
        List<String> closedLines = lines(kind == NotesSearch.Kind.TITLE ? "needle title" : "Closed body",
            "body prefix\nbefore needle after");
        Path closed = Files.writeString(vault.notesRoot().resolve("closed.md"), String.join("\n", closedLines));
        byte[] disk = Files.readAllBytes(closed);
        try (var window = window(vault, "first.md", "First", "original")) {
            openVault(window, vault);
            var original = window.active();
            search(window, "needle");
            assertEquals(1, window.tabs.size(), "The selected note starts as a closed disk search input");
            var placed = window.ui.sidebar.placement.notesSearch();
            int row = -1;
            for (int index = 0; index < placed.rows().size(); index++) {
                var hit = placed.rows().get(index).hit();
                if (hit != null && hit.id().equals(closed.toString()) && hit.kind() == kind) { row = index; break; }
            }
            assertTrue(row >= 0);
            var content = placed.list().contentBounds();
            int physical = row - placed.list().state().firstVisibleIndex();
            assertTrue(physical >= 0 && physical < content.height());
            window.pointer(PointerEvent.Kind.PRESS, content.y() + physical, content.x() + 2);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));

            Position cursor = kind == NotesSearch.Kind.TITLE ? new Position(6, 0) : new Position(9, 13);
            window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab && closed.equals(path(window.active()))
                && cursor.equals(window.active().state().getCursor()));
            var admitted = window.active();
            assertFalse(window.ui.sidebar.focused);
            assertEquals(closedLines, admitted.tabSession().model().snapshotLines());
            assertFalse(admitted.state().isDirty());
            if (kind == NotesSearch.Kind.TITLE) assertFalse(admitted.state().hasSelection());
            else assertEquals(new Position(9, 7), admitted.state().getSelectionAnchor());
            assertEquals(lines("First", "original"), original.tabSession().model().snapshotLines());
            assertFalse(original.state().isDirty());
            assertArrayEquals(disk, Files.readAllBytes(closed));
        }
    }

    @Test void aClosedSearchTargetsVersionIsRecheckedAfterItsQueuedOpenAndCannotSelectAnOldRange() throws Exception {
        VaultConfiguration vault = vault();
        Path closed = Files.writeString(vault.notesRoot().resolve("closed.md"), String.join("\n", lines("Closed", "needle old")));
        var tasks = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(vault.notesRoot(), "first.md", false, lines("First", "original"), Runnable::run, tasks::addLast)) {
            try {
                openVault(window, vault);
                var original = window.active();
                search(window, "needle");
                var placed = window.ui.sidebar.placement.notesSearch();
                int row = -1;
                for (int index = 0; index < placed.rows().size(); index++) {
                    var hit = placed.rows().get(index).hit();
                    if (hit != null && hit.id().equals(closed.toString()) && hit.kind() == NotesSearch.Kind.BODY) { row = index; break; }
                }
                assertTrue(row >= 0);
                var content = placed.list().contentBounds();
                int physical = row - placed.list().state().firstVisibleIndex();
                assertTrue(physical >= 0 && physical < content.height());
                window.pointer(PointerEvent.Kind.PRESS, content.y() + physical, content.x() + 2);
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
                assertFalse(tasks.isEmpty());
                assertEquals(1, window.tabs.size(), "A queued open has not admitted an editable Source");
                assertEquals(lines("First", "original"), original.tabSession().model().snapshotLines());

                Files.writeString(closed, String.join("\n", lines("Closed", "new prefix\nneedle changed")));
                runNext(tasks); window.frame();
                window.await(() -> window.notification.message != null && window.notification.message.contains("changed"));
                assertTrue(window.notification.message != null && window.notification.message.contains("changed"), window.notification.message);
                for (var tab : window.tabs) assertFalse(tab.state().hasSelection(), "A stale hit cannot select its old raw range");
                assertEquals(1, window.tabs.size(), "A mismatching read must not admit a Source before its version is checked");
                assertEquals(lines("First", "original"), original.tabSession().model().snapshotLines());
                assertFalse(original.state().isDirty());
                window.await(() -> window.ui.sidebar.notesSearch.completed()
                    && window.ui.sidebar.placement.notesSearch().rows().stream().anyMatch(value -> value.hit() != null
                        && value.hit().kind() == NotesSearch.Kind.BODY && value.hit().id().equals(closed.toString())
                        && value.hit().start() == String.join("\n", lines("Closed", "new prefix\nneedle changed")).indexOf("needle")));
                var refreshed = window.ui.sidebar.placement.notesSearch(); int currentRow = -1;
                for (int index = 0; index < refreshed.rows().size(); index++) {
                    var hit = refreshed.rows().get(index).hit();
                    if (hit != null && hit.kind() == NotesSearch.Kind.BODY && hit.id().equals(closed.toString())) { currentRow = index; break; }
                }
                assertTrue(currentRow >= 0);
                var refreshedContent = refreshed.list().contentBounds();
                int currentPhysical = currentRow - refreshed.list().state().firstVisibleIndex();
                assertTrue(currentPhysical >= 0 && currentPhysical < refreshedContent.height());
                window.pointer(PointerEvent.Kind.PRESS, refreshedContent.y() + currentPhysical, refreshedContent.x() + 2);
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
                assertFalse(tasks.isEmpty()); runNext(tasks); window.frame();
                window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab && closed.equals(path(window.active()))
                    && new Position(9, 6).equals(window.active().state().getCursor()));
                assertEquals(new Position(9, 0), window.active().state().getSelectionAnchor());
            } finally { while (!tasks.isEmpty()) runNext(tasks); }
        }
    }

    private VaultConfiguration vault() throws Exception {
        Path root = Files.createDirectory(directory.resolve("vault"));
        var config = VaultConfiguration.defaults(root);
        VaultConfiguration.create(config, dev.tuink.editor.storage.StorageOperation.untracked());
        return config;
    }
    private static EditorWindowFixture window(VaultConfiguration vault, String filename, String title, String body) throws Exception {
        return new EditorWindowFixture(vault.notesRoot(), filename, false, lines(title, body));
    }
    private static List<String> lines(String title, String body) {
        return java.util.stream.Stream.concat(java.util.stream.Stream.of("---", "title: '" + title + "'",
            "created: '" + CREATED + "'", "modified: '" + OLD + "'", "tags: [Disk]", "---", "# " + title, ""),
            body.lines()).toList();
    }
    private static void openVault(EditorWindowFixture window, VaultConfiguration vault) throws Exception {
        window.resize(40, 110);
        window.controller.openFolder(vault.root());
        window.await(() -> window.ui.sidebar.notesMode() && row(window, window.document) != null
            && !row(window, window.document).warning().contains("Updating"));
        assertTrue(window.ui.notesAvailable);
    }
    private static NotesPanel.Note row(EditorWindowFixture window, Path path) {
        return window.ui.sidebar.notes.rows().stream().map(item -> item.value().note())
            .filter(note -> note != null && note.path().equals(path)).findFirst().orElse(null);
    }
    private static void append(EditorWindowFixture window, String value) {
        if (window.ui.sidebar.focused) window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
        window.command(TuinkCommand.CURSOR_DOCUMENT_END); window.event(new TextInput(value));
    }
    private static void search(EditorWindowFixture window, String query) throws Exception {
        window.command(TuinkCommand.NOTES_SEARCH);
        window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput(query));
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> window.ui.sidebar.notesSearch.completed()
            && window.ui.sidebar.notesSearch.searchStatus().state() == ProjectSearchPresentation.State.COMPLETE);
    }
    private static void dialogFocus(EditorWindowFixture window, NotesDialogs.Target target) {
        for (int index = 0; index < NotesDialogs.Target.values().length
            && window.ui.notesDialog.focus.focused().orElse(null) != target; index++)
            window.event(KeyStroke.of(KeyStroke.Key.TAB));
        assertEquals(target, window.ui.notesDialog.focus.focused().orElse(null));
    }
    private static void submitDialog(EditorWindowFixture window) {
        dialogFocus(window, NotesDialogs.Target.APPLY); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    private static void openOverviewNote(EditorWindowFixture window, Path target) throws Exception {
        window.await(() -> row(window, target) != null);
        window.command(TuinkCommand.NOTES_OVERVIEW); window.event(KeyStroke.of(KeyStroke.Key.HOME));
        for (int index = 0; index <= window.ui.sidebar.notes.rows().size()
            && (window.ui.sidebar.notes.selectedNote() == null || !window.ui.sidebar.notes.selectedNote().path().equals(target)); index++)
            window.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertNotNull(window.ui.sidebar.notes.selectedNote());
        assertEquals(target, window.ui.sidebar.notes.selectedNote().path());
        window.event(KeyStroke.of(KeyStroke.Key.ENTER));
        window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab && path(window.active()).equals(target));
    }
    private static Path path(TerminalEditorApp.EditorTab tab) { return JvmDocumentStorage.pathOf(tab.state().getCurrentResource()); }
    private static NoteDocument parsed(TerminalEditorApp.EditorTab tab) {
        return NoteDocument.parse(String.join("\n", tab.tabSession().model().snapshotLines()), path(tab).getFileName().toString());
    }
    private static NoteDocument read(Path path) throws Exception { return NoteDocument.parse(Files.readString(path), path.getFileName().toString()); }
    private static KeyStroke ctrl(KeyStroke.Key key) { return KeyStroke.of(key, KeyStroke.Modifier.CTRL); }
    private static void runNext(ArrayDeque<Runnable> tasks) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Runnable task = tasks.removeFirst();
        Thread worker = new Thread(() -> {
            try { task.run(); } catch (Throwable problem) { failure.set(problem); }
        }, "test-notes-document-reader");
        worker.start(); worker.join(5_000);
        assertFalse(worker.isAlive(), "Notes document worker did not finish");
        if (failure.get() != null) throw new AssertionError("Notes document worker failed", failure.get());
    }
}
