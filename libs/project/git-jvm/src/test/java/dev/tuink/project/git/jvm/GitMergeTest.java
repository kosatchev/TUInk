package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryMerge.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitMergeTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture()throws Exception{
        f=new GitNetworkTest();f.root=root;f.fixture();f.git(f.work,"config","user.name","Merge Fixture");f.git(f.work,"config","user.email","merge@example.invalid");
    }
    State state(){return assertInstanceOf(StateReady.class,f.service.mergeState(f.context(),()->false)).state();}
    Conflict conflict(State state){return assertInstanceOf(ConflictReady.class,f.service.mergeConflict(state,state.conflicts().getFirst(),()->false)).conflict();}
    Plan plan(String ref){return assertInstanceOf(PlanReady.class,f.service.prepareMerge(state(),ref,()->false)).plan();}
    RepositoryWrite.Result write(Plan plan){return f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);}
    void commit(String content,String message)throws Exception{Files.writeString(f.work.resolve("file.txt"),content);f.git(f.work,"add",".");f.git(f.work,"commit","-m",message);}
    void diverge()throws Exception{
        f.git(f.work,"branch","topic");commit("current\n","CURRENT");f.git(f.work,"switch","topic");commit("incoming\n","INCOMING");f.git(f.work,"switch","main");
    }
    int nativeGit(String...args)throws Exception{
        var cmd=new ArrayList<>(List.of("git","-c","core.editor=true","-c","commit.gpgsign=false"));cmd.addAll(List.of(args));var builder=new ProcessBuilder(cmd).directory(f.work.toFile()).redirectErrorStream(true);builder.environment().clear();builder.environment().putAll(f.env);var process=builder.start();process.getInputStream().readAllBytes();assertTrue(process.waitFor(15,TimeUnit.SECONDS));return process.exitValue();
    }
    @Test void externalMergeAndReopenReadExactStagesWithoutChangingIndexOrWorkingFile()throws Exception{
        diverge();assertEquals(1,nativeGit("merge","--no-commit","topic"));byte[] index=Files.readAllBytes(f.work.resolve(".git/index")),disk=Files.readAllBytes(f.work.resolve("file.txt"));
        var state=state();assertEquals(Kind.MERGE,state.kind());assertFalse(state.canContinue());assertTrue(state.canAbort());assertFalse(state.canSkip());var conflict=conflict(state);
        assertEquals(List.of("base",""),conflict.base().lines());assertEquals(List.of("current",""),conflict.current().lines());assertEquals(List.of("incoming",""),conflict.incoming().lines());assertTrue(conflict.editable());assertEquals(state.version(),state().version());
        assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertArrayEquals(disk,Files.readAllBytes(f.work.resolve("file.txt")));
    }
    @Test void storageContentFingerprintAndGitReviewIdentityHaveSeparateContracts() throws Exception {
        diverge();assertTrue(write(plan("topic")).succeeded());Path file=f.work.resolve("file.txt");
        byte[] saved="\ufeffsaved\r\nresult".getBytes(StandardCharsets.UTF_8);Files.write(file,saved);
        var conflict=conflict(state());assertEquals(HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(saved)),conflict.diskVersion());
        var request=assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.SAVED,()->false)).plan();
        assertNotEquals(conflict.diskVersion(),request.workingVersion());
        org.junit.jupiter.api.Assumptions.assumeTrue(Files.getFileStore(file).supportsFileAttributeView("posix"));
        var permissions=Files.getPosixFilePermissions(file);permissions.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);Files.setPosixFilePermissions(file,permissions);
        byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));var result=write(request);
        assertFalse(result.succeeded());assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertArrayEquals(saved,Files.readAllBytes(file));
    }
    @Test void rebaseRolesDescribeRebasedHeadAndReplayedCommitAndFollowExternalAbort()throws Exception{
        diverge();f.git(f.work,"switch","topic");assertEquals(1,nativeGit("rebase","main"));var state=state();assertEquals(Kind.REBASE,state.kind());assertTrue(state.canSkip());assertFalse(state.canContinue());var conflict=conflict(state);
        assertTrue(conflict.current().role().contains("rebased"));assertTrue(conflict.incoming().role().contains("replayed"));assertEquals("current",conflict.current().lines().getFirst());assertEquals("incoming",conflict.incoming().lines().getFirst());
        assertEquals(0,nativeGit("rebase","--abort"));assertEquals(Kind.NONE,state().kind());assertInstanceOf(Failure.class,f.service.mergeConflict(state,conflict.path(),()->false));
    }
    @Test void stashConflictHasNoInventedContinueSkipOrAbort()throws Exception{
        Files.writeString(f.work.resolve("file.txt"),"stashed\n");f.git(f.work,"stash","push","-m","STASH");commit("new head\n","HEAD");assertEquals(1,nativeGit("stash","apply"));var state=state();assertEquals(Kind.UNMERGED,state.kind());assertFalse(state.canContinue());assertFalse(state.canSkip());assertFalse(state.canAbort());assertInstanceOf(Failure.class,f.service.prepareMergeControl(state,Action.ABORT,()->false));
    }
    @Test void savedResolutionStagesOnlyTheSelectedPathAndOrdinaryCommitCreatesExactMergeParents()throws Exception{
        diverge();String current=f.head(f.work),incoming=f.git(f.work,"rev-parse","topic").strip();assertTrue(write(plan("topic")).succeeded());
        Files.writeString(f.work.resolve("other.txt"),"other staged\n");f.git(f.work,"add","other.txt");String other=f.git(f.work,"rev-parse",":other.txt");Files.writeString(f.work.resolve("file.txt"),"resolved exact\n");
        var conflict=conflict(state());var request=assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.SAVED,()->false)).plan();var result=write(request);assertTrue(result.succeeded(),result.message());assertEquals(other,f.git(f.work,"rev-parse",":other.txt"));assertEquals("resolved exact\n",f.git(f.work,"show",":file.txt"));assertEquals("",f.git(f.work,"ls-files","--unmerged"));
        var preview=assertInstanceOf(RepositoryCommit.Ready.class,f.service.prepareCommit(f.work.toUri().toString(),()->false)).preview();assertEquals("",preview.problem());assertEquals(List.of(incoming),preview.mergeHeads());assertTrue(preview.initialMessage().contains("Merge"));
        var receipt=f.service.write(new RepositoryCommit.Request(preview,"MERGED\n"),RepositoryOperation.Monitor.NONE,()->false);assertTrue(receipt.succeeded(),receipt.message());assertEquals(current+" "+incoming,f.git(f.work,"show","-s","--format=%P").strip());assertEquals(Kind.NONE,state().kind());
    }
    @Test void binaryAndAbsentSidesUseExplicitFileDecisions()throws Exception{
        f.git(f.work,"branch","topic");byte[] current={1,0,2};Files.write(f.work.resolve("file.txt"),current);f.git(f.work,"add",".");f.git(f.work,"commit","-m","BINARY CURRENT");f.git(f.work,"switch","topic");Files.write(f.work.resolve("file.txt"),new byte[]{3,0,4});f.git(f.work,"add",".");f.git(f.work,"commit","-m","BINARY INCOMING");f.git(f.work,"switch","main");assertTrue(write(plan("topic")).succeeded());
        var conflict=conflict(state());assertFalse(conflict.editable());assertTrue(conflict.current().problem().contains("Binary"));var resolved=write(assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.CURRENT,()->false)).plan());assertTrue(resolved.succeeded(),resolved.message());assertArrayEquals(current,Files.readAllBytes(f.work.resolve("file.txt")));
        assertTrue(write(assertInstanceOf(PlanReady.class,f.service.prepareMergeControl(state(),Action.ABORT,()->false)).plan()).succeeded());
    }
    @Test void modifyDeleteAndRenameDeleteKeepTheirActualIndexPaths()throws Exception{
        f.git(f.work,"branch","topic");f.git(f.work,"mv","file.txt","renamed.txt");f.git(f.work,"commit","-m","RENAME");f.git(f.work,"switch","topic");f.git(f.work,"rm","file.txt");f.git(f.work,"commit","-m","DELETE");f.git(f.work,"switch","main");assertTrue(write(plan("topic")).succeeded());
        var conflict=conflict(state());assertEquals("renamed.txt",conflict.path().utf8().orElseThrow());assertTrue(conflict.current().present());assertFalse(conflict.incoming().present());assertInstanceOf(Failure.class,f.service.prepareResolution(conflict,Choice.INCOMING,()->false));
        var result=write(assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.DELETE,()->false)).plan());assertTrue(result.succeeded(),result.message());assertFalse(Files.exists(f.work.resolve("renamed.txt")));assertEquals("",f.git(f.work,"ls-files","--unmerged"));
    }
    @Test void abortReconcilesSavedUserEditsAndStalePlansCannotActOnAnotherConflict()throws Exception{
        diverge();assertTrue(write(plan("topic")).succeeded());Files.writeString(f.work.resolve("file.txt"),"user saved result\n");var state=state();var request=assertInstanceOf(PlanReady.class,f.service.prepareMergeControl(state,Action.ABORT,()->false)).plan();assertTrue(write(request).succeeded());assertEquals("current\n",Files.readString(f.work.resolve("file.txt")));assertEquals(Kind.NONE,state().kind());assertFalse(write(request).succeeded());
    }
    @Test void sourceMovementAndChangedSavedResultsAreRefusedBeforeWriting()throws Exception{
        diverge();var plan=plan("topic");f.git(f.work,"update-ref","refs/heads/topic",f.head(f.work));assertFalse(write(plan).succeeded());assertEquals(Kind.NONE,state().kind());
        f.git(f.work,"update-ref","refs/heads/topic",plan.sourceId());assertTrue(write(plan("topic")).succeeded());Files.writeString(f.work.resolve("file.txt"),"saved\n");var conflict=conflict(state());var request=assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.SAVED,()->false)).plan();Files.writeString(f.work.resolve("file.txt"),"external changed\n");assertFalse(write(request).succeeded());assertFalse(state().conflicts().isEmpty());assertEquals("external changed\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void aRejectingCommitHookKeepsTheResolvedMergeAndItsExactSavedBytes()throws Exception{
        diverge();assertTrue(write(plan("topic")).succeeded());Files.writeString(f.work.resolve("file.txt"),"result\n");var conflict=conflict(state());assertTrue(write(assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.SAVED,()->false)).plan()).succeeded());
        Path hook=f.work.resolve(".git/hooks/pre-commit");Files.writeString(hook,"#!/bin/sh\nexit 1\n");assertTrue(hook.toFile().setExecutable(true));var preview=assertInstanceOf(RepositoryCommit.Ready.class,f.service.prepareCommit(f.work.toUri().toString(),()->false)).preview();String before=f.head(f.work);var result=f.service.write(new RepositoryCommit.Request(preview,"MERGE\n"),RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded());assertEquals(before,f.head(f.work));assertEquals(Kind.MERGE,state().kind());assertEquals("result\n",f.git(f.work,"show",":file.txt"));
    }
    @Test void externalRebaseCanContinueOrAbortUsingItsRecordedOriginalBranch()throws Exception{
        diverge();String original=f.git(f.work,"rev-parse","topic").strip();f.git(f.work,"switch","topic");assertEquals(1,nativeGit("rebase","main"));var before=state();assertEquals(original,before.originalHead());assertEquals("refs/heads/topic",before.originalRef());
        var abort=assertInstanceOf(PlanReady.class,f.service.prepareMergeControl(before,Action.ABORT,()->false)).plan();assertTrue(write(abort).succeeded());assertEquals(original,f.head(f.work));assertEquals("topic",f.git(f.work,"branch","--show-current").strip());
        assertEquals(1,nativeGit("rebase","main"));Files.writeString(f.work.resolve("file.txt"),"rebased result\n");var conflict=conflict(state());assertTrue(write(assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.SAVED,()->false)).plan()).succeeded());
        var next=assertInstanceOf(PlanReady.class,f.service.prepareMergeControl(state(),Action.CONTINUE,()->false)).plan();var result=write(next);assertTrue(result.succeeded(),result.message());assertEquals(Kind.NONE,state().kind());assertEquals("topic",f.git(f.work,"branch","--show-current").strip());assertEquals("rebased result\n",f.git(f.work,"show","HEAD:file.txt"));
    }
    @Test void externallyStartedCherryPickCanSkipItsConflictingCommit()throws Exception{
        diverge();String head=f.head(f.work);assertEquals(1,nativeGit("cherry-pick","topic"));var state=state();assertEquals(Kind.CHERRY_PICK,state.kind());assertTrue(state.canSkip());var result=write(assertInstanceOf(PlanReady.class,f.service.prepareMergeControl(state,Action.SKIP,()->false)).plan());assertTrue(result.succeeded(),result.message());assertEquals(head,f.head(f.work));assertEquals(Kind.NONE,state().kind());assertEquals("current\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void explicitPullMergeAcceptsDivergenceAndKeepsConflictsForTheOrdinaryCommit()throws Exception{
        f.serverCommit("file.txt","server version\n");commit("local version\n","LOCAL");String before=f.head(f.work);var selection=f.selection(RepositoryNetwork.Action.PULL_MERGE,"main","main",false,List.of());var plan=assertInstanceOf(RepositoryNetwork.PlanReady.class,f.service.prepareNetwork(selection,RepositoryNetwork.Authentication.NONE,()->false)).plan();
        var result=f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());assertEquals(before,f.head(f.work));assertEquals(Kind.MERGE,state().kind());assertFalse(state().conflicts().isEmpty());assertEquals(f.head(f.other),state().incoming().getFirst());
    }
    @Test void equalTreesStillAllowARealTwoParentMergeCommitWithoutStagedRows()throws Exception{
        f.git(f.work,"branch","topic");f.git(f.work,"commit","--allow-empty","-m","CURRENT EMPTY");String current=f.head(f.work);f.git(f.work,"switch","topic");f.git(f.work,"commit","--allow-empty","-m","INCOMING EMPTY");String incoming=f.head(f.work);f.git(f.work,"switch","main");assertTrue(write(plan("topic")).succeeded());
        var preview=assertInstanceOf(RepositoryCommit.Ready.class,f.service.prepareCommit(f.work.toUri().toString(),()->false)).preview();assertTrue(preview.files().isEmpty());assertTrue(preview.available());assertFalse(preview.initialMessage().contains("# Conflicts"));var result=f.service.write(new RepositoryCommit.Request(preview,"EMPTY TREE MERGE\n"),RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());assertEquals(current+" "+incoming,f.git(f.work,"show","-s","--format=%P").strip());
    }
    @Test void aHookCannotReplaceTheReviewedMergeParentsBeforePublication()throws Exception{
        diverge();assertTrue(write(plan("topic")).succeeded());Files.writeString(f.work.resolve("file.txt"),"result\n");var conflict=conflict(state());assertTrue(write(assertInstanceOf(PlanReady.class,f.service.prepareResolution(conflict,Choice.SAVED,()->false)).plan()).succeeded());
        var preview=assertInstanceOf(RepositoryCommit.Ready.class,f.service.prepareCommit(f.work.toUri().toString(),()->false)).preview();String before=f.head(f.work);Path hook=f.work.resolve(".git/hooks/commit-msg");Files.writeString(hook,"#!/bin/sh\nprintf '%s\\n' '"+before+"' > .git/MERGE_HEAD\n");assertTrue(hook.toFile().setExecutable(true));var result=f.service.write(new RepositoryCommit.Request(preview,"MERGE\n"),RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded());assertEquals(before,f.head(f.work));assertEquals("result\n",f.git(f.work,"show",":file.txt"));
    }
}
