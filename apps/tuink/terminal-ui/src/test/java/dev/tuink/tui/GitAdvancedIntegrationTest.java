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

class GitAdvancedIntegrationTest {
    @TempDir Path root;final GitNetworkIntegrationTest support=new GitNetworkIntegrationTest();
    Path repo(){return root.resolve("repo");}
    String git(String...args)throws Exception{return support.git(repo(),args);}
    EditorWindowFixture fixture()throws Exception{Files.createDirectories(repo());support.root=repo();return support.fixture();}
    void global(EditorWindowFixture w,TuinkCommand command){if(command==TuinkCommand.SETTINGS_GIT_SIGNING){w.command(TuinkCommand.MENU_SETTINGS);w.selectMenuCommand(command);w.event(KeyStroke.of(KeyStroke.Key.ENTER));}else support.global(w,command);}
    void loaded(EditorWindowFixture w)throws Exception{w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading,20_000L);assertEquals("",w.ui.gitDialog.error);}
    void apply(EditorWindowFixture w){support.apply(w);}
    void review(EditorWindowFixture w)throws Exception{apply(w);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading&&(w.ui.gitDialog.advanced().draft.plan!=null||!w.ui.gitDialog.error.isEmpty()),25_000L);assertEquals("",w.ui.gitDialog.error);assertNotNull(w.ui.gitDialog.advanced().draft.plan);}
    void finished(EditorWindowFixture w)throws Exception{support.finished(w);}
    @Test void changedTextRootResultUsesTheSharedDiffAndPreservesDirtySourceUndo()throws Exception {
        try(var w=fixture()) {
            var source=w.active();w.event(new TextInput("retained "));var dirty=source.tabSession().model().snapshotLines();String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");
            global(w,TuinkCommand.GIT_SEARCH_CHANGED_TEXT);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("base");apply(w);w.await(()->w.selected() instanceof GitChangedTextTab,20_000L);var results=(GitChangedTextTab)w.selected();assertEquals(1,results.page.hits().size());assertEquals("",results.page.hits().getFirst().parentId());assertEquals(dirty,source.tabSession().model().snapshotLines());
            results.select(2);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->w.selected() instanceof GitFilesTab,20_000L);var diff=(GitFilesTab)w.selected();diff.select(java.util.stream.IntStream.range(0,diff.rowCount()).filter(i->diff.diffFiles().row(i).kind()==GitDiffFiles.Kind.FILE).findFirst().orElseThrow());w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->diff.copyAll().contains("base"),20_000L);assertTrue(diff.copyAll().contains("file.txt"));assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals(dirty,source.tabSession().model().snapshotLines());source.documentSession().execute(new dev.tuink.editor.command.DocumentCommand.Edit(dev.tuink.editor.command.DocumentCommand.EditAction.UNDO));assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void compactSearchAndCancellationKeepFieldsAndNeverChangeGitOrTheDocument()throws Exception {
        try(var w=fixture()){var source=w.active();String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");global(w,TuinkCommand.GIT_SEARCH_CHANGED_TEXT);loaded(w);var s=w.ui.gitDialog;s.field(GitDialogs.Target.SUMMARY).set("literal [text]");s.field(GitDialogs.Target.SINCE).set("25");w.resize(8,30);assertEquals("literal [text]",s.field(GitDialogs.Target.SUMMARY).text());w.resize(42,120);assertEquals("25",s.field(GitDialogs.Target.SINCE).text());w.event(KeyStroke.of(KeyStroke.Key.ESCAPE));assertSame(source,w.selected());assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals("base",source.tabSession().model().getLine(0));}
    }
    @Test void signingSettingsShowLocalOverridesAndPublishOnlyAfterApply()throws Exception {
        try(var w=fixture()) {
            git("config","gpg.format","ssh");git("config","user.signingkey",root.resolve("public-identifier").toString());git("config","commit.gpgsign","true");git("config","tag.gpgsign","false");String before=Files.readString(repo().resolve(".git/config"));
            global(w,TuinkCommand.SETTINGS_GIT_SIGNING);loaded(w);var s=w.ui.gitDialog;assertEquals("ssh",s.refPicker.value());assertEquals("SIGN",s.sourcePicker.value());assertEquals("UNSIGNED",s.advanced().extraPicker.value());s.refPicker.setValue("inherit");s.field(GitDialogs.Target.NAME).set("");s.sourcePicker.setValue("INHERIT");s.advanced().extraPicker.setValue("INHERIT");review(w);assertEquals(before,Files.readString(repo().resolve(".git/config")));var plan=s.advanced().draft.plan;w.resize(8,30);assertSame(plan,s.advanced().draft.plan);w.resize(42,120);apply(w);finished(w);String after=git("config","--local","--list");assertFalse(after.contains("gpg.format="));assertFalse(after.contains("user.signingkey="));assertFalse(after.contains("commit.gpgsign="));assertFalse(after.contains("tag.gpgsign="));assertTrue(after.contains("user.name=Fixture"));
        }
    }
    @Test void explicitCommitSigningUsesNativeKeysWithoutChangingDefaults()throws Exception {
        try(var w=fixture()) {
            Path key=root.resolve("test-key");var process=new ProcessBuilder("ssh-keygen","-q","-t","ed25519","-N","","-f",key.toString()).redirectErrorStream(true).start();String diagnostic=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);assertEquals(0,process.waitFor(),diagnostic);Path allowed=root.resolve("allowed");Files.writeString(allowed,"fixture@example.invalid "+Files.readString(key.resolveSibling("test-key.pub")));git("config","gpg.format","ssh");git("config","gpg.ssh.allowedSignersFile",allowed.toString());
            Files.writeString(repo().resolve("file.txt"),"signed from UI\n");git("add","file.txt");String before=Files.readString(repo().resolve(".git/config"));global(w,TuinkCommand.GIT_COMMIT);loaded(w);var s=w.ui.gitDialog;assertEquals("INHERIT",s.sourcePicker.value());s.sourcePicker.setValue("SIGN");s.field(GitDialogs.Target.EMAIL).set(key.toString());s.field(GitDialogs.Target.SUMMARY).set("Signed from UI");apply(w);finished(w);assertTrue(git("cat-file","commit","HEAD").contains("gpgsig -----BEGIN SSH SIGNATURE-----"));assertEquals(before,Files.readString(repo().resolve(".git/config")));
        }
    }
    @Test void lfsTrackingKeepsDirtyUnrelatedSourceAndUsesTheOrdinaryStatusTab()throws Exception {
        var extension=new ProcessBuilder("git","lfs","version").redirectOutput(ProcessBuilder.Redirect.DISCARD).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        boolean available=extension.waitFor(5,java.util.concurrent.TimeUnit.SECONDS);if(!available)extension.destroyForcibly();
        org.junit.jupiter.api.Assumptions.assumeTrue(available&&extension.exitValue()==0,"Git LFS extension is required for native tracking integration");
        try(var w=fixture()) {
            git("lfs","install","--local");var source=w.active();w.event(new TextInput("draft "));var dirty=source.tabSession().model().snapshotLines();String index=git("ls-files","--stage");global(w,TuinkCommand.GIT_LFS_TRACK);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("*.bin");review(w);apply(w);finished(w);assertTrue(Files.readString(repo().resolve(".gitattributes")).contains("*.bin filter=lfs"));assertEquals(index,git("ls-files","--stage"));assertEquals(dirty,source.tabSession().model().snapshotLines());
            global(w,TuinkCommand.GIT_LFS_STATUS);w.await(()->w.selected() instanceof GitLfsTab,20_000L);assertTrue(((GitLfsTab)w.selected()).catalog.installed());assertTrue(((GitLfsTab)w.selected()).copyAll().contains("*.bin"));global(w,TuinkCommand.GIT_LFS_UNTRACK);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set("*.bin");review(w);apply(w);finished(w);assertFalse(Files.readString(repo().resolve(".gitattributes")).contains("filter=lfs"));assertEquals(dirty,source.tabSession().model().snapshotLines());
        }
    }
    @Test void automaticBisectNeedsExplicitRunAndFindsTheKnownRevision()throws Exception {
        try(var w=fixture()) {
            var ids=new ArrayList<String>();for(int i=0;i<7;i++){Files.writeString(repo().resolve("test.txt"),i+"\n");git("add","test.txt");git("commit","-m","REV "+i);ids.add(git("rev-parse","HEAD").strip());}global(w,TuinkCommand.GIT_BISECT_START);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.NAME).set(ids.getFirst());w.ui.gitDialog.field(GitDialogs.Target.EMAIL).set(ids.getLast());apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.local().draft.plan!=null&&!w.ui.gitDialog.loading,20_000L);apply(w);finished(w);w.await(()->w.ui.gitMergeState!=null&&w.ui.gitMergeState.kind()==RepositoryMerge.Kind.BISECT);
            Path marker=root.resolve("test-started");global(w,TuinkCommand.GIT_BISECT_RUN);loaded(w);w.ui.gitDialog.field(GitDialogs.Target.SUMMARY).set("printf started > '"+marker+"'; test \"$(cat test.txt)\" -lt 3");w.ui.gitDialog.field(GitDialogs.Target.SINCE).set("5");review(w);assertFalse(Files.exists(marker));apply(w);finished(w);assertTrue(Files.exists(marker));assertTrue(Files.readString(repo().resolve(".git/BISECT_LOG")).replace("# first 'bad' commit:", "# first bad commit:").contains("# first bad commit: ["+ids.get(3)+"]"));assertEquals(ids.getLast(),git("rev-parse","main").strip());
            global(w,TuinkCommand.GIT_BISECT_RESET);loaded(w);apply(w);w.await(()->w.ui.gitDialog!=null&&w.ui.gitDialog.local().draft.plan!=null&&!w.ui.gitDialog.loading,20_000L);apply(w);finished(w);assertEquals("main",git("branch","--show-current").strip());
        }
    }
    @Test void preserveRebasePreviewShowsParentsAndUsesTheCommonWriteLifecycle()throws Exception {
        try(var w=fixture()) {
            String base=git("rev-parse","HEAD").strip();git("branch","side");Files.writeString(repo().resolve("a.txt"),"a\n");git("add","a.txt");git("commit","-m","TOPIC A");git("switch","side");Files.writeString(repo().resolve("b.txt"),"b\n");git("add","b.txt");git("commit","-m","TOPIC B");git("switch","main");git("merge","--no-ff","side","-m","TOPIC MERGE");git("branch","topic");git("switch","-c","target",base);Files.writeString(repo().resolve("upstream.txt"),"upstream\n");git("add","upstream.txt");git("commit","-m","UPSTREAM");git("switch","topic");
            global(w,TuinkCommand.GIT_REBASE_PRESERVE);w.await(()->w.ui.gitDialog!=null&&!w.ui.gitDialog.loading,20_000L);var s=w.ui.gitDialog;s.field(GitDialogs.Target.NAME).set(base);s.field(GitDialogs.Target.EMAIL).set("target");apply(w);w.await(()->!s.loading&&s.rewrite().draft!=null,20_000L);assertEquals(RepositoryRewrite.Mode.PRESERVE,s.rewrite().mode);assertTrue(s.rewrite().steps.stream().anyMatch(step->step.label().contains("merge ←")));apply(w);w.await(()->!s.loading&&s.rewrite().plan!=null,20_000L);apply(w);finished(w);assertEquals(2,git("show","-s","--format=%P","HEAD").strip().split(" ").length);assertEquals("topic",git("branch","--show-current").strip());assertEquals("upstream\n",Files.readString(repo().resolve("upstream.txt")));
        }
    }
    @Test void submoduleListUpdateAndOpenRetainTheParentSourceAndIndex()throws Exception {
        try(var w=fixture()) {
            Path child=root.resolve("child-source"),checkout=repo().resolve("child");Files.createDirectory(child);support.git(child,"init","-b","main");Files.writeString(child.resolve("data.txt"),"one\n");support.git(child,"add",".");support.git(child,"commit","-m","ONE");String one=support.git(child,"rev-parse","HEAD").strip();Files.writeString(child.resolve("data.txt"),"two\n");support.git(child,"commit","-am","TWO");String two=support.git(child,"rev-parse","HEAD").strip();git("-c","protocol.file.allow=always","submodule","add",child.toString(),"child");support.git(checkout,"checkout",one);git("add",".gitmodules","child");git("commit","-m","ADD SUBMODULE");git("update-index","--cacheinfo","160000,"+two+",child");String index=git("ls-files","--stage");var source=w.active();w.event(new TextInput("parent draft "));var dirty=source.tabSession().model().snapshotLines();
            global(w,TuinkCommand.GIT_SUBMODULE_UPDATE);loaded(w);review(w);apply(w);finished(w);assertEquals(two,support.git(checkout,"rev-parse","HEAD").strip());assertEquals(index,git("ls-files","--stage"));assertEquals(dirty,source.tabSession().model().snapshotLines());global(w,TuinkCommand.GIT_SUBMODULES);w.await(()->w.selected() instanceof GitSubmodulesTab,20_000L);var tab=(GitSubmodulesTab)w.selected();tab.select(2);w.frame();w.event(KeyStroke.of(KeyStroke.Key.ENTER));w.await(()->checkout.equals(w.ui.project.root()),20_000L);assertEquals(dirty,source.tabSession().model().snapshotLines());source.documentSession().execute(new dev.tuink.editor.command.DocumentCommand.Edit(dev.tuink.editor.command.DocumentCommand.EditAction.UNDO));assertEquals("base",source.tabSession().model().getLine(0));
        }
    }
    @Test void signedLightweightTagIsDisabledAndPolicyChoicesRemainIndependent()throws Exception {
        try(var w=fixture()) {
            var service=new dev.tuink.project.git.jvm.GitCliRepositoryService();var snapshot=assertInstanceOf(RepositoryService.Ready.class,service.status(repo().toUri().toString(),()->false)).snapshot();var s=new GitDialogs.State(GitDialogs.Mode.REFS,snapshot.location());s.refs().action=RepositoryRefs.Action.CREATE_TAG;s.field(GitDialogs.Target.NAME).set("v1");s.description().set("Tag message");s.refs().preview=assertInstanceOf(RepositoryRefs.Ready.class,service.refPreview(new RepositoryRefs.Target(snapshot.location(),snapshot.head(),"",snapshot.head().objectId(),snapshot.head().objectId()),()->false)).preview();
            s.refPicker=new dev.tuiframe.widget.DropDown<>(List.of(new dev.tuiframe.widget.DropDown.Option<>("Lightweight","Lightweight"),new dev.tuiframe.widget.DropDown.Option<>("Annotated","Annotated")),"Lightweight");s.sourcePicker.setValue("SIGN");assertEquals("Signed tags must be annotated",s.validation());assertFalse(GitDialogs.place(s,new Rect(0,0,120,42)).scope().target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());s.refPicker.setValue("Annotated");assertEquals("",s.validation());assertTrue(GitDialogs.place(s,new Rect(0,0,120,42)).scope().target(GitDialogs.Target.APPLY).orElseThrow().focusEligible());assertEquals(RepositorySigning.Policy.SIGN,s.signingOptions().policy());
        }
    }
    @Test void unsignedVerificationIsReadOnlyAndClearlyDistinguishedFromValid()throws Exception {
        try(var w=fixture()){var source=w.active();String index=git("ls-files","--stage"),head=git("rev-parse","HEAD");global(w,TuinkCommand.GIT_VERIFY_SIGNATURE);w.await(()->w.selected() instanceof GitSignatureTab,20_000L);assertEquals(RepositorySigning.Status.UNSIGNED,((GitSignatureTab)w.selected()).verification.status());assertTrue(((GitFileTab)w.selected()).copyAll().contains("Unsigned commit"));assertEquals(index,git("ls-files","--stage"));assertEquals(head,git("rev-parse","HEAD"));assertEquals("base",source.tabSession().model().getLine(0));}
    }
}
