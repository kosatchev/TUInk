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
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

class GitRewriteIntegrationTest {
    @TempDir Path root;
    GitNetworkIntegrationTest support;
    EditorWindowFixture fixture() throws Exception {
        support=new GitNetworkIntegrationTest();support.root=root;var w=support.fixture();
        Files.writeString(root.resolve(".git/info/exclude"),"server.git/\nother/\n");w.ui.autoReloadUnmodifiedFilesSetting=false;return w;
    }
    String git(String... args) throws Exception {return support.git(root,args);}
    String commit(String name,String text,String message) throws Exception {Files.writeString(root.resolve(name),text);git("add",name);git("commit","-m",message);return git("rev-parse","HEAD").strip();}
    void global(EditorWindowFixture w,TuinkCommand command) throws Exception {w.await(()->w.ui.gitAvailable||w.ui.gitFileHistoryAvailable);support.global(w,command);}
    void ready(EditorWindowFixture w) throws Exception {support.loaded(w);}
    void apply(EditorWindowFixture w) {support.apply(w);}
    void finished(EditorWindowFixture w) throws Exception {support.finished(w);}
    void press(EditorWindowFixture w,GitDialogs.Target target) {
        w.frame();var s=w.ui.gitDialog;var scope=GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope();assertTrue(scope.target(target).orElseThrow().focusEligible(),target.toString());s.focus.focus(scope,target);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    void select(EditorWindowFixture w,int at) {
        w.frame();var s=w.ui.gitDialog;s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.FILES);w.frame();w.event(KeyStroke.of(KeyStroke.Key.HOME));for(int i=0;i<at;i++)w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertEquals(at,s.files.selectedIndex());
    }
    void action(EditorWindowFixture w,RepositoryRewrite.Action action) {
        press(w,GitDialogs.Target.KIND);w.event(KeyStroke.of(KeyStroke.Key.HOME));for(int i=0;i<action.ordinal();i++)w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));w.event(KeyStroke.of(KeyStroke.Key.ENTER));assertEquals(action,w.ui.gitDialog.rewrite().steps.get(w.ui.gitDialog.files.selectedIndex()).action());
    }
    void message(EditorWindowFixture w,String text) {
        var s=w.ui.gitDialog;s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.DESCRIPTION);w.frame();w.command(TuinkCommand.EDIT_SELECT_ALL);w.event(new PasteEvent(text));assertEquals(text,s.description().text());
    }
    void open(EditorWindowFixture w,TuinkCommand command,String source) throws Exception {
        global(w,command);ready(w);var s=w.ui.gitDialog;s.field(GitDialogs.Target.NAME).set(source);apply(w);w.await(()->s.rewrite().draft!=null&&!s.loading&&(s.rewrite().mode.rebase()?s.rewrite().draft.spec().upstream():s.rewrite().draft.spec().source()).equals(source));
    }
    void review(EditorWindowFixture w) throws Exception {ready(w);if(w.ui.gitDialog.rewrite().plan==null)apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&w.ui.gitDialog.rewrite().plan!=null);}
    @Test
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void cherryPickFinishesInDetailsAfterTheRewriteFormIsHidden() throws Exception {
        try (var w = fixture()) {
            git("switch", "-c", "topic");
            String target = commit("file.txt", "picked\n", "PICKED");
            git("switch", "main");
            Path hooks = Files.createDirectory(root.resolve(".git/test-hooks"));
            Path hook = hooks.resolve("prepare-commit-msg");
            Files.writeString(hook, """
                #!/bin/sh
                touch .git/test-hooks/ready
                while test ! -f .git/test-hooks/release; do sleep 0.01; done
                """);
            assertTrue(hook.toFile().setExecutable(true));
            git("config", "core.hooksPath", hooks.toString());
            var source = w.active();
            open(w, TuinkCommand.GIT_CHERRY_PICK, target);
            review(w);
            var form = w.ui.gitDialog;
            try {
                apply(w);
                w.await(() -> Files.exists(hooks.resolve("ready")));
                assertTrue(form.busy);
                press(w, GitDialogs.Target.DETAILS);
                var details = assertInstanceOf(GitOperationTab.class, w.selected());
                assertEquals(form.operationId, details.operationId);
                assertNull(w.ui.gitDialog);
            } finally {
                Files.createFile(hooks.resolve("release"));
            }
            finished(w);
            assertFalse(form.busy);
            assertNull(form.rewrite().plan);
            assertEquals(form.operationId, assertInstanceOf(GitOperationTab.class, w.selected()).operationId);
            assertEquals("picked", source.tabSession().model().getLine(0));
            assertEquals("PICKED", git("log", "-1", "--format=%s").strip());
        }
    }

    @Test void cherryPickAndRevertRefreshTheSameSourceWithoutAutomaticReloadOrNewLocalVersionIds() throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.command(TuinkCommand.SETTINGS_TOGGLE_LOCAL_HISTORY);var history=source.documentSession().document().localHistory();var ids=history.entries().stream().map(e->e.id()).toList();
            git("switch","-c","topic");String target=commit("file.txt","picked\n","PICKED");git("switch","main");String base=git("rev-parse","HEAD").strip();
            open(w,TuinkCommand.GIT_CHERRY_PICK,target);review(w);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("picked"));assertEquals(base,git("show","-s","--format=%P").strip());assertEquals(ids,history.entries().stream().map(e->e.id()).toList());
            String picked=git("rev-parse","HEAD").strip();open(w,TuinkCommand.GIT_REVERT,picked);review(w);apply(w);finished(w);w.await(()->source.tabSession().model().getLine(0).equals("base"));assertSame(source.documentSession(),w.active().documentSession());assertEquals(ids,history.entries().stream().map(e->e.id()).toList());assertEquals("base\n",Files.readString(root.resolve("file.txt")));
        }
    }
    @Test void interactiveControlsPreserveOrderActionsAndMessagesAcrossCompactResizeAndRunTheExactPlan() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");String one=commit("one.txt","one\n","ONE"),two=commit("two.txt","two\n","TWO"),fix=commit("fix.txt","fixed\n","FIX"),drop=commit("drop.txt","drop\n","DROP");
            open(w,TuinkCommand.GIT_INTERACTIVE_REBASE,"main");assertEquals(4,w.ui.gitDialog.rewrite().steps.size());select(w,1);press(w,GitDialogs.Target.REWRITE_UP);assertEquals(two,w.ui.gitDialog.rewrite().steps.getFirst().commit().objectId());
            select(w,1);action(w,RepositoryRewrite.Action.REWORD);message(w,"RENAMED\n\nUI body\n");select(w,2);action(w,RepositoryRewrite.Action.FIXUP);select(w,3);action(w,RepositoryRewrite.Action.DROP);
            var retained=w.ui.gitDialog.rewrite().steps;w.resize(10,34);assertEquals(retained,w.ui.gitDialog.rewrite().steps);w.resize(42,120);assertEquals(retained,w.ui.gitDialog.rewrite().steps);
            review(w);assertEquals(retained,w.ui.gitDialog.rewrite().plan.steps());apply(w);finished(w);assertEquals("RENAMED\nTWO",git("log","-2","--format=%s").strip());assertEquals("fixed\n",Files.readString(root.resolve("fix.txt")));assertFalse(Files.exists(root.resolve("drop.txt")));assertEquals("2",git("rev-list","--count","main..HEAD").strip());
        }
    }
    @Test void invalidFirstFixupDisablesReviewAndCancelPreservesSourceUndoIndexAndRefs() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("one.txt","one\n","ONE");var source=w.active();w.event(new TextInput("draft "));String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");
            open(w,TuinkCommand.GIT_INTERACTIVE_REBASE,"main");action(w,RepositoryRewrite.Action.FIXUP);w.frame();var s=w.ui.gitDialog;assertTrue(s.validation().contains("preceding"));assertFalse(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope().target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals("draft base",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void dirtyCancelNeverStartsThePreparedReplay() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");String target=commit("file.txt","picked\n","PICKED");git("switch","main");var source=w.active();w.event(new TextInput("draft "));String head=git("rev-parse","HEAD");
            open(w,TuinkCommand.GIT_CHERRY_PICK,target);review(w);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertEquals(head,git("rev-parse","HEAD"));assertEquals("base\n",Files.readString(root.resolve("file.txt")));assertEquals("draft base",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void changingInputsAfterReviewRequiresAnotherPlanAndMovedRefsCannotStart() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("one.txt","one\n","ONE");open(w,TuinkCommand.GIT_INTERACTIVE_REBASE,"main");review(w);String head=git("rev-parse","HEAD");w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set("HEAD");apply(w);ready(w);assertNull(w.ui.gitDialog.rewrite().plan);assertEquals(head,git("rev-parse","HEAD"));
            w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set("");apply(w);ready(w);review(w);git("update-ref","refs/heads/main",git("rev-parse","topic").strip());apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.busy&&!w.ui.gitDialog.error.isEmpty());assertEquals(head,git("rev-parse","HEAD"));assertFalse(Files.exists(root.resolve(".git/rebase-merge")));
        }
    }
    @Test void autosquashButtonUsesTheSourceTargetAndKeepsTheUnrelatedCommit() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("one.txt","one\n","ONE");commit("two.txt","two\n","TWO");commit("fix.txt","fixed\n","fixup! ONE");open(w,TuinkCommand.GIT_INTERACTIVE_REBASE,"main");press(w,GitDialogs.Target.REWRITE_AUTOSQUASH);assertEquals(List.of(RepositoryRewrite.Action.PICK,RepositoryRewrite.Action.FIXUP,RepositoryRewrite.Action.PICK),w.ui.gitDialog.rewrite().steps.stream().map(RepositoryRewrite.Step::action).toList());review(w);apply(w);finished(w);assertEquals("2",git("rev-list","--count","main..HEAD").strip());assertEquals("fixed\n",git("show","HEAD^:fix.txt"));
        }
    }
    @Test void rebaseConflictUsesTheExistingResultAndContinueEditsItsCommitMessage() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("file.txt","topic\n","TOPIC");git("switch","main");String onto=commit("file.txt","main\n","MAIN");git("switch","topic");
            open(w,TuinkCommand.GIT_REBASE,"main");review(w);apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null&&w.ui.gitMergeState!=null&&w.ui.gitMergeState.kind()==RepositoryMerge.Kind.REBASE);
            global(w,TuinkCommand.GIT_CONFLICTS);w.await(()->w.selected() instanceof GitConflictsTab);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab&&w.active().uiState().merge!=null);w.command(TuinkCommand.EDIT_SELECT_ALL);w.event(new PasteEvent("resolved\n"));w.command(TuinkCommand.DOCUMENT_SAVE);w.await(()->!w.active().state().isDirty());
            global(w,TuinkCommand.GIT_RESOLVE_SAVED);ready(w);apply(w);finished(w);w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.canContinue());global(w,TuinkCommand.GIT_CONTINUE);ready(w);message(w,"RESOLVED REPLAY\n\nBody\n");review(w);apply(w);finished(w);assertEquals("RESOLVED REPLAY",git("show","-s","--format=%s").strip());assertEquals(onto,git("rev-parse","HEAD^").strip());assertEquals("resolved\n",Files.readString(root.resolve("file.txt")));assertEquals("topic",git("branch","--show-current").strip());
        }
    }
    @Test void pullRebaseReviewsLocalCommitsAndKeepsTheServerBranchAtItsFetchedCommit() throws Exception {
        try(var w=fixture()) {
            commit("local.txt","local\n","LOCAL");Path other=root.resolve("other");support.git(root,"clone",root.resolve("server.git").toString(),other.toString());Files.writeString(other.resolve("server.txt"),"server\n");support.git(other,"add","server.txt");support.git(other,"commit","-m","SERVER");support.git(other,"push","origin","main");String server=support.git(other,"rev-parse","HEAD").strip();
            global(w,TuinkCommand.GIT_PULL_REBASE);ready(w);apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&w.ui.gitDialog.network().plan!=null);assertNotNull(w.ui.gitDialog.network().plan.rewrite());assertTrue(w.ui.gitDialog.network().plan.commits().getFirst().contains("LOCAL"));apply(w);finished(w);assertEquals(server,git("rev-parse","HEAD^").strip());assertEquals("LOCAL",git("show","-s","--format=%s").strip());assertEquals("local\n",Files.readString(root.resolve("local.txt")));assertEquals("server\n",Files.readString(root.resolve("server.txt")));assertEquals(server,support.git(root.resolve("server.git"),"rev-parse","main").strip());
        }
    }
    @Test void anEditorFailureRetainsTheInteractiveDraftAndCanBeReviewedAgain() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("one.txt","one\n","ONE");open(w,TuinkCommand.GIT_INTERACTIVE_REBASE,"main");action(w,RepositoryRewrite.Action.REWORD);message(w,"RETAINED DRAFT\n");review(w);var retained=w.ui.gitDialog.rewrite().steps;String head=git("rev-parse","HEAD");
            Path hook=root.resolve(".git/hooks/pre-rebase");git("config","core.hooksPath",root.resolve(".git/hooks").toString());Files.writeString(hook,"#!/bin/sh\nfor file in .git/tuink-rewrite-*/sequence.sh; do\n  if [ -f \"$file\" ]; then printf 'exit 1\\n' > \"$file\"; fi\ndone\n");assertTrue(hook.toFile().setExecutable(true));apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&!w.ui.gitDialog.busy&&!w.ui.gitDialog.error.isEmpty());assertEquals(retained,w.ui.gitDialog.rewrite().steps);assertEquals(head,git("rev-parse","HEAD"));Files.delete(hook);press(w,GitDialogs.Target.REFRESH);ready(w);assertEquals(retained,w.ui.gitDialog.rewrite().steps);review(w);apply(w);finished(w);assertEquals("RETAINED DRAFT",git("show","-s","--format=%s").strip());
        }
    }
    @Test void mergeParentPickerIsExplicitAndUsesNativeDisabledStylingBeforeSelection() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("topic.txt","topic\n","TOPIC");git("switch","main");commit("main.txt","main\n","MAIN");git("merge","--no-ff","topic","-m","MERGED");global(w,TuinkCommand.GIT_REVERT);ready(w);var s=w.ui.gitDialog;assertEquals(2,s.rewrite().draft.commits().getFirst().parents().size());assertFalse(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope().target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());press(w,GitDialogs.Target.SOURCE_PICKER);w.event(KeyStroke.of(KeyStroke.Key.HOME));w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));w.event(KeyStroke.of(KeyStroke.Key.ENTER));assertEquals("1",s.sourcePicker.value());apply(w);ready(w);review(w);apply(w);finished(w);assertFalse(Files.exists(root.resolve("topic.txt")));assertEquals("main\n",Files.readString(root.resolve("main.txt")));
        }
    }
    @Test void saveCopyPreservesTheDraftAndUndoWhileTheOriginalFileIsReplayed() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");String target=commit("file.txt","picked\n","PICKED");git("switch","main");var source=w.active();w.event(new TextInput("draft "));open(w,TuinkCommand.GIT_CHERRY_PICK,target);review(w);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE_DIRTY);press(w,GitDialogs.Target.SAVE_COPY);w.await(()->source.uiState().modalState.isSaveAs());Path copy=root.resolve("safe-copy.txt");w.event(KeyStroke.of(KeyStroke.Key.A,KeyStroke.Modifier.CTRL));w.event(new TextInput(copy.toString()));w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.mode==GitDialogs.Mode.WRITE&&!w.ui.gitDialog.loading);apply(w);finished(w);assertEquals("draft base\n",Files.readString(copy));assertEquals("picked\n",Files.readString(root.resolve("file.txt")));assertEquals(copy,dev.tuink.storage.jvm.JvmDocumentStorage.boundPhysicalPath(source.documentSession().document().binding()));assertEquals("draft base",source.tabSession().model().getLine(0));w.command(TuinkCommand.EDIT_UNDO);assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void replayReconcilesStandalonePreviewAndNotesWithoutAutomaticReload() throws Exception {
        try(var w=fixture()) {
            Files.writeString(root.resolve("note.md"),"# Before\n");var vault=dev.tuink.notes.jvm.VaultConfiguration.defaults(root);dev.tuink.notes.jvm.VaultConfiguration.create(vault,dev.tuink.editor.storage.StorageOperation.untracked());git("add","note.md",".tuink/vault.json");git("commit","-m","DOCUMENTS");w.controller.openFolder(root);w.await(()->w.ui.notesAvailable);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            w.command(TuinkCommand.TAB_NEW);w.controller.openInitialPath(root.resolve("note.md"),dev.tuink.editor.storage.DocumentOpenMode.DETECT);w.await(()->w.selected() instanceof TerminalEditorApp.EditorTab t&&t.tabSession().model().getLine(0).equals("# Before"));w.ui.markdownOpenBothTabsSetting=true;w.ui.markdownReplaceTabOnToggleSetting=false;var preview=w.captureStandalonePreview();var frozen=((DocumentPreview.ClosedSnapshot)preview.source()).subject();
            git("switch","-c","topic");Files.writeString(root.resolve("note.md"),"# After\n");Files.writeString(vault.notesRoot().resolve("incoming.md"),"# Incoming\n");git("add","note.md",root.relativize(vault.notesRoot().resolve("incoming.md")).toString());git("commit","-m","PREVIEW NOTES");String target=git("rev-parse","HEAD").strip();git("switch","main");open(w,TuinkCommand.GIT_CHERRY_PICK,target);review(w);apply(w);finished(w);w.await(()->frozen.source().text().lineText(0).toString().equals("# After"));w.await(()->w.ui.notesAvailable&&w.ui.sidebar.notes.rows().stream().anyMatch(row->row.label().contains("All notes (1)")));assertEquals("# Incoming\n",Files.readString(vault.notesRoot().resolve("incoming.md")));
        }
    }
    @Test void aCleanRebaseIndexShowsTheExistingHeadMessageAsDisabledReadOnlyInput() throws Exception {
        try(var w=fixture()) {
            git("switch","-c","topic");commit("file.txt","topic\n","TOPIC");git("switch","main");commit("file.txt","main\n","MAIN");git("switch","topic");open(w,TuinkCommand.GIT_REBASE,"main");review(w);apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null);Files.writeString(root.resolve("file.txt"),"main\n");git("add","file.txt");global(w,TuinkCommand.GIT_REFRESH);w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.canContinue());global(w,TuinkCommand.GIT_CONTINUE);ready(w);var s=w.ui.gitDialog;assertFalse(s.rewrite().messageEditable);assertEquals("MAIN",s.description().text().strip());assertFalse(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope().target(GitDialogs.Target.DESCRIPTION).orElseThrow().focusEligible());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertTrue(Files.isDirectory(root.resolve(".git/rebase-merge")));
        }
    }
}
