package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitPreparedBoundaryTest {
    @TempDir Path root;
    private GitStashTest fixture()throws Exception{var t=new GitStashTest();t.root=root;t.fixture();return t;}
    private GitProcess process(GitStashTest t){return new GitProcess("git",t.f.env,32*1024*1024,65536);}
    private GitReadContext read(GitStashTest t){return new GitReadContext(process(t),Duration.ofSeconds(30).toNanos(),t.f.state().location(),()->false);}
    private GitProcess.Output input(GitStashTest t,byte[] bytes,String...args)throws Exception{return process(t).readInput(t.f.work,List.of(args),bytes,System.nanoTime()+Duration.ofSeconds(15).toNanos(),()->false);}
    private Path journal(GitStashTest t)throws Exception{try(var files=Files.list(t.f.work.resolve(".git/tuink/operations"))){return files.findFirst().orElseThrow();}}
    private RepositoryPatchTransfer.Plan patch(GitStashTest t,Path patch,RepositoryPatchTransfer.Scope scope){
        var result=t.f.service.preparePatchTransfer(new RepositoryPatchTransfer.Spec(t.f.context(),RepositoryPatchTransfer.Action.IMPORT_PATCH,patch.toUri().toString(),scope,"","",null),()->false);
        return assertInstanceOf(RepositoryPatchTransfer.PlanReady.class,result,result.toString()).plan();
    }
    private static final String NEXT="diff --git a/file.txt b/file.txt\n--- a/file.txt\n+++ b/file.txt\n@@ -1 +1 @@\n-changed\n+second\n";

    @Test void publishedIndexCanImmediatelyBeUsedByNativeGitWithoutARefreshWorkaround()throws Exception{
        var t=fixture();t.file("file.txt","changed\n");Path first=root.resolve("first.patch");Files.writeString(first,t.git("diff","--binary","--full-index"));t.git("restore","file.txt");
        var result=t.f.service.write(patch(t,first,RepositoryPatchTransfer.Scope.BOTH),RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());
        Path second=root.resolve("second.patch");Files.writeString(second,NEXT);
        t.git("apply","--index",second.toString());
        assertEquals("second\n",Files.readString(t.f.work.resolve("file.txt")));assertEquals("second\n",t.git("show",":file.txt"));
    }
    @Test void recoveryContainsCanonicalIndexObjectsEvenAfterGarbageCollection()throws Exception{
        var t=fixture();t.file("file.txt","staged before\n");t.git("add","file.txt");String before=t.git("rev-parse",":file.txt").strip();
        t.file("file.txt","staged after\n");Path file=root.resolve("index.patch");Files.writeString(file,t.git("diff","--binary","--full-index"));t.file("file.txt","base\n");
        var result=t.f.service.write(patch(t,file,RepositoryPatchTransfer.Scope.INDEX),RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());Path journal=journal(t);
        t.git("prune","--expire=now");assertNotEquals(0,input(t,new byte[0],"cat-file","-e",before).exitCode(),"Fixture must make the old staged blob unreachable");
        Path pack=journal.resolve("index-objects.pack");assertTrue(Files.exists(pack),"Recovery needs canonical staged bytes, independently of Git GC");
        var restored=input(t,Files.readAllBytes(pack),"unpack-objects","-q");assertEquals(0,restored.exitCode(),new String(restored.stderr(),StandardCharsets.UTF_8));
        var original=read(t).runIndex(journal.resolve("before.index"),"show",":file.txt");assertEquals(0,original.exitCode());assertEquals("staged before\n",new String(original.stdout(),StandardCharsets.UTF_8));
    }
    @Test void resolvingUndoMetadataAfterReviewRevokesThePreparedWrite()throws Exception{
        var t=fixture();String base=t.git("rev-parse",":file.txt").strip();
        t.file("file.txt","current\n");String current=t.git("hash-object","-w","file.txt").strip();t.file("file.txt","incoming\n");String incoming=t.git("hash-object","-w","file.txt").strip();
        String entries="0 "+"0".repeat(40)+"\tfile.txt\n100644 "+base+" 1\tfile.txt\n100644 "+current+" 2\tfile.txt\n100644 "+incoming+" 3\tfile.txt\n";
        assertEquals(0,input(t,entries.getBytes(StandardCharsets.US_ASCII),"update-index","--index-info").exitCode());
        t.file("file.txt","resolved\n");t.git("add","file.txt");assertFalse(t.git("ls-files","--resolve-undo").isEmpty());t.file("file.txt","working\n");
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),null,RepositoryStash.Action.CREATE,"resolved",List.of(t.path("file.txt")),false,false,false,""));
        t.git("update-index","--clear-resolve-undo");var result=t.write(plan);
        assertFalse(result.succeeded(),result.message());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals("working\n",Files.readString(t.f.work.resolve("file.txt")));assertEquals("resolved\n",t.git("show",":file.txt"));assertTrue(t.catalog().entries().isEmpty());
    }
    @Test void aConcurrentSuccessfulHeadSwitchCannotBeSilentlyOverwritten()throws Exception{
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");t.git("branch","side");
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),entry,RepositoryStash.Action.BRANCH,"",List.of(),false,false,true,"recovered"));
        var switched=new AtomicReference<GitProcess.Output>();
        var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&switched.get()==null)try{switched.set(input(t,new byte[0],"symbolic-ref","HEAD","refs/heads/side"));}catch(Exception failure){throw new IllegalStateException(failure);}}};
        var result=t.f.service.write(plan,monitor,()->false);assertNotNull(switched.get());
        assertTrue(switched.get().exitCode()!=0||!result.succeeded(),"The concurrent switch succeeded, but the prepared operation overwrote it and reported success");
        if(switched.get().exitCode()==0)assertEquals("side",t.git("branch","--show-current").strip());
    }
    @Test void anUnsupportedDisplacementFilesystemCannotPartiallyCreateAStash()throws Exception{
        Path primaryParent=Path.of(System.getProperty("user.dir")).resolve("build/cross-filesystem-fixtures");Files.createDirectories(primaryParent);
        Assumptions.assumeFalse(Files.getFileStore(primaryParent).equals(Files.getFileStore(root)),"Requires different worktree and gitdir filesystems");
        Path primary=Files.createTempDirectory(primaryParent,"repo-");
        try{
            var t=new GitStashTest();t.root=primary;t.fixture();Path linked=root.resolve("linked");t.git("worktree","add","-b","linked",linked.toString());t.f.work=linked;t.file("file.txt","saved work\n");
            var catalog=t.catalog();var plan=t.plan(new RepositoryStash.Selection(catalog,null,RepositoryStash.Action.CREATE,"cross filesystem",List.of(t.path("file.txt")),false,false,false,""));
            var result=t.write(plan);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertTrue(t.catalog().entries().isEmpty());assertEquals("saved work\n",Files.readString(linked.resolve("file.txt")));
        }finally{GitChangeState.remove(primary);}
    }
    @Test void changingTheHeadReflogAfterReviewCannotResurrectItsOldEntries()throws Exception{
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),entry,RepositoryStash.Action.BRANCH,"",List.of(),false,false,true,"recovered"));
        t.git("reflog","expire","--expire=all","HEAD");
        Path log=t.f.work.resolve(".git/logs/HEAD");byte[] expired=Files.readAllBytes(log);assertEquals(0,expired.length);
        var result=t.write(plan);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals("main",t.git("branch","--show-current").strip());assertArrayEquals(expired,Files.readAllBytes(log));assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
    }
    @ParameterizedTest @ValueSource(strings={"HEAD.lock","refs/heads/main.lock","index.lock"})
    void aForeignMetadataLockRefusesPublicationAndReleasesOnlyOurLocks(String name)throws Exception{
        var t=fixture();t.file("file.txt","saved\n");var plan=t.plan(new RepositoryStash.Selection(t.catalog(),null,RepositoryStash.Action.CREATE,"locked",List.of(t.path("file.txt")),false,false,false,""));
        Path lock=t.f.work.resolve(".git").resolve(name);Files.writeString(lock,"foreign lock\n",StandardOpenOption.CREATE_NEW);
        var result=t.write(plan);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals("foreign lock\n",Files.readString(lock));assertEquals("saved\n",Files.readString(t.f.work.resolve("file.txt")));assertTrue(t.catalog().entries().isEmpty());
        for(String path:List.of("HEAD.lock","refs/heads/main.lock","index.lock"))if(!path.equals(name))assertFalse(Files.exists(t.f.work.resolve(".git").resolve(path)),path);
    }
    @Test void stoppingAfterBranchCreationReportsTheActualChangedRefs()throws Exception{
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");
        t.git("config","core.hooksPath",t.f.work.resolve(".git/hooks").toString());Path hook=t.f.work.resolve(".git/hooks/reference-transaction");
        Files.writeString(hook,"#!/bin/sh\nif test \"$1\" = committed; then\n if grep -q ' refs/heads/recovered$'; then printf 'stop-after-ref\\n'; fi\nelse cat >/dev/null; fi\n");assertTrue(hook.toFile().setExecutable(true));
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),entry,RepositoryStash.Action.BRANCH,"",List.of(),false,false,true,"recovered"));
        var stop=new java.util.concurrent.atomic.AtomicBoolean();var output=new StringBuilder();
        var monitor=new RepositoryOperation.Monitor(){@Override public void output(RepositoryOperation.Stream stream,byte[] bytes,int offset,int length){synchronized(output){output.append(new String(bytes,offset,length,StandardCharsets.UTF_8));if(output.indexOf("stop-after-ref")>=0)stop.set(true);}}};
        var result=t.f.service.write(plan,monitor,stop::get);assertTrue(stop.get());assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome(),result.message());assertFalse(t.git("for-each-ref","refs/heads/recovered").isEmpty());assertEquals("main",t.git("branch","--show-current").strip());assertEquals("base\n",Files.readString(t.f.work.resolve("file.txt")));assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
        assertEquals(RepositoryStage.Outcome.CHANGED,t.f.service.checkWrite(plan,result.token()).outcome());
    }
    @Test void checkingRestoreCannotClaimTheIndexWasPreservedAfterFlagsChange()throws Exception{
        var t=fixture();t.file("file.txt","working\n");var snapshot=t.f.state();var comparison=new RepositoryComparison.Request(snapshot.location(),snapshot.head(),snapshot.entries().getFirst(),RepositoryComparison.Kind.UNSTAGED);
        var request=assertInstanceOf(RepositoryRestore.Ready.class,t.f.service.prepareRestore(comparison,RepositoryRestore.Source.HEAD,"","",()->false)).request();
        var result=t.f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());assertTrue(t.f.service.checkWrite(request,result.token()).succeeded());
        t.git("update-index","--assume-unchanged","file.txt");assertEquals(RepositoryStage.Outcome.CHANGED,t.f.service.checkWrite(request,result.token()).outcome());
    }
    private void branchMustNotActivateAnUnreviewedHook(boolean conditional)throws Exception{
        var t=fixture();t.file("other.txt","committed\n");Path hooks=conditional?root.resolve("conditional-hooks"):t.f.work.resolve(".hooks");Files.createDirectories(hooks);
        Path hook=hooks.resolve("post-checkout");Files.writeString(hook,"#!/bin/sh\nrm -f other.txt\n");assertTrue(hook.toFile().setExecutable(true));
        t.git("add",".");t.git("commit","-m","BASE WITH OTHER FILE");t.file("file.txt","saved\n");var entry=t.stash("saved");
        if(conditional){Path config=root.resolve("branch-config");Files.writeString(config,"[core]\n\thooksPath = "+hooks+"\n");t.git("config","includeIf.onbranch:recovered.path",config.toString());}
        else {assertTrue(hook.toFile().setExecutable(false,false));t.git("add",".");t.git("commit","-m","DISABLE HOOK");t.git("config","core.hooksPath",hooks.toString());}
        t.git("update-index","--assume-unchanged","other.txt");t.file("other.txt","unique hidden working data\n");
        var selection=new RepositoryStash.Selection(t.catalog(),entry,RepositoryStash.Action.BRANCH,"",List.of(),false,false,true,"recovered");
        var preparation=t.f.service.prepareStash(selection,()->false);
        if(preparation instanceof RepositoryStash.PlanReady ready)t.write(ready.plan());
        assertTrue(Files.exists(t.f.work.resolve("other.txt")),"An unreviewed hook deleted hidden working data outside the stash and journal scope");
        assertEquals("unique hidden working data\n",Files.readString(t.f.work.resolve("other.txt")));assertEquals("main",t.git("branch","--show-current").strip());assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());assertInstanceOf(RepositoryStash.Failure.class,preparation);
    }
    @Test void branchConditionalConfigurationCannotActivateAnUnreviewedHook()throws Exception{branchMustNotActivateAnUnreviewedHook(true);}
    @Test void trackedExecutableChangesCannotActivateAnUnreviewedHook()throws Exception{branchMustNotActivateAnUnreviewedHook(false);}
    @Test void aHookInstalledDuringPublicationIsNotExecuted()throws Exception{
        var t=fixture();t.file("other.txt","committed\n");t.git("add",".");t.git("commit","-m","OTHER FILE");t.git("update-index","--assume-unchanged","other.txt");t.file("other.txt","unique hidden data\n");t.file("file.txt","saved\n");
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),null,RepositoryStash.Action.CREATE,"saved",List.of(t.path("file.txt")),false,false,false,""));
        var installed=new java.util.concurrent.atomic.AtomicBoolean();
        var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&installed.compareAndSet(false,true))try{Path hook=t.f.work.resolve(".git/hooks/post-index-change");Files.writeString(hook,"#!/bin/sh\nrm -f other.txt\n");assertTrue(hook.toFile().setExecutable(true));}catch(Exception failure){throw new IllegalStateException(failure);}}};
        var result=t.f.service.write(plan,monitor,()->false);assertTrue(installed.get());assertFalse(result.succeeded());assertEquals("unique hidden data\n",Files.readString(t.f.work.resolve("other.txt")));assertEquals(1,t.catalog().entries().size());
    }
}
