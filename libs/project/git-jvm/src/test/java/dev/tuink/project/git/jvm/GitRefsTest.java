package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import static dev.tuink.project.git.RepositoryRefs.Action.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitRefsTest {
    @TempDir Path directory;
    Path root;
    GitCliRepositoryService service;
    @BeforeEach void setup() throws Exception {
        root=Files.createDirectory(directory.resolve("repo"));Path home=Files.createDirectory(directory.resolve("home"));
        var env=new HashMap<>(System.getenv());env.put("HOME",home.toString());env.put("GIT_CONFIG_NOSYSTEM","1");env.put("XDG_CONFIG_HOME",home.toString());
        service=new GitCliRepositoryService("git",env,Duration.ofSeconds(15),4*1024*1024,65536,5000);
        git("init","-b","main");git("config","user.name","Fixture");git("config","user.email","fixture@example.invalid");
        git("config","commit.gpgsign","false");git("config","tag.gpgsign","false");
        Files.writeString(root.resolve("code.txt"),"base\n");git("add",".");git("commit","-m","BASE");
    }
    private RepositorySnapshot snapshot() {return assertInstanceOf(RepositoryService.Ready.class,service.status(root.toUri().toString(),()->false)).snapshot();}
    private RepositoryRefs.Preview preview(String ref) throws Exception {
        var s=snapshot();String oid=git("rev-parse",ref).strip(),commit=git("rev-parse",ref+"^{commit}").strip();
        return assertInstanceOf(RepositoryRefs.Ready.class,service.refPreview(new RepositoryRefs.Target(s.location(),s.head(),ref.equals("HEAD")?"":ref,oid,commit),()->false)).preview();
    }
    private RepositoryRefs.Change change(RepositoryRefs.Preview p,RepositoryRefs.Action a,String name) {return new RepositoryRefs.Change(p,a,name,null,false,"",false,false);}
    private RepositoryWrite.Result write(RepositoryRefs.Change r) {return service.write(r,RepositoryOperation.Monitor.NONE,()->false);}
    @Test void createsFromExactCommitWithoutSwitchingAndPreservesIndexAndDisk() throws Exception {
        var p=preview("HEAD");String head=git("rev-parse","HEAD");
        Files.writeString(root.resolve("code.txt"),"staged\n");git("add",".");Files.writeString(root.resolve("code.txt"),"working\n");
        var r=write(change(p,NEW_BRANCH,"feature/α"));assertTrue(r.succeeded(),r.message());
        assertEquals(head,git("rev-parse","feature/α"));assertEquals("main",git("branch","--show-current").strip());
        assertEquals("staged\n",git("show",":code.txt"));assertEquals("working\n",Files.readString(root.resolve("code.txt")));
    }
    @Test void renameMovesConfigurationAndRejectsDuplicateAndCurrentBranches() throws Exception {
        git("branch","topic");git("config","branch.topic.description","retained description");
        String originalReflog=Files.readString(root.resolve(".git/logs/refs/heads/topic"));
        var r=write(change(preview("refs/heads/topic"),RENAME,"renamed"));assertTrue(r.succeeded(),r.message());
        assertEquals(git("rev-parse","HEAD"),git("rev-parse","renamed"));assertEquals("retained description",git("config","branch.renamed.description").strip());
        assertTrue(Files.readString(root.resolve(".git/logs/refs/heads/renamed")).startsWith(originalReflog));
        assertNotEquals(0,run("show-ref","--verify","refs/heads/topic").exitCode());
        assertFalse(write(change(preview("refs/heads/renamed"),RENAME,"main")).succeeded());
        assertFalse(write(change(preview("refs/heads/main"),RENAME,"current")).succeeded());
        assertEquals("main",git("branch","--show-current").strip());
    }
    @Test void mergedDeleteAndExplicitForceDeleteLeaveOtherRefsUntouched() throws Exception {
        git("branch","merged");assertTrue(write(change(preview("refs/heads/merged"),DELETE_BRANCH,"")).succeeded());
        git("switch","-c","unmerged");Files.writeString(root.resolve("extra.txt"),"extra\n");git("add",".");git("commit","-m","unmerged");git("switch","main");
        var p=preview("refs/heads/unmerged");assertFalse(p.merged());
        assertFalse(write(change(p,DELETE_BRANCH,"")).succeeded());
        assertTrue(write(new RepositoryRefs.Change(p,DELETE_BRANCH,"",null,false,"",true,false)).succeeded());
        assertEquals("main",git("branch","--show-current").strip());assertEquals("base\n",Files.readString(root.resolve("code.txt")));
    }
    @Test void movedRefAndForeignConfigLockAreRefusedBeforeAnyMutation() throws Exception {
        git("branch","topic");var p=preview("refs/heads/topic");
        git("commit","--allow-empty","-m","second");git("branch","-f","topic","HEAD");
        String actual=git("rev-parse","topic");var r=write(change(p,DELETE_BRANCH,""));assertFalse(r.succeeded());assertEquals(actual,git("rev-parse","topic"));
        p=preview("refs/heads/topic");Files.writeString(root.resolve(".git/config.lock"),"foreign");
        r=write(change(p,RENAME,"new"));assertFalse(r.succeeded());assertEquals(actual,git("rev-parse","topic"));
        assertEquals("foreign",Files.readString(root.resolve(".git/config.lock")));
    }
    @Test void invalidNamesAndMovedConfigPreserveAllOriginalState() throws Exception {
        var p=preview("HEAD");
        for(String name:List.of("-bad","bad..name","bad lock.lock","a:b","HEAD"))assertFalse(write(change(p,NEW_BRANCH,name)).succeeded(),name);
        git("config","branch.main.description","external");assertFalse(write(change(p,NEW_BRANCH,"stale")).succeeded());
        assertEquals("main",git("branch","--show-current").strip());assertEquals("base\n",git("show",":code.txt"));
    }
    @Test void linkedWorktreeBranchCannotBeRenamedDeletedOrSwitchedTo() throws Exception {
        Path worktree=directory.resolve("linked");git("worktree","add","-b","occupied",worktree.toString());
        var p=preview("refs/heads/occupied");assertEquals(worktree.toString(),p.worktree());
        for(var a:List.of(RENAME,DELETE_BRANCH,SWITCH))assertFalse(write(change(p,a,"other")).succeeded(),a.name());
        assertEquals("main",git("branch","--show-current").strip());assertTrue(Files.exists(worktree.resolve("code.txt")));
    }
    @Test void replacingAWorktreeIndirectionRevokesSwitchWithoutWritingIntoTheOtherWorktree() throws Exception {
        Path linked=directory.resolve("linked"),other=directory.resolve("other");
        git("branch","free");git("worktree","add","-b","linked",linked.toString());git("worktree","add","-b","other",other.toString());
        var s=assertInstanceOf(RepositoryService.Ready.class,service.status(linked.toUri().toString(),()->false)).snapshot();
        String oid=git("rev-parse","free").strip();
        var target=new RepositoryRefs.Target(s.location(),s.head(),"refs/heads/free",oid,oid);
        var p=assertInstanceOf(RepositoryRefs.Ready.class,service.refPreview(target,()->false)).preview();
        byte[] original=Files.readAllBytes(linked.resolve(".git"));
        try {
            Files.write(linked.resolve(".git"),Files.readAllBytes(other.resolve(".git")));
            assertFalse(write(change(p,SWITCH,"")).succeeded());
            assertEquals("other",fixture(other,"branch","--show-current").strip());assertEquals("base\n",Files.readString(other.resolve("code.txt")));
        }finally{Files.write(linked.resolve(".git"),original);}
        assertEquals("linked",fixture(linked,"branch","--show-current").strip());assertEquals(oid,git("rev-parse","free").strip());
    }
    @Test void trackingSetClearAndCreationOnlyChangeLocalConfigAndRefs() throws Exception {
        git("remote","add","origin",directory.resolve("server.git").toString());git("update-ref","refs/remotes/origin/main","HEAD");
        var remote=preview("refs/remotes/origin/main");
        var r=write(change(remote,TRACK,"tracking"));assertTrue(r.succeeded(),r.message());
        assertEquals(git("rev-parse","HEAD"),git("rev-parse","tracking"));assertEquals("origin",git("config","branch.tracking.remote").strip());
        assertEquals("refs/heads/main",git("config","branch.tracking.merge").strip());
        var main=preview("refs/heads/main");r=write(new RepositoryRefs.Change(main,UPSTREAM,"",remote.target(),false,"",false,false));assertTrue(r.succeeded(),r.message());
        assertEquals("refs/remotes/origin/main",git("rev-parse","--symbolic-full-name","main@{u}").strip());
        assertTrue(write(change(preview("refs/heads/main"),CLEAR_UPSTREAM,"")).succeeded());
        assertNotEquals(0,run("config","--get","branch.main.remote").exitCode());assertFalse(Files.exists(directory.resolve("server.git")));
    }
    @Test void disappearingOrMovingRemoteRevokesTrackingChoice() throws Exception {
        git("remote","add","origin",directory.resolve("server.git").toString());git("update-ref","refs/remotes/origin/main","HEAD");
        var remote=preview("refs/remotes/origin/main");git("update-ref","-d","refs/remotes/origin/main");
        assertFalse(write(change(remote,TRACK,"tracking")).succeeded());assertNotEquals(0,run("show-ref","--verify","refs/heads/tracking").exitCode());
    }
    @Test void trackingUsesFetchedRefsFromABareRemoteAndTwoClonesWithoutChangingTheServer() throws Exception {
        Path server=directory.resolve("server.git"),peer=directory.resolve("peer");
        git("clone","--bare",root.toString(),server.toString());git("clone",server.toString(),peer.toString());
        git("remote","add","origin",server.toString());git("fetch","origin");var remote=preview("refs/remotes/origin/main");
        assertTrue(write(change(remote,TRACK,"tracking")).succeeded());assertEquals(remote.target().objectId(),git("rev-parse","tracking").strip());
        fixture(peer,"commit","--allow-empty","-m","PEER");fixture(peer,"push","origin","main");String serverHead=fixture(server,"rev-parse","HEAD");
        git("fetch","origin");assertFalse(write(change(remote,TRACK,"stale")).succeeded());
        var main=preview("refs/heads/main");var moved=preview("refs/remotes/origin/main");
        assertTrue(write(new RepositoryRefs.Change(main,UPSTREAM,"",moved.target(),false,"",false,false)).succeeded());
        assertEquals(serverHead,fixture(server,"rev-parse","HEAD"));assertEquals("origin",git("config","branch.main.remote").strip());
        assertEquals("refs/heads/main",git("config","branch.main.merge").strip());assertEquals(remote.target().objectId(),git("rev-parse","tracking").strip());
    }
    @Test void switchUpdatesFilesAndPreservesLocalChangesOrReportsNativeRefusal() throws Exception {
        git("switch","-c","other");Files.writeString(root.resolve("code.txt"),"other\n");Files.writeString(root.resolve("new.txt"),"new\n");git("add",".");git("commit","-m","OTHER");git("switch","main");
        var p=preview("refs/heads/other");Files.writeString(root.resolve("code.txt"),"local\n");
        var r=write(change(p,SWITCH,""));assertFalse(r.succeeded(),r.message());assertEquals("main",git("branch","--show-current").strip());assertEquals("local\n",Files.readString(root.resolve("code.txt")));
        Files.writeString(root.resolve("code.txt"),"base\n");r=write(change(p,SWITCH,""));assertTrue(r.succeeded(),r.message());
        assertEquals("other\n",Files.readString(root.resolve("code.txt")));assertEquals("new\n",Files.readString(root.resolve("new.txt")));
        assertEquals("other",git("branch","--show-current").strip());assertEquals("other\n",git("show",":code.txt"));
        assertTrue(write(change(preview("refs/heads/main"),SWITCH,"")).succeeded());assertFalse(Files.exists(root.resolve("new.txt")));
    }
    @Test void optionalSwitchAfterCreationUsesExactOid() throws Exception {
        var p=preview("HEAD");var r=write(new RepositoryRefs.Change(p,NEW_BRANCH,"new",null,false,"",false,true));
        assertTrue(r.succeeded(),r.message());assertEquals("new",git("branch","--show-current").strip());assertEquals(p.target().commitId(),git("rev-parse","HEAD").strip());
    }
    @Test void changedIndexRevokesSwitchAndAnUnboundOidWorksFromDetachedHead() throws Exception {
        git("branch","other");var p=preview("refs/heads/other");
        Files.writeString(root.resolve("code.txt"),"staged\n");git("add",".");var r=write(change(p,SWITCH,""));
        assertFalse(r.succeeded());assertTrue(r.message().contains("Index changed"),r.message());assertEquals("main",git("branch","--show-current").strip());assertEquals("staged\n",git("show",":code.txt"));
        git("reset","--hard","HEAD");git("switch","--detach","HEAD");p=preview("HEAD");
        assertTrue(write(change(p,NEW_BRANCH,"from-detached")).succeeded());assertEquals("",git("branch","--show-current").strip());
        assertTrue(write(change(preview("refs/heads/other"),SWITCH,"")).succeeded());
    }
    @Test void lightweightAndAnnotatedTagsPinObjectTypeAndLocalDeletionPreservesRemote() throws Exception {
        var p=preview("HEAD");assertTrue(write(change(p,CREATE_TAG,"v-light")).succeeded());
        var r=write(new RepositoryRefs.Change(p,CREATE_TAG,"v-annotated",null,true,"Release α\n\nNotes\n",false,false));assertTrue(r.succeeded(),r.message());
        assertEquals("commit",git("cat-file","-t","v-light").strip());assertEquals("tag",git("cat-file","-t","v-annotated").strip());
        var annotation=preview("refs/tags/v-annotated");assertTrue(annotation.tagMessage().contains("Release α\n\nNotes"));assertEquals(p.target().commitId(),annotation.target().commitId());
        assertFalse(write(change(p,CREATE_TAG,"v-light")).succeeded());
        git("clone","--bare",root.toString(),directory.resolve("server.git").toString());
        assertTrue(write(change(annotation,DELETE_TAG,"")).succeeded());
        var remote=new ProcessBuilder("git","--git-dir="+directory.resolve("server.git"),"show-ref","--verify","refs/tags/v-annotated").start();assertTrue(remote.waitFor(5,TimeUnit.SECONDS));assertEquals(0,remote.exitValue());
    }
    @Test void tagMovedAfterPreparationIsNotDeleted() throws Exception {
        git("tag","release");var p=preview("refs/tags/release");git("commit","--allow-empty","-m","second");git("tag","-f","release");
        var r=write(change(p,DELETE_TAG,""));assertFalse(r.succeeded());assertEquals(git("rev-parse","HEAD"),git("rev-parse","release"));
    }
    @Test void nativeRefTransactionRejectsAMoveBetweenPreflightAndPublication() throws Exception {
        git("branch","topic");String first=git("rev-parse","HEAD").strip();git("commit","--allow-empty","-m","second");String second=git("rev-parse","HEAD").strip();
        var p=preview("refs/heads/topic");Path wrapper=directory.resolve("git-wrapper");
        Files.writeString(wrapper,"#!/bin/sh\ncase \" $* \" in *' update-ref --no-deref --stdin '*) /usr/bin/git --git-dir='"+root.resolve(".git")+"' update-ref refs/heads/topic "+second+" "+first+" || exit 2;; esac\nexec /usr/bin/git \"$@\"\n");wrapper.toFile().setExecutable(true,true);
        var env=new HashMap<>(System.getenv());env.put("GIT_CONFIG_NOSYSTEM","1");
        var wrapped=new GitCliRepositoryService(wrapper.toString(),env,Duration.ofSeconds(15),4*1024*1024,65536,5000);
        var r=wrapped.write(change(p,RENAME,"renamed"),RepositoryOperation.Monitor.NONE,()->false);
        assertFalse(r.succeeded(),r.message());assertEquals(second,git("rev-parse","topic").strip());assertNotEquals(0,run("show-ref","--verify","refs/heads/renamed").exitCode());
        assertEquals("base\n",Files.readString(root.resolve("code.txt")));
    }
    @Test void annotatedTagsDoNotDisableConfiguredSigningAndLightweightRemainsExplicit() throws Exception {
        Path signer=directory.resolve("signer"),called=directory.resolve("signer-called");
        Files.writeString(signer,"#!/bin/sh\nprintf called > '"+called+"'\nexit 1\n");signer.toFile().setExecutable(true,true);
        git("config","gpg.program",signer.toString());git("config","tag.gpgSign","true");var p=preview("HEAD");
        var r=write(new RepositoryRefs.Change(p,CREATE_TAG,"signed",null,true,"Annotation\n",false,false));
        assertFalse(r.succeeded());assertTrue(Files.exists(called));assertNotEquals(0,run("show-ref","--verify","refs/tags/signed").exitCode());
        assertTrue(write(change(p,CREATE_TAG,"unsigned-lightweight")).succeeded());assertEquals("commit",git("cat-file","-t","unsigned-lightweight").strip());
    }
    @Test void symbolicRefRaceCannotDeleteTheBranchToWhichAnAliasWasRetargeted() throws Exception {
        git("branch","topic");var p=preview("refs/heads/topic");String main=git("rev-parse","main");
        Path wrapper=directory.resolve("git-symbolic-race");
        Files.writeString(wrapper,"#!/bin/sh\ncase \" $* \" in *' update-ref --no-deref --stdin '*) /usr/bin/git --git-dir='"+root.resolve(".git")+"' symbolic-ref refs/heads/topic refs/heads/main || exit 2;; esac\nexec /usr/bin/git \"$@\"\n");wrapper.toFile().setExecutable(true,true);
        var env=new HashMap<>(System.getenv());env.put("GIT_CONFIG_NOSYSTEM","1");
        var wrapped=new GitCliRepositoryService(wrapper.toString(),env,Duration.ofSeconds(15),4*1024*1024,65536,5000);
        var result=wrapped.write(change(p,DELETE_BRANCH,""),RepositoryOperation.Monitor.NONE,()->false);
        assertNotEquals(RepositoryStage.Outcome.UNKNOWN,result.outcome(),result.message());
        assertEquals(main,git("rev-parse","main"));assertEquals("main",git("branch","--show-current").strip());assertEquals("base\n",Files.readString(root.resolve("code.txt")));
    }
    @Test void git231KeepsBaseFeaturesButReportsTheRequiredRefVersionBeforeWriting() throws Exception {
        var p=preview("HEAD");Path wrapper=directory.resolve("git-231");
        Files.writeString(wrapper,"#!/bin/sh\ncase \" $* \" in *' --version '*|*' version '*) printf 'git version 2.31.9\\n'; exit 0;; esac\nexec /usr/bin/git \"$@\"\n");wrapper.toFile().setExecutable(true,true);
        var env=new HashMap<>(System.getenv());env.put("GIT_CONFIG_NOSYSTEM","1");
        var older=new GitCliRepositoryService(wrapper.toString(),env,Duration.ofSeconds(15),4*1024*1024,65536,5000);
        assertInstanceOf(RepositoryService.Ready.class,older.status(root.toUri().toString(),()->false));
        var failure=assertInstanceOf(RepositoryRefs.Failure.class,older.refPreview(p.target(),()->false));
        assertEquals(RepositoryService.Problem.UNSUPPORTED_GIT,failure.problem());assertTrue(failure.message().contains("2.36"));
        var capabilities=assertInstanceOf(RepositoryCapabilities.Ready.class,older.capabilities(root.toUri().toString(),()->false)).snapshot();
        assertTrue(capabilities.supported(),capabilities.version());
        assertTrue(capabilities.operations().stream().noneMatch(s->s.startsWith("Local branches")),capabilities.operations().toString());
        assertFalse(older.write(change(p,NEW_BRANCH,"blocked"),RepositoryOperation.Monitor.NONE,()->false).succeeded());assertEquals("main",git("branch","--show-current").strip());
        assertNotEquals(0,run("show-ref","--verify","refs/heads/blocked").exitCode());
    }
    private record Output(int exitCode,String text) {}
    private Output run(String... arguments) throws Exception {
        var cmd=new ArrayList<>(List.of("git","-c","core.hooksPath="+root.resolve("no-hooks")));cmd.addAll(List.of(arguments));
        var p=new ProcessBuilder(cmd).directory(root.toFile()).redirectErrorStream(true).start();String text=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10,TimeUnit.SECONDS));return new Output(p.exitValue(),text);
    }
    private String git(String... args) throws Exception {var result=run(args);assertEquals(0,result.exitCode(),result.text());return result.text();}
    private String fixture(Path folder,String... args) throws Exception {
        var cmd=new ArrayList<>(List.of("git","-c","user.name=Peer","-c","user.email=peer@example.invalid","-c","commit.gpgsign=false","-c","core.hooksPath="+root.resolve("no-hooks")));cmd.addAll(List.of(args));
        var p=new ProcessBuilder(cmd).directory(folder.toFile()).redirectErrorStream(true).start();String text=new String(p.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(p.waitFor(10,TimeUnit.SECONDS));assertEquals(0,p.exitValue(),text);return text;
    }
}
