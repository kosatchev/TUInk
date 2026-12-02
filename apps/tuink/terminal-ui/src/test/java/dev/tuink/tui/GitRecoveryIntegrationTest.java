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

class GitRecoveryIntegrationTest {
    @TempDir Path root;
    GitNetworkIntegrationTest support;
    EditorWindowFixture fixture()throws Exception {
        support=new GitNetworkIntegrationTest();support.root=root;var w=support.fixture();Files.writeString(root.resolve(".git/info/exclude"),"server.git/\nother/\n");w.ui.autoReloadUnmodifiedFilesSetting=false;return w;
    }
    String git(String... args)throws Exception { return support.git(root,args); }
    String commit(String name,String text,String message)throws Exception { Files.writeString(root.resolve(name),text);git("add",name);git("commit","-m",message);return git("rev-parse","HEAD").strip(); }
    void global(EditorWindowFixture w,TuinkCommand command)throws Exception { w.await(()->w.ui.gitAvailable||w.ui.gitFileHistoryAvailable);support.global(w,command); }
    void ready(EditorWindowFixture w)throws Exception { support.loaded(w); }
    void apply(EditorWindowFixture w) { support.apply(w); }
    void finished(EditorWindowFixture w)throws Exception { support.finished(w); }
    void reset(EditorWindowFixture w,RepositoryRecovery.Mode mode,String target)throws Exception {
        global(w,TuinkCommand.GIT_RESET);ready(w);var s=w.ui.gitDialog;s.field(GitDialogs.Target.NAME).set(target);s.refPicker.setValue(mode.name());apply(w);w.await(()->s.recovery().plan!=null&&!s.loading);assertEquals(mode,s.recovery().plan.spec().mode());
    }
    void press(EditorWindowFixture w,GitDialogs.Target target) {
        var s=w.ui.gitDialog;var scope=GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope();s.focus.focus(scope,target);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    void metadataReset(RepositoryRecovery.Mode mode)throws Exception {
        try(var w=fixture()) {
            var source=w.active();String base=git("rev-parse","HEAD").strip();commit("file.txt","committed\n","HEAD");Files.writeString(root.resolve("file.txt"),"staged\n");git("add","file.txt");Files.writeString(root.resolve("file.txt"),"working\n");
            w.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);var history=source.documentSession().document().localHistory();var ids=history.entries().stream().map(e->e.id()).toList();var initial=source.tabSession().model().snapshotLines();w.event(new TextInput("draft "));var dirty=source.tabSession().model().snapshotLines();
            reset(w,mode,base);apply(w);finished(w);assertEquals(base,git("rev-parse","HEAD").strip());assertSame(source.documentSession(),w.active().documentSession());assertEquals(dirty,source.tabSession().model().snapshotLines());assertEquals(ids,history.entries().stream().map(e->e.id()).toList());assertEquals("working\n",Files.readString(root.resolve("file.txt")));assertEquals(mode==RepositoryRecovery.Mode.SOFT?"staged\n":"base\n",git("show",":file.txt"));w.command(TuinkCommand.EDIT_UNDO);assertEquals(initial,source.tabSession().model().snapshotLines());
        }
    }
    @Test void softResetPreservesTheDirtySourceUndoAndLocalVersions()throws Exception { metadataReset(RepositoryRecovery.Mode.SOFT); }
    @Test void mixedResetPreservesTheDirtySourceAndSavedWorkingBytes()throws Exception { metadataReset(RepositoryRecovery.Mode.MIXED); }
    @Test void cancellingHardResetKeepsAllFourStates()throws Exception {
        try(var w=fixture()) {
            String base=git("rev-parse","HEAD").strip(),head=commit("file.txt","head\n","HEAD");var source=w.active();w.event(new TextInput("draft "));var dirty=source.tabSession().model().snapshotLines();byte[] index=Files.readAllBytes(root.resolve(".git/index"));
            reset(w,RepositoryRecovery.Mode.HARD,base);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(head,git("rev-parse","HEAD").strip());assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));assertEquals("head\n",Files.readString(root.resolve("file.txt")));assertEquals(dirty,source.tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void hardResetSaveCopyKeepsTheSameSourceAndUndoWhileRestoringTheTrackedFile()throws Exception {
        try(var w=fixture()) {
            String base=git("rev-parse","HEAD").strip();commit("file.txt","head\n","HEAD");var source=w.active();var initial=source.tabSession().model().snapshotLines();w.event(new TextInput("draft "));var dirty=source.tabSession().model().snapshotLines();
            reset(w,RepositoryRecovery.Mode.HARD,base);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);press(w,GitDialogs.Target.SAVE_COPY);w.await(()->source.uiState().modalState.isSaveAs());Path copy=root.resolve("saved-copy.txt");w.event(KeyStroke.of(KeyStroke.Key.A,KeyStroke.Modifier.CTRL));w.event(new TextInput(copy.toString()));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE&&!w.ui.gitDialog.loading);apply(w);finished(w);
            assertEquals(base,git("rev-parse","HEAD").strip());assertEquals("base\n",Files.readString(root.resolve("file.txt")));assertEquals("base\n",git("show",":file.txt"));assertEquals(copy,dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()));assertEquals(dirty,source.tabSession().model().snapshotLines());assertTrue(Files.readString(copy).startsWith("draft "));w.command(TuinkCommand.EDIT_UNDO);assertEquals(initial,source.tabSession().model().snapshotLines());
        }
    }
    @Test void hardResetReloadsTheSameCleanSourceWithAutomaticReloadDisabled()throws Exception {
        try(var w=fixture()) {
            var source=w.active();String base=git("rev-parse","HEAD").strip();w.ui.autoReloadUnmodifiedFilesSetting=true;commit("file.txt","head\n","HEAD");w.await(()->source.tabSession().model().getLine(0).equals("head"));w.ui.autoReloadUnmodifiedFilesSetting=false;
            reset(w,RepositoryRecovery.Mode.HARD,base);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("base"));assertSame(source.documentSession(),w.active().documentSession());assertEquals("base\n",Files.readString(root.resolve("file.txt")));
        }
    }
    @Test void changingModeRequiresANewReviewAndCompactCancelPreservesThePlanAndGit()throws Exception {
        try(var w=fixture()) {
            String base=git("rev-parse","HEAD").strip(),head=commit("new.txt","head\n","HEAD");reset(w,RepositoryRecovery.Mode.SOFT,base);var s=w.ui.gitDialog;s.refPicker.setValue(RepositoryRecovery.Mode.HARD.name());apply(w);w.await(()->s.recovery().plan!=null&&!s.loading&&s.recovery().plan.spec().mode()==RepositoryRecovery.Mode.HARD);assertEquals(head,git("rev-parse","HEAD").strip());
            var retained=s.recovery().plan;w.resize(8,30);assertEquals(retained,s.recovery().plan);w.resize(42,120);assertEquals(retained,s.recovery().plan);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(head,git("rev-parse","HEAD").strip());assertTrue(Files.exists(root.resolve("new.txt")));
        }
    }
    @Test void reflogLoadsOlderEntriesViewsAndComparesTheExactLostObjectAndRecoversItAsABranch()throws Exception {
        try(var w=fixture()) {
            String base=git("rev-parse","HEAD").strip(),lost=commit("new.txt","lost\n","LOST");git("reset","--soft",base);for(int i=0;i<206;i++)git("update-ref","-m","EVENT "+i,"refs/heads/main",i%2==0?lost:base);var source=w.active();w.event(new TextInput("retain "));var draft=source.tabSession().model().snapshotLines();byte[] index=Files.readAllBytes(root.resolve(".git/index"));
            global(w,TuinkCommand.GIT_REFLOG);ready(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("main");apply(w);w.await(()->w.selected() instanceof GitReflogTab);var tab=(GitReflogTab)w.selected();assertEquals(200,tab.catalog.entries().size());assertTrue(tab.catalog.truncated());tab.select(tab.rowCount()-1);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->tab.catalog.entries().size()>200);assertEquals(202,tab.selectedIndex());assertFalse(tab.catalog.truncated());
            int selected=java.util.stream.IntStream.range(0,tab.catalog.entries().size()).filter(i->tab.catalog.entries().get(i).objectId().equals(lost)).findFirst().orElseThrow();tab.select(selected+2);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof GitDetailsTab);assertTrue(((GitDetailsTab)w.selected()).copyAll().contains(lost));w.command(TuinkCommand.TAB_CLOSE);assertSame(tab,w.selected());
            var menus=new GitHistoryActionsIntegrationTest();menus.menuAction(w,GitSelectionActions.MENU_KEY,"reflog-compare");ready(w);apply(w);w.await(()->w.selected() instanceof GitTreesTab);assertTrue(((GitTreesTab)w.selected()).copyAll().contains("new.txt"));w.command(TuinkCommand.TAB_CLOSE);
            menus.menuAction(w,GitSelectionActions.MENU_KEY,"reflog-branch");ready(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("recovered");apply(w);finished(w);assertEquals(lost,git("rev-parse","recovered").strip());assertEquals(base,git("rev-parse","HEAD").strip());assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));assertEquals(draft,source.tabSession().model().snapshotLines());w.command(TuinkCommand.TAB_CLOSE);w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void leasedPushPinsTheDisplayedOidAcrossFetchAndRequiresExplicitReviewAfterRejection()throws Exception {
        try(var w=fixture()) {
            String shared=commit("file.txt","shared\n","SHARED");git("push","origin","main");String local=commit("file.txt","rewritten\n","EXTRA");git("reset","--soft","HEAD^");git("commit","--amend","-m","REWRITTEN");local=git("rev-parse","HEAD").strip();var source=w.active();w.event(new TextInput("retain "));var draft=source.tabSession().model().snapshotLines();
            global(w,TuinkCommand.GIT_PUSH_LEASE);support.review(w);var s=w.ui.gitDialog;var pinned=s.network().plan;assertEquals(shared,s.network().plan.updates().getFirst().before());Path other=root.resolve("other");support.git(root,"clone",support.bare().toString(),other.toString());Files.writeString(other.resolve("foreign.txt"),"foreign\n");support.git(other,"add",".");support.git(other,"commit","-m","FOREIGN");support.git(other,"push","origin","main");String foreign=support.git(other,"rev-parse","HEAD").strip();git("fetch","origin");assertEquals(shared,s.network().plan.updates().getFirst().before());
            apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==s&&!s.busy&&s.network().plan==pinned&&!s.error.isEmpty(),30_000L);assertEquals(foreign,support.git(support.bare(),"rev-parse","main").strip());assertEquals(local,git("rev-parse","HEAD").strip());assertEquals(draft,source.tabSession().model().snapshotLines());
            press(w,GitDialogs.Target.REFRESH);ready(w);support.review(w);assertEquals(foreign,s.network().plan.updates().getFirst().before());apply(w);finished(w);assertEquals(local,support.git(support.bare(),"rev-parse","main").strip());assertEquals(draft,source.tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
}
