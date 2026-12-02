package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.widget.MenuBar;
import dev.tuink.editor.command.CommandInvocation;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitRefsIntegrationTest {
    @TempDir Path root;
    @BeforeEach void repository() throws Exception {
        Files.writeString(root.resolve("code.txt"),"base\n");Files.writeString(root.resolve("note.md"),"# Base\n");Files.writeString(root.resolve("unchanged.txt"),"unchanged\n");
        git("init","-b","main");git("config","user.name","Fixture");git("config","user.email","fixture@example.invalid");
        git("add",".");git("commit","-m","BASE");git("switch","-c","other");
        Files.writeString(root.resolve("code.txt"),"other\n");Files.writeString(root.resolve("note.md"),"# Other\n");
        Files.writeString(root.resolve("appeared.txt"),"appeared\n");git("add",".");git("commit","-m","OTHER");git("switch","main");
    }
    private void choose(EditorWindowFixture w,String name) throws Exception {
        if(!root.equals(w.ui.project.root()))w.controller.openFolder(root);w.command(TuinkCommand.GIT_BRANCHES);
        String actualHead=git("branch","--show-current").strip();
        w.await(()->w.ui.sidebar.branches.tree.catalog()!=null&&!w.ui.sidebar.branches.loading()&&!w.ui.sidebar.branches.catalogRequested()
            &&w.ui.sidebar.branches.tree.catalog().request().head().name().equals(actualHead)
            &&w.ui.sidebar.branches.tree.rows().stream().anyMatch(row->row.source()!=null&&row.source().fullName().equals("refs/heads/"+name)));
        var tree=w.ui.sidebar.branches.tree;
        int i=java.util.stream.IntStream.range(0,tree.rows().size()).filter(n->tree.rows().get(n).kind()==GitHistoryTree.Kind.SOURCE&&tree.rows().get(n).source().fullName().equals("refs/heads/"+name)).findFirst().orElseThrow();
        tree.position(i,0);w.frame();
    }
    private void action(EditorWindowFixture w,RepositoryRefs.Action action) throws Exception {
        w.event(KeyStroke.of(KeyStroke.Key.F8));w.openMenuSubmenu("git-refs");
        var view=TopMenuView.build(w.ui,List.of(),-1,w.host.theme.label(),new CommandRouter(w.keymap),w.menu.state(),w.controller.activeSurface());
        var entries=MenuTestSupport.activeEntries(view,w.menu.state());
        int at=java.util.stream.IntStream.range(0,entries.size()).filter(i->entries.get(i) instanceof MenuBar.Item<?> item&&((CommandInvocation)item.value()).argument("action").orElse("").equals(action.name())).findFirst().orElseThrow();
        w.event(KeyStroke.of(KeyStroke.Key.HOME));for(int i=0;i<50&&w.menu.state().selectedEntryIndex()!=at;i++)w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertEquals(at,w.menu.state().selectedEntryIndex());w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);
    }
    private void focus(EditorWindowFixture w,GitDialogs.Target target) {var s=w.ui.gitDialog;s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),target);w.frame();}
    private void apply(EditorWindowFixture w) throws Exception {focus(w,GitDialogs.Target.APPLY);w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    private void finished(EditorWindowFixture w) throws Exception {w.await(()->!w.ui.gitWriteBusy);}
    @Test void createsAndRenamesFromTheSelectedBranchWithoutChangingDocuments() throws Exception {
        try(var w=new EditorWindowFixture(root,"code.txt",false,List.of("base",""))) {
            var source=w.active();w.event(new TextInput("draft "));choose(w,"other");action(w,RepositoryRefs.Action.NEW_BRANCH);
            w.event(new TextInput("from-other"));apply(w);finished(w);
            assertEquals(git("rev-parse","other"),git("rev-parse","from-other"));assertEquals("main",git("branch","--show-current").strip());
            assertEquals("draft base",source.tabSession().model().getLine(0));
            choose(w,"from-other");action(w,RepositoryRefs.Action.RENAME);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("renamed");apply(w);finished(w);
            assertEquals(git("rev-parse","other"),git("rev-parse","renamed"));assertEquals("base\n",Files.readString(root.resolve("code.txt")));
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void switchCancelKeepsDirtySourceAndUndoThenSaveRefusalShowsActualHead() throws Exception {
        try(var w=new EditorWindowFixture(root,"code.txt",false,List.of("base",""))) {
            var source=w.active();w.ui.autoReloadUnmodifiedFilesSetting=false;w.event(new TextInput("draft "));
            choose(w,"other");action(w,RepositoryRefs.Action.SWITCH);apply(w);assertEquals(GitDialogs.Mode.REF_DIRTY,w.ui.gitDialog.mode);
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals("draft base",source.tabSession().model().getLine(0));assertEquals("main",git("branch","--show-current").strip());
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_REDO);
            choose(w,"other");action(w,RepositoryRefs.Action.SWITCH);apply(w);w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.REFS&&!w.ui.gitDialog.busy&&w.ui.gitDialog.stale);
            assertEquals("main",git("branch","--show-current").strip());assertEquals("draft base\n",Files.readString(root.resolve("code.txt")));
            assertEquals("draft base",source.tabSession().model().getLine(0));assertTrue(w.ui.gitDialog.error.contains("Git refused"),w.ui.gitDialog.error);
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
        }
    }
    @Test void saveCopyRebindsTheDirtyDocumentAndThenAllowsSwitchWithoutOverwritingItsText() throws Exception {
        try(var w=new EditorWindowFixture(root,"code.txt",false,List.of("base",""))) {
            var source=w.active();w.ui.autoReloadUnmodifiedFilesSetting=false;w.event(new TextInput("draft "));
            choose(w,"other");action(w,RepositoryRefs.Action.SWITCH);apply(w);focus(w,GitDialogs.Target.SAVE_COPY);w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->source.uiState().modalState.isSaveAs());
            Path copy=root.resolve("saved-copy.txt");w.event(KeyStroke.of(KeyStroke.Key.A,KeyStroke.Modifier.CTRL));w.event(new TextInput(copy.toString()));w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null&&gitUnchecked("branch","--show-current").strip().equals("other"));
            assertEquals("draft base\n",Files.readString(copy));assertEquals("other\n",Files.readString(root.resolve("code.txt")));
            assertEquals("draft base",source.tabSession().model().getLine(0));assertEquals(copy,dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()));
            w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void saveBeforeSwitchCarriesAnUnconflictingDirtyFileAndKeepsItsUndo() throws Exception {
        try(var w=new EditorWindowFixture(root,"unchanged.txt",false,List.of("unchanged",""))) {
            var source=w.active();w.event(new TextInput("draft "));choose(w,"other");action(w,RepositoryRefs.Action.SWITCH);apply(w);
            assertEquals(GitDialogs.Mode.REF_DIRTY,w.ui.gitDialog.mode);w.event(KeyStroke.of(KeyStroke.Key.ENTER));
            w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null&&gitUnchecked("branch","--show-current").strip().equals("other"));
            assertEquals("draft unchanged\n",Files.readString(root.resolve("unchanged.txt")));assertEquals("draft unchanged",source.tabSession().model().getLine(0));
            assertEquals("unchanged\n",git("show",":unchanged.txt"));w.command(TuinkCommand.EDIT_UNDO);assertEquals("unchanged",source.tabSession().model().getLine(0));
        }
    }
    @Test void forceDeletionUsesAnExplicitCheckboxAndKeepsTheCurrentBranchAndFile() throws Exception {
        try(var w=new EditorWindowFixture(root,"code.txt",false,List.of("base",""))) {
            choose(w,"other");action(w,RepositoryRefs.Action.DELETE_BRANCH);
            assertEquals(GitDialogs.Target.CANCEL,w.ui.gitDialog.focus.focused().orElseThrow());
            w.event(KeyStroke.of(KeyStroke.Key.TAB,KeyStroke.Modifier.SHIFT));w.event(new TextInput(" "));
            assertTrue(w.ui.gitDialog.refs().force);assertEquals(GitDialogs.Target.FORCE,w.ui.gitDialog.focus.focused().orElseThrow());
            w.event(KeyStroke.of(KeyStroke.Key.TAB));w.event(KeyStroke.of(KeyStroke.Key.ENTER));finished(w);
            assertFalse(git("branch","--list").contains("other"));assertEquals("main",git("branch","--show-current").strip());assertEquals("base\n",Files.readString(root.resolve("code.txt")));
        }
    }
    @Test void switchRediscoversNotesConfigurationWhenTheVaultAppearsAndDisappears() throws Exception {
        git("switch","other");
        var vault=dev.tuink.notes.jvm.VaultConfiguration.defaults(root);
        dev.tuink.notes.jvm.VaultConfiguration.create(vault,dev.tuink.editor.storage.StorageOperation.untracked());
        Files.writeString(vault.notesRoot().resolve("branch-note.md"),"# Branch note\n");git("add",".");git("commit","-m","NOTES");git("switch","main");
        try(var w=new EditorWindowFixture(root,"code.txt",false,List.of("base",""))) {
            choose(w,"other");assertFalse(w.ui.notesAvailable);action(w,RepositoryRefs.Action.SWITCH);apply(w);finished(w);
            w.await(()->w.ui.notesAvailable&&w.ui.sidebar.notes.rows().stream().anyMatch(row->row.label().contains("All notes (1)")));
            assertTrue(w.ui.sidebar.gitEnabled());choose(w,"main");action(w,RepositoryRefs.Action.SWITCH);apply(w);finished(w);
            w.await(()->!w.ui.notesAvailable);assertTrue(w.ui.sidebar.gitEnabled());assertEquals("base",w.active().tabSession().model().getLine(0));
        }
    }
    @Test void switchReconcilesInactiveSourceAndStandaloneMarkdownPreviewEvenWithAutoReloadOff() throws Exception {
        try(var w=new EditorWindowFixture(root,"note.md",false,List.of("# Base",""))) {
            w.ui.markdownOpenBothTabsSetting=true;w.ui.markdownReplaceTabOnToggleSetting=false;
            var preview=w.captureStandalonePreview();
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("code.txt"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);
            w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab tab&&tab.tabSession().model().getLine(0).equals("base"));var source=w.active();
            w.ui.autoReloadUnmodifiedFilesSetting=false;choose(w,"other");action(w,RepositoryRefs.Action.SWITCH);apply(w);finished(w);
            assertEquals("other",source.tabSession().model().getLine(0));
            var frozen=((DocumentPreview.ClosedSnapshot)preview.source()).subject();assertEquals("# Other",frozen.source().text().lineText(0).toString());
            assertEquals("appeared\n",Files.readString(root.resolve("appeared.txt")));
            choose(w,"main");action(w,RepositoryRefs.Action.SWITCH);apply(w);finished(w);
            assertEquals("base",source.tabSession().model().getLine(0));assertEquals("# Base",frozen.source().text().lineText(0).toString());assertFalse(Files.exists(root.resolve("appeared.txt")));
        }
    }
    private String gitUnchecked(String... args){try{return git(args);}catch(Exception e){throw new RuntimeException(e);}}
    private String git(String... args)throws Exception {
        var cmd=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false","-c","core.hooksPath="+root.resolve("no-hooks")));cmd.addAll(List.of(args));
        var p=new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true).start();String text=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10,TimeUnit.SECONDS));assertEquals(0,p.exitValue(),text);return text;
    }
}
