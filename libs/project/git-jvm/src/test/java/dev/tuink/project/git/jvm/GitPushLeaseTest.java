package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryNetwork.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitPushLeaseTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture()throws Exception { f=new GitNetworkTest();f.root=root;f.fixture(); }
    String git(String... args)throws Exception { return f.git(f.work,args); }
    String rewrite()throws Exception {
        Files.writeString(f.work.resolve("file.txt"),"shared\n");git("commit","-am","SHARED");assertTrue(f.write(f.plan(Action.PUSH)).succeeded());String old=f.head(f.work);
        Files.writeString(f.work.resolve("file.txt"),"rewritten\n");git("add","file.txt");git("commit","--amend","-m","REWRITTEN");return old;
    }
    @Test void explicitLeaseReplacesTheReviewedHeadWhileOrdinaryPushStaysNonForce()throws Exception {
        String before=rewrite(),after=f.head(f.work);byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));assertFalse(f.write(f.plan(Action.PUSH)).succeeded());assertEquals(before,f.head(f.bare));
        var p=f.plan(Action.PUSH_LEASE);assertEquals(before,p.updates().getFirst().before());assertTrue(p.commits().contains("Server commits removed from this branch:"));var result=f.write(p);assertTrue(result.succeeded(),result.message());assertEquals(after,f.head(f.bare));assertEquals(after,f.head(f.work));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals("rewritten\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void backgroundFetchDoesNotAdvanceAnOpenPlansExpectedServerOid()throws Exception {
        String before=rewrite(),after=f.head(f.work);var p=f.plan(Action.PUSH_LEASE);f.git(f.other,"fetch","origin");f.git(f.other,"reset","--hard","origin/main");f.serverCommit("other.txt","foreign\n");String foreign=f.head(f.bare);assertTrue(f.write(f.plan(Action.FETCH)).succeeded());assertEquals(foreign,git("rev-parse","origin/main").strip());
        assertEquals(before,p.updates().getFirst().before());byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));var result=f.write(p);assertFalse(result.succeeded());assertEquals(foreign,f.head(f.bare));assertEquals(after,f.head(f.work));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals("rewritten\n",Files.readString(f.work.resolve("file.txt")));
    }
    private static String quote(Path path) { return "'"+path.toString().replace("'","'\\''")+"'"; }
    @Test void nativeLeaseStillRefusesARaceAfterTheApplicationsServerPrecheck()throws Exception {
        String before=rewrite();f.git(f.other,"fetch","origin");f.git(f.other,"switch","-c","competing","origin/main");Files.writeString(f.other.resolve("foreign.txt"),"foreign\n");f.git(f.other,"add",".");f.git(f.other,"commit","-m","FOREIGN");String foreign=f.head(f.other);f.git(f.other,"push","origin","competing");
        Path wrapper=root.resolve("git-race.sh"),arguments=root.resolve("push-arguments.txt");
        Files.writeString(wrapper,"#!/bin/sh\nis_push=no\nfor arg do if [ \"$arg\" = push ]; then is_push=yes; fi; done\nif [ \"$is_push\" = yes ]; then\n  printf '%s\\n' \"$@\" > "+quote(arguments)+"\n  /usr/bin/git --git-dir="+quote(f.bare)+" update-ref refs/heads/main "+foreign+" "+before+" || exit 71\nfi\nexec /usr/bin/git \"$@\"\n");assertTrue(wrapper.toFile().setExecutable(true));
        var proxy=new GitCliRepositoryService(wrapper.toString(),f.env,Duration.ofSeconds(15),8*1024*1024,65536,5000);var p=assertInstanceOf(PlanReady.class,proxy.prepareNetwork(f.selection(Action.PUSH_LEASE,"main","main",false,List.of()),Authentication.NONE,()->false)).plan();String local=f.head(f.work);var result=proxy.networkWrite(p,Authentication.NONE,RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded(),result.message());assertEquals(foreign,f.head(f.bare));assertEquals(local,f.head(f.work));
        var args=Files.readAllLines(arguments);assertTrue(args.contains("--force-with-lease=refs/heads/main:"+before));assertFalse(args.contains("--force"));assertFalse(args.contains("--force-with-lease"));
    }
    @Test void anAbsentServerBranchHasAnExplicitEmptyLeaseAndCannotReplaceALateCreation()throws Exception {
        var p=f.plan(f.selection(Action.PUSH_LEASE,"main","new-branch",false,List.of()));assertEquals("",p.updates().getFirst().before());assertTrue(f.write(p).succeeded());assertEquals(f.head(f.work),f.git(f.bare,"rev-parse","refs/heads/new-branch").strip());
        p=f.plan(f.selection(Action.PUSH_LEASE,"main","racing",false,List.of()));f.serverCommit("new.txt","other commit\n");String foreign=f.head(f.bare);f.git(f.bare,"update-ref","refs/heads/racing",foreign);assertFalse(f.write(p).succeeded());assertEquals(foreign,f.git(f.bare,"rev-parse","refs/heads/racing").strip());
    }
}
