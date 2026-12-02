package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.storage.DocumentCheckpoints;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.flow.AppSettingsStoreFixtures;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.TextInput;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SessionHistoryIntegrationTest {
    @TempDir Path directory;
    @Test void anOwnerUpdateBeforePollingDoesNotDropHistoryKeyboardInput() throws Exception {
        try(var window=window()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            window.command(TuinkCommand.FILE_HISTORY);select(window,1);
            var panel=window.ui.sidebar.history;
            panel.failure("History refreshed before the next input poll");
            window.loop.invalidate();
            window.event(new TextInput("m"));
            assertEquals(dev.tuink.workbench.history.FileVersion.CompareMode.PREVIOUS,panel.mode());
        }
    }
    @Test void aLocalVersionCanReplaceTheDirtySourceInOneUndoWithoutSaving() throws Exception {
        try(var window=window()) {
            var source=window.active();window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            window.event(new TextInput("saved "));save(window);window.event(new TextInput("draft "));
            var dirty=source.tabSession().model().snapshotLines();var binding=source.documentSession().document().binding();
            window.command(TuinkCommand.FILE_HISTORY);select(window,1);window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(()->window.selected() instanceof FileHistoryDiffTab);
            assertNotNull(((FileHistoryDiffTab)window.selected()).beforeVersion);
            window.command(TuinkCommand.MENU_FILE);window.openMenuSubmenu("file-versions");window.selectMenuCommand(TuinkCommand.GIT_CONTENT_ACTION);
            window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(()->window.selected()==source&&source.tabSession().model().getLine(0).equals("original"));
            assertEquals("saved original\n",Files.readString(window.document));assertEquals(binding,source.documentSession().document().binding());
            window.command(TuinkCommand.EDIT_UNDO);assertEquals(dirty,source.tabSession().model().snapshotLines());
            window.command(TuinkCommand.EDIT_UNDO);assertEquals("saved original",source.tabSession().model().getLine(0));
        }
    }
    @Test void repositoryDiscoveryDoesNotRevokeAnInFlightRetainedLocalComparison() throws Exception {
        var entered=new java.util.concurrent.CountDownLatch(1);var release=new java.util.concurrent.CountDownLatch(1);
        try(var window=window()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);window.event(new TextInput("draft "));window.command(TuinkCommand.FILE_HISTORY);select(window,1);
            var source=window.active();var subject=source.documentSession().document();var retained=dev.tuink.workbench.history.CheckpointHistorySource.version(subject.documentId(),subject.localHistory().entries().getFirst());
            var blocked=new dev.tuink.workbench.history.FileVersion(retained.key(),retained.label(),retained.createdAt(),token->{entered.countDown();try{if(!release.await(10,java.util.concurrent.TimeUnit.SECONDS))throw new java.io.IOException("Test comparison not released");}catch(InterruptedException e){Thread.currentThread().interrupt();throw new java.io.IOException(e);}return retained.content().read(token);},retained.previousSave(),retained.derivedFrom());
            var frozen=subject.freezeSource();var current=dev.tuink.workbench.history.FileVersion.captured(new dev.tuink.workbench.history.FileVersion.Key(dev.tuink.workbench.history.FileVersion.Origin.CURRENT,subject.documentId().value(),"captured"),"Current buffer",null,new dev.tuink.workbench.history.FileVersion.Content(frozen.text().source(),frozen.metadata(),null),null,null);
            var compare=EditorWindowController.class.getDeclaredMethod("compareHistoryVersions",dev.tuink.editor.session.document.DocumentSaveSubject.class,dev.tuink.workbench.history.FileVersion.class,dev.tuink.workbench.history.FileVersion.class,String.class);compare.setAccessible(true);compare.invoke(window.controller,subject,blocked,current,"");assertTrue(entered.await(5,java.util.concurrent.TimeUnit.SECONDS));
            var field=EditorWindowController.class.getDeclaredField("fileHistoryRepository");field.setAccessible(true);var repository=(dev.tuink.workbench.git.RepositoryCoordinator)field.get(window.controller);long before=repository.observation().generation();repository.context(directory.toUri().toString(),42);window.frame();assertTrue(repository.observation().generation()>before);release.countDown();
            window.await(()->window.selected() instanceof FileHistoryDiffTab);assertEquals("draft original",source.tabSession().model().getLine(0));assertEquals("original\n",Files.readString(window.document));
        }finally{release.countDown();}
    }
    @Test void localHistoryIsOptInAndOffersHistoryOutsideGitWithoutEnablingTheGitMenu() throws Exception {
        try (var window = window()) {
            var history = history(window);
            assertFalse(history.enabled()); assertTrue(history.entries().isEmpty()); assertFalse(window.ui.fileHistoryAvailable);
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            assertTrue(history.enabled()); assertEquals(1, history.entries().size());
            assertEquals("original", history.entries().getFirst().text().lineText(0).toString());
            assertEquals(DocumentCheckpoints.Kind.OPENED, history.entries().getFirst().kind());
            assertTrue(window.ui.fileHistoryAvailable); assertFalse(window.ui.gitAvailable); assertFalse(window.ui.gitFileHistoryAvailable);
            window.command(TuinkCommand.MENU_GIT); assertFalse(window.menu.isOpen());
            window.command(TuinkCommand.FILE_HISTORY);
            assertEquals(SidebarState.Content.HISTORY, window.ui.sidebar.content);
            assertTrue(screen(window).contains("[LOCAL] Opened"));
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            assertTrue(history.entries().isEmpty()); assertFalse(window.ui.fileHistoryAvailable);
        }
    }
    @Test void savesPinExactVersionsAndDoNotBecomeUndoStepsOrDisappearWithRedo() throws Exception {
        try (var window = window()) {
            var source = window.active(); window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            window.event(new TextInput("first ")); save(window);
            assertEquals(2, history(window).entries().size()); assertFalse(source.state().isDirty());
            var saved = history(window).entries().getLast();
            assertEquals("first original", saved.text().lineText(0).toString());
            window.command(TuinkCommand.EDIT_UNDO); assertTrue(source.state().isDirty());
            assertEquals("original", source.tabSession().model().getLine(0));
            window.event(new TextInput("other ")); window.command(TuinkCommand.EDIT_REDO);
            assertEquals("other original", source.tabSession().model().getLine(0));
            assertEquals("first original", saved.text().lineText(0).toString());
            save(window); assertEquals(3, history(window).entries().size());
            assertEquals("other original", history(window).entries().getLast().text().lineText(0).toString());
            assertEquals(2, history(window).entries().getLast().previousId());
            assertEquals(1, history(window).entries().getLast().derivedFromId());
            assertNotNull(history(window).entries().getLast().fingerprint());
            assertEquals("other original\n", Files.readString(window.document));
        }
    }
    @Test void snapshotsCompareWithCurrentPreviousAndMarkedPairsUsingTheExistingDiffControls() throws Exception {
        try (var window = window()) {
            var source = window.active(); window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            window.event(new TextInput("saved ")); save(window);
            window.event(new TextInput("draft "));
            var dirty = source.tabSession().model().snapshotLines();
            window.command(TuinkCommand.FILE_HISTORY);
            select(window, 1); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertTrue(screen(window).contains("+ saved draft original") || screen(window).contains("+ draft saved original"), screen(window));
            assertTrue(screen(window).contains("- original"));
            window.command(TuinkCommand.TAB_CLOSE);
            window.command(TuinkCommand.FILE_HISTORY);
            select(window, 2); window.event(new TextInput("m")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            assertTrue(screen(window).contains("+ saved original"), screen(window));
            assertFalse(screen(window).contains("+ saved draft original"));
            window.command(TuinkCommand.TAB_CLOSE); window.command(TuinkCommand.FILE_HISTORY);
            select(window, 1); window.event(new TextInput("a")); select(window, 2); window.event(new TextInput("b"));
            window.await(() -> window.selected() instanceof FileHistoryDiffTab);
            window.command(TuinkCommand.VIEW_DIFF_PARALLEL);
            assertTrue(screen(window).contains("Before") && screen(window).contains("After"));
            window.command(TuinkCommand.SEARCH_OPEN); window.event(new TextInput("saved original")); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.command(TuinkCommand.SEARCH_CLOSE); window.command(TuinkCommand.EDIT_SELECT_ALL); window.command(TuinkCommand.EDIT_COPY);
            assertTrue(window.host.clipboard.text().contains("saved original"));
            assertFalse(window.host.clipboard.text().contains("@@"));
            assertEquals(dirty, source.tabSession().model().snapshotLines()); assertTrue(source.state().isDirty());
        }
    }
    @Test void lateRepositoryDiscoveryKeepsALocalSelectionAndItsComparisonEpoch() throws Exception {
        try (var window = window()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            window.event(new TextInput("saved ")); save(window);
            window.command(TuinkCommand.FILE_HISTORY); select(window, 1);
            var panel = window.ui.sidebar.history; var selected = panel.selectedVersion().key(); long epoch = panel.historyEpoch();
            panel.unavailable("No repository found after delayed discovery");
            assertEquals(selected, panel.selectedVersion().key()); assertEquals(epoch, panel.historyEpoch());
            var location = new dev.tuink.project.git.RepositorySnapshot.Location(directory.toUri().toString(),
                directory.resolve(".git").toUri().toString(), directory.resolve(".git").toUri().toString());
            var context = new dev.tuink.project.git.RepositoryBranches.Request(location,
                new dev.tuink.project.git.RepositorySnapshot.Head(dev.tuink.project.git.RepositorySnapshot.HeadKind.UNBORN, "main", "", "", 0, 0));
            panel.target(new dev.tuink.project.git.RepositoryFileHistory.Target(context,
                new dev.tuink.project.git.GitPath("file.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
            assertEquals(selected, panel.selectedVersion().key()); assertEquals(epoch, panel.historyEpoch());
        }
    }
    @Test void onlyThePreferenceSurvivesAnotherWindowAndDocumentsHaveIndependentCheckpoints() throws Exception {
        Path settings = directory.resolve("settings.properties");
        try (var window = window()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            var history = history(window); assertEquals(1, history.entries().size());
            AppSettingsStoreFixtures.save(settings, window.ui.settingsSnapshot(window.host.theme));
        }
        var loaded = AppSettingsStoreFixtures.loadSnapshot(settings).settings(); assertTrue(loaded.localHistory());
        try (var window = window()) {
            window.ui.apply(loaded); window.frame();
            assertEquals(1, history(window).entries().size()); assertEquals(1, history(window).entries().getFirst().id());
            var first = history(window); window.command(TuinkCommand.TAB_NEW);
            assertNotSame(first, history(window));
        }
    }
    @Test void liveAndRetainedPreviewKeepTheDocumentHistoryAndFrozenSavesAppendVersions() throws Exception {
        try (var window = new EditorWindowFixture(directory, "document.md", false, List.of("# Original"))) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            var source = window.active(); var original = history(window).entries().getFirst();
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW); window.await(() -> window.preview().ready());
            assertSame(source.documentSession().document().localHistory().entries().getFirst(), original);
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.event(KeyStroke.of(KeyStroke.Key.HOME, KeyStroke.Modifier.CTRL));
            window.event(new TextInput("saved ")); save(window);
            var entries = history(window).entries(); assertEquals(2, entries.size());
            var preview = window.captureStandalonePreview();
            var frozen = ((DocumentPreview.ClosedSnapshot) preview.source()).subject();
            assertSame(entries, frozen.localHistory().entries());
            var shown = frozen.source().text().line(0);
            window.command(TuinkCommand.DOCUMENT_SAVE);
            window.await(() -> !window.documentIo.busy() && !frozen.io().busy());
            assertEquals(3, frozen.localHistory().entries().size());
            assertEquals(shown, frozen.localHistory().entries().getLast().text().lineText(0).toString());
            assertEquals("saved # Original", entries.getLast().text().lineText(0).toString(), "A retained Preview saves its exact shown text without changing the earlier Source version");
            var retained = frozen.localHistory().entries();
            window.command(TuinkCommand.VIEW_TOGGLE_MARKDOWN_PREVIEW);
            window.await(() -> !window.documentIo.busy() && window.selected() instanceof TerminalEditorApp.EditorTab);
            assertSame(retained, history(window).entries());
        }
    }
    @Test void failedSaveDoesNotPublishAVersionAndRepeatedSuccessfulSaveHasItsOwnCheckpoint() throws Exception {
        try (var window = window()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY); save(window); save(window);
            assertEquals(3, history(window).entries().size());
            window.event(new TextInput("draft ")); Files.delete(window.document); save(window);
            assertEquals(3, history(window).entries().size());
            assertTrue(window.active().state().isDirty());
            assertTrue(window.notification.message.startsWith("Save failed:"), window.notification.message);
        }
    }
    @Test void historyRefusesAMissingLocalPredecessorAfterRetentionPrunesIt() throws Exception {
        try (var window = window()) {
            window.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);
            var history = history(window); var opened = history.entries().getFirst();
            for (int i = 0; i < 140; i++) history.capture(opened.text(), opened.metadata(), opened.binding(), DocumentCheckpoints.Kind.SAVED);
            window.frame(); window.command(TuinkCommand.FILE_HISTORY);
            select(window, history.entries().getFirst().id()); window.event(new TextInput("m"));
            int count = window.context.presentations().size(); window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            assertEquals(count, window.context.presentations().size());
            assertTrue(window.ui.sidebar.history.status().contains("Previous local version is unavailable"));
            assertEquals("original\n", Files.readString(window.document));
        }
    }
    private EditorWindowFixture window() throws Exception {
        var window = new EditorWindowFixture(directory, "file.txt", false, List.of("original", ""));
        window.resize(48, 120); return window;
    }
    private static DocumentCheckpoints history(EditorWindowFixture window) { return window.active().documentSession().document().localHistory(); }
    private static void save(EditorWindowFixture window) throws Exception {
        window.command(TuinkCommand.DOCUMENT_SAVE);
        window.await(() -> !window.documentIo.busy() && !window.active().documentSession().document().io().busy());
    }
    private static void select(EditorWindowFixture window, long id) {
        var panel = window.ui.sidebar.history;
        int target = java.util.stream.IntStream.range(0, panel.rows().size()).filter(i -> panel.rows().get(i).local() != null
            && !panel.rows().get(i).metadata() && panel.rows().get(i).local().id() == id).findFirst().orElseThrow();
        window.event(KeyStroke.of(KeyStroke.Key.HOME));
        for (int i = 0; panel.selectedIndex() != target && i < panel.rows().size() * 2; i++)
            window.event(KeyStroke.of(panel.selectedIndex() < target ? KeyStroke.Key.ARROW_DOWN : KeyStroke.Key.ARROW_UP));
        assertEquals(target, panel.selectedIndex());
    }
    private static String screen(EditorWindowFixture window) {
        var result = new StringBuilder(); for (int i = 0; i < window.height; i++) result.append(window.screenRow(i)).append('\n'); return result.toString();
    }
}
