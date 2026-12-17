package dev.tuink.tui;
import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuiframe.input.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
class GitDialogIntegrationTest {
    @TempDir Path root;
    @Test void clipboardEditsStayWithTheCommitDraftAndRepairOnlyTheFocusedField() throws Exception {
        Files.writeString(root.resolve("file.txt"), "base\n");
        git("init", "-b", "main");
        git("config", "user.name", "Fixture");
        git("config", "user.email", "fixture@example.invalid");
        git("add", "file.txt");
        git("commit", "-m", "BASE");
        Files.writeString(root.resolve("file.txt"), "updated\n");
        git("add", "file.txt");
        try (var window = new EditorWindowFixture(root, "file.txt", false, List.of("updated", ""))) {
            window.command(TuinkCommand.GIT_REFRESH);
            window.await(() -> window.ui.gitAvailable);
            window.command(TuinkCommand.GIT_COMMIT);
            window.await(() -> window.ui.gitDialog != null && !window.ui.gitDialog.loading);
            var dialog = window.ui.gitDialog;
            window.host.clipboard.setText("subject");
            window.command(TuinkCommand.EDIT_PASTE);
            assertEquals("subject", dialog.field(GitDialogs.Target.SUMMARY).text());
            assertEquals("", dialog.validation());
            window.event(KeyStroke.of(KeyStroke.Key.TAB));
            assertTrue(dialog.descriptionFocused());
            window.host.clipboard.setText("x".repeat(65537));
            window.command(TuinkCommand.EDIT_PASTE);
            assertFalse(dialog.validation().isEmpty());
            window.host.clipboard.setText("line one\nline two");
            window.command(TuinkCommand.EDIT_PASTE);
            assertEquals("", dialog.validation());
            assertEquals("subject\n\nline one\nline two\n", dialog.message());
            window.command(TuinkCommand.EDIT_SELECT_ALL);
            window.command(TuinkCommand.EDIT_CUT);
            assertEquals("line one\nline two", window.host.clipboard.text());
            assertEquals("subject\n", dialog.message());
        }
    }

    @Test void aDirtyOnlyDocumentOffersStageAndCancellingItsWindowDialogPreservesSourceFocusAndUndo() throws Exception {
        Files.writeString(root.resolve("file.txt"),"base\n");git("init","-b","main");git("add","file.txt");git("commit","-m","BASE");
        try(var window=new EditorWindowFixture(root,"file.txt",false,List.of("base",""))){
            var source=window.active();window.event(new TextInput("draft "));
            window.command(TuinkCommand.GIT_REFRESH);window.await(()->window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.F8));window.openMenuSubmenu(GitSelectionActions.MENU_KEY);
            window.await(()->window.ui.gitSelection.stageEnabled());window.selectMenuCommand(TuinkCommand.GIT_STAGE_FILE);window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(()->window.ui.gitDialog!=null);assertEquals(GitDialogs.Mode.DIRTY,window.ui.gitDialog.mode);
            assertEquals(ActiveSurface.ModalScope.WINDOW,window.controller.activeSurface().modalScope());
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertNull(window.ui.gitDialog);
            assertFalse(window.ui.sidebar.focused);assertEquals(ActiveSurface.Focus.CONTENT,window.controller.activeSurface().focus());
            window.command(TuinkCommand.EDIT_UNDO);assertEquals(List.of("base",""),source.tabSession().model().snapshotLines());
            assertEquals("base\n",Files.readString(root.resolve("file.txt")));assertEquals("",git("diff","--cached","--name-only"));
        }
    }
    @Test void closingTheDocumentDuringPostSavePreparationRevokesStageAndBlocksConcurrentWrites() throws Exception {
        Files.writeString(root.resolve("file.txt"),"base\n");
        git("init","-b","main");
        Files.writeString(root.resolve(".gitattributes"),"file.txt filter=hold\n");
        Path barriers=Files.createDirectory(root.resolve(".git/barriers"));
        Path enabled=root.resolve(".git/hold-reads"),release=root.resolve(".git/release-reads");
        Files.writeString(root.resolve(".git/clean.sh"),"#!/bin/sh\nif test \"$GIT_OPTIONAL_LOCKS\" = 0 && test -f .git/hold-reads; then\n: > .git/barriers/$$\nwhile test ! -f .git/release-reads; do sleep 0.01; done\nfi\ncat\n");
        git("config","filter.hold.clean","sh .git/clean.sh");git("config","filter.hold.required","true");
        git("add","file.txt",".gitattributes");git("commit","-m","BASE");
        try(var window=new EditorWindowFixture(root,"file.txt",false,List.of("base",""))){
            window.ui.gitPreferences=dev.tuink.tui.flow.GitPreferences.defaults().with("refresh",0);
            window.controller.openFolder(root);window.command(TuinkCommand.GIT_REFRESH);window.await(()->window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));window.event(KeyStroke.of(KeyStroke.Key.DELETE));window.event(new TextInput("n"));
            window.event(KeyStroke.of(KeyStroke.Key.F8));window.openMenuSubmenu(GitSelectionActions.MENU_KEY);
            window.await(()->window.ui.gitSelection.stageEnabled());window.selectMenuCommand(TuinkCommand.GIT_STAGE_FILE);window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(()->window.ui.gitDialog!=null);Files.writeString(enabled,"hold");
            window.event(KeyStroke.of(KeyStroke.Key.ENTER)); // Save and stage.
            window.await(()->{
                try(var files=Files.list(barriers)){
                    return Files.readString(root.resolve("file.txt")).equals("nase\n")&&files.count()>=2;
                }catch(java.io.IOException failure){throw new java.io.UncheckedIOException(failure);}
            });
            assertTrue(window.ui.gitWriteBusy,"The save receipt still has a pending Git preparation");
            window.command(TuinkCommand.GIT_COMMIT);assertNull(window.ui.gitDialog,"A second write cannot enter the pending pipeline");
            window.command(TuinkCommand.TAB_CLOSE);Files.writeString(release,"go");
            window.await(()->!window.ui.gitWriteBusy);
            assertEquals("base\n",git("show",":file.txt"));assertEquals("nase\n",Files.readString(root.resolve("file.txt")));
        }finally{Files.writeString(release,"go");}
    }
    @Test void cancellingSaveApprovalRevokesTheGitContinuationWithoutWritingEitherVersion() throws Exception {
        Files.writeString(root.resolve("file.txt"),"base\n");git("init","-b","main");git("add","file.txt");git("commit","-m","BASE");
        try(var window=new EditorWindowFixture(root,"file.txt",false,List.of("base",""))){
            var source=window.active();window.ui.autoReloadUnmodifiedFilesSetting=false;window.event(new TextInput("draft "));
            Files.writeString(root.resolve("file.txt"),"external\n");window.command(TuinkCommand.GIT_REFRESH);window.await(()->window.ui.gitAvailable);
            window.event(KeyStroke.of(KeyStroke.Key.F8));window.openMenuSubmenu(GitSelectionActions.MENU_KEY);
            window.await(()->window.ui.gitSelection.stageEnabled());window.selectMenuCommand(TuinkCommand.GIT_STAGE_FILE);window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(()->window.ui.gitDialog!=null);window.event(KeyStroke.of(KeyStroke.Key.ENTER));
            window.await(()->source.uiState().modalState.isSaveOverwriteConfirm());window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            window.await(()->!window.ui.gitWriteBusy);
            assertEquals("external\n",Files.readString(root.resolve("file.txt")));assertEquals("base\n",git("show",":file.txt"));
            assertEquals("draft base",source.tabSession().model().getLine(0));
            window.command(TuinkCommand.GIT_COMMIT);window.await(()->window.ui.gitDialog!=null);assertEquals(GitDialogs.Mode.COMMIT,window.ui.gitDialog.mode);
            window.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
        }
    }
    private String git(String... args)throws Exception{
        var command=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false","-c","core.hooksPath="+root.resolve("no-hooks")));command.addAll(List.of(args));
        var p=new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();String output=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10,TimeUnit.SECONDS));assertEquals(0,p.exitValue(),output);return output;
    }
}
