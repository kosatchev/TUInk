package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class GitStashTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture() throws Exception {
        f = new GitNetworkTest(); f.root = root; f.fixture();
        f.git(f.work,"config","user.name","Stash Fixture"); f.git(f.work,"config","user.email","stash@example.invalid");
    }
    String git(String... args) throws Exception { return f.git(f.work,args); }
    void file(String name,String text) throws Exception { Files.writeString(f.work.resolve(name),text); }
    Catalog catalog() { var result=f.service.stashes(f.context(),()->false); return assertInstanceOf(CatalogReady.class,result,result.toString()).catalog(); }
    Selection selection(Action action,Entry entry,boolean restore) { return new Selection(catalog(),entry,action,"saved work",List.of(),false,false,restore,""); }
    Plan plan(Selection selection) { var result=f.service.prepareStash(selection,()->false); return assertInstanceOf(PlanReady.class,result,result.toString()).plan(); }
    RepositoryWrite.Result write(Plan plan) { return f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false); }
    Entry stash(String message) throws Exception { git("stash","push","-u","-m",message);return catalog().entries().getFirst(); }
    View view(Catalog catalog,Entry entry) { var result=f.service.stashView(catalog,entry,()->false);return assertInstanceOf(ViewReady.class,result,result.toString()).view(); }
    GitPath path(String name) { return new GitPath(name.getBytes(StandardCharsets.UTF_8)); }
    @ParameterizedTest @EnumSource(value=Action.class,names={"APPLY","APPLY_DROP","BRANCH"})
    void ignoredLocalFilesRefuseStashCheckoutWithoutDroppingTheEntry(Action action) throws Exception {
        file(".gitignore","local.txt\n");git("add",".gitignore");git("commit","-m","IGNORE");
        file("local.txt","stashed tracked addition\n");git("add","-f","local.txt");var entry=stash("addition");
        file("local.txt","unique local data\n");
        var c=catalog();String head=f.head(f.work);byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var result=f.service.prepareStash(new Selection(c,entry,action,"",List.of(),false,false,true,"recovered"),()->false);
        assertInstanceOf(Failure.class,result);
        assertEquals("unique local data\n",Files.readString(f.work.resolve("local.txt")));
        assertEquals(head,f.head(f.work));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
        assertEquals(c.version(),catalog().version());assertEquals("main",git("branch","--show-current").strip());
    }
    @Test void branchCheckoutProtectsIgnoredFilesPresentOnlyInTheStashBase() throws Exception {
        file(".gitignore","local.txt\n");file("local.txt","old tracked data\n");
        git("add",".gitignore");git("add","-f","local.txt");git("commit","-m","BASE");
        file("file.txt","stashed edit\n");var entry=stash("edit");
        git("rm","local.txt");git("commit","-m","UNTRACK");file("local.txt","unique local data\n");
        var result=f.service.prepareStash(new Selection(catalog(),entry,Action.BRANCH,"",List.of(),false,false,true,"recovered"),()->false);
        assertInstanceOf(Failure.class,result);assertEquals("unique local data\n",Files.readString(f.work.resolve("local.txt")));
        assertEquals(entry.objectId(),catalog().entries().getFirst().objectId());
    }
    @ParameterizedTest @EnumSource(value=Action.class,names={"APPLY","APPLY_DROP","BRANCH"})
    void ignoredDirectoryCreatedAtDispatchKeepsFilesIndexBranchAndStash(Action action) throws Exception {
        file(".gitignore","local-dir\n");git("add",".gitignore");git("commit","-m","IGNORE");
        Files.createDirectory(f.work.resolve("local-dir"));file("local-dir/saved.txt","stashed addition\n");
        git("add","-f","local-dir/saved.txt");var entry=stash("directory");
        var c=catalog();var p=plan(new Selection(c,entry,action,"",List.of(),false,false,true,"recovered"));
        String head=f.head(f.work);byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var monitor=new RepositoryOperation.Monitor() {
            @Override public void phase(RepositoryOperation.Phase phase) {
                if(phase==RepositoryOperation.Phase.RUNNING)try {Files.writeString(f.work.resolve("local-dir"),"unique obstruction\n");}
                catch(java.io.IOException failure){throw new AssertionError(failure);}
            }
        };
        var result=f.service.write(p,monitor,()->false);
        assertFalse(result.succeeded(),result.message());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());
        assertEquals("unique obstruction\n",Files.readString(f.work.resolve("local-dir")));
        assertEquals(head,f.head(f.work));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
        assertEquals(c.version(),catalog().version());assertEquals("main",git("branch","--show-current").strip());
    }
    @Test void createReadsSeparateIndexWorkingAndUntrackedSnapshotsWithoutChangingAnythingDuringInspection() throws Exception {
        file("file.txt","staged\n");git("add","file.txt");file("file.txt","working\n");file("new.txt","untracked\n");file(".gitignore","ignored.txt\n");git("add",".gitignore");git("commit","-m","IGNORE","--only",".gitignore");file("ignored.txt","kept\n");
        var c=catalog();var p=plan(new Selection(c,null,Action.CREATE,"layers",List.of(),true,false,false,""));var result=write(p);assertTrue(result.succeeded(),result.message());assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));assertFalse(Files.exists(f.work.resolve("new.txt")));assertEquals("kept\n",Files.readString(f.work.resolve("ignored.txt")));
        var after=catalog();byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));String head=f.head(f.work);var v=view(after,after.entries().getFirst());assertEquals(3,v.sections().size());assertEquals("staged\n",git("show",v.index()+":file.txt"));assertEquals("working\n",git("show",v.entry().objectId()+":file.txt"));assertEquals("untracked\n",git("show",v.untracked()+":new.txt"));
        for(var section:v.sections())for(var change:section.changes()){var diff=f.service.stashFile(new FileRequest(v,section,change),()->false);assertInstanceOf(FileReady.class,diff);}
        assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals(head,f.head(f.work));assertTrue(f.service.checkWrite(p,result.token()).succeeded());
    }
    @Test void keepIndexRetainsThePreparedBytesAndSavesTheUnstagedVersion() throws Exception {
        file("file.txt","prepared\n");git("add","file.txt");file("file.txt","working\n");var result=write(plan(new Selection(catalog(),null,Action.CREATE,"keep prepared",List.of(),false,true,false,"")));assertTrue(result.succeeded(),result.message());assertEquals("prepared\n",git("show",":file.txt"));assertEquals("prepared\n",Files.readString(f.work.resolve("file.txt")));assertEquals("working\n",git("show",result.objectId()+":file.txt"));
    }
    @Test void selectedScopeKeepsOtherIndexAndWorkingChangesAndHandlesLiteralUnusualNames() throws Exception {
        String name="odd [*]\nимя.txt";file(name,"base\n");file("other.txt","base other\n");git("add",".");git("commit","-m","FILES");file(name,"selected\n");file("other.txt","other index\n");git("add","other.txt");file("other.txt","other working\n");String other=git("rev-parse",":other.txt");
        var result=write(plan(new Selection(catalog(),null,Action.CREATE,"selected",List.of(path(name)),false,false,false,"")));assertTrue(result.succeeded(),result.message());assertEquals("base\n",Files.readString(f.work.resolve(name)));assertEquals("other working\n",Files.readString(f.work.resolve("other.txt")));assertEquals(other,git("rev-parse",":other.txt"));assertEquals("selected\n",git("show",result.objectId()+":"+name));
    }
    @Test void applyAndRestoreIndexHaveDifferentExactIndexResultsAndBothKeepTheEntry() throws Exception {
        file("file.txt","index\n");git("add","file.txt");file("file.txt","working\n");var entry=stash("layers");var result=write(plan(selection(Action.APPLY,entry,false)));assertTrue(result.succeeded(),result.message());assertEquals("base\n",git("show",":file.txt"));assertEquals("working\n",Files.readString(f.work.resolve("file.txt")));assertEquals(1,catalog().entries().size());
        git("reset","--hard","HEAD");result=write(plan(selection(Action.APPLY,entry,true)));assertTrue(result.succeeded(),result.message());assertEquals("index\n",git("show",":file.txt"));assertEquals("working\n",Files.readString(f.work.resolve("file.txt")));assertEquals(1,catalog().entries().size());
    }
    @Test void applyAndDropOnlyRemovesTheSelectedOlderEntry() throws Exception {
        file("first.txt","first\n");var first=stash("first");file("second.txt","second\n");var second=stash("second");var c=catalog();var selected=c.entries().stream().filter(e->e.objectId().equals(first.objectId())).findFirst().orElseThrow();var result=write(plan(new Selection(c,selected,Action.APPLY_DROP,"",List.of(),false,false,false,"")));assertTrue(result.succeeded(),result.message());assertEquals("first\n",Files.readString(f.work.resolve("first.txt")));assertFalse(Files.exists(f.work.resolve("second.txt")));assertEquals(List.of(second.objectId()),catalog().entries().stream().map(Entry::objectId).toList());
    }
    @Test void conflictingApplyAndDropKeepsTheEntryAndUsesTheUnownedConflictState() throws Exception {
        file("file.txt","stashed\n");var entry=stash("conflict");file("file.txt","current\n");git("commit","-am","CURRENT");String head=f.head(f.work);var result=write(plan(selection(Action.APPLY_DROP,entry,false)));assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome());assertEquals(head,f.head(f.work));assertEquals(entry.objectId(),catalog().entries().getFirst().objectId());assertFalse(git("ls-files","--unmerged").isEmpty());var state=assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(f.context(),()->false)).state();assertEquals(RepositoryMerge.Kind.UNMERGED,state.kind());assertFalse(state.canContinue());assertFalse(state.canAbort());
    }
    @Test void aShiftedListRejectsOldViewAndPreparedDropInsteadOfDeletingItsNewNeighbour() throws Exception {
        file("first.txt","first\n");var entry=stash("first");var c=catalog();var p=plan(new Selection(c,entry,Action.DROP,"",List.of(),false,false,false,""));file("second.txt","second\n");stash("second");var before=catalog();byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));assertInstanceOf(Failure.class,f.service.stashView(c,entry,()->false));var result=write(p);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals(before.version(),catalog().version());assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
    }
    @Test void editsAfterReviewRefuseCreateAndApplyWithoutOverwritingTheNewSavedVersion() throws Exception {
        file("file.txt","first\n");var p=plan(selection(Action.CREATE,null,false));file("file.txt","later\n");assertFalse(write(p).succeeded());assertEquals("later\n",Files.readString(f.work.resolve("file.txt")));assertTrue(catalog().entries().isEmpty());var entry=stash("later");p=plan(selection(Action.APPLY,entry,false));file("file.txt","outside\n");assertFalse(write(p).succeeded());assertEquals("outside\n",Files.readString(f.work.resolve("file.txt")));assertEquals(entry.objectId(),catalog().entries().getFirst().objectId());
    }
    @Test void branchRestoresTheRecordedBaseIndexAndWorkingTreeThenDropsOnlyItsEntry() throws Exception {
        String base=f.head(f.work);file("file.txt","index\n");git("add","file.txt");file("file.txt","working\n");var entry=stash("branch");file("later.txt","later\n");git("add","later.txt");git("commit","-m","LATER");String main=f.head(f.work);var result=write(plan(new Selection(catalog(),entry,Action.BRANCH,"",List.of(),false,false,true,"recovered")));assertTrue(result.succeeded(),result.message());assertEquals("recovered",git("branch","--show-current").strip());assertEquals(base,f.head(f.work));assertEquals(main,git("rev-parse","main").strip());assertEquals("index\n",git("show",":file.txt"));assertEquals("working\n",Files.readString(f.work.resolve("file.txt")));assertTrue(catalog().entries().isEmpty());assertFalse(Files.exists(f.work.resolve("later.txt")));
    }
    @Test void existingBranchAndCancellationDoNotChangeTheStashOrLocalData() throws Exception {
        file("file.txt","saved\n");var entry=stash("cancel");var c=catalog();assertInstanceOf(Failure.class,f.service.prepareStash(new Selection(c,entry,Action.BRANCH,"",List.of(),false,false,true,"main"),()->false));var p=plan(selection(Action.APPLY,entry,false));var result=f.service.write(p,RepositoryOperation.Monitor.NONE,()->true);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals(c.version(),catalog().version());assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void dropPreservesDirtyFilesAndIndexBytesAndVerifiedReceiptsDetectLaterChanges() throws Exception {
        file("new.txt","new\n");var entry=stash("drop");file("file.txt","dirty\n");git("add","file.txt");byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));var p=plan(selection(Action.DROP,entry,false));var result=write(p);assertTrue(result.succeeded(),result.message());assertEquals("dirty\n",Files.readString(f.work.resolve("file.txt")));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertTrue(f.service.checkWrite(p,result.token()).succeeded());
        p=plan(selection(Action.CREATE,null,false));result=write(p);assertTrue(result.succeeded(),result.message());file("file.txt","later\n");assertEquals(RepositoryStage.Outcome.CHANGED,f.service.checkWrite(p,result.token()).outcome());
    }
    @Test void aHookShiftingTheListDuringBranchCreationPreventsTheFollowingDrop() throws Exception {
        file("file.txt","applied\n");String target=stash("original entry").objectId();
        file("sibling.txt","sibling\n");var sibling=stash("sibling entry");
        var entry=catalog().entries().stream().filter(e->e.objectId().equals(target)).findFirst().orElseThrow();
        git("config","core.hooksPath",f.work.resolve(".git/hooks").toString());
        Path hook=f.work.resolve(".git/hooks/post-checkout");
        Files.writeString(hook,"""
            #!/bin/sh
            if test ! -e .git/shifted-once; then
              : > .git/shifted-once
              git -c core.hooksPath=/dev/null stash store -m external-shift %s
            fi
            """.formatted(entry.objectId()));assertTrue(hook.toFile().setExecutable(true));
        var result=write(plan(new Selection(catalog(),entry,Action.BRANCH,"",List.of(),false,false,true,"hook-branch")));assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome());assertEquals("applied\n",Files.readString(f.work.resolve("file.txt")));var after=catalog();assertEquals(3,after.entries().size());assertEquals("external-shift",after.entries().getFirst().message());assertEquals("main",after.entries().getFirst().branch());assertEquals(sibling.objectId(),after.entries().get(1).objectId());assertEquals(entry.objectId(),after.entries().get(2).objectId());
    }
    @Test void selectedScopePreservesStagedRenameAndDeletionEvenWhenTheOldPathIsAbsentFromTheIndex() throws Exception {
        git("mv","file.txt","renamed.txt");file("renamed.txt","renamed working\n");
        var result=write(plan(new Selection(catalog(),null,Action.CREATE,"rename",List.of(path("file.txt"),path("renamed.txt")),false,false,false,"")));assertTrue(result.succeeded(),result.message());assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));assertFalse(Files.exists(f.work.resolve("renamed.txt")));var entry=catalog().entries().getFirst();assertTrue(write(plan(selection(Action.APPLY,entry,true))).succeeded());assertFalse(Files.exists(f.work.resolve("file.txt")));assertEquals("renamed working\n",Files.readString(f.work.resolve("renamed.txt")));assertEquals("base\n",git("show",":renamed.txt"));
        git("reset","--hard","HEAD");git("rm","file.txt");result=write(plan(new Selection(catalog(),null,Action.CREATE,"delete",List.of(path("file.txt")),false,false,false,"")));assertTrue(result.succeeded(),result.message());assertTrue(Files.exists(f.work.resolve("file.txt")));assertTrue(write(plan(selection(Action.APPLY,catalog().entries().getFirst(),true))).succeeded());assertFalse(Files.exists(f.work.resolve("file.txt")));assertEquals("file.txt",git("diff","--cached","--name-only").strip());
    }
    @Test void anIndexChangeAfterReviewRefusesCreationAndPreservesTheNewEntry() throws Exception {
        file("file.txt","reviewed\n");var p=plan(selection(Action.CREATE,null,false));file("other.txt","new index entry\n");git("add","other.txt");String index=git("ls-files","--stage");var result=write(p);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals(index,git("ls-files","--stage"));assertEquals("reviewed\n",Files.readString(f.work.resolve("file.txt")));assertTrue(catalog().entries().isEmpty());
    }
    @Test void allSavedScopeIncludesChangesMadeBeforeReviewAndKeepsExplicitDirtyCandidates() throws Exception {
        var c=catalog();file("later.txt","saved later\n");git("add","later.txt");var p=plan(new Selection(c,null,Action.CREATE,"all current saved changes",List.of(path("file.txt")),false,false,false,"",true));assertTrue(p.paths().contains(path("later.txt")));assertTrue(p.paths().contains(path("file.txt")));var result=write(p);assertTrue(result.succeeded(),result.message());assertEquals("saved later\n",git("show",result.objectId()+":later.txt"));assertFalse(Files.exists(f.work.resolve("later.txt")));
    }
}
