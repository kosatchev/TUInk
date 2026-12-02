package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.editor.command.CommandInvocation;
import dev.tuiframe.input.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.widget.MenuBar;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitHistoryActionsIntegrationTest {
    @TempDir Path root;
    List<String> original(){var lines=new ArrayList<String>();for(int i=0;i<24;i++)lines.add("line "+i);lines.add("");return lines;}
    EditorWindowFixture fixture() throws Exception {
        var w=new EditorWindowFixture(root,"file.txt",false,original());
        git("init","-b","main");git("config","user.name","Fixture");git("config","user.email","fixture@example.invalid");git("config","core.autocrlf","false");
        git("add","file.txt");git("commit","-m","BASE\n\nFull body with α and a searchable needle");
        w.ui.autoReloadUnmodifiedFilesSetting=false;w.resize(42,120);w.controller.openFolder(root);
        w.await(()->w.ui.gitFileHistoryAvailable&&w.ui.gitAvailable
            &&w.ui.sidebar.branches.selectionStatus().startsWith("main ·")
            &&w.ui.sidebar.git.rows().stream().noneMatch(row->row.startsWith("Refreshing")));
        w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));return w;
    }
    void content(EditorWindowFixture w,String id) throws Exception {menuAction(w,GitSelectionActions.MENU_KEY,id);}
    void menuAction(EditorWindowFixture w,String submenu,String id) throws Exception {
        w.event(KeyStroke.of(KeyStroke.Key.F8));w.openMenuSubmenu(submenu);
        var view=TopMenuView.build(w.ui,List.of(),-1,w.host.theme.label(),new CommandRouter(w.keymap),w.menu.state(),w.controller.activeSurface());
        var entries=MenuTestSupport.activeEntries(view,w.menu.state());
        int at=java.util.stream.IntStream.range(0,entries.size()).filter(i->entries.get(i) instanceof MenuBar.Item<?> item&&((CommandInvocation)item.value()).argument("action").orElse("").equals(id)).findFirst().orElseThrow();
        w.event(KeyStroke.of(KeyStroke.Key.HOME));for(int n=0;n<100&&w.menu.state().selectedEntryIndex()!=at;n++)w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertEquals(at,w.menu.state().selectedEntryIndex());w.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    void apply(EditorWindowFixture w){w.frame();var s=w.ui.gitDialog;assertNotNull(s);assertEquals("",s.validation());s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.APPLY);assertEquals(GitDialogs.Target.APPLY,s.focus.focused().orElseThrow());w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    void global(EditorWindowFixture w,TuinkCommand command){w.event(KeyStroke.of(KeyStroke.Key.F8));w.selectMenuCommand(command);w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    void finished(EditorWindowFixture w) throws Exception {w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null);}
    void find(EditorWindowFixture w,String text){w.command(TuinkCommand.SEARCH_OPEN);w.event(new TextInput(text));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.command(TuinkCommand.SEARCH_CLOSE);w.frame();}
    void chooseBranch(EditorWindowFixture w,String name) throws Exception {
        w.command(TuinkCommand.GIT_BRANCHES);var tree=w.ui.sidebar.branches.tree;
        w.await(()->tree.catalog()!=null&&!w.ui.sidebar.branches.loading()&&!w.ui.sidebar.branches.catalogRequested()&&tree.rows().stream().anyMatch(row->row.kind()==GitHistoryTree.Kind.SOURCE&&row.source().fullName().equals("refs/heads/"+name)));
        int at=java.util.stream.IntStream.range(0,tree.rows().size()).filter(i->tree.rows().get(i).kind()==GitHistoryTree.Kind.SOURCE&&tree.rows().get(i).source().fullName().equals("refs/heads/"+name)).findFirst().orElseThrow();tree.position(at,0);w.frame();
    }
    @Test void fullDetailsUseCommonFindAndCopyWithoutTouchingTheSource() throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.event(new TextInput("draft "));String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");
            content(w,"commit-details");w.await(()->w.selected() instanceof GitDetailsTab);
            var details=(GitDetailsTab)w.selected();assertTrue(details.copyAll().contains("none · root commit"));assertTrue(details.copyAll().contains("Full body with α"));assertTrue(details.copyAll().contains("Signature: Unsigned"));
            find(w,"searchable needle");w.command(TuinkCommand.EDIT_COPY);assertEquals("searchable needle",w.host.clipboard.text());
            w.command(TuinkCommand.TAB_CLOSE);assertSame(source,w.selected());assertEquals("draft line 0",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("line 0",source.tabSession().model().getLine(0));
            assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals(String.join("\n",original()),Files.readString(root.resolve("file.txt")));
        }
    }
    @Test void bothTreeDirectionsUseExistingExpandableDiff() throws Exception {
        try(var w=fixture()) {
            String before=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("added.txt"),"added payload\n");git("add",".");git("commit","-m","ADD");String after=git("rev-parse","HEAD").strip();
            w.command(TuinkCommand.GIT_REFRESH);w.await(()->w.ui.sidebar.history.target()!=null&&w.ui.sidebar.history.target().context().head().objectId().equals(after));
            for(boolean reverse:List.of(false,true)) {
                w.command(TuinkCommand.GIT_COMPARE_COMMITS);w.await(()->w.ui.gitDialog!=null);
                w.ui.gitDialog.field(GitDialogs.Target.NAME).set(reverse?after:before);w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set(reverse?before:after);apply(w);w.await(()->w.selected() instanceof GitTreesTab&&w.ui.gitDialog==null);
                var tab=(GitTreesTab)w.selected();assertEquals(1,tab.comparison.changes().size());assertEquals(reverse?RepositoryBranches.ChangeKind.DELETED:RepositoryBranches.ChangeKind.ADDED,tab.comparison.changes().getFirst().kind());
                w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->tab.copyAll().contains("added payload"));find(w,"added payload");w.command(TuinkCommand.EDIT_COPY);assertEquals("added payload",w.host.clipboard.text());w.command(TuinkCommand.TAB_CLOSE);
            }
            assertEquals(after,git("rev-parse","HEAD").strip());
        }
    }
    @Test void amendShowsActualHeadRetainsUnstagedTextAndPreservesOtherStagedContent() throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.event(new TextInput("draft "));
            Files.writeString(root.resolve("other.txt"),"staged payload\n");git("add","other.txt");String head=git("rev-parse","HEAD").strip(),tree=git("rev-parse","HEAD^{tree}"),index=git("ls-files","--stage");
            global(w,TuinkCommand.GIT_AMEND);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);
            assertEquals(head,w.ui.gitDialog.commit().target.commitId());assertEquals("Message only",w.ui.gitDialog.refPicker.value());assertEquals("BASE",w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());
            w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("AMENDED");apply(w);finished(w);
            assertNotEquals(head,git("rev-parse","HEAD").strip());assertEquals(tree,git("rev-parse","HEAD^{tree}"));assertEquals(index,git("ls-files","--stage"));
            assertEquals("draft line 0",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("line 0",source.tabSession().model().getLine(0));
        }
    }
    @Test void fixupSelectionNamesTheTargetAndUsesTheShownIndex() throws Exception {
        try(var w=fixture()) {
            String target=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("other.txt"),"fixup payload\n");git("add","other.txt");
            content(w,"fixup");w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);
            assertEquals(target,w.ui.gitDialog.commit().target.commitId());assertEquals("fixup! BASE",w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).text());assertEquals(1,w.ui.gitDialog.commit().preview.files().size());
            apply(w);finished(w);assertEquals("fixup! BASE",git("show","-s","--format=%s").strip());assertEquals(target,git("rev-parse","HEAD^").strip());assertEquals("fixup payload\n",git("show","HEAD:other.txt"));
        }
    }
    @Test void blameMapsUnsavedLinesAndCopyStillContainsOnlyTheDocument() throws Exception {
        try(var w=fixture()) {
            var source=w.active();String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");w.event(new TextInput("unsaved"));w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.command(TuinkCommand.GIT_BLAME_TOGGLE);w.await(()->source.uiState().blame.data!=null);
            var blame=source.uiState().blame;assertFalse(blame.data.lines().getFirst().committed());assertTrue(blame.data.lines().get(1).committed());
            assertTrue(java.util.stream.IntStream.range(0,w.height).mapToObj(w::screenRow).anyMatch(row->row.contains("Uncommitted")));
            w.command(TuinkCommand.EDIT_SELECT_ALL);w.command(TuinkCommand.EDIT_COPY);assertEquals("unsaved\n"+String.join("\n",original()),w.host.clipboard.text());
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));w.command(TuinkCommand.GIT_BLAME_TOGGLE);assertFalse(blame.enabled);w.frame();assertEquals(0,source.renderPlanBuilder().annotationWidth());
            assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));
        }
    }
    @Test void largeBlameHasAnExplicitBoundAndKeepsEditingResponsive()throws Exception {
        try(var w=new EditorWindowFixture(root,"large.txt",false,Collections.nCopies(12001,"large line"))) {
            git("init","-b","main");git("add","large.txt");git("commit","-m","LARGE");w.resize(42,120);w.controller.openFolder(root);w.await(()->w.ui.gitFileHistoryAvailable);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            var source=w.active();w.command(TuinkCommand.GIT_BLAME_TOGGLE);w.await(()->!source.uiState().blame.loading&&!source.uiState().blame.problem.isEmpty());
            assertTrue(source.uiState().blame.problem.contains("12000"));assertNull(source.uiState().blame.data);
            w.event(new TextInput("draft "));assertEquals("draft large line",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("large line",source.tabSession().model().getLine(0));
            w.command(TuinkCommand.GIT_BLAME_TOGGLE);assertFalse(source.uiState().blame.enabled);
        }
    }
    @Test void historyFiltersAreExplicitAndClearRestoresTheSameView() throws Exception {
        try(var w=fixture()) {
            w.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);w.command(TuinkCommand.FILE_HISTORY);w.await(()->w.ui.sidebar.history.target()!=null&&w.ui.sidebar.history.rows().stream().anyMatch(row->row.version()!=null&&row.version().key().origin()==dev.tuink.workbench.history.FileVersion.Origin.GIT));
            var local=w.ui.sidebar.history.rows().stream().filter(row->row.local()!=null).map(row->row.version().key()).toList();assertFalse(local.isEmpty());
            w.command(TuinkCommand.GIT_HISTORY_FILTERS);w.await(()->w.ui.gitDialog!=null);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("no such author");apply(w);
            var panel=w.ui.sidebar.history;w.await(()->!panel.requested()&&panel.rows().stream().noneMatch(row->row.version()!=null&&row.version().key().origin()==dev.tuink.workbench.history.FileVersion.Origin.GIT));
            assertEquals(local,panel.rows().stream().filter(row->row.local()!=null).map(row->row.version().key()).toList());
            assertTrue(panel.filters().active());assertTrue(panel.rows().stream().anyMatch(row->row.text().contains("no such author")));
            w.command(TuinkCommand.GIT_CLEAR_HISTORY_FILTERS);w.await(()->panel.rows().stream().anyMatch(row->row.version()!=null&&row.version().key().origin()==dev.tuink.workbench.history.FileVersion.Origin.GIT));assertFalse(panel.filters().active());
        }
    }
    @Test void milestoneM2SwitchPartialStageCommitAndAmendKeepTheRemainingHunk() throws Exception {
        try(var w=fixture()) {
            git("branch","topic");w.command(TuinkCommand.GIT_REFRESH);chooseBranch(w,"topic");menuAction(w,"git-refs","SWITCH");w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);apply(w);finished(w);
            assertEquals("topic",git("branch","--show-current").strip());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            String saved=String.join("\n",original()).replace("line 0\n","FIRST\n").replace("line 23\n","LAST\n");Files.writeString(root.resolve("file.txt"),saved);
            w.command(TuinkCommand.GIT_OPEN);w.await(()->w.ui.sidebar.git.selection()!=null);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof DiffTab);find(w,"FIRST");
            content(w,"stage-hunk");w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);apply(w);finished(w);String staged=String.join("\n",original()).replace("line 0\n","FIRST\n");assertEquals(staged,git("show",":file.txt"));
            global(w,TuinkCommand.GIT_COMMIT);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("PARTIAL");apply(w);finished(w);assertEquals(staged,git("show","HEAD:file.txt"));
            String old=git("rev-parse","HEAD"),parents=git("show","-s","--format=%P"),tree=git("rev-parse","HEAD^{tree}");
            global(w,TuinkCommand.GIT_AMEND);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("PARTIAL AMENDED");apply(w);finished(w);
            assertNotEquals(old,git("rev-parse","HEAD"));assertEquals(parents,git("show","-s","--format=%P"));assertEquals(tree,git("rev-parse","HEAD^{tree}"));assertEquals(saved,Files.readString(root.resolve("file.txt")));assertEquals("",git("diff","--cached","--name-only"));assertTrue(git("diff").contains("LAST"));
        }
    }
    String git(String... arguments)throws Exception {
        var command=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false"));command.addAll(List.of(arguments));
        var builder=new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);builder.environment().keySet().removeIf(n->n.startsWith("GIT_"));builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-config").toString());
        var process=builder.start();String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertTrue(process.waitFor(15,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),output);return output;
    }
}
