package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryWorktrees.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitWorktreesTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture()throws Exception {f=new GitNetworkTest();f.root=root;f.fixture();}
    String git(String... args)throws Exception{return f.git(f.work,args);}
    Catalog catalog(){var r=f.service.worktrees(f.context(),()->false);return assertInstanceOf(CatalogReady.class,r,r.toString()).catalog();}
    Spec spec(Action action,Entry entry,Path path,String source,String branch){return new Spec(catalog(),action,entry,path==null?"":path.toUri().toString(),source,branch,"");}
    Plan plan(Spec spec){var r=f.service.prepareWorktree(spec,()->false);return assertInstanceOf(PlanReady.class,r,r.toString()).plan();}
    RepositoryWrite.Result write(Plan p){return f.service.write(p,RepositoryOperation.Monitor.NONE,()->false);}
    Entry entry(Path path){return catalog().entries().stream().filter(e->Path.of(java.net.URI.create(e.directory())).equals(path)).findFirst().orElseThrow();}
    Entry create(Path target,String branch){var r=write(plan(spec(Action.CREATE,null,target,"HEAD",branch)));assertTrue(r.succeeded(),r.message());return entry(target);}
    @Test void createFromPinnedCommitKeepsOriginalHeadIndexWorkingFileAndUnrelatedRefs()throws Exception {
        String head=git("rev-parse","HEAD").strip();Files.writeString(f.work.resolve("file.txt"),"staged\n");git("add","file.txt");Files.writeString(f.work.resolve("file.txt"),"working\n");byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));Path target=root.resolve("new tree");var e=create(target,"feature");
        assertEquals(head,e.objectId());assertEquals("refs/heads/feature",e.branch());assertEquals("base\n",Files.readString(target.resolve("file.txt")));assertEquals(head,git("rev-parse","HEAD").strip());assertEquals("working\n",Files.readString(f.work.resolve("file.txt")));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals(head,git("rev-parse","origin/main").strip());
    }
    @Test void existingBranchCanBeOpenedOnlyOnceAndOccupiedOrNonemptyTargetsArePreserved()throws Exception {
        git("branch","side");Path target=root.resolve("side");assertTrue(write(plan(spec(Action.CREATE,null,target,"side",""))).succeeded());
        assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.CREATE,null,root.resolve("duplicate"),"side",""),()->false));
        Path occupied=Files.createDirectory(root.resolve("occupied"));Files.writeString(occupied.resolve("keep"),"kept");assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.CREATE,null,occupied,"HEAD","fresh"),()->false));assertEquals("kept",Files.readString(occupied.resolve("keep")));assertFalse(Files.exists(root.resolve("duplicate")));
    }
    @Test void lockUnlockMoveAndRemoveRetainTheBranchAndSharedObjects()throws Exception {
        Path a=root.resolve("side"),b=root.resolve("moved side");var e=create(a,"side");String head=e.objectId();
        var lock=new Spec(catalog(),Action.LOCK,e,"","","","Portable\nreason");assertTrue(write(plan(lock)).succeeded());assertTrue(entry(a).locked());assertEquals("Portable\nreason",entry(a).lockReason());
        assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.MOVE,entry(a),b,"",""),()->false));
        assertTrue(write(plan(spec(Action.UNLOCK,entry(a),null,"",""))).succeeded());var move=plan(spec(Action.MOVE,entry(a),b,"",""));var moved=write(move);assertTrue(moved.succeeded(),moved.message());assertFalse(Files.exists(a));assertEquals("base\n",Files.readString(b.resolve("file.txt")));assertTrue(f.service.checkWrite(move,moved.token()).succeeded());
        var removed=write(plan(spec(Action.REMOVE,entry(b),null,"","")));assertTrue(removed.succeeded(),removed.message());assertFalse(Files.exists(b));assertEquals(head,git("rev-parse","side").strip());assertEquals("base\n",git("show","side:file.txt"));
    }
    @Test void dirtyUntrackedIgnoredAndLateFilesRefuseRemovalWithoutLosingBytes()throws Exception {
        Path target=root.resolve("side");create(target,"side");var p=plan(spec(Action.REMOVE,entry(target),null,"",""));Files.writeString(target.resolve("late.txt"),"late");assertFalse(write(p).succeeded());assertEquals("late",Files.readString(target.resolve("late.txt")));
        assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.REMOVE,entry(target),null,"",""),()->false));Files.delete(target.resolve("late.txt"));Files.writeString(f.work.resolve(".git/info/exclude"),"ignored.tmp\n");Files.writeString(target.resolve("ignored.tmp"),"ignored");assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.REMOVE,entry(target),null,"",""),()->false));assertEquals("ignored",Files.readString(target.resolve("ignored.tmp")));Files.delete(target.resolve("ignored.tmp"));Files.writeString(target.resolve("file.txt"),"dirty\n");assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.MOVE,entry(target),root.resolve("move"),"",""),()->false));assertEquals("dirty\n",Files.readString(target.resolve("file.txt")));
    }
    @Test void repairRelocatedLinkedTreeAndPrunePreviewKeepLockedMissingRecords()throws Exception {
        Path a=root.resolve("side"),moved=root.resolve("external move");create(a,"side");Files.move(a,moved);var old=entry(a);assertTrue(old.missing());var repair=write(plan(spec(Action.REPAIR,old,moved,"","")));assertTrue(repair.succeeded(),repair.message());assertFalse(entry(moved).missing());assertEquals("base\n",f.git(moved,"show","HEAD:file.txt"));
        Path locked=root.resolve("locked");create(locked,"locked");assertTrue(write(plan(spec(Action.LOCK,entry(locked),null,"",""))).succeeded());
        for(Path p:List.of(moved,locked))try(var files=Files.walk(p)){for(Path file:files.sorted(Comparator.reverseOrder()).toList())Files.delete(file);}
        var preview=plan(spec(Action.PRUNE,null,null,"",""));assertTrue(preview.details().stream().anyMatch(s->s.contains("Removing worktrees/")),preview.details().toString());assertTrue(entry(moved).missing());assertTrue(entry(locked).locked());var pruned=write(preview);assertTrue(pruned.succeeded(),pruned.message());assertTrue(catalog().entries().stream().noneMatch(e->Path.of(java.net.URI.create(e.directory())).equals(moved)));assertTrue(entry(locked).locked());assertEquals(git("rev-parse","HEAD").strip(),git("rev-parse","side").strip());
    }
    @Test void staleCatalogSourceAndExternalLocksRequireAnotherReview()throws Exception {
        Path target=root.resolve("side");var create=plan(spec(Action.CREATE,null,target,"HEAD","side"));git("tag","external");assertFalse(write(create).succeeded());assertFalse(Files.exists(target));
        create(target,"side");var remove=plan(spec(Action.REMOVE,entry(target),null,"",""));git("worktree","lock","--reason","external",target.toString());assertFalse(write(remove).succeeded());assertTrue(Files.isDirectory(target));assertTrue(entry(target).locked());
    }
    @Test void aLinkedIndexLockPreventsPrepareAndLateRemovalWithoutDeletingTheOtherProcessLock()throws Exception {
        Path target=root.resolve("side");create(target,"side");var spec=spec(Action.REMOVE,entry(target),null,"","");var reviewed=plan(spec);Path admin=Path.of(f.git(target,"rev-parse","--absolute-git-dir").strip()),lock=admin.resolve("index.lock");Files.writeString(lock,"external operation\n");assertInstanceOf(Failure.class,f.service.prepareWorktree(spec,()->false));var result=write(reviewed);assertFalse(result.succeeded());assertEquals("external operation\n",Files.readString(lock));assertEquals("base\n",Files.readString(target.resolve("file.txt")));assertEquals(git("rev-parse","side"),f.git(target,"rev-parse","HEAD"));
    }
    @Test void aRejectedPostCheckoutHookReportsTheActuallyCreatedWorktreeWithoutPretendingToRollBack()throws Exception {
        Path hooks=Files.createDirectory(root.resolve("hooks")),hook=hooks.resolve("post-checkout");Files.writeString(hook,"#!/bin/sh\nprintf '%s\\n' WORKTREE_POST_CHECKOUT_REJECTED >&2\nexit 7\n");assertTrue(hook.toFile().setExecutable(true,true));git("config","core.hooksPath",hooks.toString());String head=git("rev-parse","HEAD").strip();byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));Path target=root.resolve("partly-reported");var reviewed=plan(spec(Action.CREATE,null,target,"HEAD","side"));var result=write(reviewed);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome());assertTrue(result.message().contains("WORKTREE_POST_CHECKOUT_REJECTED"),result.message());assertEquals(head,entry(target).objectId());assertEquals("base\n",Files.readString(target.resolve("file.txt")));assertEquals(head,git("rev-parse","side").strip());assertEquals(head,git("rev-parse","HEAD").strip());assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals(RepositoryStage.Outcome.CHANGED,f.service.checkWrite(reviewed,result.token()).outcome());
    }
    @Test void nulDelimitedPathsAndCancellationDoNotRetargetTheMainWorktree()throws Exception {
        Path target=root.resolve("side\nwith\ttab");var p=plan(spec(Action.CREATE,null,target,"HEAD","side"));var stopped=f.service.write(p,RepositoryOperation.Monitor.NONE,()->true);assertFalse(stopped.succeeded());assertFalse(Files.exists(target));create(target,"side");assertEquals(target,Path.of(java.net.URI.create(entry(target).directory())));assertInstanceOf(Failure.class,f.service.prepareWorktree(spec(Action.REMOVE,entry(f.work),null,"",""),()->false));assertTrue(Files.isDirectory(f.work));
    }
}
