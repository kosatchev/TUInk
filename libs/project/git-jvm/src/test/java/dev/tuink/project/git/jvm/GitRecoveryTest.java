package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRecovery.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitRecoveryTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture()throws Exception {
        f=new GitNetworkTest();f.root=root;f.fixture();git("config","user.name","Recovery Fixture");git("config","user.email","recovery@example.invalid");git("config","commit.gpgsign","false");
    }
    String git(String... args)throws Exception { return f.git(f.work,args); }
    void file(String name,String text)throws Exception { Files.writeString(f.work.resolve(name),text); }
    String commit(String name,String text)throws Exception { file(name,text);git("add",name);git("commit","-m","UPDATE "+name);return git("rev-parse","HEAD").strip(); }
    Plan plan(Mode mode,String source) { var r=f.service.prepareReset(new Spec(f.context(),mode,source),()->false);return assertInstanceOf(PlanReady.class,r,r.toString()).plan(); }
    RepositoryWrite.Result write(Plan plan) { return f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false); }
    Catalog log(String ref,int limit) { var r=f.service.reflog(f.context(),ref,limit,()->false);return assertInstanceOf(CatalogReady.class,r,r.toString()).catalog(); }
    void resetStates(Mode mode)throws Exception {
        String base=git("rev-parse","HEAD").strip();String old=commit("file.txt","committed\n");git("branch","retained",old);
        file("file.txt","staged\n");git("add","file.txt");file("file.txt","working\n");file("untracked.txt","keep\n");byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var p=plan(mode,base);var result=write(p);assertTrue(result.succeeded(),result.message());assertEquals(base,git("rev-parse","HEAD").strip());assertEquals(old,git("rev-parse","retained").strip());assertEquals("keep\n",Files.readString(f.work.resolve("untracked.txt")));
        assertEquals(mode==Mode.SOFT?"staged\n":"base\n",git("show",":file.txt"));assertEquals(mode==Mode.HARD?"base\n":"working\n",Files.readString(f.work.resolve("file.txt")));
        if(mode==Mode.SOFT)assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
        assertTrue(f.service.checkWrite(p,result.token()).succeeded());assertEquals(old,git("rev-parse","ORIG_HEAD").strip());
    }
    @Test void softMovesOnlyHeadAndRetainsTheExactIndexAndWorkingFiles()throws Exception { resetStates(Mode.SOFT); }
    @Test void mixedResetsHeadAndIndexButKeepsTheWorkingBytes()throws Exception { resetStates(Mode.MIXED); }
    @Test void hardResetsTrackedFilesAndPreservesUnrelatedUntrackedContent()throws Exception { resetStates(Mode.HARD); }
    @Test void reflogReadsNativeEventTimeAndKeepsIndexDiskAndRefs()throws Exception {
        f.env.put("GIT_COMMITTER_DATE","2001-01-01T00:00:00+0000");String old=commit("file.txt","old date\n");f.env.remove("GIT_COMMITTER_DATE");long now=Instant.now().getEpochSecond();assertTrue(write(plan(Mode.SOFT,"HEAD^")).succeeded());
        byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));String head=git("rev-parse","HEAD"),disk=Files.readString(f.work.resolve("file.txt"));var limited=log("HEAD",1);assertTrue(limited.truncated());assertEquals(1,limited.entries().size());assertTrue(limited.entries().getFirst().message().startsWith("reset:"));assertTrue(limited.entries().getFirst().timestamp()>=now);
        var branch=log("main",200);assertFalse(branch.entries().isEmpty());assertEquals(log("refs/heads/main",200).entries(),branch.entries());var all=log("HEAD",200);assertTrue(all.entries().stream().anyMatch(e->e.objectId().equals(old)&&e.timestamp()<now-100000));assertEquals(head,git("rev-parse","HEAD"));assertEquals(disk,Files.readString(f.work.resolve("file.txt")));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertFalse(log("refs/heads/no-such-branch",200).truncated());
    }
    @Test void movedTargetAndChangedHeadNeverFollowTheNewRevision()throws Exception {
        String base=git("rev-parse","HEAD").strip();String head=commit("file.txt","head\n");git("branch","target",base);var p=plan(Mode.HARD,"target");git("update-ref","refs/heads/target",head);assertFalse(write(p).succeeded());assertEquals(head,git("rev-parse","HEAD").strip());
        p=plan(Mode.SOFT,base);String moved=commit("new.txt","external\n");assertFalse(write(p).succeeded());assertEquals(moved,git("rev-parse","HEAD").strip());
    }
    @Test void changedIndexAndSavedFileInvalidateHardPreview()throws Exception {
        String base=git("rev-parse","HEAD").strip();commit("file.txt","head\n");var p=plan(Mode.HARD,base);file("file.txt","late draft\n");assertFalse(write(p).succeeded());assertEquals("late draft\n",Files.readString(f.work.resolve("file.txt")));
        p=plan(Mode.HARD,base);git("add","file.txt");assertFalse(write(p).succeeded());assertEquals("late draft\n",git("show",":file.txt"));
    }
    @Test void untrackedAndIgnoredBlockersAreRefusedInsteadOfDeleted()throws Exception {
        String base=git("rev-parse","HEAD").strip();String target=commit("incoming.txt","tracked\n");git("reset","--hard",base);file("incoming.txt","untracked draft\n");
        var r=f.service.prepareReset(new Spec(f.context(),Mode.HARD,target),()->false);assertInstanceOf(Failure.class,r);assertEquals("untracked draft\n",Files.readString(f.work.resolve("incoming.txt")));
        Files.writeString(f.work.resolve(".git/info/exclude"),"incoming.txt\n");r=f.service.prepareReset(new Spec(f.context(),Mode.HARD,target),()->false);assertInstanceOf(Failure.class,r);assertEquals("untracked draft\n",Files.readString(f.work.resolve("incoming.txt")));assertEquals(base,git("rev-parse","HEAD").strip());
        assertTrue(write(plan(Mode.MIXED,target)).succeeded());assertEquals("untracked draft\n",Files.readString(f.work.resolve("incoming.txt")));
    }
    @Test void directoryAndParentObstructionsRetainTheirUntrackedBytes()throws Exception {
        String base=git("rev-parse","HEAD").strip();String target=commit("incoming","tracked\n");git("reset","--hard",base);Files.createDirectory(f.work.resolve("incoming"));file("incoming/keep.tmp","keep\n");Files.writeString(f.work.resolve(".git/info/exclude"),"*.tmp\n");
        assertInstanceOf(Failure.class,f.service.prepareReset(new Spec(f.context(),Mode.HARD,target),()->false));assertEquals("keep\n",Files.readString(f.work.resolve("incoming/keep.tmp")));
        Files.createDirectory(f.work.resolve("folder"));target=commit("folder/file.txt","nested\n");git("reset","--hard",base);file("folder","parent draft\n");assertInstanceOf(Failure.class,f.service.prepareReset(new Spec(f.context(),Mode.HARD,target),()->false));assertEquals("parent draft\n",Files.readString(f.work.resolve("folder")));
    }
    @ParameterizedTest @ValueSource(strings={"--assume-unchanged","--skip-worktree"})
    void hiddenReplacementDirectoriesCannotLoseTheirUntrackedOrIgnoredContents(String flag)throws Exception {
        git("update-index",flag,"file.txt");Files.delete(f.work.resolve("file.txt"));
        Files.createDirectories(f.work.resolve("file.txt/sub"));file("file.txt/sub/precious.txt","unique local data\n");
        Files.writeString(f.work.resolve(".git/info/exclude"),"precious.txt\n");
        String head=f.head(f.work);byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        assertInstanceOf(Failure.class,f.service.prepareReset(new Spec(f.context(),Mode.HARD,"HEAD"),()->false));
        assertEquals("unique local data\n",Files.readString(f.work.resolve("file.txt/sub/precious.txt")));
        assertEquals(head,f.head(f.work));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
    }
    @ParameterizedTest @ValueSource(strings={"--assume-unchanged","--skip-worktree"})
    void hiddenSavedBytesParticipateInReviewAndLaterEditsRevokeReset(String flag)throws Exception {
        git("update-index",flag,"file.txt");file("file.txt","hidden reviewed bytes\n");
        var reviewed=plan(Mode.HARD,"HEAD");assertTrue(reviewed.paths().contains(new GitPath("file.txt".getBytes(java.nio.charset.StandardCharsets.UTF_8))));
        file("file.txt","hidden later bytes\n");var result=write(reviewed);
        assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());
        assertEquals("hidden later bytes\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void anIndexFlagChangeAfterReviewRevokesEvenAnOtherwiseCleanReset()throws Exception {
        var reviewed=plan(Mode.HARD,"HEAD");git("update-index","--assume-unchanged","file.txt");
        Files.delete(f.work.resolve("file.txt"));Files.createDirectory(f.work.resolve("file.txt"));file("file.txt/precious.txt","kept\n");
        Files.writeString(f.work.resolve(".git/info/exclude"),"precious.txt\n");
        var result=write(reviewed);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());
        assertEquals("kept\n",Files.readString(f.work.resolve("file.txt/precious.txt")));
    }
    @Test void missingSelectedObjectNeverFallsBackToHead()throws Exception {
        String base=git("rev-parse","HEAD").strip();String old=commit("file.txt","unreachable\n");assertTrue(write(plan(Mode.HARD,base)).succeeded());assertTrue(log("HEAD",200).entries().stream().anyMatch(e->e.objectId().equals(old)));Files.delete(f.work.resolve(".git/objects/"+old.substring(0,2)+"/"+old.substring(2)));
        assertInstanceOf(Failure.class,f.service.prepareReset(new Spec(f.context(),Mode.HARD,old),()->false));assertEquals(base,git("rev-parse","HEAD").strip());assertEquals("base\n",git("show",":file.txt"));assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void cancellationAndNativeIndexLockDoNotClaimSuccessfulReset()throws Exception {
        String base=git("rev-parse","HEAD").strip();String head=commit("file.txt","head\n");var p=plan(Mode.HARD,base);var r=f.service.write(p,RepositoryOperation.Monitor.NONE,()->true);assertFalse(r.succeeded());assertEquals(head,git("rev-parse","HEAD").strip());
        Files.writeString(f.work.resolve(".git/index.lock"),"held externally\n");r=write(p);assertFalse(r.succeeded());assertEquals(head,git("rev-parse","HEAD").strip());assertEquals("head\n",Files.readString(f.work.resolve("file.txt")));assertEquals("held externally\n",Files.readString(f.work.resolve(".git/index.lock")));
    }
    @Test void stoppingTheProcessAfterARealResetReportsChangedStateRatherThanRollback()throws Exception {
        String base=git("rev-parse","HEAD").strip();commit("file.txt","head\n");file("untracked.txt","kept\n");
        Path wrapper=root.resolve("git-stop.sh");Files.writeString(wrapper,"#!/bin/sh\nis_reset=no\nfor arg do if [ \"$arg\" = reset ]; then is_reset=yes; fi; done\nif [ \"$is_reset\" = yes ]; then\n /usr/bin/git \"$@\" || exit $?\n printf 'TUINK_RESET_WRITTEN\\n' >&2\n sleep 10\n exit 0\nfi\nexec /usr/bin/git \"$@\"\n");assertTrue(wrapper.toFile().setExecutable(true));
        var proxy=new GitCliRepositoryService(wrapper.toString(),f.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);var p=assertInstanceOf(PlanReady.class,proxy.prepareReset(new Spec(f.context(),Mode.HARD,base),()->false)).plan();var stop=new java.util.concurrent.atomic.AtomicBoolean();var log=new java.io.ByteArrayOutputStream();
        var monitor=new RepositoryOperation.Monitor(){@Override public synchronized void output(RepositoryOperation.Stream stream,byte[] bytes,int offset,int length){log.write(bytes,offset,length);if(log.toString(java.nio.charset.StandardCharsets.UTF_8).contains("TUINK_RESET_WRITTEN"))stop.set(true);}};
        var result=proxy.write(p,monitor,stop::get);assertTrue(stop.get());assertTrue(result.stopped());assertFalse(result.succeeded());assertNotEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals(base,result.objectId());assertEquals(base,git("rev-parse","HEAD").strip());assertEquals("base\n",git("show",":file.txt"));assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));assertEquals("kept\n",Files.readString(f.work.resolve("untracked.txt")));
    }
}
