package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitStashIntegrationTest {
    @TempDir Path root;
    GitNetworkIntegrationTest support;
    EditorWindowFixture fixture() throws Exception {return fixture(()->{});}
    EditorWindowFixture fixture(GitNetworkIntegrationTest.FixtureSetup setup) throws Exception {
        support=new GitNetworkIntegrationTest();support.root=root;var w=support.fixture(setup);
        Files.writeString(root.resolve(".git/info/exclude"),"server.git/\n");
        git("config","commit.gpgsign","false");w.ui.autoReloadUnmodifiedFilesSetting=false;return w;
    }
    String git(String...args) throws Exception {return support.git(root,args);}
    void global(EditorWindowFixture w,TuinkCommand command) throws InterruptedException {
        // Freezing a standalone Preview rebinds its repository asynchronously.
        w.await(()->w.ui.gitAvailable);
        support.global(w,command);
    }
    void loaded(EditorWindowFixture w) throws Exception {support.loaded(w);}
    void apply(EditorWindowFixture w) {support.apply(w);}
    void finished(EditorWindowFixture w) throws Exception {support.finished(w);}
    void review(EditorWindowFixture w) throws Exception {
        loaded(w);apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&w.ui.gitDialog.stash().plan!=null);
    }
    void create(EditorWindowFixture w,boolean untracked) throws Exception {
        global(w,TuinkCommand.GIT_STASH_CREATE);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("UI stash");
        if(untracked)check(w,GitDialogs.Target.STASH_UNTRACKED);
        review(w);apply(w);finished(w);
    }
    void check(EditorWindowFixture w,GitDialogs.Target target) {
        w.frame();var dialog=w.ui.gitDialog;dialog.focus.focus(GitDialogs.place(dialog,new Rect(0,0,w.width,w.height)).scope(),target);w.frame();
        w.event(KeyStroke.of(KeyStroke.Key.SPACE));
    }
    void list(EditorWindowFixture w) throws Exception {
        global(w,TuinkCommand.GIT_STASH_LIST);w.await(()->w.selected() instanceof GitStashesTab);
    }
    void open(EditorWindowFixture w) throws Exception {
        list(w);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof GitStashTab);w.frame();
    }
    @Test void createAndApplyRefreshTheSameSourceWithAutoReloadOffAndRetainLocalVersionIdentity() throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);var history=source.documentSession().document().localHistory();
            w.event(new TextInput("saved "));w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!source.state().isDirty()&&!w.documentIo.busy());
            var versions=history.entries().stream().map(e->e.id()).toList();create(w,false);
            w.await(()->source.tabSession().model().getLine(0).equals("base"));assertEquals(versions,history.entries().stream().map(e->e.id()).toList());
            open(w);var view=(GitStashTab)w.selected();assertEquals("main",view.view.entry().branch());
            global(w,TuinkCommand.GIT_STASH_APPLY);review(w);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("saved base"));
            assertEquals("saved base\n",Files.readString(root.resolve("file.txt")));assertEquals("base\n",git("show",":file.txt"));assertEquals(versions,history.entries().stream().map(e->e.id()).toList());assertEquals(1,w.ui.gitStashes.entries().size());
        }
    }
    @Test void stashPartsExpandInTheSharedParallelDiffAndSupportFindCopyWithoutChangingGit() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("file.txt"),"index text\n");git("add","file.txt");Files.writeString(root.resolve("file.txt"),"working text\n");Files.writeString(root.resolve("new.txt"),"untracked text\n");git("stash","push","-u","-m","three layers");byte[] index=Files.readAllBytes(root.resolve(".git/index"));String head=git("rev-parse","HEAD");open(w);
            var tab=(GitStashTab)w.selected();assertEquals(3,tab.view.sections().size());assertTrue(tab.copyAll().contains("Index"));assertTrue(tab.copyAll().contains("Working tree"));assertTrue(tab.copyAll().contains("Untracked"));
            w.command(TuinkCommand.VIEW_DIFF_PARALLEL);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->tab.copyAll().contains("index text"));assertTrue(tab.diffFiles().parallel());
            w.command(TuinkCommand.SEARCH_OPEN);w.event(new TextInput("index text"));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.command(TuinkCommand.EDIT_COPY);assertEquals("index text",w.host.clipboard.text());
            assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));assertEquals(head,git("rev-parse","HEAD"));assertEquals("base\n",Files.readString(root.resolve("file.txt")));
        }
    }
    @Test void createDirtyCancelKeepsTheBufferDiskIndexAndStashList() throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.event(new TextInput("draft "));byte[] index=Files.readAllBytes(root.resolve(".git/index"));
            global(w,TuinkCommand.GIT_STASH_CREATE);review(w);
            var plan=w.ui.gitDialog.stash().plan;var disposed=new java.util.concurrent.atomic.AtomicBoolean();
            var preparation=new RepositoryWrite.Preparation(){public String id(){return plan.preparation().id();}public void close(){disposed.set(true);plan.close();}};
            w.ui.gitDialog.stash().plan=new RepositoryStash.Plan(plan.selection(),plan.baseObject(),plan.paths(),plan.verificationPaths(),plan.indexManifest(),plan.indexFlagsManifest(),plan.workingVersion(),plan.operationVersion(),plan.outsideWorkingVersion(),preparation);
            apply(w);assertEquals(GitDialogs.Mode.WRITE_DIRTY,w.ui.gitDialog.mode);assertFalse(disposed.get());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertTrue(disposed.get());
            assertEquals("draft base",source.tabSession().model().getLine(0));assertTrue(source.state().isDirty());assertEquals("base\n",Files.readString(root.resolve("file.txt")));assertEquals("",git("stash","list"));assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void aStaleStashAfterSaveReportsFailureInTheSharedConfirmation() throws Exception {
        try (var w = fixture()) {
            w.event(new TextInput("draft "));
            global(w, TuinkCommand.GIT_STASH_CREATE);
            review(w);
            apply(w);
            assertEquals(GitDialogs.Mode.WRITE_DIRTY, w.ui.gitDialog.mode);
            w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(() -> w.ui.gitDialog != null && w.ui.gitDialog.mode == GitDialogs.Mode.WRITE);
            var confirmation = w.ui.gitDialog;
            assertInstanceOf(RepositoryStash.Plan.class, confirmation.writeRequest());
            git("commit", "--allow-empty", "-m", "HEAD moved after Save");
            apply(w);
            w.await(() -> !w.ui.gitWriteBusy);
            assertSame(confirmation, w.ui.gitDialog);
            assertEquals(w.ui.gitOperation.id(), confirmation.operationId);
            assertFalse(confirmation.busy);
            assertTrue(confirmation.stale);
            assertFalse(confirmation.error.isBlank());
            assertEquals("", git("stash", "list"));
            assertEquals("draft base\n", Files.readString(root.resolve("file.txt")));
        }
    }

    @Test void savingADirtySourceThenCreatesAStashOfThoseSavedBytes() throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.event(new TextInput("draft "));global(w,TuinkCommand.GIT_STASH_CREATE);review(w);apply(w);assertEquals(GitDialogs.Mode.WRITE_DIRTY,w.ui.gitDialog.mode);w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE&&!w.ui.gitDialog.loading);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("base"));assertEquals("draft base\n",git("show","stash@{0}:file.txt"));
        }
    }
    @Test void saveCopyRemainsOnDiskEvenWithIncludeUntrackedAndTheDraftKeepsUndo() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("file.txt"),"saved before\n");var source=w.active();w.event(new TextInput("draft "));
            global(w,TuinkCommand.GIT_STASH_CREATE);loaded(w);check(w,GitDialogs.Target.STASH_UNTRACKED);review(w);apply(w);assertEquals(GitDialogs.Mode.WRITE_DIRTY,w.ui.gitDialog.mode);
            var dialog=w.ui.gitDialog;dialog.focus.focus(GitDialogs.place(dialog,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.SAVE_COPY);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->source.uiState().modalState.isSaveAs());Path copy=root.resolve("safe-copy.txt");w.event(KeyStroke.of(KeyStroke.Key.A,KeyStroke.Modifier.CTRL));w.event(new TextInput(copy.toString()));w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE&&!w.ui.gitDialog.loading);apply(w);finished(w);
            assertEquals("draft base\n",Files.readString(copy));assertEquals("saved before\n",git("show","stash@{0}:file.txt"));assertEquals("base\n",Files.readString(root.resolve("file.txt")));assertEquals(copy,dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()));assertEquals("draft base",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void restoreIndexOptionAndApplyAndDropRestoreTheExactTwoSavedLayers() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("file.txt"),"index\n");git("add","file.txt");Files.writeString(root.resolve("file.txt"),"working\n");git("stash","push","-m","layers");var source=w.active();open(w);global(w,TuinkCommand.GIT_STASH_APPLY_DROP);loaded(w);check(w,GitDialogs.Target.STASH_RESTORE_INDEX);assertTrue(w.ui.gitDialog.stash().restoreIndex);review(w);apply(w);finished(w);
            assertEquals("index\n",git("show",":file.txt"));assertEquals("working\n",Files.readString(root.resolve("file.txt")));assertEquals("",git("stash","list"));w.await(()->source.tabSession().model().getLine(0).equals("working"));
        }
    }
    @Test void keepIndexCheckboxRetainsPreparedTextWhenCreatingTheStash() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("file.txt"),"prepared\n");git("add","file.txt");Files.writeString(root.resolve("file.txt"),"working\n");global(w,TuinkCommand.GIT_STASH_CREATE);loaded(w);check(w,GitDialogs.Target.STASH_KEEP_INDEX);assertTrue(w.ui.gitDialog.stash().keepIndex);review(w);apply(w);finished(w);assertEquals("prepared\n",git("show",":file.txt"));assertEquals("prepared\n",Files.readString(root.resolve("file.txt")));assertEquals("working\n",git("show","stash@{0}:file.txt"));
        }
    }
    @Test void aConflictingApplyOpensTheExistingMergeResultAndKeepsItsStash() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("file.txt"),"stashed\n");git("stash","push","-m","conflict");Files.writeString(root.resolve("file.txt"),"current\n");git("commit","-am","CURRENT");var source=w.active();open(w);global(w,TuinkCommand.GIT_STASH_APPLY_DROP);review(w);apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog!=null&&!w.ui.gitDialog.busy&&!gitQuiet("ls-files","--unmerged").isEmpty());assertEquals(1,w.ui.gitStashes.entries().size());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            global(w,TuinkCommand.GIT_CONFLICTS);w.await(()->w.selected() instanceof GitConflictsTab);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab&&w.active().uiState().merge!=null);assertSame(source.documentSession().document(),w.active().documentSession().document());assertEquals(RepositoryMerge.Kind.UNMERGED,w.ui.gitMergeState.kind());assertFalse(w.ui.gitMergeState.canContinue());assertFalse(w.ui.gitMergeState.canAbort());assertTrue(w.ui.gitMergeBlocks>0);
        }
    }
    @Test void externallyShiftedStashesRefuseThePreparedDropAndKeepBothEntries() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("first.txt"),"first\n");git("stash","push","-u","-m","first");open(w);global(w,TuinkCommand.GIT_STASH_DROP);review(w);String selected=w.ui.gitDialog.stash().entry.objectId();Files.writeString(root.resolve("second.txt"),"second\n");git("stash","push","-u","-m","second");String before=git("stash","list","--format=%H");byte[] index=Files.readAllBytes(root.resolve(".git/index"));apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog!=null&&!w.ui.gitDialog.busy);assertEquals(before,git("stash","list","--format=%H"));assertTrue(before.contains(selected));assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
        }
    }
    @Test void branchFromStashRestoresItsBaseAndLeavesTheOriginalBranchAtItsNewerCommit() throws Exception {
        try(var w=fixture()) {
            String base=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("file.txt"),"restored\n");git("stash","push","-m","branch");Files.writeString(root.resolve("later.txt"),"later\n");git("add","later.txt");git("commit","-m","LATER");String main=git("rev-parse","HEAD").strip();var source=w.active();open(w);global(w,TuinkCommand.GIT_STASH_BRANCH);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("restored-branch");review(w);assertEquals(base,w.ui.gitDialog.stash().plan.baseObject());apply(w);finished(w);assertEquals("restored-branch",git("branch","--show-current").strip());assertEquals(base,git("rev-parse","HEAD").strip());assertEquals(main,git("rev-parse","main").strip());assertEquals("",git("stash","list"));w.await(()->source.tabSession().model().getLine(0).equals("restored"));
        }
    }
    @Test void gitChangesCanCollapseStashesAndOpenThePinnedEntryWithEnter() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("file.txt"),"saved\n");git("stash","push","-m","palette entry");
            global(w,TuinkCommand.GIT_REFRESH);w.await(()->w.ui.gitStashes!=null&&!w.ui.gitStashes.entries().isEmpty());
            global(w,TuinkCommand.GIT_OPEN);w.await(()->w.ui.sidebar.focused&&w.ui.sidebar.content==SidebarState.Content.GIT
                &&w.ui.sidebar.git.rows().stream().noneMatch(row->row.startsWith("Refreshing")));
            var rows=w.ui.sidebar.git.rows();int header=java.util.stream.IntStream.range(0,rows.size()).filter(i->rows.get(i).contains("Stashes (")).findFirst().orElseThrow();
            w.event(KeyStroke.of(KeyStroke.Key.HOME));for(int i=0;i<header;i++)w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));w.event(KeyStroke.of(KeyStroke.Key.ENTER));assertTrue(w.ui.sidebar.git.rows().stream().noneMatch(row->row.contains("◆")));
            w.event(KeyStroke.of(KeyStroke.Key.ENTER));assertTrue(w.ui.sidebar.git.rows().stream().anyMatch(row->row.contains("palette entry")));w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof GitStashTab);assertEquals(w.ui.gitStashes.entries().getFirst().objectId(),((GitStashTab)w.selected()).view.entry().objectId());
        }
    }
    @Test void stashRoundTripRefreshesStandaloneMarkdownPreviewAndNotesWithAutoReloadOff() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("note.md"),"# Before\n");var vault=dev.tuink.notes.jvm.VaultConfiguration.defaults(root);dev.tuink.notes.jvm.VaultConfiguration.create(vault,dev.tuink.editor.storage.StorageOperation.untracked());git("add","note.md",".tuink/vault.json");git("commit","-m","DOCUMENTS");w.controller.openFolder(root);w.await(()->w.ui.notesAvailable);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("note.md"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab tab&&tab.tabSession().model().getLine(0).equals("# Before"));w.ui.markdownOpenBothTabsSetting=true;w.ui.markdownReplaceTabOnToggleSetting=false;var preview=w.captureStandalonePreview();var frozen=((DocumentPreview.ClosedSnapshot)preview.source()).subject();
            Files.writeString(root.resolve("note.md"),"# Saved\n");Files.writeString(vault.notesRoot().resolve("incoming.md"),"# Incoming note\n");create(w,true);assertEquals("# Before\n",Files.readString(root.resolve("note.md")));assertFalse(Files.exists(vault.notesRoot().resolve("incoming.md")));assertEquals("# Before",frozen.source().text().lineText(0).toString());
            open(w);global(w,TuinkCommand.GIT_STASH_APPLY);review(w);apply(w);finished(w);w.await(()->frozen.source().text().lineText(0).toString().equals("# Saved"));w.await(()->w.ui.notesAvailable&&w.ui.sidebar.notes.rows().stream().anyMatch(row->row.label().contains("All notes (1)")));assertEquals("# Incoming note\n",Files.readString(vault.notesRoot().resolve("incoming.md")));
        }
    }
    @Test void workspaceStashesStayPinnedWhileAnotherRepositoryDocumentHasItsOwnStashActions() throws Exception {
        try(var w=fixture()) {
            Path other=root.resolve("external-repo");Files.createDirectories(other);Files.writeString(root.resolve(".git/info/exclude"),"server.git/\nexternal-repo/\n");
            support.git(other,"init","-b","other");Path external=other.resolve("other.txt");Files.writeString(external,"other base\n");support.git(other,"add","other.txt");support.git(other,"commit","-m","OTHER");Files.writeString(external,"other saved\n");support.git(other,"stash","push","-m","document stash");
            Files.writeString(root.resolve("file.txt"),"workspace saved\n");git("stash","push","-m","workspace stash");String workspaceStash=git("rev-parse","stash@{0}").strip();global(w,TuinkCommand.GIT_REFRESH);w.await(()->w.ui.gitStashes!=null&&!w.ui.gitStashes.entries().isEmpty());
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(external,dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab tab&&external.equals(dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(tab.documentSession().document().binding()))&&tab.tabSession().model().getLine(0).equals("other base"));var source=w.active();
            Files.writeString(root.resolve("second.txt"),"workspace second\n");git("stash","push","-u","-m","workspace second");global(w,TuinkCommand.GIT_REFRESH);w.await(()->w.ui.sidebar.git.rows().stream().anyMatch(row->row.contains("Stashes (2)")));
            open(w);assertEquals(other.toUri().toString(),((GitStashTab)w.selected()).view.catalog().snapshot().location().workTree());assertTrue(w.ui.sidebar.git.rows().stream().anyMatch(row->row.contains("workspace stash")));
            global(w,TuinkCommand.GIT_STASH_APPLY);review(w);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("other saved"));assertEquals("base\n",Files.readString(root.resolve("file.txt")));assertEquals(2,git("stash","list","--format=%H").lines().count());
            global(w,TuinkCommand.GIT_OPEN);w.await(()->w.ui.sidebar.focused&&w.ui.sidebar.content==SidebarState.Content.GIT);
            // A status refresh can add/remove informational rows while navigating.
            // Activate the captured stash identity, rather than a previously counted row.
            var panel=w.ui.sidebar.git;w.event(KeyStroke.of(KeyStroke.Key.HOME));
            for(int step=0;step<panel.rows().size()*2;step++) {
                var selected=panel.stashSelection();
                if(selected!=null&&selected.entry().objectId().equals(workspaceStash))break;
                w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
            }
            assertNotNull(panel.stashSelection());assertEquals(workspaceStash,panel.stashSelection().entry().objectId());
            w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->w.selected() instanceof GitStashTab tab&&tab.view.catalog().snapshot().location().workTree().equals(root.toUri().toString())&&tab.view.entry().objectId().equals(workspaceStash));
            global(w,TuinkCommand.GIT_STASH_APPLY);review(w);apply(w);finished(w);assertEquals("workspace saved\n",Files.readString(root.resolve("file.txt")));assertEquals("other saved\n",Files.readString(external));assertEquals(2,git("stash","list","--format=%H").lines().count());assertEquals(1,support.git(other,"stash","list","--format=%H").lines().count());
        }
    }
    String gitQuiet(String...args) {try{return git(args);}catch(Exception e){throw new AssertionError(e);}}
}
