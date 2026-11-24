package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import static org.junit.jupiter.api.Assertions.*;

class GitHistoryActionsTest {
    @TempDir Path root;
    GitCliRepositoryService service;
    @BeforeEach void repository()throws Exception {
        git("init","-b","main");git("config","core.autocrlf","false");git("config","user.name","Fixture");git("config","user.email","fixture@example.invalid");
        Files.writeString(root.resolve("file.txt"),"one\ntwo\n");Files.writeString(root.resolve("other.txt"),"other\n");git("add",".");git("commit","-m","BASE\n\nlong body α");
        var env=new HashMap<>(System.getenv());env.put("GIT_CONFIG_NOSYSTEM","1");env.put("GIT_CONFIG_GLOBAL",root.resolve("no-config").toString());
        service=new GitCliRepositoryService("git",env,Duration.ofSeconds(20),8*1024*1024,65536,5000);
    }
    RepositorySnapshot state(){return assertInstanceOf(RepositoryService.Ready.class,service.status(root.toUri().toString(),()->false)).snapshot();}
    RepositoryBranches.Request context(){var s=state();return new RepositoryBranches.Request(s.location(),s.head());}
    RepositoryRefs.Target target(String oid,String ref){var s=state();return new RepositoryRefs.Target(s.location(),s.head(),ref,oid,oid);}
    RepositoryCommit.Preview preview(){return assertInstanceOf(RepositoryCommit.Ready.class,service.prepareCommit(root.toUri().toString(),()->false)).preview();}
    RepositoryWrite.Result write(RepositoryCommit.Request request){return service.write(request,RepositoryOperation.Monitor.NONE,()->false);}
    @Test void detailsExposeRootParentsPeopleFullMessageAndAnnotatedTagWithoutMutations()throws Exception {
        String oid=git("rev-parse","HEAD").strip();git("tag","-a","v1","-m","release notes");
        var s=state();String tag=git("rev-parse","v1").strip();var index=Files.readAllBytes(root.resolve(".git/index"));
        var result=assertInstanceOf(RepositoryInspect.DetailsReady.class,service.details(new RepositoryRefs.Target(s.location(),s.head(),"refs/tags/v1",tag,oid),()->false)).details();
        assertEquals(List.of(),result.parents());assertEquals("Fixture",result.author().name());assertEquals("fixture@example.invalid",result.committer().email());
        assertTrue(result.message().contains("long body α"));assertEquals("Unsigned",result.signature());assertTrue(result.refs().contains("refs/tags/v1 (annotated)"));
        assertEquals(git("rev-parse","HEAD^{tree}").strip(),result.tree());assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
    }
    @Test void treeComparisonsReverseAddsDeletesAndRenamesAndPreserveWorkingFiles()throws Exception {
        String before=git("rev-parse","HEAD").strip();git("mv","file.txt","renamed.txt");Files.writeString(root.resolve("added.txt"),"added\n");git("rm","other.txt");git("add",".");git("commit","-m","MOVE");
        String after=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("renamed.txt"),"unsaved disk\n");var index=Files.readAllBytes(root.resolve(".git/index"));
        var forward=assertInstanceOf(RepositoryInspect.TreesReady.class,service.compareTrees(new RepositoryInspect.Compare(context(),before,after),()->false)).trees();
        assertTrue(forward.changes().stream().anyMatch(c->c.kind()==RepositoryBranches.ChangeKind.RENAMED));
        assertTrue(forward.changes().stream().anyMatch(c->c.kind()==RepositoryBranches.ChangeKind.ADDED));
        var reverse=assertInstanceOf(RepositoryInspect.TreesReady.class,service.compareTrees(new RepositoryInspect.Compare(context(),after,before),()->false)).trees();
        var addition=reverse.changes().stream().filter(c->c.path().label().equals("added.txt")).findFirst().orElseThrow();assertEquals(RepositoryBranches.ChangeKind.DELETED,addition.kind());
        assertInstanceOf(RepositoryInspect.FileReady.class,service.compareTreeFile(new RepositoryInspect.TreeFile(reverse,addition),()->false));
        assertEquals("unsaved disk\n",Files.readString(root.resolve("renamed.txt")));assertArrayEquals(index,Files.readAllBytes(root.resolve(".git/index")));
    }
    @Test void movingAComparedRefRevokesTheOldFileRequest()throws Exception {
        String old=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("file.txt"),"new\n");git("commit","-am","NEXT");git("branch","selected");
        var trees=assertInstanceOf(RepositoryInspect.TreesReady.class,service.compareTrees(new RepositoryInspect.Compare(context(),old,"selected"),()->false)).trees();
        git("update-ref","refs/heads/selected",old);assertInstanceOf(RepositoryInspect.Failure.class,service.compareTreeFile(new RepositoryInspect.TreeFile(trees,trees.changes().getFirst()),()->false));
    }
    @ParameterizedTest @EnumSource(value=RepositoryCommit.Mode.class,names={"AMEND_MESSAGE","AMEND_STAGED"})
    void amendUsesTheShownHeadAndPreservesItsParents(RepositoryCommit.Mode mode)throws Exception {
        String before=git("rev-parse","HEAD").strip(),tree=git("rev-parse","HEAD^{tree}").strip();
        Files.writeString(root.resolve("other.txt"),"staged other\n");git("add","other.txt");Files.writeString(root.resolve("file.txt"),"working only\n");byte[] index=gitBytes("ls-files","--stage","-z");
        var result=write(new RepositoryCommit.Request(preview(),"AMENDED\n\nbody\n",mode,null));assertTrue(result.succeeded(),result.message());
        assertNotEquals(before,git("rev-parse","HEAD").strip());assertEquals("",git("show","-s","--format=%P").strip());assertEquals("AMENDED",git("show","-s","--format=%s").strip());
        assertEquals("working only\n",Files.readString(root.resolve("file.txt")));
        if(mode==RepositoryCommit.Mode.AMEND_MESSAGE){assertEquals(tree,git("rev-parse","HEAD^{tree}").strip());assertArrayEquals(index,gitBytes("ls-files","--stage","-z"));}
        else {assertEquals("staged other\n",git("show","HEAD:other.txt"));assertEquals("",git("diff","--cached","--name-only"));}
    }
    @Test void messageOnlyAmendWorksWithoutStagedChanges()throws Exception {
        var result=write(new RepositoryCommit.Request(preview(),"NEW MESSAGE\n",RepositoryCommit.Mode.AMEND_MESSAGE,null));assertTrue(result.succeeded(),result.message());
        assertEquals("NEW MESSAGE",git("show","-s","--format=%s").strip());
        var rejected=write(new RepositoryCommit.Request(preview(),"no staged\n",RepositoryCommit.Mode.AMEND_STAGED,null));assertFalse(rejected.succeeded());
    }
    @Test void amendPreservesBothMergeParents()throws Exception {
        git("switch","-c","topic");Files.writeString(root.resolve("topic.txt"),"topic\n");git("add",".");git("commit","-m","TOPIC");git("switch","main");
        Files.writeString(root.resolve("main.txt"),"main\n");git("add",".");git("commit","-m","MAIN");git("merge","--no-ff","topic","-m","MERGE");
        String parents=git("show","-s","--format=%P");var details=assertInstanceOf(RepositoryInspect.DetailsReady.class,service.details(target(git("rev-parse","HEAD").strip(),""),()->false)).details();assertEquals(2,details.parents().size());
        assertTrue(write(new RepositoryCommit.Request(preview(),"AMENDED MERGE\n",RepositoryCommit.Mode.AMEND_MESSAGE,null)).succeeded());assertEquals(parents,git("show","-s","--format=%P"));
    }
    @Test void staleAmendAndRefusedHookCannotBecomeSuccess()throws Exception {
        var request=new RepositoryCommit.Request(preview(),"draft\n",RepositoryCommit.Mode.AMEND_MESSAGE,null);git("commit","--allow-empty","-m","external");
        String head=git("rev-parse","HEAD");assertFalse(write(request).succeeded());assertEquals(head,git("rev-parse","HEAD"));
        Path hook=root.resolve(".git/hooks/commit-msg");Files.writeString(hook,"#!/bin/sh\nexit 7\n");Assumptions.assumeTrue(hook.toFile().setExecutable(true));
        var refused=write(new RepositoryCommit.Request(preview(),"draft remains\n",RepositoryCommit.Mode.AMEND_MESSAGE,null));assertFalse(refused.succeeded());assertEquals(head,git("rev-parse","HEAD"));
    }
    @Test void aMessageOnlyHookCannotSmuggleStagedContentIntoTheAmendedTree()throws Exception {
        Files.writeString(root.resolve("other.txt"),"staged\n");git("add","other.txt");byte[] index=gitBytes("ls-files","--stage","-z");String head=git("rev-parse","HEAD");
        Path hook=root.resolve(".git/hooks/pre-commit");Files.writeString(hook,"#!/bin/sh\ngit add other.txt\n");Assumptions.assumeTrue(hook.toFile().setExecutable(true));
        var result=write(new RepositoryCommit.Request(preview(),"message only\n",RepositoryCommit.Mode.AMEND_MESSAGE,null));assertFalse(result.succeeded(),result.message());
        assertEquals(head,git("rev-parse","HEAD"));assertArrayEquals(index,gitBytes("ls-files","--stage","-z"));
    }
    @Test void fixupUsesTheSelectedTargetAndTheActualStagedComposition()throws Exception {
        String oid=git("rev-parse","HEAD").strip();var target=target(oid,"refs/heads/main");Files.writeString(root.resolve("file.txt"),"staged fix\n");git("add","file.txt");Files.writeString(root.resolve("file.txt"),"working only\n");
        var result=write(new RepositoryCommit.Request(preview(),"fixup\n",RepositoryCommit.Mode.FIXUP,target));assertTrue(result.succeeded(),result.message());
        assertEquals("fixup! BASE",git("show","-s","--format=%s").strip());assertEquals(oid,git("show","-s","--format=%P").strip());assertEquals("staged fix\n",git("show","HEAD:file.txt"));assertEquals("working only\n",Files.readString(root.resolve("file.txt")));
    }
    @Test void aMovedFixupTargetAndEmptyIndexAreRefused()throws Exception {
        String oid=git("rev-parse","HEAD").strip();git("branch","target");var target=target(oid,"refs/heads/target");
        assertFalse(write(new RepositoryCommit.Request(preview(),"fixup\n",RepositoryCommit.Mode.FIXUP,target)).succeeded());
        Files.writeString(root.resolve("file.txt"),"second\n");git("commit","-am","SECOND");target=target(oid,"refs/heads/target");Files.writeString(root.resolve("file.txt"),"staged\n");git("add","file.txt");var request=new RepositoryCommit.Request(preview(),"fixup\n",RepositoryCommit.Mode.FIXUP,target);
        git("update-ref","refs/heads/target",git("rev-parse","HEAD").strip());String head=git("rev-parse","HEAD");assertFalse(write(request).succeeded());assertEquals(head,git("rev-parse","HEAD"));
    }
    @Test void blameMapsOnlyEqualLinesAndMarksInsertedOrChangedTextUncommitted()throws Exception {
        String oid=git("rev-parse","HEAD").strip();var request=new RepositoryInspect.BlameRequest(context(),new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),List.of("one","inserted","two",""),42);
        var result=assertInstanceOf(RepositoryInspect.BlameReady.class,service.blame(request,()->false)).blame();
        assertEquals(4,result.lines().size());assertEquals(oid,result.lines().get(0).objectId());assertFalse(result.lines().get(1).committed());assertEquals(oid,result.lines().get(2).objectId());assertEquals(1,result.lines().get(2).originalLine());
        assertEquals("one\ntwo\n",Files.readString(root.resolve("file.txt")));
    }
    @Test void blameFollowsRenamesAndRejectsOldContextAndUnsupportedContent()throws Exception {
        String original=git("rev-parse","HEAD").strip();git("mv","file.txt","renamed.txt");git("commit","-m","RENAME");
        var request=new RepositoryInspect.BlameRequest(context(),new GitPath("renamed.txt".getBytes(StandardCharsets.UTF_8)),List.of("one","two"),0);
        var blame=assertInstanceOf(RepositoryInspect.BlameReady.class,service.blame(request,()->false)).blame();assertEquals(original,blame.lines().getFirst().objectId());assertEquals("file.txt",blame.lines().getFirst().path().label());
        git("commit","--allow-empty","-m","external");assertInstanceOf(RepositoryInspect.Failure.class,service.blame(request,()->false));
        Files.write(root.resolve("renamed.txt"),new byte[]{0,1,2});git("add","renamed.txt");git("commit","-m","BINARY");assertInstanceOf(RepositoryInspect.Failure.class,service.blame(new RepositoryInspect.BlameRequest(context(),request.path(),List.of("binary"),0),()->false));
    }
    @Test void filtersSearchFullMessageHashAuthorDatesAndPathsBeforePagination()throws Exception {
        String first=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("file.txt"),"second\n");git("commit","-am","SECOND");
        var context=context();var filters=new RepositoryHistory.Filters("long body","fixture@example.invalid","2000-01-01","2099-12-31","file.txt");
        var target=new RepositoryHistory.Target(context,null).withFilters(filters);
        var page=assertInstanceOf(RepositoryHistory.PageReady.class,service.history(RepositoryHistory.PageRequest.first(target),()->false)).page();assertEquals(List.of(first),page.commits().stream().map(RepositoryHistory.Commit::objectId).toList());
        var byHash=assertInstanceOf(RepositoryHistory.PageReady.class,service.history(RepositoryHistory.PageRequest.first(target.withFilters(new RepositoryHistory.Filters(first.substring(0,8),"","","",""))),()->false)).page();assertEquals(first,byHash.commits().getFirst().objectId());
        assertInstanceOf(RepositoryHistory.FilesReady.class,service.commitFiles(new RepositoryHistory.CommitRequest(page,page.commits().getFirst()),()->false));
        for(var view:RepositoryFileHistory.View.values()) {
            var fileTarget=new RepositoryFileHistory.Target(context,new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),view).withFilters(filters);
            var result=assertInstanceOf(RepositoryFileHistory.PageReady.class,service.fileHistory(RepositoryFileHistory.PageRequest.first(fileTarget),()->false)).page();
            if(view==RepositoryFileHistory.View.LATEST_LOCAL)assertTrue(result.entries().isEmpty());else assertEquals(first,result.entries().getFirst().commit().objectId());
        }
    }
    @Test void shallowBlameAndMissingObjectsReportLocalBoundaries()throws Exception {
        Files.writeString(root.resolve("file.txt"),"changed\ntwo\n");git("commit","-am","SHALLOW");String head=git("rev-parse","HEAD").strip();Files.writeString(root.resolve(".git/shallow"),head+"\n");
        var path=new GitPath("file.txt".getBytes(StandardCharsets.UTF_8));
        var blame=assertInstanceOf(RepositoryInspect.BlameReady.class,service.blame(new RepositoryInspect.BlameRequest(context(),path,List.of("changed","two",""),0),()->false)).blame();
        assertTrue(blame.lines().getFirst().boundary());assertEquals("",blame.lines().getFirst().previousObject());
        var missing=assertInstanceOf(RepositoryInspect.Failure.class,service.compareTrees(new RepositoryInspect.Compare(context(),"f".repeat(40),head),()->false));assertFalse(missing.message().isBlank());
    }
    @Test void blameCacheMapsNewBuffersAndPreviousRevisionStaysAnImmutableGitVersion()throws Exception {
        String base=git("rev-parse","HEAD").strip();Files.writeString(root.resolve("file.txt"),"changed\ntwo\n");git("commit","-am","CHANGE");
        var request=new RepositoryInspect.BlameRequest(context(),new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),List.of("changed","two",""),1);
        var blame=assertInstanceOf(RepositoryInspect.BlameReady.class,service.blame(request,()->false)).blame();
        assertEquals(base,blame.lines().getFirst().previousObject());
        var previous=assertInstanceOf(RepositoryInspect.VersionReady.class,service.inspectVersion(new RepositoryInspect.VersionRequest(target(base,""),request.path()),()->false)).version();
        assertEquals("one\ntwo\n",String.join("",previous.lines()));
        var newer=new RepositoryInspect.BlameRequest(request.context(),request.path(),List.of("inserted","changed","two",""),2);
        var mapped=assertInstanceOf(RepositoryInspect.BlameReady.class,service.blame(newer,()->false)).blame();
        assertFalse(mapped.lines().getFirst().committed());assertEquals(blame.lines().getFirst(),mapped.lines().get(1));
        assertInstanceOf(RepositoryInspect.Failure.class,service.inspectVersion(new RepositoryInspect.VersionRequest(target(base,""),new GitPath("absent".getBytes(StandardCharsets.UTF_8))),()->false));
    }
    @Test void filteredLimitsAndPaginationNeverAdvertiseAnUnreachableEmptyPage()throws Exception {
        for(int i=0;i<5;i++){Files.writeString(root.resolve("file.txt"),"version "+i+"\n");git("commit","-am","MATCH "+i);}
        service.limits(new RepositoryLimits(100,1048576,3));
        var target=new RepositoryHistory.Target(context(),null).withFilters(new RepositoryHistory.Filters("MATCH","","","",""));
        var first=assertInstanceOf(RepositoryHistory.PageReady.class,service.history(new RepositoryHistory.PageRequest(target,0,1,""),()->false)).page();
        assertEquals(1,first.commits().size());assertTrue(first.hasMore());assertTrue(first.filterLimited());
        var last=assertInstanceOf(RepositoryHistory.PageReady.class,service.history(new RepositoryHistory.PageRequest(target,2,1,first.traversalVersion()),()->false)).page();
        assertEquals(1,last.commits().size());assertFalse(last.hasMore());assertTrue(last.filterLimited());
        var empty=assertInstanceOf(RepositoryHistory.PageReady.class,service.history(new RepositoryHistory.PageRequest(target.withFilters(new RepositoryHistory.Filters("missing","","","","")),0,1,""),()->false)).page();
        assertTrue(empty.commits().isEmpty());assertFalse(empty.hasMore());assertTrue(empty.filterLimited());
        var fileTarget=new RepositoryFileHistory.Target(context(),new GitPath("file.txt".getBytes(StandardCharsets.UTF_8))).withFilters(target.filters());
        var files=assertInstanceOf(RepositoryFileHistory.PageReady.class,service.fileHistory(new RepositoryFileHistory.PageRequest(fileTarget,0,1,""),()->false)).page();
        assertEquals(1,files.entries().size());assertTrue(files.filterLimited());
    }
    String git(String...args)throws Exception{return new String(gitBytes(args),StandardCharsets.UTF_8);}
    byte[] gitBytes(String...args)throws Exception{
        var command=new ArrayList<>(List.of("git","-c","user.name=Fixture","-c","user.email=fixture@example.invalid","-c","commit.gpgsign=false"));command.addAll(List.of(args));
        var builder=new ProcessBuilder(command).directory(root.toFile());builder.environment().keySet().removeIf(n->n.startsWith("GIT_"));builder.environment().put("GIT_CONFIG_NOSYSTEM","1");builder.environment().put("GIT_CONFIG_GLOBAL",root.resolve("no-config").toString());
        var p=builder.start();byte[] out=p.getInputStream().readAllBytes(),error=p.getErrorStream().readAllBytes();assertTrue(p.waitFor(15,TimeUnit.SECONDS));assertEquals(0,p.exitValue(),new String(error,StandardCharsets.UTF_8));return out;
    }
}
