package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import dev.tuiframe.geometry.Rect;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitNetworkIntegrationTest {
    @TempDir Path root;
    Path bare(){return root.resolve("server.git");}
    @FunctionalInterface interface FixtureSetup { void prepare() throws Exception; }
    EditorWindowFixture fixture()throws Exception {return fixture(()->{});}
    EditorWindowFixture fixture(FixtureSetup setup)throws Exception {
        Files.writeString(root.resolve("file.txt"),"base\n");
        git(root,"init","-b","main");git(root,"config","core.hooksPath",root.resolve("no-hooks").toString());git(root,"config","user.name","Fixture");git(root,"config","user.email","fixture@example.invalid");
        git(root,"add","file.txt");git(root,"commit","-m","BASE");git(root,"init","--bare","--initial-branch=main",bare().toString());git(root,"remote","add","origin",bare().toString());git(root,"push","-u","origin","main");
        // Seed fixture commits before the window starts observing HEAD.
        setup.prepare();
        var w=new EditorWindowFixture(root,"file.txt",false,List.of("base",""));
        w.resize(42,120);w.controller.openFolder(root);w.await(()->w.ui.gitAvailable&&w.ui.gitFileHistoryAvailable);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));return w;
    }
    void global(EditorWindowFixture w,TuinkCommand command){w.event(KeyStroke.of(command==TuinkCommand.GIT_CLONE||command==TuinkCommand.GIT_INIT?KeyStroke.Key.F1:KeyStroke.Key.F8));w.selectMenuCommand(command);w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    void loaded(EditorWindowFixture w)throws Exception {w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);}
    void apply(EditorWindowFixture w){w.frame();var s=w.ui.gitDialog;assertNotNull(s);assertEquals("",s.validation());var scope=GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope();assertTrue(scope.target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());s.focus.focus(scope,GitDialogs.Target.APPLY);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));}
    void review(EditorWindowFixture w)throws Exception {loaded(w);apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&w.ui.gitDialog.network().plan!=null);}
    void finished(EditorWindowFixture w)throws Exception {
        // Native writes include several result probes (and HTTPS authentication).
        // Keep the UI deadline separate from the five-second read/layout fixture wait.
        w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null,30_000L);
    }
    @Test void remotesListAndScopedAddEditRemoveUseTheStandardGitDialog()throws Exception {
        try(var w=fixture()){
            global(w,TuinkCommand.GIT_REMOTES);w.await(()->w.selected() instanceof GitRemotesTab);assertTrue(((GitRemotesTab)w.selected()).copyAll().contains("origin"));
            String before=Files.readString(root.resolve(".git/config"));global(w,TuinkCommand.GIT_REMOTE_ADD);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("cancelled");w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set(bare().toString());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(before,Files.readString(root.resolve(".git/config")));
            global(w,TuinkCommand.GIT_REMOTE_ADD);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("backup");w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set(bare().toString());apply(w);finished(w);assertEquals(bare().toString(),git(root,"remote","get-url","backup").strip());
            global(w,TuinkCommand.GIT_REMOTES);w.await(()->w.selected() instanceof GitRemotesTab tab&&tab.catalog.remote("backup")!=null);var tab=(GitRemotesTab)w.selected();tab.select(2);w.frame();assertEquals("backup",tab.selectedRemote().name());
            global(w,TuinkCommand.GIT_REMOTE_EDIT);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set(root.resolve("push-only.git").toString());apply(w);finished(w);assertTrue(git(root,"remote","get-url","--push","backup").contains("push-only.git"));
            global(w,TuinkCommand.GIT_REMOTE_REMOVE);loaded(w);assertEquals("backup",w.ui.gitDialog.field(GitDialogs.Target.NAME).text());apply(w);finished(w);assertEquals("origin",git(root,"remote").strip());
        }
    }
    @Test void pushShowsTheExactDirectionAndNeverSendsIndexOnlyText()throws Exception {
        try(var w=fixture()){
            Files.writeString(root.resolve("committed.txt"),"committed\n");git(root,"add","committed.txt");git(root,"commit","-m","OUTGOING");String expected=git(root,"rev-parse","HEAD").strip();Files.writeString(root.resolve("staged.txt"),"staged\n");git(root,"add","staged.txt");
            global(w,TuinkCommand.GIT_PUSH);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set("published");w.ui.gitDialog.network().upstream=true;review(w);
            var plan=w.ui.gitDialog.network().plan;assertEquals("refs/heads/published",plan.updates().getFirst().destination());assertEquals(expected,plan.updates().getFirst().after());assertTrue(plan.commits().stream().anyMatch(s->s.contains("OUTGOING")));apply(w);finished(w);
            assertEquals(expected,git(bare(),"rev-parse","published").strip());assertEquals("",git(bare(),"ls-tree","published","staged.txt"));assertEquals("refs/heads/published",git(root,"config","branch.main.merge").strip());
        }
    }
    @Test void editsAfterReviewRequireANewPlanInsteadOfSendingTheOldTarget()throws Exception {
        try(var w=fixture()){
            global(w,TuinkCommand.GIT_PUSH);review(w);w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set("another");apply(w);w.await(()->w.ui.gitDialog.network().plan!=null&&!w.ui.gitDialog.loading&&w.ui.gitDialog.network().plan.selection().destinationRef().equals("another"));
            assertEquals("",git(bare(),"for-each-ref","--format=%(refname)","refs/heads/another"));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals("",git(bare(),"for-each-ref","--format=%(refname)","refs/heads/another"));
        }
    }
    @Test void fileMenuCloneAndInitWorkBeforeGitDetectionAndKeepTheDocumentFocus()throws Exception {
        try(var w=new EditorWindowFixture(root,"outside.txt",false,List.of("keep source",""))){
            w.resize(42,120);var source=w.active();global(w,TuinkCommand.GIT_INIT);loaded(w);Path target=root.resolve("initialized");w.ui.gitDialog.field(GitDialogs.Target.PATH).set(target.toString());w.ui.gitDialog.field(GitDialogs.Target.NAME).set("fresh");apply(w);finished(w);
            assertEquals("fresh",git(target,"symbolic-ref","--short","HEAD").strip());assertSame(source,w.selected());assertFalse(w.ui.sidebar.focused);w.await(()->w.ui.gitAvailable);
            git(root,"init","--bare","--initial-branch=main",bare().toString());global(w,TuinkCommand.GIT_CLONE);loaded(w);Path clone=root.resolve("cloned");w.ui.gitDialog.field(GitDialogs.Target.PATH).set(clone.toString());w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set(bare().toString());apply(w);finished(w);assertTrue(Files.isDirectory(clone.resolve(".git")));assertSame(source,w.selected());assertEquals("keep source",source.tabSession().model().getLine(0));
        }
    }
    @Test void fetchPreservesDirtySourceAndPullUsesTheExistingDirtyDocumentDecision()throws Exception {
        try(var w=fixture()){
            Path other=root.resolve("second");git(root,"clone",bare().toString(),other.toString());Files.writeString(other.resolve("file.txt"),"server\n");git(other,"add",".");git(other,"commit","-m","SERVER");git(other,"push","origin","main");
            var source=w.active();w.event(new TextInput("draft "));global(w,TuinkCommand.GIT_FETCH);review(w);apply(w);finished(w);assertEquals("draft base",source.tabSession().model().getLine(0));assertEquals("base\n",Files.readString(root.resolve("file.txt")));
            global(w,TuinkCommand.GIT_PULL_FF);review(w);assertTrue(w.ui.gitDialog.network().plan.changesFiles());apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals("draft base",source.tabSession().model().getLine(0));assertEquals("base\n",Files.readString(root.resolve("file.txt")));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
            global(w,TuinkCommand.GIT_PULL_FF);review(w);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("server"));assertEquals(git(other,"rev-parse","HEAD"),git(root,"rev-parse","HEAD"));
        }
    }
    @Test void pullReconcilesMultipleSourcesStandalonePreviewAndNewNotesWithoutAutoReload()throws Exception {
        try(var w=fixture()){
            var first=w.active();
            Files.writeString(root.resolve("note.md"),"# Before\n");Files.writeString(root.resolve("second.txt"),"second before\n");
            git(root,"add","note.md","second.txt");git(root,"commit","-m","DOCUMENTS");git(root,"push","origin","main");
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("note.md"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);
            w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab tab&&tab.tabSession().model().getLine(0).equals("# Before"));
            w.ui.markdownOpenBothTabsSetting=true;w.ui.markdownReplaceTabOnToggleSetting=false;var preview=w.captureStandalonePreview();
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("second.txt"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);
            w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab tab&&tab.tabSession().model().getLine(0).equals("second before"));var second=w.active();
            Path other=root.resolve("second-clone");git(root,"clone",bare().toString(),other.toString());
            Files.writeString(other.resolve("file.txt"),"first after\n");Files.writeString(other.resolve("second.txt"),"second after\n");Files.writeString(other.resolve("note.md"),"# After\n");
            var vault=dev.tuink.notes.jvm.VaultConfiguration.defaults(other);dev.tuink.notes.jvm.VaultConfiguration.create(vault,dev.tuink.editor.storage.StorageOperation.untracked());
            Files.writeString(vault.notesRoot().resolve("incoming.md"),"# Incoming note\n");git(other,"add",".");git(other,"commit","-m","INCOMING DOCUMENTS AND NOTES");git(other,"push","origin","main");
            w.ui.autoReloadUnmodifiedFilesSetting=false;global(w,TuinkCommand.GIT_PULL_FF);review(w);apply(w);finished(w);
            w.await(()->first.tabSession().model().getLine(0).equals("first after")&&second.tabSession().model().getLine(0).equals("second after"));
            var frozen=((DocumentPreview.ClosedSnapshot)preview.source()).subject();assertEquals("# After",frozen.source().text().lineText(0).toString());
            w.await(()->w.ui.notesAvailable&&w.ui.sidebar.notes.rows().stream().anyMatch(row->row.label().contains("All notes (1)")));
            assertEquals(git(other,"rev-parse","HEAD"),git(root,"rev-parse","HEAD"));assertEquals(second.presentationId(),w.selected().presentationId());
        }
    }
    @Test void aChangedRemoteConfigurationKeepsTheFormAndTheUserValues()throws Exception {
        try(var w=fixture()){
            global(w,TuinkCommand.GIT_PUSH);review(w);git(root,"config","remote.origin.url",root.resolve("moved.git").toString());apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog!=null&&!w.ui.gitDialog.busy);
            assertTrue(w.ui.gitDialog.error.contains("changed"),w.ui.gitDialog.error);assertEquals("main",w.ui.gitDialog.field(GitDialogs.Target.NAME).text());assertFalse(w.ui.gitOperation.canCheck());
        }
    }
    String git(Path directory,String...args)throws Exception {
        var cmd=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false","-c","tag.gpgsign=false"));cmd.addAll(List.of(args));var b=new ProcessBuilder(cmd).directory(directory.toFile());b.environment().keySet().removeIf(n->n.startsWith("GIT_"));b.environment().put("GIT_CONFIG_NOSYSTEM","1");b.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-global").toString());var p=b.start();String out=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);String err=new String(p.getErrorStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertTrue(p.waitFor(15,TimeUnit.SECONDS));assertEquals(0,p.exitValue(),err);return out;
    }
}
