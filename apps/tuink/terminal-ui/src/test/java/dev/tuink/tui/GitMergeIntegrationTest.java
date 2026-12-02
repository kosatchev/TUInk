package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import dev.tuiframe.geometry.Rect;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitMergeIntegrationTest {
    @TempDir Path root;
    GitNetworkIntegrationTest support;
    EditorWindowFixture fixture()throws Exception{support=new GitNetworkIntegrationTest();support.root=root;var w=support.fixture();support.git(root,"config","commit.gpgsign","false");return w;}
    String git(String...args)throws Exception{return support.git(root,args);}
    void current(String value,String subject)throws Exception{Files.writeString(root.resolve("file.txt"),value);git("add","file.txt");git("commit","-m",subject);}
    void diverge()throws Exception{git("branch","topic");current("current\n","CURRENT");git("switch","topic");current("incoming\n","INCOMING");git("switch","main");}
    int nativeGit(String...args)throws Exception{var cmd=new ArrayList<>(List.of("git","-c","commit.gpgsign=false","-c","core.editor=true"));cmd.addAll(List.of(args));var builder=new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true);builder.environment().keySet().removeIf(name->name.startsWith("GIT_"));builder.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-global").toString());builder.environment().put("GIT_CONFIG_NOSYSTEM","1");var p=builder.start();p.getInputStream().readAllBytes();assertTrue(p.waitFor(10,TimeUnit.SECONDS));return p.exitValue();}
    void global(EditorWindowFixture w,TuinkCommand command){support.global(w,command);}
    void apply(EditorWindowFixture w){support.apply(w);}
    void finished(EditorWindowFixture w)throws Exception{support.finished(w);}
    void start(EditorWindowFixture w)throws Exception{global(w,TuinkCommand.GIT_MERGE);support.loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("topic");apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&w.ui.gitDialog.merge().plan!=null);apply(w);finished(w);}
    void open(EditorWindowFixture w)throws Exception{global(w,TuinkCommand.GIT_CONFLICTS);w.await(()->w.selected() instanceof GitConflictsTab);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab&&w.active().uiState().merge!=null&&!w.documentIo.busy());w.frame();}
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"7, merge","7, diff3","9, merge","9, diff3"})
    void takingConflictSidesPreservesMarkerLikeContentThroughUndoAndSave(int width,String style)throws Exception{
        try(var w=fixture()){
            git("config","merge.conflictStyle",style);
            Files.writeString(root.resolve(".gitattributes"),"file.txt conflict-marker-size="+width+"\n");git("add",".gitattributes");git("commit","-m","MARKER WIDTH");git("branch","topic");
            var current=List.of("current before","|".repeat(width)+"literal","<".repeat(width)+"literal",">".repeat(width)+"literal","=".repeat(width)+"literal","current after");
            current(String.join("\n",current)+"\n","CURRENT");git("switch","topic");current("incoming\n","INCOMING");git("switch","main");
            start(w);open(w);var markers=w.active().tabSession().model().snapshotLines();assertEquals(1,w.ui.gitMergeBlocks);
            for(var command:List.of(TuinkCommand.GIT_MERGE_USE_CURRENT,TuinkCommand.GIT_MERGE_USE_INCOMING,TuinkCommand.GIT_MERGE_USE_BOTH)){
                var expected=new ArrayList<String>();if(command!=TuinkCommand.GIT_MERGE_USE_INCOMING)expected.addAll(current);if(command!=TuinkCommand.GIT_MERGE_USE_CURRENT)expected.add("incoming");expected.add("");
                global(w,command);assertEquals(expected,w.active().tabSession().model().snapshotLines());
                w.command(TuinkCommand.EDIT_UNDO);assertEquals(markers,w.active().tabSession().model().snapshotLines());
                w.command(TuinkCommand.EDIT_REDO);assertEquals(expected,w.active().tabSession().model().snapshotLines());
                w.command(TuinkCommand.EDIT_UNDO);assertEquals(markers,w.active().tabSession().model().snapshotLines());
            }
            global(w,TuinkCommand.GIT_MERGE_USE_BOTH);w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!w.active().state().isDirty()&&!w.documentIo.busy());
            assertEquals(String.join("\n",current)+"\nincoming\n",Files.readString(root.resolve("file.txt")));
        }
    }
    @Test void resultSharesTheOpenSourceAndUsesItsUndoSaveFingerprintAndOrdinaryMergeCommit()throws Exception{
        try(var w=fixture()){
            diverge();var source=w.active();String before=git("rev-parse","HEAD").strip(),incoming=git("rev-parse","topic").strip();int owners=w.tabs.size();start(w);open(w);assertSame(source.documentSession().document(),w.active().documentSession().document());assertEquals(owners,w.tabs.size());assertTrue(w.ui.gitMergeBlocks>0);
            var markers=w.active().tabSession().model().snapshotLines();global(w,TuinkCommand.GIT_MERGE_USE_CURRENT);assertEquals(List.of("current",""),w.active().tabSession().model().snapshotLines());assertTrue(w.active().state().isDirty());w.command(TuinkCommand.EDIT_UNDO);assertEquals(markers,w.active().tabSession().model().snapshotLines());w.command(TuinkCommand.EDIT_REDO);assertEquals(List.of("current",""),w.active().tabSession().model().snapshotLines());
            w.command(TuinkCommand.SEARCH_OPEN);w.event(new TextInput("current"));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.active().state().hasSelection());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));w.command(TuinkCommand.EDIT_COPY);assertEquals("current",w.host.clipboard.text());
            w.active().tabSession().engine().navigateTo(new dev.tuink.core.Position(0,0),false);w.frame();int row=w.active().uiState().merge.placement.bounds().bottomExclusive(),column=w.screenRow(row).indexOf("current")+2;assertTrue(column>=2);for(int click=0;click<2;click++){w.pointer(PointerEvent.Kind.PRESS,row,column);w.pointer(PointerEvent.Kind.RELEASE,row,column);}w.command(TuinkCommand.EDIT_COPY);assertEquals("current",w.host.clipboard.text());
            w.command(TuinkCommand.GIT_RESOLVE_SAVED);assertFalse(git("ls-files","--unmerged").isEmpty());w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!w.active().state().isDirty()&&!w.documentIo.busy());
            global(w,TuinkCommand.GIT_RESOLVE_SAVED);support.loaded(w);apply(w);finished(w);assertEquals("",git("ls-files","--unmerged"));assertEquals("current\n",git("show",":file.txt"));w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.canContinue());
            global(w,TuinkCommand.GIT_CONTINUE);support.loaded(w);assertEquals(GitDialogs.Mode.COMMIT,w.ui.gitDialog.mode);assertFalse(w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).text().isBlank());apply(w);finished(w);assertEquals(before+" "+incoming,git("show","-s","--format=%P").strip());
        }
    }
    @Test void externallyStartedMergePreservesDirtyResultWhenOpeningAnotherConflict()throws Exception{
        try(var w=fixture()){
            Files.writeString(root.resolve("second.txt"),"base\n");git("add","second.txt");git("commit","-m","SECOND");git("branch","topic");Files.writeString(root.resolve("second.txt"),"current second\n");current("current\n","CURRENT");git("add","second.txt");git("commit","-m","CURRENT SECOND");git("switch","topic");Files.writeString(root.resolve("second.txt"),"incoming second\n");current("incoming\n","INCOMING");git("add","second.txt");git("commit","-m","INCOMING SECOND");git("switch","main");
            w.ui.autoReloadUnmodifiedFilesSetting=false;w.event(new TextInput("draft "));var source=w.active();String draft=String.join("\n",source.tabSession().model().snapshotLines());assertEquals(1,nativeGit("merge","--no-commit","topic"));open(w);assertEquals(draft,String.join("\n",source.tabSession().model().snapshotLines()));
            global(w,TuinkCommand.GIT_CONFLICTS);w.await(()->w.selected() instanceof GitConflictsTab);var list=(GitConflictsTab)w.selected();list.select(3);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab tab&&tab.uiState().merge!=null&&tab.uiState().merge.conflict.path().label().contains("second.txt"));assertEquals(draft,String.join("\n",source.tabSession().model().snapshotLines()));assertTrue(source.state().isDirty());
        }
    }
    @Test void sideViewUsesCommonFindAndCopyAndBaseNeverMutatesTheResult()throws Exception{
        try(var w=fixture()){
            diverge();start(w);open(w);var source=w.active();var lines=source.tabSession().model().snapshotLines();global(w,TuinkCommand.GIT_CONFLICT_BASE);assertTrue(w.selected() instanceof GitFileTab);assertTrue(((GitTextTab)w.selected()).copyAll().contains("base"));
            w.command(TuinkCommand.SEARCH_OPEN);w.event(new TextInput("base"));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.command(TuinkCommand.EDIT_COPY);assertEquals("base",w.host.clipboard.text());assertEquals(lines,source.tabSession().model().snapshotLines());
        }
    }
    @Test void sideScrollbarsCancelBeforeSmallResizeAndLayoutsKeepTheSameResultOwner()throws Exception{
        try(var w=fixture()){
            var base=new ArrayList<String>();for(int i=0;i<80;i++)base.add("line "+i);current(String.join("\n",base)+"\n","LONG");git("branch","topic");current(String.join("\n",base).replace("line 40","current 40")+"\n","CURRENT");git("switch","topic");current(String.join("\n",base).replace("line 40","incoming 40")+"\n","INCOMING");git("switch","main");start(w);open(w);var owner=w.active().documentSession().document();
            global(w,TuinkCommand.GIT_MERGE_PARALLEL);w.frame();var view=w.active().uiState().merge;var pane=view.placement.scope().target(GitMergeView.Pane.CURRENT).orElseThrow().placement().bounds();w.pointer(PointerEvent.Kind.PRESS,pane.y(),pane.rightExclusive()-1);assertNotNull(view.current.drag());w.pointer(PointerEvent.Kind.DRAG,pane.bottomExclusive()-1,pane.rightExclusive()-1);w.resize(8,36);assertNull(view.current.drag());w.frame();w.resize(42,120);global(w,TuinkCommand.GIT_MERGE_STACKED);w.frame();assertSame(owner,w.active().documentSession().document());assertEquals(GitMergeView.Layout.STACKED,view.layout);global(w,TuinkCommand.GIT_MERGE_AUTO);w.frame();
        }
    }
    @Test void staleResolutionDoesNotRunAfterAnExternalAbort()throws Exception{
        try(var w=fixture()){
            diverge();start(w);open(w);global(w,TuinkCommand.GIT_MERGE_USE_CURRENT);w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!w.active().state().isDirty());global(w,TuinkCommand.GIT_RESOLVE_SAVED);support.loaded(w);assertEquals(0,nativeGit("merge","--abort"));String index=git("ls-files","--stage");apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog!=null&&!w.ui.gitDialog.busy);assertEquals(index,git("ls-files","--stage"));assertEquals("current\n",Files.readString(root.resolve("file.txt")));assertEquals("",git("ls-files","--unmerged"));
        }
    }
    @Test void cleanMergeRefreshesMultipleSourcesStandalonePreviewAndIncomingNotes()throws Exception{
        try(var w=fixture()){
            var first=w.active();Files.writeString(root.resolve("note.md"),"# Before\n");Files.writeString(root.resolve("second.txt"),"second before\n");git("add","note.md","second.txt");git("commit","-m","DOCUMENTS");git("branch","topic");Files.writeString(root.resolve("local.txt"),"local\n");git("add","local.txt");git("commit","-m","LOCAL");String before=git("rev-parse","HEAD").strip();
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("note.md"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->w.active().tabSession().model().getLine(0).equals("# Before"));w.ui.markdownOpenBothTabsSetting=true;w.ui.markdownReplaceTabOnToggleSetting=false;var preview=w.captureStandalonePreview();
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("second.txt"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->w.active().tabSession().model().getLine(0).equals("second before"));var second=w.active();
            git("switch","topic");Files.writeString(root.resolve("file.txt"),"first after\n");Files.writeString(root.resolve("second.txt"),"second after\n");Files.writeString(root.resolve("note.md"),"# After\n");var vault=dev.tuink.notes.jvm.VaultConfiguration.defaults(root);dev.tuink.notes.jvm.VaultConfiguration.create(vault,dev.tuink.editor.storage.StorageOperation.untracked());Files.writeString(vault.notesRoot().resolve("incoming.md"),"# Incoming note\n");git("add","file.txt","second.txt","note.md",".tuink/vault.json","notes");git("commit","-m","INCOMING");String incoming=git("rev-parse","HEAD").strip();git("switch","main");
            w.ui.autoReloadUnmodifiedFilesSetting=false;start(w);w.await(()->first.tabSession().model().getLine(0).equals("first after")&&second.tabSession().model().getLine(0).equals("second after"));assertEquals("# After",((DocumentPreview.ClosedSnapshot)preview.source()).subject().source().text().lineText(0).toString());w.await(()->w.ui.notesAvailable&&w.ui.sidebar.notes.rows().stream().anyMatch(row->row.label().contains("All notes (1)")));assertEquals(second.presentationId(),w.selected().presentationId());w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.canContinue());global(w,TuinkCommand.GIT_CONTINUE);support.loaded(w);apply(w);finished(w);assertEquals(before+" "+incoming,git("show","-s","--format=%P").strip());
        }
    }
    @Test void saveCopyKeepsTheDraftAndResolvesTheOriginalConflictAfterSourceRebinding()throws Exception{
        try(var w=fixture()){
            diverge();start(w);open(w);var source=w.active();var markers=source.tabSession().model().snapshotLines();w.event(new TextInput("draft "));var draft=source.tabSession().model().snapshotLines();global(w,TuinkCommand.GIT_RESOLVE_CURRENT);support.loaded(w);assertEquals(GitDialogs.Mode.WRITE_DIRTY,w.ui.gitDialog.mode);var dialog=w.ui.gitDialog;dialog.focus.focus(GitDialogs.place(dialog,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.SAVE_COPY);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->source.uiState().modalState.isSaveAs());Path copy=root.resolve("saved-copy.txt");w.event(KeyStroke.of(KeyStroke.Key.A,KeyStroke.Modifier.CTRL));w.event(new TextInput(copy.toString()));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE&&!w.ui.gitDialog.loading);apply(w);finished(w);
            assertEquals(copy,dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()));assertEquals(draft,source.tabSession().model().snapshotLines());assertTrue(Files.readString(copy).startsWith("draft "));assertEquals("current\n",Files.readString(root.resolve("file.txt")));assertEquals("current\n",git("show",":file.txt"));assertEquals("",git("ls-files","--unmerged"));w.command(TuinkCommand.EDIT_UNDO);assertEquals(markers,source.tabSession().model().snapshotLines());
        }
    }
    @Test void externallyStartedRebaseHasItsOwnAbortAndCompletionClearsAvailableActions()throws Exception{
        try(var w=fixture()){
            diverge();git("switch","topic");String original=git("rev-parse","HEAD").strip();assertEquals(1,nativeGit("rebase","main"));global(w,TuinkCommand.GIT_STATE_DETAILS);w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.kind()==RepositoryMerge.Kind.REBASE);assertTrue(w.ui.gitMergeState.canSkip());global(w,TuinkCommand.GIT_ABORT);support.loaded(w);assertEquals(RepositoryMerge.Action.ABORT,((RepositoryRewrite.Plan)w.ui.gitDialog.write().request).control());apply(w);finished(w);assertEquals(original,git("rev-parse","HEAD").strip());assertEquals("topic",git("branch","--show-current").strip());
            assertEquals(1,nativeGit("rebase","main"));global(w,TuinkCommand.GIT_STATE_DETAILS);w.await(()->w.ui.gitMergeState.kind()==RepositoryMerge.Kind.REBASE);assertEquals(0,nativeGit("rebase","--abort"));global(w,TuinkCommand.GIT_STATE_DETAILS);w.await(()->!w.ui.gitMergeState.active());assertFalse(w.ui.gitMergeState.canContinue());assertFalse(w.ui.gitMergeState.canAbort());assertFalse(w.ui.gitMergeState.canSkip());
        }
    }
    @Test void binaryConflictOpensAFileDecisionAndStagesTheExactSelectedBytes()throws Exception{
        try(var w=fixture()){
            byte[] before={1,0,2},incoming={3,0,4};Files.write(root.resolve("file.txt"),new byte[]{0,1});git("add","file.txt");git("commit","-m","BINARY BASE");git("branch","topic");Files.write(root.resolve("file.txt"),before);git("commit","-am","CURRENT");git("switch","topic");Files.write(root.resolve("file.txt"),incoming);git("commit","-am","INCOMING");git("switch","main");start(w);global(w,TuinkCommand.GIT_CONFLICTS);w.await(()->w.selected() instanceof GitConflictsTab);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof GitConflictTab);assertTrue(((GitTextTab)w.selected()).copyAll().toLowerCase().contains("binary"));assertFalse(w.ui.gitMergeView);global(w,TuinkCommand.GIT_RESOLVE_INCOMING);support.loaded(w);apply(w);finished(w);assertArrayEquals(incoming,Files.readAllBytes(root.resolve("file.txt")));assertEquals("",git("ls-files","--unmerged"));assertEquals(git("rev-parse","topic:file.txt"),git("rev-parse",":file.txt"));
        }
    }
}
