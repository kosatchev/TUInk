package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.ByteBuffer;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitDirectoryPublicationSafetyTest {
    @TempDir Path root;
    @Test void aClonePreservesAFileCreatedAfterDestinationReservation()throws Exception {
        var f=new GitNetworkTest();f.root=root;f.fixture();Path target=root.resolve("clone");
        var request=new RepositoryNetwork.Creation(RepositoryNetwork.CreationKind.CLONE,target.toUri().toString(),f.bare.toString(),"",false);
        var once=new AtomicBoolean();var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&once.compareAndSet(false,true))try{Files.writeString(target.resolve("file.txt"),"late clone data\n");}catch(Exception e){throw new AssertionError(e);}}};
        var result=f.service.write(request,monitor,()->false);assertTrue(once.get());assertFalse(result.succeeded(),result.message());
        assertEquals("late clone data\n",Files.readString(target.resolve("file.txt")));assertFalse(f.service.checkWrite(request,result.token()).succeeded());assertTrue(result.message().contains("Recovery:"),result.message());
    }
    @Test void aCloneDoesNotAcceptAChangedResultWhileRefreshingItsIndex()throws Exception {
        var f=new GitNetworkTest();f.root=root;f.fixture();Path target=root.resolve("clone"),wrapper=root.resolve("git-late-refresh");
        Files.writeString(wrapper,"#!/bin/sh\nfor arg do if test \"$arg\" = update-index && test -d .git; then printf 'late clone edit\\n' > file.txt; fi; done\nexec /usr/bin/git \"$@\"\n");assertTrue(wrapper.toFile().setExecutable(true));
        f.service=new GitCliRepositoryService(wrapper.toString(),f.env,Duration.ofSeconds(15),8*1024*1024,65536,5000);
        var request=new RepositoryNetwork.Creation(RepositoryNetwork.CreationKind.CLONE,target.toUri().toString(),f.bare.toString(),"",false);
        var result=f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded(),result.message());
        assertEquals("late clone edit\n",Files.readString(target.resolve("file.txt")));assertFalse(f.service.checkWrite(request,result.token()).succeeded());
    }
    @Test void aCloneReceiptSurvivesANativeIndexStatRefresh()throws Exception {
        var f=new GitNetworkTest();f.root=root;f.fixture();Path target=root.resolve("clone");
        var request=new RepositoryNetwork.Creation(RepositoryNetwork.CreationKind.CLONE,target.toUri().toString(),f.bare.toString(),"",false);
        var result=f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());
        Path file=target.resolve("file.txt");Files.setLastModifiedTime(file,java.nio.file.attribute.FileTime.fromMillis(Files.getLastModifiedTime(file).toMillis()+10000));f.git(target,"update-index","--refresh");
        assertTrue(f.service.checkWrite(request,result.token()).succeeded());
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void addingOrMovingAWorktreeNeverOverwritesALateDestinationFile(boolean move)throws Exception {
        var t=new GitWorktreesTest();t.root=root;t.fixture();Path target=root.resolve("published"),original=root.resolve("original");
        RepositoryWorktrees.Plan plan;
        if(move){t.create(original,"side");plan=t.plan(t.spec(RepositoryWorktrees.Action.MOVE,t.entry(original),target,"",""));}
        else plan=t.plan(t.spec(RepositoryWorktrees.Action.CREATE,null,target,"HEAD","side"));
        var once=new AtomicBoolean();var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&once.compareAndSet(false,true))try{Files.writeString(target.resolve("file.txt"),"late worktree data\n");}catch(Exception e){throw new AssertionError(e);}}};
        var result=t.f.service.write(plan,monitor,()->false);assertTrue(once.get());assertFalse(result.succeeded(),result.message());
        assertEquals("late worktree data\n",Files.readString(target.resolve("file.txt")));assertFalse(t.f.service.checkWrite(plan,result.token()).succeeded());assertTrue(result.message().contains("Recovery:"),result.message());
        try(var walk=Files.walk(t.f.work.resolve(".git/tuink/operations"))){assertTrue(walk.anyMatch(path->path.endsWith("owned-worktree/file.txt")&&isText(path,"base\n")),"The complete owned checkout remains available");}
    }
    @Test void removalKeepsWritesThroughAnAlreadyOpenDirectoryDescriptor()throws Exception {
        var t=new GitWorktreesTest();t.root=root;t.fixture();Path target=root.resolve("side");t.create(target,"side");
        try(var stream=Files.newDirectoryStream(target)) {
            Assumptions.assumeTrue(stream instanceof SecureDirectoryStream<?>);
            @SuppressWarnings("unchecked") var directory=(SecureDirectoryStream<Path>)stream;
            var plan=t.plan(t.spec(RepositoryWorktrees.Action.REMOVE,t.entry(target),null,"",""));var once=new AtomicBoolean();
            var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){
                if(phase==RepositoryOperation.Phase.PUBLISHING&&once.compareAndSet(false,true))try(var file=directory.newByteChannel(Path.of("late.txt"),Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE))){file.write(ByteBuffer.wrap("late descriptor data\n".getBytes(java.nio.charset.StandardCharsets.UTF_8)));}catch(Exception e){throw new AssertionError(e);}
            }};
            var result=t.f.service.write(plan,monitor,()->false);assertTrue(once.get(),result.message());assertTrue(result.succeeded(),result.message());assertFalse(Files.exists(target));
            try(var walk=Files.walk(t.f.work.resolve(".git/tuink/operations"))){assertTrue(walk.anyMatch(path->path.endsWith("preserved-worktree/late.txt")&&isText(path,"late descriptor data\n")),"Unregistration must never delete the preserved physical directory");}
        }
    }
    @Test void aReusedSubmoduleRepositoryCannotOverwriteALateWorkingFile()throws Exception {
        var t=new GitSubmodulesTest();t.root=root;t.setup();t.git("submodule","deinit","--","child space");var plan=t.plan(RepositorySubmodules.Action.UPDATE);
        var once=new AtomicBoolean();var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&once.compareAndSet(false,true))try{Files.writeString(t.checkout.resolve("file.txt"),"late child data\n");}catch(Exception e){throw new AssertionError(e);}}};
        var result=t.f.service.write(plan,monitor,()->false);assertTrue(once.get(),result.message());assertFalse(result.succeeded());assertEquals("late child data\n",Files.readString(t.checkout.resolve("file.txt")));assertFalse(t.f.service.checkWrite(plan,result.token()).succeeded());
    }
    @Test void aFreshSubmoduleClonePublishesOnlyItsExactStagedRevision()throws Exception {
        var t=new GitSubmodulesTest();t.root=root;t.setup();t.git("submodule","deinit","--","child space");
        GitChangeState.remove(t.f.work.resolve(".git/modules/child space"));
        var result=t.write(t.plan(RepositorySubmodules.Action.UPDATE));assertTrue(result.succeeded(),result.message());
        assertEquals(t.initial,t.f.git(t.checkout,"rev-parse","HEAD").strip());assertEquals("child base\n",Files.readString(t.checkout.resolve("file.txt")));assertFalse(Files.exists(t.checkout.resolve("incoming.txt")));
    }
    @Test void aReusedUninitializedSubmoduleFetchesAMissingStagedRevision()throws Exception {
        var t=new GitSubmodulesTest();t.root=root;t.setup();t.git("submodule","deinit","--","child space");t.targetNext();
        String index=t.git("ls-files","--stage"),head=t.git("rev-parse","HEAD");var plan=t.plan(RepositorySubmodules.Action.UPDATE);
        var result=t.write(plan);assertTrue(result.succeeded(),result.message());assertTrue(t.f.service.checkWrite(plan,result.token()).succeeded());
        assertEquals(t.next,t.f.git(t.checkout,"rev-parse","HEAD").strip());assertEquals("incoming\n",Files.readString(t.checkout.resolve("incoming.txt")));assertEquals(index,t.git("ls-files","--stage"));assertEquals(head,t.git("rev-parse","HEAD"));
    }
    @Test void initVerifiesOnlyItsPublishedAdministrationInALargeExistingDirectory()throws Exception {
        var f=new GitNetworkTest();f.root=root;f.fixture();Path target=Files.createDirectory(root.resolve("existing"));
        for(int i=0;i<10001;i++)Files.createFile(target.resolve("keep-"+i));
        var request=new RepositoryNetwork.Creation(RepositoryNetwork.CreationKind.INIT,target.toUri().toString(),"","fresh",false);
        var result=f.service.write(request,RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());
        Files.writeString(target.resolve("keep-1"),"later user data\n");assertTrue(f.service.checkWrite(request,result.token()).succeeded());assertEquals("later user data\n",Files.readString(target.resolve("keep-1")));
    }
    @Test void lfsTrackingRetainsALateAttributesFileAndAllowsANewReview()throws Exception {
        var t=new GitLfsTest();t.root=root;t.setup();t.lfs();var plan=t.plan(RepositoryLfs.Action.TRACK,"*.bin");
        var once=new AtomicBoolean();var monitor=new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase phase){if(phase==RepositoryOperation.Phase.PUBLISHING&&once.compareAndSet(false,true))try{Files.writeString(t.f.work.resolve(".gitattributes"),"*.md text eol=lf\n");}catch(Exception e){throw new AssertionError(e);}}};
        var result=t.f.service.write(plan,monitor,()->false);assertTrue(once.get(),result.message());assertFalse(result.succeeded());assertEquals("*.md text eol=lf\n",Files.readString(t.f.work.resolve(".gitattributes")));assertFalse(t.f.service.checkWrite(plan,result.token()).succeeded());
        assertFalse(Files.exists(t.f.work.resolve(".git/tuink/checkout-pending")),"A purely private refused edit needs a new Review, not manual native-state recovery");
        result=t.write(t.plan(RepositoryLfs.Action.TRACK,"*.bin"));assertTrue(result.succeeded(),result.message());assertTrue(Files.readString(t.f.work.resolve(".gitattributes")).startsWith("*.md text eol=lf\n"));
    }
    private static boolean isText(Path path,String text){try{return Files.isRegularFile(path)&&Files.readString(path).equals(text);}catch(Exception ignored){return false;}}
}
