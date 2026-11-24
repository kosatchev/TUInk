package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryPatchTransfer.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.PosixFilePermission;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitPatchTransferTest {
    @TempDir Path root;GitNetworkTest f;
    @BeforeEach void fixture()throws Exception {f=new GitNetworkTest();f.root=root;f.fixture();for(Path p:List.of(f.work,f.other)){f.git(p,"config","user.name","Receiver");f.git(p,"config","user.email","receiver@example.invalid");}}
    String git(String...args)throws Exception{return f.git(f.work,args);}
    RepositoryBranches.Request context(Path dir){var s=assertInstanceOf(RepositoryService.Ready.class,f.service.status(dir.toUri().toString(),()->false)).snapshot();return new RepositoryBranches.Request(s.location(),s.head());}
    Spec spec(Path repo,Action action,Path file,Scope scope,String before,String after){return new Spec(context(repo),action,file.toUri().toString(),scope,before,after,null);}
    Plan plan(Spec spec){var r=f.service.preparePatchTransfer(spec,()->false);return assertInstanceOf(PlanReady.class,r,r.toString()).plan();}
    RepositoryWrite.Result write(Plan plan){return f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);}
    Path patch()throws Exception {Files.writeString(f.work.resolve("file.txt"),"changed\n");Path file=root.resolve("input.patch");Files.writeString(file,git("diff","--binary","--full-index","--no-ext-diff","--no-textconv","--no-color","--"));git("restore","file.txt");return file;}
    @Test void aRawIndexNameCannotAliasASelectedUtf8ReplacementCharacter() throws Exception {
        Assumptions.assumeTrue(java.io.File.separatorChar=='/');
        String selected="collision-\ufffd";Path raw=Path.of(java.net.URI.create(f.work.toUri()+"collision-%FF"));
        Files.writeString(f.work.resolve(selected),"selected before\n");Files.writeString(raw,"unrelated raw bytes\n");git("add",".");git("commit","-m","DISTINCT NAMES");
        Files.writeString(f.work.resolve(selected),"selected after\n");Path patch=root.resolve("names.patch");
        Files.writeString(patch,git("diff","--binary","--full-index","--",selected));git("restore","--",selected);
        var plan=plan(spec(f.work,Action.IMPORT_PATCH,patch,Scope.INDEX,"",""));
        assertTrue(plan.files().stream().flatMap(file->file.rows().stream()).anyMatch(row->row.marker()=='-'&&row.text().equals("selected before")));
        assertTrue(write(plan).succeeded());assertEquals("unrelated raw bytes\n",Files.readString(raw));
        assertEquals("selected after\n",git("show",":"+selected));assertEquals("selected before\n",Files.readString(f.work.resolve(selected)));
    }
    @Test void rawPatchFileNamesAreRefusedBeforeReviewCanAliasTheirBytes() throws Exception {
        Assumptions.assumeTrue(java.io.File.separatorChar=='/');
        Path raw=Path.of(java.net.URI.create(f.work.toUri()+"raw-%FF"));Files.writeString(raw,"raw before\n");git("add",".");git("commit","-m","RAW NAME");
        Files.writeString(raw,"raw after\n");Path patch=root.resolve("raw-name.patch");Files.writeString(patch,git("diff","--binary","--full-index"));
        byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var result=f.service.preparePatchTransfer(spec(f.work,Action.IMPORT_PATCH,patch,Scope.WORKING,"",""),()->false);
        var failure=assertInstanceOf(Failure.class,result);assertTrue(failure.message().contains("UTF-8"),failure.message());
        assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals("raw after\n",Files.readString(raw));
    }
    @Test void rawSymlinkTargetsSurviveReadOnlyPreviewExportAndImport() throws Exception {
        Assumptions.assumeTrue(java.io.File.separatorChar=='/');
        Path link=f.work.resolve("selected"),before=Path.of(java.net.URI.create(f.work.toUri()+"target-%FF")).getFileName(),after=Path.of(java.net.URI.create(f.work.toUri()+"target-%FE")).getFileName();
        Files.createSymbolicLink(link,before);git("add","selected");git("commit","-m","RAW LINK");Files.delete(link);Files.createSymbolicLink(link,after);
        String objects=git("count-objects","-v");byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));Path output=root.resolve("raw.patch");
        var exported=plan(spec(f.work,Action.EXPORT_DIFF,output,Scope.WORKING,"",""));
        assertEquals(objects,git("count-objects","-v"));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals(after,Files.readSymbolicLink(link));
        assertTrue(write(exported).succeeded());git("restore","selected");
        objects=git("count-objects","-v");index=Files.readAllBytes(f.work.resolve(".git/index"));
        var imported=plan(spec(f.work,Action.IMPORT_PATCH,output,Scope.WORKING,"",""));
        assertEquals(objects,git("count-objects","-v"));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals(before,Files.readSymbolicLink(link));
        var result=write(imported);assertTrue(result.succeeded(),result.message());assertEquals(after,Files.readSymbolicLink(link));
    }
    @Test void exportUsesTheExactNativeDiffAndKeepsHeadIndexSavedBytesAndRefState()throws Exception {
        String head=git("rev-parse","HEAD").strip();Files.writeString(f.work.resolve("file.txt"),"staged\n");git("add","file.txt");Files.writeString(f.work.resolve("file.txt"),"working\n");byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        byte[] expected=git("diff","--binary","--full-index","--no-ext-diff","--no-textconv","--no-color","--").getBytes(StandardCharsets.UTF_8);Path output=root.resolve("out.patch");var p=plan(spec(f.work,Action.EXPORT_DIFF,output,Scope.WORKING,"",""));assertArrayEquals(expected,p.payload());assertTrue(p.files().stream().flatMap(d->d.rows().stream()).anyMatch(r->r.marker()=='+'&&r.text().contains("working")));assertFalse(Files.exists(output));
        var r=write(p);assertTrue(r.succeeded(),r.message());assertArrayEquals(expected,Files.readAllBytes(output));assertTrue(f.service.checkWrite(p,r.token()).succeeded());assertEquals(head,git("rev-parse","HEAD").strip());assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals("working\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void importRespectsWorkingIndexAndBothAndReturnsAnObservedReceipt()throws Exception {
        Path input=patch();String head=git("rev-parse","HEAD").strip();
        for(Scope scope:Scope.values()) {
            git("reset","--hard",head);
            if(scope==Scope.WORKING){Files.writeString(f.work.resolve("file.txt"),"index-only\n");git("add","file.txt");Files.writeString(f.work.resolve("file.txt"),"base\n");}
            if(scope==Scope.INDEX)Files.writeString(f.work.resolve("file.txt"),"working-only\n");
            byte[] oldIndex=Files.readAllBytes(f.work.resolve(".git/index"));var p=plan(spec(f.work,Action.IMPORT_PATCH,input,scope,"",""));var r=write(p);assertTrue(r.succeeded(),r.message());assertTrue(f.service.checkWrite(p,r.token()).succeeded());assertEquals(head,git("rev-parse","HEAD").strip());
            assertEquals(scope==Scope.WORKING?"index-only\n":"changed\n",git("show",":file.txt"));assertEquals(scope==Scope.INDEX?"working-only\n":"changed\n",Files.readString(f.work.resolve("file.txt")));if(scope==Scope.WORKING)assertArrayEquals(oldIndex,Files.readAllBytes(f.work.resolve(".git/index")));
        }
    }
    @Test void binaryRenameCrLfBomAndExecutableModesRoundTripThroughAnotherRepository()throws Exception {
        git("mv","file.txt","renamed \t[1].txt");byte[] binary={0,1,2,(byte)255,13,10};byte[] text="\ufeffone\r\ntwo\r\n".getBytes(StandardCharsets.UTF_8);Files.write(f.work.resolve("binary.dat"),binary);Files.write(f.work.resolve("eol.txt"),text);Files.writeString(f.work.resolve("exec.sh"),"#!/bin/sh\necho ok\n");var mode=Files.getPosixFilePermissions(f.work.resolve("exec.sh"));mode.add(PosixFilePermission.OWNER_EXECUTE);Files.setPosixFilePermissions(f.work.resolve("exec.sh"),mode);git("add",".");
        Path output=root.resolve("roundtrip.patch");var exported=plan(spec(f.work,Action.EXPORT_DIFF,output,Scope.INDEX,"",""));assertTrue(exported.files().stream().anyMatch(d->d.marker()=='R'));assertTrue(write(exported).succeeded());var imported=plan(spec(f.other,Action.IMPORT_PATCH,output,Scope.BOTH,"",""));var r=write(imported);assertTrue(r.succeeded(),r.message());
        assertFalse(Files.exists(f.other.resolve("file.txt")));assertEquals("base\n",Files.readString(f.other.resolve("renamed \t[1].txt")));assertArrayEquals(binary,Files.readAllBytes(f.other.resolve("binary.dat")));assertArrayEquals(text,Files.readAllBytes(f.other.resolve("eol.txt")));assertTrue(Files.isExecutable(f.other.resolve("exec.sh")));assertEquals(git("rev-parse",":binary.dat"),f.git(f.other,"rev-parse",":binary.dat"));
    }
    @Test void staleInputSavedBytesIndexAndConfigurationRequireAnotherReview()throws Exception {
        Path input=patch();var p=plan(spec(f.work,Action.IMPORT_PATCH,input,Scope.WORKING,"",""));Files.writeString(input,"changed input");assertFalse(write(p).succeeded());assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));Files.write(input,p.payload());
        p=plan(spec(f.work,Action.IMPORT_PATCH,input,Scope.WORKING,"",""));Files.writeString(f.work.resolve("file.txt"),"late bytes\n");assertFalse(write(p).succeeded());assertEquals("late bytes\n",Files.readString(f.work.resolve("file.txt")));git("restore","file.txt");
        p=plan(spec(f.work,Action.IMPORT_PATCH,input,Scope.BOTH,"",""));git("config","apply.whitespace","fix");assertFalse(write(p).succeeded());assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));git("config","--unset","apply.whitespace");
    }
    @Test void invalidPathsAndASymlinkParentNeverModifyTheirTargets()throws Exception {
        Path input=patch();String raw=Files.readString(input);Path outside=root.resolve("outside");Files.writeString(outside,"kept\n");
        for(String target:List.of("../../outside",".git/config","link/outside")) {
            if(target.startsWith("link"))Files.createSymbolicLink(f.work.resolve("link"),root);
            Files.writeString(input,raw.replace("a/file.txt","a/"+target).replace("b/file.txt","b/"+target));assertInstanceOf(Failure.class,f.service.preparePatchTransfer(spec(f.work,Action.IMPORT_PATCH,input,Scope.WORKING,"",""),()->false));assertEquals("kept\n",Files.readString(outside));assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));
        }
    }
    @Test void aPatchWithOneUnapplicableFileDoesNotPartiallyWriteTheOtherFile()throws Exception {
        Files.writeString(f.work.resolve("second.txt"),"second\n");git("add","second.txt");git("commit","-m","SECOND");String head=git("rev-parse","HEAD").strip();Files.writeString(f.work.resolve("file.txt"),"changed\n");Files.writeString(f.work.resolve("second.txt"),"updated\n");Path input=root.resolve("two.patch");Files.writeString(input,git("diff","--binary","--full-index"));git("restore",".");Files.writeString(f.work.resolve("second.txt"),"late different bytes\n");byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        assertInstanceOf(Failure.class,f.service.preparePatchTransfer(spec(f.work,Action.IMPORT_PATCH,input,Scope.BOTH,"",""),()->false));assertEquals(head,git("rev-parse","HEAD").strip());assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));assertEquals("late different bytes\n",Files.readString(f.work.resolve("second.txt")));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));
    }
    @Test void exportCancellationAndALateDestinationNeverOverwriteAnExistingFile()throws Exception {
        Files.writeString(f.work.resolve("file.txt"),"changed\n");Path output=root.resolve("out.patch");var p=plan(spec(f.work,Action.EXPORT_DIFF,output,Scope.WORKING,"",""));assertFalse(f.service.write(p,RepositoryOperation.Monitor.NONE,()->true).succeeded());assertFalse(Files.exists(output));Files.writeString(output,"late destination\n");assertFalse(write(p).succeeded());assertEquals("late destination\n",Files.readString(output));assertInstanceOf(Failure.class,f.service.preparePatchTransfer(spec(f.work,Action.EXPORT_DIFF,output,Scope.WORKING,"",""),()->false));
    }
    Path series()throws Exception {
        String base=git("rev-parse","HEAD").strip();Files.writeString(f.work.resolve("file.txt"),"one\n");git("add","file.txt");git("-c","user.name=Author One","-c","user.email=one@example.invalid","commit","-m","ONE\n\nFirst body α");Files.writeString(f.work.resolve("two.txt"),"two\n");git("add","two.txt");git("-c","user.name=Author Two","-c","user.email=two@example.invalid","commit","-m","TWO\n\nSecond body");Path output=root.resolve("series.mbox");var r=write(plan(spec(f.work,Action.EXPORT_COMMITS,output,Scope.BOTH,base,"HEAD")));assertTrue(r.succeeded(),r.message());return output;
    }
    @Test void mailboxPreservesMessagesAuthorsOrderAndTreesWithoutWritingDuringReview()throws Exception {
        Path mailbox=series();String original=f.git(f.other,"rev-parse","HEAD").strip();String objects=f.git(f.other,"count-objects","-v");var p=plan(spec(f.other,Action.APPLY_SERIES,mailbox,Scope.BOTH,"",""));assertEquals(2,p.commitCount());assertTrue(p.details().stream().anyMatch(s->s.contains("First body α")));assertEquals(objects,f.git(f.other,"count-objects","-v"));assertEquals(original,f.git(f.other,"rev-parse","HEAD").strip());assertEquals("base\n",Files.readString(f.other.resolve("file.txt")));
        var r=write(p);assertTrue(r.succeeded(),r.message());assertEquals(git("rev-parse","HEAD^{tree}"),f.git(f.other,"rev-parse","HEAD^{tree}"));assertEquals(git("log","--reverse","--format=%an%x00%ae%x00%aI%x00%B",original+"..HEAD"),f.git(f.other,"log","--reverse","--format=%an%x00%ae%x00%aI%x00%B",original+"..HEAD"));assertEquals(original,f.git(f.other,"rev-parse","HEAD~2").strip());
    }
    @Test void aConflictingMailboxUsesNativeAmStateAndContinuesAfterServiceRestart()throws Exception {
        Path mailbox=series();Files.writeString(f.other.resolve("file.txt"),"receiver\n");f.git(f.other,"add","file.txt");f.git(f.other,"commit","-m","RECEIVER");String receiver=f.git(f.other,"rev-parse","HEAD").strip();var p=plan(spec(f.other,Action.APPLY_SERIES,mailbox,Scope.BOTH,"",""));var r=write(p);assertFalse(r.succeeded());
        f.service=new GitCliRepositoryService("git",f.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);var state=assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(context(f.other),()->false)).state();assertEquals(RepositoryMerge.Kind.AM,state.kind());assertFalse(state.conflicts().isEmpty());Files.writeString(f.other.resolve("file.txt"),"resolved\n");f.git(f.other,"add","file.txt");state=assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(context(f.other),()->false)).state();var continuation=assertInstanceOf(RepositoryMerge.PlanReady.class,f.service.prepareMergeControl(state,RepositoryMerge.Action.CONTINUE,()->false)).plan();var continued=f.service.write(continuation,RepositoryOperation.Monitor.NONE,()->false);assertTrue(continued.succeeded(),continued.message());assertEquals(receiver,f.git(f.other,"rev-parse","HEAD~2").strip());assertEquals("resolved\n",Files.readString(f.other.resolve("file.txt")));assertEquals("two\n",Files.readString(f.other.resolve("two.txt")));assertEquals(RepositoryMerge.Kind.NONE,assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(context(f.other),()->false)).state().kind());
    }
    @Test void abortReturnsThePreSeriesBranchIndexAndSavedFile()throws Exception {
        Path mailbox=series();Files.writeString(f.other.resolve("file.txt"),"receiver\n");f.git(f.other,"add","file.txt");f.git(f.other,"commit","-m","RECEIVER");String head=f.git(f.other,"rev-parse","HEAD");assertFalse(write(plan(spec(f.other,Action.APPLY_SERIES,mailbox,Scope.BOTH,"",""))).succeeded());var state=assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(context(f.other),()->false)).state();var abort=assertInstanceOf(RepositoryMerge.PlanReady.class,f.service.prepareMergeControl(state,RepositoryMerge.Action.ABORT,()->false)).plan();var r=f.service.write(abort,RepositoryOperation.Monitor.NONE,()->false);assertTrue(r.succeeded(),r.message());assertEquals(head,f.git(f.other,"rev-parse","HEAD"));assertEquals("main",f.git(f.other,"branch","--show-current").strip());assertEquals("receiver\n",f.git(f.other,"show",":file.txt"));assertEquals("receiver\n",Files.readString(f.other.resolve("file.txt")));
    }
    private String beginConflict(Path mailbox)throws Exception {
        Files.writeString(f.other.resolve("file.txt"),"receiver\n");f.git(f.other,"add","file.txt");f.git(f.other,"commit","-m","RECEIVER");String head=f.git(f.other,"rev-parse","HEAD").strip();assertFalse(write(plan(spec(f.other,Action.APPLY_SERIES,mailbox,Scope.BOTH,"",""))).succeeded());return head;
    }
    private RepositoryMerge.State amState(){return assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(context(f.other),()->false)).state();}
    private RepositoryMerge.Plan amControl(RepositoryMerge.Action action){var result=f.service.prepareMergeControl(amState(),action,()->false);return assertInstanceOf(RepositoryMerge.PlanReady.class,result,result.toString()).plan();}
    @Test void emptyConflictResolutionShowsNativeReasonAndSkipContinuesTheRemainingMessages()throws Exception {
        String head=beginConflict(series());Files.writeString(f.other.resolve("file.txt"),"receiver\n");f.git(f.other,"add","file.txt");var continuation=amControl(RepositoryMerge.Action.CONTINUE);var result=f.service.write(continuation,RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded());assertTrue(result.message().contains("No changes"),result.message());assertEquals(RepositoryMerge.Kind.AM,amState().kind());assertEquals(head,f.git(f.other,"rev-parse","HEAD").strip());
        result=f.service.write(amControl(RepositoryMerge.Action.SKIP),RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());assertEquals(RepositoryMerge.Kind.NONE,amState().kind());assertEquals(head,f.git(f.other,"rev-parse","HEAD^").strip());assertEquals("two\n",Files.readString(f.other.resolve("two.txt")));
    }
    @Test void continuedMailboxProtectsIgnoredFuturePathsEvenAfterRestart()throws Exception {
        String head=beginConflict(series());Files.writeString(f.other.resolve("file.txt"),"resolved\n");f.git(f.other,"add","file.txt");Files.writeString(f.other.resolve(".git/info/exclude"),"two.txt\n");var continuation=amControl(RepositoryMerge.Action.CONTINUE);byte[] index=Files.readAllBytes(f.other.resolve(".git/index"));Files.writeString(f.other.resolve("two.txt"),"precious ignored\n");
        var result=f.service.write(continuation,RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded());assertEquals(head,f.git(f.other,"rev-parse","HEAD").strip());assertEquals("precious ignored\n",Files.readString(f.other.resolve("two.txt")));assertArrayEquals(index,Files.readAllBytes(f.other.resolve(".git/index")));f.service=new GitCliRepositoryService("git",f.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);assertInstanceOf(RepositoryMerge.Failure.class,f.service.prepareMergeControl(amState(),RepositoryMerge.Action.CONTINUE,()->false));assertEquals("precious ignored\n",Files.readString(f.other.resolve("two.txt")));
    }
    @Test void changingAPersistedPendingMessageRevokesAReviewedContinuation()throws Exception {
        String head=beginConflict(series());Files.writeString(f.other.resolve("file.txt"),"resolved\n");f.git(f.other,"add","file.txt");var continuation=amControl(RepositoryMerge.Action.CONTINUE);byte[] index=Files.readAllBytes(f.other.resolve(".git/index"));Files.writeString(f.other.resolve(".git/rebase-apply/0002"),"\n",StandardOpenOption.APPEND);var result=f.service.write(continuation,RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded());assertTrue(result.message().contains("messages changed"),result.message());assertEquals(head,f.git(f.other,"rev-parse","HEAD").strip());assertArrayEquals(index,Files.readAllBytes(f.other.resolve(".git/index")));assertFalse(Files.exists(f.other.resolve("two.txt")));
    }
    @Test void aLaterMailboxConflictIsChangedRatherThanACompletedSeries()throws Exception {
        Path input=series();Files.writeString(f.other.resolve("two.txt"),"receiver two\n");f.git(f.other,"add","two.txt");f.git(f.other,"commit","-m","RECEIVER TWO");String head=beginConflict(input);Files.writeString(f.other.resolve("file.txt"),"resolved\n");f.git(f.other,"add","file.txt");var result=f.service.write(amControl(RepositoryMerge.Action.CONTINUE),RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded(),result.message());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome());assertEquals(RepositoryMerge.Kind.AM,amState().kind());assertTrue(amState().conflicts().stream().anyMatch(p->p.label().equals("two.txt")));assertEquals(head,f.git(f.other,"rev-parse","HEAD^").strip());
    }
    @Test void rootMailboxIntoAnUnbornBranchIsRefusedBeforeAnyWrite()throws Exception {
        Path unborn=Files.createDirectory(root.resolve("unborn")),input=root.resolve("root.mbox");f.git(unborn,"init","-b","main");Files.writeString(input,git("format-patch","--stdout","--root","HEAD"));var result=f.service.preparePatchTransfer(spec(unborn,Action.APPLY_SERIES,input,Scope.BOTH,"",""),()->false);assertInstanceOf(Failure.class,result);assertFalse(Files.exists(unborn.resolve("file.txt")));assertFalse(Files.exists(unborn.resolve(".git/rebase-apply")));assertEquals("refs/heads/main",f.git(unborn,"symbolic-ref","HEAD").strip());
    }
    @Test void emptyCommitsAndMalformedMailboxesAreExplicitlyUnsupported()throws Exception {
        String base=git("rev-parse","HEAD").strip();git("commit","--allow-empty","-m","EMPTY");Path output=root.resolve("empty.mbox");assertInstanceOf(Failure.class,f.service.preparePatchTransfer(spec(f.work,Action.EXPORT_COMMITS,output,Scope.BOTH,base,"HEAD"),()->false));assertFalse(Files.exists(output));Files.writeString(output,"not a mailbox\n");assertInstanceOf(Failure.class,f.service.preparePatchTransfer(spec(f.other,Action.APPLY_SERIES,output,Scope.BOTH,"",""),()->false));assertFalse(Files.exists(f.other.resolve(".git/rebase-apply")));
    }
}
