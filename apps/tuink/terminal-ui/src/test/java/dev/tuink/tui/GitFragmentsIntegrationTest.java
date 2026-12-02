package dev.tuink.tui;

import dev.tuink.workbench.presentation.DocumentPreview;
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
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitFragmentsIntegrationTest {
    @TempDir Path root;
    EditorWindowFixture fixture() throws Exception {
        var lines=new ArrayList<String>();for(int i=0;i<24;i++)lines.add("line "+i);lines.add("");
        var w=new EditorWindowFixture(root,"file.txt",false,lines);
        git("init","-b","main");git("config","core.autocrlf","false");git("config","core.hooksPath",root.resolve("no-hooks").toString());
        git("add","file.txt");git("commit","-m","BASE");
        Files.writeString(w.document,String.join("\n",lines).replace("line 0\n","FIRST\n").replace("line 23\n","LAST\n"));
        w.resize(42,120);w.controller.openFolder(root);w.command(TuinkCommand.GIT_OPEN);
        w.await(()->w.ui.sidebar.git.selection()!=null&&w.ui.sidebar.git.selection().request().kind()==RepositoryComparison.Kind.UNSTAGED);
        w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof DiffTab);return w;
    }
    void firstChange(EditorWindowFixture w) {
        w.command(TuinkCommand.SEARCH_OPEN);w.event(new TextInput("FIRST"));
        w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.command(TuinkCommand.SEARCH_CLOSE);w.frame();
        assertEquals("FIRST",((DiffTab)w.selected()).selected().text());
    }
    void content(EditorWindowFixture w,String id) throws Exception {
        w.event(KeyStroke.of(KeyStroke.Key.F8));w.openMenuSubmenu(GitSelectionActions.MENU_KEY);
        var view=TopMenuView.build(w.ui,List.of(),-1,w.host.theme.label(),new CommandRouter(w.keymap),w.menu.state(),w.controller.activeSurface());
        var entries=MenuTestSupport.activeEntries(view,w.menu.state());
        int at=java.util.stream.IntStream.range(0,entries.size()).filter(i->entries.get(i) instanceof MenuBar.Item<?> item
            &&((CommandInvocation)item.value()).argument("action").orElse("").equals(id)).findFirst().orElseThrow();
        w.event(KeyStroke.of(KeyStroke.Key.HOME));for(int i=0;i<100&&w.menu.state().selectedEntryIndex()!=at;i++)w.event(KeyStroke.of(KeyStroke.Key.ARROW_DOWN));
        assertEquals(at,w.menu.state().selectedEntryIndex());w.event(KeyStroke.of(KeyStroke.Key.ENTER));
        w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);
    }
    void apply(EditorWindowFixture w) {
        var s=w.ui.gitDialog;assertNotNull(s);s.focus.focus(GitDialogs.place(s,new Rect(0,0,w.width,w.height)).scope(),GitDialogs.Target.APPLY);
        w.event(KeyStroke.of(KeyStroke.Key.ENTER));
    }
    @Test void stageHunkFromActionsPublishesOnlyThatHunkAndKeepsSourceUndoAndDisk() throws Exception {
        try(var w=fixture()) {
            var source=w.context.presentations().stream().filter(p->p instanceof TerminalEditorApp.EditorTab).map(p->(TerminalEditorApp.EditorTab)p).findFirst().orElseThrow();
            var revision=source.tabSession().model().revision();byte[] disk=Files.readAllBytes(w.document);firstChange(w);content(w,"stage-hunk");
            assertEquals(GitDialogs.Mode.WRITE,w.ui.gitDialog.mode);assertTrue(w.ui.gitDialog.write().confirmation.stream().anyMatch(s->s.contains("Index only")));
            apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null);
            String index=git("show",":file.txt");assertTrue(index.startsWith("FIRST\n"));assertTrue(index.endsWith("line 23\n"));
            assertArrayEquals(disk,Files.readAllBytes(w.document));assertEquals(revision,source.tabSession().model().revision());
        }
    }
    @Test void changedDiskRejectsTheCapturedHunkWithoutPublishingAnIndex() throws Exception {
        try(var w=fixture()) {
            firstChange(w);content(w,"stage-hunk");byte[] index=Files.readAllBytes(root.resolve(".git/index"));
            Files.writeString(w.document,"external\n");apply(w);w.await(()->!w.ui.gitWriteBusy);
            assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));assertEquals("external\n",Files.readString(w.document));
            assertTrue(w.ui.gitDialog.stale);assertTrue(w.ui.gitDialog.error.contains("changed"),w.ui.gitDialog.error);
        }
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void selectedAdditionUsesOriginalCoordinatesInUnifiedAndParallel(boolean parallel) throws Exception {
        try(var w=fixture()) {
            w.command(parallel?TuinkCommand.VIEW_DIFF_PARALLEL:TuinkCommand.VIEW_DIFF_UNIFIED);firstChange(w);
            if(parallel)w.event(KeyStroke.of(KeyStroke.Key.ARROW_RIGHT));
            w.event(KeyStroke.of(KeyStroke.Key.HOME));w.event(KeyStroke.of(KeyStroke.Key.END,KeyStroke.Modifier.SHIFT));
            var diff=(DiffTab)w.selected();var selected=diff.patchRows(diff.snapshot,true);
            assertEquals(1,selected.size());assertEquals('+',diff.snapshot.rows().get(selected.getFirst()).marker());
            assertEquals("FIRST",diff.copiedText());
            content(w,"stage-lines");apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null);
            assertTrue(git("show",":file.txt").startsWith("line 0\nFIRST\nline 1\n"));
            assertTrue(git("show",":file.txt").endsWith("line 23\n"));assertTrue(Files.readString(w.document).startsWith("FIRST\n"));
        }
    }
    @Test void restoreHunkChangesOnlyWorkingFileAndUsesSharedDocumentReconciliation() throws Exception {
        try(var w=fixture()) {
            byte[] index=Files.readAllBytes(root.resolve(".git/index"));firstChange(w);content(w,"restore-hunk");
            assertTrue(w.ui.gitDialog.write().confirmation.stream().anyMatch(s->s.contains("Working file on disk")));
            apply(w);w.await(()->!w.ui.gitWriteBusy&&w.ui.gitDialog==null);
            assertTrue(Files.readString(w.document).startsWith("line 0\n"));assertTrue(Files.readString(w.document).endsWith("LAST\n"));
            assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
        }
    }
    @Test void dirtySourceRequiresAChoiceBeforeAnyWorkingFileWrite() throws Exception {
        try(var w=fixture()) {
            w.command(TuinkCommand.TAB_CLOSE);w.event(new TextInput("draft "));
            w.command(TuinkCommand.GIT_OPEN);w.await(()->w.ui.sidebar.git.selection()!=null);
            w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof DiffTab);
            firstChange(w);content(w,"restore-hunk");assertEquals(GitDialogs.Mode.WRITE_DIRTY,w.ui.gitDialog.mode);
            assertEquals(GitDialogs.Target.SAVE,w.ui.gitDialog.focus.focused().orElseThrow());
            w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertTrue(Files.readString(w.document).startsWith("FIRST\n"));
        }
    }
    @Test void aRetainedDirtyMarkdownSourceAlsoBlocksWorkingFileRestoration() throws Exception {
        try(var w=new EditorWindowFixture(root,"note.md",false,List.of("# Base",""))) {
            git("init","-b","main");git("add","note.md");git("commit","-m","BASE");
            w.ui.markdownOpenBothTabsSetting=true;w.ui.markdownReplaceTabOnToggleSetting=false;
            w.event(new TextInput("draft "));var preview=w.captureStandalonePreview();
            var frozen=((DocumentPreview.ClosedSnapshot)preview.source()).subject();assertTrue(frozen.hasLocalEdits());
            var dirty=frozen.source();Files.writeString(root.resolve("note.md"),"# Working\n");
            byte[] index=Files.readAllBytes(root.resolve(".git/index"));
            w.resize(42,120);w.controller.openFolder(root);w.command(TuinkCommand.GIT_OPEN);
            w.await(()->w.ui.sidebar.git.selection()!=null);w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof DiffTab);
            content(w,"restore-head");w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading);
            assertEquals(GitDialogs.Mode.WRITE_DIRTY,w.ui.gitDialog.mode);w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertSame(dirty,frozen.source());assertEquals("# Working\n",Files.readString(root.resolve("note.md")));
            assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
        }
    }
    @Test void unsupportedConversionsExplainAndDisablePartialWritesBeforeStartingAnOperation() throws Exception {
        try(var w=fixture()) {
            firstChange(w);Files.writeString(root.resolve(".gitattributes"),"file.txt text\n");byte[] index=Files.readAllBytes(root.resolve(".git/index"));
            content(w,"stage-hunk");var state=w.ui.gitDialog;
            assertTrue(state.stale);assertTrue(state.error.contains("conversions"),state.error);assertFalse(w.ui.gitWriteBusy);
            assertFalse(GitDialogs.place(state,new Rect(0,0,w.width,w.height)).scope().target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());
            assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));
            assertInstanceOf(DiffTab.class,w.selected());
        }
    }
    private String git(String... arguments) throws Exception {
        var command=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false"));command.addAll(List.of(arguments));
        var builder=new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);builder.environment().keySet().removeIf(n->n.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-config").toString());
        var process=builder.start();String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertTrue(process.waitFor(15,TimeUnit.SECONDS));assertEquals(0,process.exitValue(),output);return output;
    }
}
