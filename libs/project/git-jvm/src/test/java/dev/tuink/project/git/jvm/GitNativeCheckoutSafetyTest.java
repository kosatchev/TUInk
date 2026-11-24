package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;
import org.junit.jupiter.api.Test;

/** Cross-workflow contract: a successful Git exit/HEAD change never authorizes overwriting a late file. */
class GitNativeCheckoutSafetyTest {
    @TempDir Path root;
    static Stream<Arguments> checkouts() {
        return Stream.of("switch","merge","rebase","PULL_FF","PULL_MERGE","PULL_REBASE","reset","am","cherry-pick","revert")
            .flatMap(kind->Stream.of("file","directory","link").map(shape->Arguments.of(kind,shape)));
    }
    private RepositoryWrite.Request prepare(GitCheckoutProtectionTest t,String kind)throws Exception {
        var f=t.f;f.git(f.work,"config","user.name","Checkout Safety");f.git(f.work,"config","user.email","checkout@example.invalid");
        if(kind.equals("reset"))return assertInstanceOf(RepositoryRecovery.PlanReady.class,f.service.prepareReset(new RepositoryRecovery.Spec(f.context(),RepositoryRecovery.Mode.HARD,"topic"),()->false)).plan();
        if(kind.equals("am")) {
            Path mail=root.resolve("series.mbox");Files.writeString(mail,f.git(f.work,"format-patch","-1","--stdout","topic"));
            return assertInstanceOf(RepositoryPatchTransfer.PlanReady.class,f.service.preparePatchTransfer(new RepositoryPatchTransfer.Spec(f.context(),RepositoryPatchTransfer.Action.APPLY_SERIES,mail.toUri().toString(),RepositoryPatchTransfer.Scope.BOTH,"","",null),()->false)).plan();
        }
        if(kind.equals("cherry-pick")||kind.equals("revert")) {
            if(kind.equals("revert")){f.git(f.work,"cherry-pick","topic");f.git(f.work,"rm","local.txt","local-dir/file.txt");f.git(f.work,"commit","-m","DELETE TRACKED FILES");}
            var mode=kind.equals("revert")?RepositoryRewrite.Mode.REVERT:RepositoryRewrite.Mode.CHERRY_PICK;
            var draft=assertInstanceOf(RepositoryRewrite.DraftReady.class,f.service.rewriteDraft(new RepositoryRewrite.Spec(f.context(),mode,kind.equals("revert")?"HEAD":"topic","","",0,false),()->false)).draft();
            return assertInstanceOf(RepositoryRewrite.PlanReady.class,f.service.prepareRewrite(draft,draft.steps(),()->false)).plan();
        }
        return Objects.requireNonNull(t.prepare(kind));
    }
    @ParameterizedTest @MethodSource("checkouts")
    void everyCheckoutPreservesAnIgnoredArrivalAtPublicationAndCannotConfirmPartialState(String kind,String shape)throws Exception {
        var t=new GitCheckoutProtectionTest();t.root=root;t.fixture();var request=prepare(t,kind);
        var injected=new AtomicBoolean();Path local=t.f.work.resolve("local.txt");
        var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){
            if(phase==RepositoryOperation.Phase.PUBLISHING&&injected.compareAndSet(false,true))try {
                if(shape.equals("directory")){Files.createDirectory(local);Files.writeString(local.resolve("precious"),"unique local data\n");}
                else if(shape.equals("link"))Files.createSymbolicLink(local,Path.of("unique-native-link-target"));
                else Files.writeString(local,"unique local data\n");
            }catch(Exception failure){throw new AssertionError(failure);}
        }};
        var result=t.f.service.write(request,monitor,()->false);assertTrue(injected.get(),result.message());
        assertFalse(result.succeeded(),result.message());assertEquals(RepositoryStage.Outcome.UNKNOWN,result.outcome(),result.message());
        assertFalse(t.f.service.checkWrite(request,result.token()).succeeded());
        if(shape.equals("link"))assertEquals(Path.of("unique-native-link-target"),Files.readSymbolicLink(local));
        else assertEquals("unique local data\n",Files.readString(shape.equals("directory")?local.resolve("precious"):local));
        assertTrue(result.message().contains("Recovery:"),result.message());
        assertFalse(t.f.service.write(request,RepositoryOperation.Monitor.NONE,()->false).succeeded(),"An unsettled checkout cannot be blindly retried");
    }
    @ParameterizedTest @ValueSource(strings={"switch","merge","rebase","reset","am","cherry-pick","revert"})
    void successfulNativeCheckoutsRemainUsableByNativeGitAndHaveRecovery(String kind)throws Exception {
        var t=new GitCheckoutProtectionTest();t.root=root;t.fixture();var request=prepare(t,kind);
        var result=t.f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);
        assertTrue(result.succeeded(),result.message());assertEquals("incoming file\n",Files.readString(t.f.work.resolve("local.txt")));
        assertTrue(result.message().contains("Recovery:"),result.message());
        assertFalse(Files.exists(t.f.work.resolve(".git/tuink/checkout-pending")));
        assertEquals("",t.f.git(t.f.work,"diff","--name-only"));assertEquals("",t.f.git(t.f.work,"diff","--cached","--name-only"));
        assertTrue(t.f.service.checkWrite(request,result.token()).succeeded());
    }
    @Test void unsafeLowLevelCheckoutCannotBypassPublication()throws Exception {
        var t=new GitCheckoutProtectionTest();t.root=root;t.fixture();
        var process=new GitProcess("git",t.f.env,8*1024*1024,65536);
        for(var arguments:List.of(List.of("reset","--hard","topic"),List.of("switch","topic"),List.of("checkout","topic"),List.of("merge","topic"),List.of("rebase","topic"),
                List.of("cherry-pick","topic"),List.of("revert","HEAD"),List.of("am"),List.of("bisect","reset"),List.of("restore","."),List.of("checkout-index","-a"),List.of("worktree","remove","side"),
                List.of("init"),List.of("lfs","pull"),List.of("clone","source","target"),List.of("pull"),List.of("clean","-fd"),List.of("mv","a","b"),List.of("stash","pop"),List.of("sparse-checkout","set","a"),
                List.of("submodule","update"),List.of("submodule","deinit","child"),List.of("submodule","update","--","init"),List.of("apply","--index"),List.of("apply","--","--cached"),List.of("rm","--force","file.txt"),List.of("rm","--","--cached"),List.of("read-tree","-mu","topic")))
            assertThrows(java.io.IOException.class,()->process.write(t.f.work,arguments,new byte[0],null,System.nanoTime()+10_000_000_000L,()->false),arguments.toString());
        for(var arguments:List.of(List.of("pull"),List.of("clone","source","target"),List.of("submodule","update"),List.of("lfs","pull"),List.of("lfs","pull","--","fetch")))
            assertThrows(java.io.IOException.class,()->process.network(t.f.work,arguments,System.nanoTime()+10_000_000_000L,()->false,RepositoryOperation.Monitor.NONE,null,null),arguments.toString());
        assertFalse(Files.exists(t.f.work.resolve("local.txt")));assertEquals("main",t.f.git(t.f.work,"branch","--show-current").strip());
    }
    @Test void nativeResetRecoveryKeepsStagedObjectsAfterGarbageCollection()throws Exception {
        var t=new GitRecoveryTest();t.root=root;t.fixture();t.file("file.txt","unique staged data\n");t.git("add","file.txt");
        String staged=t.git("rev-parse",":file.txt").strip();t.file("file.txt","unique raw working data\n");
        var result=t.write(t.plan(RepositoryRecovery.Mode.HARD,"HEAD"));assertTrue(result.succeeded(),result.message());
        Path journal;try(var files=Files.list(t.f.work.resolve(".git/tuink/operations"))){journal=files.findFirst().orElseThrow();}
        t.git("prune","--expire=now");
        var process=new GitProcess("git",t.f.env,8*1024*1024,65536);long deadline=System.nanoTime()+20_000_000_000L;
        assertNotEquals(0,process.run(t.f.work,List.of("cat-file","-e",staged),deadline,()->false).exitCode());
        assertEquals(0,process.readInput(t.f.work,List.of("unpack-objects","-q"),Files.readAllBytes(journal.resolve("before-objects.pack")),deadline,()->false).exitCode());
        var restored=process.readIndex(t.f.work,List.of("show",":file.txt"),journal.resolve("before.index"),deadline,()->false);
        assertEquals("unique staged data\n",new String(restored.stdout(),java.nio.charset.StandardCharsets.UTF_8));
        try(var files=Files.list(journal.resolve("displaced"))){assertTrue(files.anyMatch(file->{try{return Files.readString(file).equals("unique raw working data\n");}catch(Exception unavailable){return false;}}));}
    }
    @Test void nativeRecoveryIndexesRemainStandaloneAfterSplitIndexFilesDisappear()throws Exception {
        var t=new GitRecoveryTest();t.root=root;t.fixture();t.git("config","core.splitIndex","true");t.git("update-index","--split-index");
        t.file("file.txt","split staged data\n");t.git("add","file.txt");String staged=t.git("rev-parse",":file.txt").strip();
        var result=t.write(t.plan(RepositoryRecovery.Mode.HARD,"HEAD"));assertTrue(result.succeeded(),result.message());
        Path journal;try(var files=Files.list(t.f.work.resolve(".git/tuink/operations"))){journal=files.findFirst().orElseThrow();}
        try(var files=Files.list(t.f.work.resolve(".git"))){for(Path file:files.filter(path->path.getFileName().toString().startsWith("sharedindex.")).toList())Files.delete(file);}
        var process=new GitProcess("git",t.f.env,8*1024*1024,65536);long deadline=System.nanoTime()+20_000_000_000L;
        var before=process.readIndex(t.f.work,List.of("ls-files","--stage"),journal.resolve("before.index"),deadline,()->false);assertEquals(0,before.exitCode(),new String(before.stderr()));assertTrue(new String(before.stdout()).contains(staged));
        var expected=process.readIndex(t.f.work,List.of("ls-files","--stage"),journal.resolve("expected.index"),deadline,()->false);assertEquals(0,expected.exitCode(),new String(expected.stderr()));assertFalse(new String(expected.stdout()).contains(staged));
        assertEquals("",t.git("diff","--name-only"));
    }
    @ParameterizedTest @ValueSource(strings={"START","GOOD","BAD","SKIP","RESET"})
    void everyBisectTransitionPreservesALateReplacement(String action)throws Exception {
        var t=new GitBisectTest();t.root=root;t.fixture();var command=RepositoryBisect.Action.valueOf(action);
        if(command!=RepositoryBisect.Action.START)t.run(RepositoryBisect.Action.START);
        var plan=t.plan(command);var once=new AtomicBoolean();var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&once.compareAndSet(false,true))try{Files.writeString(t.f.work.resolve("file.txt"),"late bisect data\n");}catch(Exception e){throw new AssertionError(e);}}};
        var result=t.f.service.write(plan,monitor,()->false);assertTrue(once.get(),result.message());assertFalse(result.succeeded());assertEquals("late bisect data\n",Files.readString(t.f.work.resolve("file.txt")));assertFalse(t.f.service.checkWrite(plan,result.token()).succeeded());
    }
}
