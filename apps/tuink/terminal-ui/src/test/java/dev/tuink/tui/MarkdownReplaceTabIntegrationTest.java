package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import dev.tuink.core.Position;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.notes.jvm.VaultConfiguration;
import dev.tuink.notes.NoteDocument;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettings;
import dev.tuink.tui.style.UiStyles;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MarkdownReplaceTabIntegrationTest {
    @TempDir Path directory;

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void bothPresentationPoliciesTransferTheCurrentCaretInBothDirectionsOnEveryCtrlP(boolean replace) throws Exception {
        try (var window = new EditorWindowFixture(directory, "positions.md", false,
            List.of("alpha text", "", "beta text", "", "gamma text"))) {
            var source = window.active(); window.ui.markdownReplaceTabOnToggleSetting = replace;
            source.documentSession().navigate(new Position(2, 4), false); window.frame();
            toggle(window); window.await(() -> window.preview().ready());
            assertEquals(new TextPosition(2, 4), MarkdownPreviewActions.sourcePosition(window.preview().result.document(), window.preview().cursorOffset()));
            window.command(TuinkCommand.CURSOR_DOCUMENT_END); toggle(window);
            assertEquals(new Position(4, 10), window.active().state().getCursor());
            source.documentSession().navigate(new Position(0, 2), false); window.frame();
            toggle(window); window.await(() -> window.preview().ready());
            assertEquals(new TextPosition(0, 2), MarkdownPreviewActions.sourcePosition(window.preview().result.document(), window.preview().cursorOffset()));
            window.command(TuinkCommand.CURSOR_RIGHT); toggle(window);
            assertEquals(new Position(0, 3), window.active().state().getCursor());
            assertEquals(replace ? 1 : 2, window.context.presentations().size());
            assertEquals(1, window.tabs.size()); assertSame(source.documentSession(), window.active().documentSession());
        }
    }

    @Test void repeatedInPlaceSwitchesKeepOneSlotOneEditingOwnerUndoAndContinuousCaretNavigation() throws Exception {
        try (var window = new EditorWindowFixture(directory, "before.txt", false, List.of("before"))) {
            var source = addSource(window, "middle.md", IntStream.range(0, 70).mapToObj(index -> "row %02d text".formatted(index)).toList());
            var after = addSource(window, "after.txt", List.of("after"));
            window.command(TuinkCommand.TAB_NEXT);
            assertSame(source, window.selected());
            window.ui.markdownReplaceTabOnToggleSetting = true;
            window.event(new TextInput("draft "));
            var document = source.documentSession().document(); var view = source.documentSession().viewId();
            var engine = source.tabSession().engine(); var id = source.presentationId();
            var oldSource = UiRecipient.presentation(source, UiRecipient.Flow.LOCAL);
            source.documentSession().navigate(new Position(40, 3), false); window.frame();

            toggle(window); window.await(() -> window.preview() != null && window.preview().ready());
            var preview = assertInstanceOf(PreviewTab.class, window.selected());
            assertTrue(preview.replacesSource()); assertEquals(id, preview.presentationId()); assertSame(source.uiState(), preview.uiState());
            assertEquals(1, window.context.activePresentationIndex());
            assertEquals(3, window.context.presentations().size()); assertEquals(3, window.tabs.size());
            assertEquals(3, window.host.toPresentationMenuTabs(window.context, null).size());
            assertSame(document, window.context.source(view).documentSession().document());
            assertSame(engine, window.context.source(view).tabSession().engine());
            assertFalse(oldSource.current(window.context, null));
            assertEquals(new TextPosition(40, 3), MarkdownPreviewActions.sourcePosition(window.preview().result.document(), window.preview().cursorOffset()));
            var oldPreview = UiRecipient.presentation(preview, UiRecipient.Flow.LOCAL);
            assertTrue(window.host.toPresentationTabItems(window.context, null).get(1).dirty());

            window.command(TuinkCommand.CURSOR_DOCUMENT_END); toggle(window);
            assertSame(source, window.selected()); assertFalse(source.uiState().preview.active);
            assertEquals(new Position(69, source.tabSession().model().getLine(69).length()), source.state().getCursor());
            assertFalse(oldPreview.current(window.context, null)); assertFalse(oldSource.current(window.context, null));
            window.event(ctrl(KeyStroke.Key.Z));
            assertEquals("row 00 text", source.tabSession().model().getLine(0));
            source.documentSession().navigate(new Position(12, 5), false); window.frame();
            toggle(window); window.await(() -> window.preview().ready());
            assertEquals(new TextPosition(12, 5), MarkdownPreviewActions.sourcePosition(window.preview().result.document(), window.preview().cursorOffset()));
            assertEquals(3, window.context.presentations().size()); assertEquals(id, window.selected().presentationId());
            window.command(TuinkCommand.TAB_NEXT); assertEquals(after.presentationId(), window.selected().presentationId());
            window.command(TuinkCommand.TAB_PREVIOUS);
            assertInstanceOf(PreviewTab.class, window.selected()); assertEquals(id, window.selected().presentationId());
            assertTrue(document.ownsView(view));
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void theLastInPlacePreviewPromptsAndCancelKeepsItsOwnerBeforeSaveOrDiscard(boolean save) throws Exception {
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("original"))) {
            var source = window.active(); var document = source.documentSession().document(); var view = source.documentSession().viewId();
            window.ui.markdownReplaceTabOnToggleSetting = true;
            window.event(new TextInput("draft ")); toggle(window);
            window.await(() -> window.preview().ready());
            var previewId = window.selected().presentationId();
            assertNull(window.recoveryManager.autosaveDirtyTabs(window.host.toDocumentSessions(window.tabs), Long.MAX_VALUE));
            window.frame();
            assertTrue(window.recoverySnapshots.values().stream().anyMatch(snapshot -> snapshot.lines().equals(List.of("draft original"))));
            window.command(TuinkCommand.TAB_CLOSE);
            assertTrue(window.selected().uiState().modalState.isCloseTabConfirm());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertEquals(previewId, window.selected().presentationId()); assertInstanceOf(PreviewTab.class, window.selected());
            assertTrue(document.ownsView(view)); assertTrue(source.state().isDirty());
            window.command(TuinkCommand.TAB_CLOSE);
            if (save) window.event(new TextInput("Y"));
            else {
                window.event(KeyStroke.of(KeyStroke.Key.HOME)); window.event(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT));
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            }
            window.await(() -> window.context.source(view) == null && !window.documentIo.busy());
            assertFalse(document.ownsView(view)); assertNull(document.workspace());
            assertEquals(save ? "draft original" : "original", Files.readString(window.document));
            assertEquals(1, window.context.presentations().size()); assertInstanceOf(TerminalEditorApp.EditorTab.class, window.selected());
        }
    }

    @Test void aPendingSaveKeepsItsRecipientUntilTheReceiptAndThenAllowsAnInPlaceSwitch() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("original"), jobs::addLast)) {
            try {
                var source = window.active(); var view = source.documentSession().viewId();
                window.ui.markdownReplaceTabOnToggleSetting = true;
                window.event(new TextInput("draft ")); window.event(ctrl(KeyStroke.Key.S));
                assertTrue(window.documentIo.busy()); assertFalse(jobs.isEmpty());
                long generation = source.uiState().presentationGeneration;
                toggle(window);
                assertSame(source, window.selected()); assertEquals(generation, source.uiState().presentationGeneration);
                assertTrue(source.state().isDirty());
                runNext(jobs); window.frame();
                window.await(() -> !window.documentIo.busy() && !source.state().isDirty());
                assertEquals("draft original", Files.readString(window.document));
                toggle(window); window.await(() -> window.preview() != null && window.preview().ready());
                assertEquals(1, window.context.presentations().size()); assertEquals(1, window.tabs.size());
                assertSame(source.documentSession(), window.context.source(view).documentSession());
            } finally { while (!jobs.isEmpty()) runNext(jobs); }
        }
    }

    @Test void saveAllFromTheOnlyPreviewFinishesTheSameLiveDocumentAndItsQuitContinuation() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("original"), jobs::addLast)) {
            try {
                var source = window.active(); window.ui.markdownReplaceTabOnToggleSetting = true;
                window.event(new TextInput("draft ")); toggle(window); window.await(() -> window.preview().ready());
                window.command(TuinkCommand.APP_QUIT);
                assertTrue(window.promptText().contains("Save") || window.selected().uiState().modalState.isQuitConfirm());
                window.event(new TextInput("Y"));
                window.await(() -> !jobs.isEmpty());
                runNext(jobs); window.frame();
                window.await(() -> !window.controller.running() && !window.documentIo.busy());
                assertFalse(source.state().isDirty()); assertEquals("draft original", Files.readString(window.document));
            } finally { while (!jobs.isEmpty()) runNext(jobs); }
        }
    }

    @Test void saveAllCanRequestAFilenameWithoutUnfoldingTheOnlyPreviewOrLosingItsQuitContinuation() throws Exception {
        var jobs = new ArrayDeque<Runnable>();
        try (var window = new EditorWindowFixture(directory, "note.md", false, List.of("original"), jobs::addLast)) {
            try {
                var session = window.active().documentSession();
                window.ui.markdownReplaceTabOnToggleSetting = true;
                window.event(new TextInput("draft ")); toggle(window); window.await(() -> window.preview().ready());
                var presentation = window.selected().presentationId();
                assertTrue(session.document().relocateResource(session.document().binding(), ResourceBinding.unbound()));
                window.frame();
                window.command(TuinkCommand.APP_QUIT); window.event(new TextInput("Y"));
                assertEquals(presentation, window.selected().presentationId()); assertInstanceOf(PreviewTab.class, window.selected());
                assertTrue(window.promptText().contains("Save As") || window.selected().uiState().modalState.isSaveAs());
                Path target = directory.resolve("saved-as.md");
                window.event(ctrl(KeyStroke.Key.A)); window.event(new TextInput(target.toString()));
                window.event(KeyStroke.of(KeyStroke.Key.ENTER));
                window.await(() -> !jobs.isEmpty());
                runNext(jobs); window.frame();
                window.await(() -> !jobs.isEmpty());
                assertFalse(Files.exists(target), "Target inspection cannot publish the note before its write receipt");
                assertTrue(session.view().state().isDirty());
                assertEquals(presentation, window.selected().presentationId()); assertInstanceOf(PreviewTab.class, window.selected());
                runNext(jobs); window.frame();
                window.await(() -> !window.controller.running() && !window.documentIo.busy());
                assertEquals("draft original", Files.readString(target)); assertFalse(session.view().state().isDirty());
                assertEquals(1, window.context.presentations().size()); assertEquals(1, window.tabs.size());
                assertSame(session, window.context.source(session.viewId()).documentSession());
            } finally { while (!jobs.isEmpty()) runNext(jobs); }
        }
    }

    @Test void openingBothTabsIsUnchangedUntilCtrlPAndThenTheExistingPairCollapsesWithoutDuplicatingItsEngine() throws Exception {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.markdownOpenBothTabsSetting = true; ui.markdownReplaceTabOnToggleSetting = true;
        var settings = new AppSettingsSession(ui.settingsSnapshot(UiStyles.Theme.CYAN), TuiCliOptions.parse(new String[0]));
        try (var window = new EditorWindowFixture(directory, "note.md", List.of("body"), settings)) {
            var source = window.active(); var view = source.documentSession().viewId();
            assertEquals(2, window.context.presentations().size()); assertEquals(1, window.tabs.size());
            toggle(window); window.await(() -> window.preview().ready());
            assertEquals(1, window.context.presentations().size()); assertEquals(1, window.tabs.size());
            assertEquals(source.presentationId(), window.selected().presentationId());
            assertSame(source.documentSession(), window.context.source(view).documentSession());
            toggle(window); assertSame(source, window.selected()); assertEquals(1, window.context.presentations().size());
        }
    }

    @Test void previewOnlyAdmissionCanReturnToSourceInTheSameSlotAndPlainTextIsUnaffected() throws Exception {
        var ui = UiSessionState.from(AppSettings.defaults());
        ui.markdownOpenInPreviewSetting = true; ui.markdownReplaceTabOnToggleSetting = true;
        var settings = new AppSettingsSession(ui.settingsSnapshot(UiStyles.Theme.CYAN), TuiCliOptions.parse(new String[0]));
        try (var window = new EditorWindowFixture(directory, "note.md", List.of("body"), settings)) {
            var id = window.selected().presentationId();
            assertInstanceOf(DocumentPreview.ClosedSnapshot.class, ((PreviewTab) window.selected()).source()); assertTrue(window.tabs.isEmpty());
            toggle(window); window.await(() -> window.selected() instanceof TerminalEditorApp.EditorTab && !window.documentIo.busy());
            assertEquals(id, window.selected().presentationId()); assertEquals(1, window.context.presentations().size()); assertEquals(1, window.tabs.size());
            assertEquals(List.of("body"), window.active().tabSession().model().snapshotLines());
        }
        try (var window = new EditorWindowFixture(directory, "plain.txt", false, List.of("plain"))) {
            var source = window.active(); window.ui.markdownReplaceTabOnToggleSetting = true;
            toggle(window); assertSame(source, window.selected()); assertEquals(1, window.context.presentations().size());
        }
    }

    @Test void notesAndOrdinaryReplacementPreferencesFollowTheDocumentsVaultMembership() throws Exception {
        Path root = Files.createDirectory(directory.resolve("vault")); var vault = VaultConfiguration.defaults(root);
        VaultConfiguration.create(vault, StorageOperation.untracked());
        try (var window = new EditorWindowFixture(directory, "ordinary.md", false, List.of("# Ordinary", "body"))) {
            window.ui.markdownReplaceTabOnToggleSetting = true; window.ui.notesMarkdownReplaceTabOnToggleSetting = false;
            toggle(window); window.await(() -> window.preview().ready()); assertEquals(1, window.context.presentations().size());
            toggle(window); assertInstanceOf(TerminalEditorApp.EditorTab.class, window.selected());
            assertEquals(1, window.context.presentations().size());
        }
        try (var window = new EditorWindowFixture(vault.notesRoot(), "note.md", false, List.of("# Note", "body"))) {
            var session = window.active().documentSession();
            window.ui.markdownReplaceTabOnToggleSetting = true; window.ui.notesMarkdownReplaceTabOnToggleSetting = false;
            window.await(() -> window.ui.sidebar.notesMode());
            assertNull(window.ui.project.root(), "Standalone notes use their own Markdown preferences immediately");
            toggle(window); window.await(() -> window.preview() != null && window.preview().ready());
            assertEquals(2, window.context.presentations().size()); assertEquals(1, window.tabs.size());
            assertSame(session, window.context.source(session.viewId()).documentSession());
            window.command(TuinkCommand.NOTES_TOGGLE_MARKDOWN_REPLACE_TAB_ON_TOGGLE);
            toggle(window); assertInstanceOf(TerminalEditorApp.EditorTab.class, window.selected());
            assertEquals(1, window.context.presentations().size());
            toggle(window); window.await(() -> window.preview().ready()); assertEquals(1, window.context.presentations().size());
            assertTrue(window.ui.markdownReplaceTabOnToggleSetting); assertTrue(window.ui.notesMarkdownReplaceTabOnToggleSetting);
        }
    }

    @Test void savingTheOnlyNotesPreviewUsesItsLiveSourceAndKeepsTheDatePatchAsOneUndoStep() throws Exception {
        Path root = Files.createDirectory(directory.resolve("vault")); var vault = VaultConfiguration.defaults(root);
        VaultConfiguration.create(vault, StorageOperation.untracked());
        Instant old = Instant.parse("2020-01-26T11:00:40.328Z");
        try (var window = new EditorWindowFixture(vault.notesRoot(), "note.md", false,
            List.of("---", "title: Note", "modified: '" + old + "'", "---", "body"))) {
            var session = window.active().documentSession();
            window.controller.openFolder(root); window.await(() -> window.ui.sidebar.notesMode());
            if (window.ui.sidebar.focused) window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.command(TuinkCommand.CURSOR_DOCUMENT_END); window.event(new TextInput(" draft"));
            window.ui.notesMarkdownReplaceTabOnToggleSetting = true;
            toggle(window); window.await(() -> window.preview().ready());
            window.event(ctrl(KeyStroke.Key.S));
            window.await(() -> !window.documentIo.busy() && !session.view().state().isDirty());
            assertNotEquals(old, NoteDocument.parse(Files.readString(window.document), "note.md").metadata().modified());
            assertTrue(Files.readString(window.document).endsWith("body draft"));
            assertEquals(1, window.context.presentations().size()); assertEquals(1, window.tabs.size());
            toggle(window); window.event(ctrl(KeyStroke.Key.Z));
            assertSame(session, window.active().documentSession());
            var restored = NoteDocument.parse(String.join("\n", session.view().model().snapshotLines()), "note.md");
            assertEquals(old, restored.metadata().modified()); assertTrue(restored.raw().endsWith("body draft"));
            assertTrue(session.view().state().isDirty());
        }
    }

    private TerminalEditorApp.EditorTab addSource(EditorWindowFixture window, String name, List<String> lines) throws Exception {
        Path path = Files.writeString(directory.resolve(name), String.join("\n", lines));
        var source = window.host.newEditorTab(); source.tabSession().engine().open(JvmDocumentStorage.resource(path));
        window.context.addAll(List.of(source)); window.frame(); return source;
    }
    private static void toggle(EditorWindowFixture window) { window.event(ctrl(KeyStroke.Key.P)); }
    private static KeyStroke ctrl(KeyStroke.Key key) { return KeyStroke.of(key, KeyStroke.Modifier.CTRL); }
    private static void runNext(ArrayDeque<Runnable> jobs) throws Exception {
        var failure = new AtomicReference<Throwable>(); Runnable job = jobs.removeFirst();
        Thread worker = new Thread(() -> { try { job.run(); } catch (Throwable problem) { failure.set(problem); } }, "test-inplace-markdown-save");
        worker.start(); worker.join(5_000); assertFalse(worker.isAlive());
        if (failure.get() != null) throw new AssertionError("Document worker failed", failure.get());
    }
}
