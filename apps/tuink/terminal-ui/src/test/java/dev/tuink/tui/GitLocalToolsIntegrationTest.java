package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitLocalToolsIntegrationTest {
    // A local tool performs several native reads, each with a 20-second backend
    // budget, plus durable recovery writes. These are behavior tests, not latency tests.
    private static final long LOCAL_OPERATION_TIMEOUT_MILLIS=60_000L;
    @TempDir Path root;
    final GitNetworkIntegrationTest support=new GitNetworkIntegrationTest();
    Path repo(){return root.resolve("repo");}
    String git(String...args)throws Exception{return support.git(repo(),args);}
    EditorWindowFixture fixture()throws Exception{Files.createDirectories(repo());support.root=repo();return support.fixture();}
    void global(EditorWindowFixture w,TuinkCommand c){support.global(w,c);}
    void loaded(EditorWindowFixture w)throws Exception{w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading,LOCAL_OPERATION_TIMEOUT_MILLIS);}
    void apply(EditorWindowFixture w){support.apply(w);}
    void finished(EditorWindowFixture w)throws Exception{
        // A refusal should fail immediately; a slow native mutation must never be retried.
        w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null
            ||w.ui.gitDialog!=null&&!w.ui.gitDialog.busy&&!w.ui.gitDialog.error.isEmpty(),LOCAL_OPERATION_TIMEOUT_MILLIS);
        assertNull(w.ui.gitDialog,()->"Local Git operation failed: "+w.ui.gitDialog.error);
    }
    void review(EditorWindowFixture w)throws Exception{apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&(w.ui.gitDialog.local().draft.plan!=null||!w.ui.gitDialog.error.isEmpty()),LOCAL_OPERATION_TIMEOUT_MILLIS);assertEquals("",w.ui.gitDialog.error);assertNotNull(w.ui.gitDialog.local().draft.plan);}
    void press(EditorWindowFixture w,GitDialogs.Target target){var s=w.ui.gitDialog;s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),target);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    void choose(EditorWindowFixture w,Path path){w.ui.gitDialog.sourcePicker.setValue(path.toUri().toString());}
    void create(EditorWindowFixture w,Path path,String branch,boolean fresh)throws Exception{global(w,TuinkCommand.GIT_WORKTREE_CREATE);loaded(w);var s=w.ui.gitDialog;s.field(GitDialogs.Target.PATH).set(path.toString());s.field(GitDialogs.Target.NAME).set(fresh?"HEAD":branch);s.field(GitDialogs.Target.EMAIL).set(fresh?branch:"");review(w);apply(w);finished(w);}
    Path patch()throws Exception{Files.writeString(repo().resolve("file.txt"),"patched\n");Path p=root.resolve("input.patch");Files.writeString(p,git("diff","--binary","--full-index","--"));git("restore","file.txt");return p;}
    void importPatch(EditorWindowFixture w,Path file,RepositoryPatchTransfer.Scope scope)throws Exception{global(w,TuinkCommand.GIT_IMPORT_PATCH);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.PATH).set(file.toString());w.ui.gitDialog.refPicker.setValue(scope.name());review(w);}
    @Test void existingAndNewBranchWorktreesOpenAsFoldersAndPreserveTheOriginalSourceUndo()throws Exception{
        try(var w=fixture()){
            var source=w.active();w.event(new TextInput("retained "));var text=source.tabSession().model().snapshotLines();git("branch","existing");Path first=root.resolve("existing-tree"),second=root.resolve("new-tree");
            create(w,first,"existing",false);create(w,second,"new-local",true);assertEquals("refs/heads/existing",support.git(first,"symbolic-ref","HEAD").strip());assertEquals("refs/heads/new-local",support.git(second,"symbolic-ref","HEAD").strip());assertEquals(text,source.tabSession().model().snapshotLines());
            global(w,TuinkCommand.GIT_WORKTREES);w.await(()->w.selected() instanceof GitWorktreesTab);var tab=(GitWorktreesTab)w.selected();assertEquals(3,tab.catalog.entries().size());assertTrue(tab.copyAll().contains(first.toString()+" · refs/heads/existing"));int index=java.util.stream.IntStream.range(0,tab.catalog.entries().size()).filter(i->tab.catalog.entries().get(i).directory().equals(second.toUri().toString())).findFirst().orElseThrow();tab.select(index+2);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->second.equals(w.ui.project.root()));assertEquals(text,source.tabSession().model().snapshotLines());w.command(TuinkCommand.TAB_CLOSE);source.documentSession().execute(new dev.tuink.editor.command.DocumentCommand.Edit(dev.tuink.editor.command.DocumentCommand.EditAction.UNDO));assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void worktreeLockMoveRemoveAndReadOnlyPruneUseReviewedNativeTargets()throws Exception{
        try(var w=fixture()){
            Path original=root.resolve("linked"),moved=root.resolve("moved");create(w,original,"topic",true);String head=git("rev-parse","HEAD").strip();
            global(w,TuinkCommand.GIT_WORKTREE_LOCK);loaded(w);choose(w,original);w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("Keep this folder");review(w);press(w,GitDialogs.Target.REFRESH);loaded(w);assertEquals(original.toUri().toString(),w.ui.gitDialog.sourcePicker.value());assertEquals("Keep this folder",w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());review(w);apply(w);finished(w);assertTrue(git("worktree","list","--porcelain").contains("locked Keep this folder"));
            global(w,TuinkCommand.GIT_WORKTREE_UNLOCK);loaded(w);choose(w,original);review(w);apply(w);finished(w);assertFalse(git("worktree","list","--porcelain").contains("locked"));
            global(w,TuinkCommand.GIT_WORKTREE_MOVE);loaded(w);choose(w,original);w.ui.gitDialog.field(GitDialogs.Target.PATH).set(moved.toString());review(w);w.resize(8,30);assertNotNull(w.ui.gitDialog.local().draft.plan);w.resize(42,120);apply(w);finished(w);assertFalse(Files.exists(original));assertEquals("base\n",Files.readString(moved.resolve("file.txt")));
            global(w,TuinkCommand.GIT_WORKTREE_REMOVE);loaded(w);choose(w,moved);review(w);assertTrue(w.ui.gitDialog.local().draft.details().stream().anyMatch(v->v.contains("keep its branch")));apply(w);finished(w);assertFalse(Files.exists(moved));assertEquals(head,git("rev-parse","topic").strip());
            global(w,TuinkCommand.GIT_WORKTREE_PRUNE);loaded(w);review(w);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(head,git("rev-parse","HEAD").strip());assertTrue(Files.exists(repo().resolve("file.txt")));
        }
    }
    @Test void noLinkedWorktreesGivesAnInactiveChoiceInsteadOfConstructingAnEmptyDropdown()throws Exception{
        try(var w=fixture()){global(w,TuinkCommand.GIT_WORKTREE_MOVE);loaded(w);assertEquals("Select a linked worktree",w.ui.gitDialog.validation());assertFalse(GitDialogs.place(w.ui.gitDialog,new Rect(0,0,120,42)).scope().target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals("main",git("branch","--show-current").strip());}
    }
    @Test void removingAWorktreeWithAnOpenCleanSourceIsRefused()throws Exception{
        try(var w=fixture()){Path linked=root.resolve("linked");create(w,linked,"topic",true);w.controller.openInitialPath(linked.resolve("file.txt"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->linked.resolve("file.txt").equals(dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(w.active().documentSession().document().binding())));w.ui.sidebar.focused=true;w.ui.sidebar.content=SidebarState.Content.GIT;w.frame();global(w,TuinkCommand.GIT_WORKTREE_REMOVE);loaded(w);choose(w,linked);review(w);apply(w);w.await(()->!w.ui.gitDialog.error.isEmpty());assertTrue(w.ui.gitDialog.error.contains("Close documents"));assertTrue(Files.exists(linked.resolve("file.txt")));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));}
    }
    @Test void exportPreviewUsesSharedDiffAndSavedTextWhileKeepingDirtySourceAndExactIndex()throws Exception{
        try(var w=fixture()){
            Files.writeString(repo().resolve("file.txt"),"saved patch\n");w.event(new TextInput("unsaved "));var source=w.active();var text=source.tabSession().model().snapshotLines();byte[] index=Files.readAllBytes(repo().resolve(".git/index"));Path output=root.resolve("export.patch");
            global(w,TuinkCommand.GIT_EXPORT_PATCH);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.PATH).set(output.toString());review(w);var plan=(RepositoryPatchTransfer.Plan)w.ui.gitDialog.local().draft.plan;press(w,GitDialogs.Target.EXTERNAL);w.await(()->w.selected() instanceof GitPatchTransferTab);var tab=(GitPatchTransferTab)w.selected();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->tab.copyAll().contains("saved patch"));assertEquals("unsaved base",source.tabSession().model().getLine(0));assertTrue(tab.contextCurrent);new GitHistoryActionsIntegrationTest().menuAction(w,GitSelectionActions.MENU_KEY,"patch-apply");loaded(w);apply(w);finished(w);assertArrayEquals(plan.payload(),Files.readAllBytes(output));assertArrayEquals(index,Files.readAllBytes(repo().resolve(".git/index")));assertEquals(text,source.tabSession().model().snapshotLines());
        }
    }
    @Test void indexImportPreservesDirtySourceAndSavedBytesAndWorkingImportReloadsCleanSource()throws Exception{
        try(var w=fixture()){
            Path input=patch();var source=w.active();w.event(new TextInput("draft "));var text=source.tabSession().model().snapshotLines();importPatch(w,input,RepositoryPatchTransfer.Scope.INDEX);apply(w);finished(w);assertEquals("patched\n",git("show",":file.txt"));assertEquals("base\n",Files.readString(repo().resolve("file.txt")));assertEquals(text,source.tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_UNDO);git("reset","--hard","HEAD");w.ui.autoReloadUnmodifiedFilesSetting=false;importPatch(w,input,RepositoryPatchTransfer.Scope.WORKING);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("patched"));assertEquals("base\n",git("show",":file.txt"));
        }
    }
    @Test void bothImportReconcilesUnsavedDocumentsAndRejectsAChangedInputWithoutPartialWrite()throws Exception{
        try(var w=fixture()){
            Path input=patch();var source=w.active();w.event(new TextInput("draft "));var text=source.tabSession().model().snapshotLines();byte[] index=Files.readAllBytes(repo().resolve(".git/index"));importPatch(w,input,RepositoryPatchTransfer.Scope.BOTH);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertArrayEquals(index,Files.readAllBytes(repo().resolve(".git/index")));assertEquals(text,source.tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_UNDO);
            importPatch(w,input,RepositoryPatchTransfer.Scope.BOTH);Files.writeString(input,Files.readString(input)+"changed input\n");apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog!=null&&!w.ui.gitDialog.error.isEmpty());assertEquals("base\n",Files.readString(repo().resolve("file.txt")));assertArrayEquals(index,Files.readAllBytes(repo().resolve(".git/index")));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
        }
    }
    @Test void ignoreCreatesAnOrdinaryUnsavedDocumentWithOneUndoAndEscapedLiteralRule()throws Exception{
        try(var w=fixture()){
            Files.writeString(repo().resolve("[draft] !.txt"),"keep\n");global(w,TuinkCommand.GIT_IGNORE);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("[draft] !.txt");apply(w);w.await(()->w.ui.gitDialog.local().draft.rule!=null&&!w.ui.gitDialog.loading);assertEquals("/\\[draft\\]\\ \\!.txt",w.ui.gitDialog.local().draft.rule.pattern());apply(w);w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab&&repo().resolve(".gitignore").equals(dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(w.active().documentSession().document().binding()))&&w.active().state().isDirty());assertFalse(Files.exists(repo().resolve(".gitignore")));var source=w.active();assertEquals("/\\[draft\\]\\ \\!.txt",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals(List.of(""),source.tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_REDO);w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!source.state().isDirty());assertEquals("/\\[draft\\]\\ \\!.txt\n",Files.readString(repo().resolve(".gitignore")));assertTrue(git("check-ignore","[draft] !.txt").contains("[draft] !.txt"));
        }
    }
    @Test void ignoreAppendsToAnAlreadyDirtyNestedRulesDocumentAndPreservesItsCrLfBomOnSave()throws Exception{
        try(var w=fixture()){
            Path folder=Files.createDirectory(repo().resolve("nested")),rules=folder.resolve(".gitignore");Files.writeString(rules,"\ufeff# original\r\n");Files.writeString(folder.resolve("draft.txt"),"keep\n");w.controller.openInitialPath(rules,dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->rules.equals(dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(w.active().documentSession().document().binding())));var source=w.active();w.event(new PasteEvent("# dirty\n"));var dirty=source.tabSession().model().snapshotLines();
            global(w,TuinkCommand.GIT_IGNORE);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("nested/draft.txt");w.ui.gitDialog.field(GitDialogs.Target.PATH).set(rules.toString());apply(w);w.await(()->w.ui.gitDialog.local().draft.rule!=null&&!w.ui.gitDialog.loading);apply(w);assertSame(source,w.selected());assertTrue(source.state().isDirty());assertEquals("\ufeff# original\r\n",Files.readString(rules));w.command(TuinkCommand.EDIT_UNDO);assertEquals(dirty,source.tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_REDO);w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!source.state().isDirty());assertEquals("\ufeff# dirty\r\n# original\r\n/draft.txt\r\n",Files.readString(rules));
        }
    }
    @Test void manualBisectFindsTheKnownCommitAndResetReturnsToTheOriginalBranch()throws Exception{
        try(var w=fixture()){
            var ids=new ArrayList<String>();ids.add(git("rev-parse","HEAD").strip());for(int i=1;i<=6;i++){Files.writeString(repo().resolve("test.txt"),"version "+i+"\n");git("add","test.txt");git("commit","-m","VERSION "+i);ids.add(git("rev-parse","HEAD").strip());}String original=ids.getLast();
            global(w,TuinkCommand.GIT_BISECT_START);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set(ids.getFirst());w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set(original);review(w);apply(w);finished(w);
            for(int i=0;i<6&&!Files.readString(repo().resolve(".git/BISECT_LOG")).replace("# first 'bad' commit:", "# first bad commit:").contains("# first bad commit:");i++){w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.kind()==RepositoryMerge.Kind.BISECT);int candidate=ids.indexOf(git("rev-parse","HEAD").strip());global(w,candidate>=3?TuinkCommand.GIT_BISECT_BAD:TuinkCommand.GIT_BISECT_GOOD);loaded(w);review(w);apply(w);finished(w);}
            assertTrue(Files.readString(repo().resolve(".git/BISECT_LOG")).replace("# first 'bad' commit:", "# first bad commit:").contains("# first bad commit: ["+ids.get(3)+"]"));global(w,TuinkCommand.GIT_BISECT_STATUS);w.await(()->w.selected() instanceof GitBisectTab);assertEquals(ids.get(3),((GitBisectTab)w.selected()).state.found());assertFalse(w.ui.gitMergeState.canContinue());
            global(w,TuinkCommand.GIT_BISECT_RESET);loaded(w);review(w);apply(w);finished(w);assertEquals(original,git("rev-parse","HEAD").strip());assertEquals("main",git("branch","--show-current").strip());assertFalse(Files.exists(repo().resolve(".git/BISECT_START")));
        }
    }
    @Test void dirtyBisectCancelKeepsSourceIndexAndHead()throws Exception{
        try(var w=fixture()){
            String base=git("rev-parse","HEAD").strip();Files.writeString(repo().resolve("second.txt"),"second\n");git("add","second.txt");git("commit","-m","SECOND");String head=git("rev-parse","HEAD").strip();byte[] index=Files.readAllBytes(repo().resolve(".git/index"));w.event(new TextInput("draft "));var dirty=w.active().tabSession().model().snapshotLines();global(w,TuinkCommand.GIT_BISECT_START);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set(base);review(w);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(head,git("rev-parse","HEAD").strip());assertArrayEquals(index,Files.readAllBytes(repo().resolve(".git/index")));assertEquals(dirty,w.active().tabSession().model().snapshotLines());assertFalse(Files.exists(repo().resolve(".git/BISECT_START")));
        }
    }
    @Test void mailboxConflictOpensCommonConflictsAndAbortRestoresTheOriginalBranch()throws Exception{
        try(var w=fixture()){
            String base=git("rev-parse","HEAD").strip();git("switch","-c","sender");Files.writeString(repo().resolve("file.txt"),"incoming\n");git("commit","-am","INCOMING SERIES");Path mailbox=root.resolve("series.mbox");Files.writeString(mailbox,git("format-patch","--stdout","--binary",base+"..HEAD"));git("switch","main");Files.writeString(repo().resolve("file.txt"),"receiver\n");git("commit","-am","RECEIVER");String head=git("rev-parse","HEAD").strip();global(w,TuinkCommand.GIT_APPLY_SERIES);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.PATH).set(mailbox.toString());review(w);assertEquals(1,((RepositoryPatchTransfer.Plan)w.ui.gitDialog.local().draft.plan).commitCount());apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null&&w.selected() instanceof GitConflictsTab,30_000L);assertEquals(RepositoryMerge.Kind.AM,w.ui.gitMergeState.kind());assertTrue(w.ui.gitMergeState.canAbort());global(w,TuinkCommand.GIT_ABORT);loaded(w);apply(w);finished(w);assertEquals(head,git("rev-parse","HEAD").strip());assertEquals("main",git("branch","--show-current").strip());assertEquals("receiver\n",Files.readString(repo().resolve("file.txt")));
        }
    }
}
