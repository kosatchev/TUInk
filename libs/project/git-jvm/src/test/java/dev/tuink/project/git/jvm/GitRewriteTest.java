package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryRewrite.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitRewriteTest {
    @TempDir Path root;
    GitNetworkTest f;
    @BeforeEach void fixture() throws Exception {
        f=new GitNetworkTest();f.root=root;f.fixture();
        git("config","user.name","Replay Fixture");git("config","user.email","replay@example.invalid");git("config","commit.gpgsign","false");
    }
    String git(String... args) throws Exception {return f.git(f.work,args);}
    void file(String name,String text) throws Exception {Files.writeString(f.work.resolve(name),text);}
    String commit(String name,String text,String message) throws Exception {file(name,text);git("add",name);git("commit","-m",message);return git("rev-parse","HEAD").strip();}
    Draft draft(Mode mode,String source,String upstream,String onto,int mainline,boolean flatten) {
        var result=f.service.rewriteDraft(new Spec(f.context(),mode,source,upstream,onto,mainline,flatten),()->false);
        return assertInstanceOf(DraftReady.class,result,result.toString()).draft();
    }
    Plan plan(Draft draft,List<Step> steps) {var r=f.service.prepareRewrite(draft,steps,()->false);return assertInstanceOf(PlanReady.class,r,r.toString()).plan();}
    RepositoryWrite.Result write(Plan plan) {return f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);}
    RepositoryMerge.State state() {var r=f.service.mergeState(f.context(),()->false);return assertInstanceOf(RepositoryMerge.StateReady.class,r,r.toString()).state();}
    Plan control(RepositoryMerge.Action action,String message) {var r=f.service.prepareRewriteControl(state(),action,message,()->false);return assertInstanceOf(PlanReady.class,r,r.toString()).plan();}
    void topic() throws Exception {git("switch","-c","topic");}
    @Test void cherryPickAndRevertKeepTheNativeParentsMessagesAndUntrackedFiles() throws Exception {
        topic();String source=commit("new.txt","picked\n","PICKED\n\nFull body");git("switch","main");String before=git("rev-parse","HEAD").strip();file("untracked.txt","kept\n");
        var d=draft(Mode.CHERRY_PICK,source,"","",0,false);var p=plan(d,d.steps());var result=write(p);assertTrue(result.succeeded(),result.message());
        assertEquals(before,git("show","-s","--format=%P").strip());assertEquals("PICKED\n\nFull body\n",git("cat-file","commit","HEAD").split("\n\n",2)[1]);assertEquals("picked\n",Files.readString(f.work.resolve("new.txt")));assertEquals("kept\n",Files.readString(f.work.resolve("untracked.txt")));assertTrue(f.service.checkWrite(p,result.token()).succeeded());
        String picked=git("rev-parse","HEAD").strip();d=draft(Mode.REVERT,picked,"","",0,false);result=write(plan(d,d.steps()));assertTrue(result.succeeded(),result.message());assertEquals(picked,git("show","-s","--format=%P").strip());assertFalse(Files.exists(f.work.resolve("new.txt")));assertEquals("kept\n",Files.readString(f.work.resolve("untracked.txt")));
    }
    @Test void mergeCommitNeedsTheExplicitParentAndRevertUsesThatParent() throws Exception {
        topic();commit("topic.txt","topic\n","TOPIC");git("switch","main");commit("main.txt","main\n","MAIN");git("merge","--no-ff","topic","-m","MERGED");String source=git("rev-parse","HEAD").strip();
        var d=draft(Mode.REVERT,source,"","",0,false);assertInstanceOf(Failure.class,f.service.prepareRewrite(d,d.steps(),()->false));
        d=draft(Mode.REVERT,source,"","",1,false);var result=write(plan(d,d.steps()));assertTrue(result.succeeded(),result.message());assertFalse(Files.exists(f.work.resolve("topic.txt")));assertEquals("main\n",Files.readString(f.work.resolve("main.txt")));
    }
    @Test void ordinaryRebaseShowsTheExecutionOrderAndPreservesTheOriginalOtherBranch() throws Exception {
        topic();String one=commit("one.txt","one\n","ONE"),two=commit("two.txt","two\n","TWO");git("switch","main");String onto=commit("main.txt","main\n","MAIN");git("switch","topic");
        var d=draft(Mode.REBASE,"","main","",0,false);assertEquals(List.of(one,two),d.commits().stream().map(Commit::objectId).toList());var r=write(plan(d,d.steps()));assertTrue(r.succeeded(),r.message());assertEquals("topic",git("branch","--show-current").strip());assertEquals(onto,git("rev-parse","main").strip());assertEquals(onto,git("rev-parse","HEAD~2").strip());assertEquals("TWO\nONE",git("log","-2","--format=%s").strip());assertFalse(Files.exists(f.work.resolve(".git/tuink-rewrite-session")));
    }
    @Test void interactiveOrderRewordSquashFixupAndDropHaveTheReviewedTreeAndMessages() throws Exception {
        topic();commit("one.txt","one\n","ONE");commit("squashed.txt","squashed\n","SQUASHED");commit("fixed.txt","fixed\n","FIXED");commit("drop.txt","drop\n","DROP");commit("two.txt","two\n","TWO");
        var d=draft(Mode.INTERACTIVE,"","main","",0,false);var original=d.steps();var steps=List.of(original.get(4),new Step(original.get(0).commit(),Action.REWORD,"RENAMED\n\nBody\n"),new Step(original.get(1).commit(),Action.SQUASH,"COMBINED\n\nFinal body\n"),original.get(2).action(Action.FIXUP),original.get(3).action(Action.DROP));
        var r=write(plan(d,steps));assertTrue(r.succeeded(),r.message());assertEquals("COMBINED\n\nFinal body\n",git("cat-file","commit","HEAD").split("\n\n",2)[1]);assertEquals("TWO",git("show","-s","--format=%s","HEAD^").strip());assertEquals("squashed\n",Files.readString(f.work.resolve("squashed.txt")));assertEquals("fixed\n",Files.readString(f.work.resolve("fixed.txt")));assertFalse(Files.exists(f.work.resolve("drop.txt")));assertEquals("2",git("rev-list","--count","main..HEAD").strip());
    }
    @Test void autosquashFindsTheTargetWithoutDroppingUnrelatedWork() throws Exception {
        topic();commit("one.txt","one\n","ONE");commit("two.txt","two\n","TWO");commit("fixed.txt","fixed\n","fixup! ONE");
        var d=draft(Mode.INTERACTIVE,"","main","",0,false);var steps=RepositoryRewrite.autosquash(d);assertEquals(List.of(Action.PICK,Action.FIXUP,Action.PICK),steps.stream().map(Step::action).toList());var r=write(plan(d,steps));assertTrue(r.succeeded(),r.message());assertEquals("2",git("rev-list","--count","main..HEAD").strip());assertEquals("TWO\nONE",git("log","-2","--format=%s").strip());assertEquals("fixed\n",git("show","HEAD^:fixed.txt"));
    }
    @Test void refsHeadDiskAndInvalidPlansCannotChangeAfterReview() throws Exception {
        topic();commit("one.txt","one\n","ONE");var d=draft(Mode.INTERACTIVE,"","main","",0,false);assertInstanceOf(Failure.class,f.service.prepareRewrite(d,List.of(d.steps().get(0).action(Action.FIXUP)),()->false));var p=plan(d,d.steps());
        file("file.txt","external\n");assertFalse(write(p).succeeded());assertEquals("external\n",Files.readString(f.work.resolve("file.txt")));git("restore","file.txt");
        git("switch","main");commit("other.txt","other\n","OTHER");git("switch","topic");assertFalse(write(p).succeeded());assertEquals("ONE",git("show","-s","--format=%s").strip());
    }
    @Test void rebaseMergeHistoryRequiresAnExplicitFlattenChoice() throws Exception {
        topic();commit("one.txt","one\n","ONE");git("switch","-c","side");commit("side.txt","side\n","SIDE");git("switch","topic");commit("two.txt","two\n","TWO");git("merge","--no-ff","side","-m","MERGE");
        assertInstanceOf(Failure.class,f.service.rewriteDraft(new Spec(f.context(),Mode.REBASE,"","main","",0,false),()->false));var d=draft(Mode.REBASE,"","main","",0,true);assertEquals(1,d.flattened().size());var r=write(plan(d,d.steps()));assertTrue(r.succeeded(),r.message());assertEquals("0",git("rev-list","--count","--merges","main..HEAD").strip());assertEquals("side\n",Files.readString(f.work.resolve("side.txt")));
    }
    @Test void conflictSurvivesANewServiceAndContinueUsesTheEditedMessage() throws Exception {
        topic();commit("file.txt","topic\n","TOPIC");git("switch","main");commit("file.txt","main\n","MAIN");git("switch","topic");var d=draft(Mode.INTERACTIVE,"","main","",0,false);var r=write(plan(d,List.of(d.steps().get(0).action(Action.REWORD).message("REWORDED\n"))));assertFalse(r.succeeded(),r.message());assertEquals(RepositoryMerge.Kind.REBASE,state().kind());
        f.service=new GitCliRepositoryService("git",f.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);var c=f.service.rewriteContinuation(state(),()->false);assertTrue(assertInstanceOf(ContinuationReady.class,c).continuation().managed());
        file("file.txt","resolved\n");git("add","file.txt");r=write(control(RepositoryMerge.Action.CONTINUE,"AFTER RESTART\n\nBody\n"));assertTrue(r.succeeded(),r.message());assertEquals("topic",git("branch","--show-current").strip());assertEquals("AFTER RESTART\n\nBody\n",git("cat-file","commit","HEAD").split("\n\n",2)[1]);assertEquals("resolved\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void abortAndSkipHaveDistinctNativeResultsAndRevokeOldControls() throws Exception {
        topic();String original=commit("file.txt","topic\n","TOPIC");commit("extra.txt","extra\n","EXTRA");git("switch","main");String onto=commit("file.txt","main\n","MAIN");git("switch","topic");var d=draft(Mode.REBASE,"","main","",0,false);assertFalse(write(plan(d,d.steps())).succeeded());var abort=control(RepositoryMerge.Action.ABORT,"");var r=write(abort);assertTrue(r.succeeded(),r.message());assertEquals("EXTRA",git("show","-s","--format=%s").strip());assertFalse(write(abort).succeeded());
        d=draft(Mode.REBASE,"","main","",0,false);assertFalse(write(plan(d,d.steps())).succeeded());r=write(control(RepositoryMerge.Action.SKIP,""));assertTrue(r.succeeded(),r.message());assertEquals(onto,git("rev-parse","HEAD^").strip());assertEquals("main\n",Files.readString(f.work.resolve("file.txt")));assertEquals("extra\n",Files.readString(f.work.resolve("extra.txt")));
    }
    @Test void hookFailureAndCancellationRetainRealStateWithoutClaimingSuccess() throws Exception {
        topic();commit("one.txt","one\n","ONE");var d=draft(Mode.INTERACTIVE,"","main","",0,false);var p=plan(d,List.of(d.steps().get(0).action(Action.REWORD).message("RENAMED\n")));String before=git("rev-parse","HEAD");var stopped=f.service.write(p,RepositoryOperation.Monitor.NONE,()->true);assertFalse(stopped.succeeded());assertEquals(before,git("rev-parse","HEAD"));
        Path hook=f.work.resolve(".git/hooks/pre-rebase");Files.writeString(hook,"#!/bin/sh\nexit 1\n");assertTrue(hook.toFile().setExecutable(true));var r=write(p);assertFalse(r.succeeded(),r.message());assertEquals(before,git("rev-parse","HEAD"));assertEquals(RepositoryMerge.Kind.NONE,state().kind());
    }
    @Test void cherryPickAndRevertConflictsCanBeContinuedWithTheRecordedParentSemantics() throws Exception {
        topic();String picked=commit("file.txt","topic\n","TOPIC");git("switch","main");commit("file.txt","main\n","MAIN");var d=draft(Mode.CHERRY_PICK,picked,"","",0,false);assertFalse(write(plan(d,d.steps())).succeeded());assertEquals(RepositoryMerge.Kind.CHERRY_PICK,state().kind());
        file("file.txt","picked resolution\n");git("add","file.txt");var r=write(control(RepositoryMerge.Action.CONTINUE,"PICK RESOLVED\n"));assertTrue(r.succeeded(),r.message());String change=git("rev-parse","HEAD").strip();commit("file.txt","later\n","LATER");
        d=draft(Mode.REVERT,change,"","",0,false);assertFalse(write(plan(d,d.steps())).succeeded());assertEquals(RepositoryMerge.Kind.REVERT,state().kind());file("file.txt","revert resolution\n");git("add","file.txt");r=write(control(RepositoryMerge.Action.CONTINUE,"REVERT RESOLVED\n"));assertTrue(r.succeeded(),r.message());assertEquals("REVERT RESOLVED",git("show","-s","--format=%s").strip());assertEquals("revert resolution\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void anEmptyCherryPickIsNotSuccessAndSkipLeavesTheExistingCommit() throws Exception {
        topic();String picked=commit("new.txt","new\n","NEW");git("switch","main");var d=draft(Mode.CHERRY_PICK,picked,"","",0,false);assertTrue(write(plan(d,d.steps())).succeeded());String before=git("rev-parse","HEAD");d=draft(Mode.CHERRY_PICK,picked,"","",0,false);var result=write(plan(d,d.steps()));assertFalse(result.succeeded());assertEquals(RepositoryMerge.Kind.CHERRY_PICK,state().kind());result=write(control(RepositoryMerge.Action.SKIP,""));assertTrue(result.succeeded(),result.message());assertEquals(before,git("rev-parse","HEAD"));assertEquals("new\n",Files.readString(f.work.resolve("new.txt")));
    }
    @Test void aFailedRewordHookRetainsTheMessagesForLaterStepsAcrossRestart() throws Exception {
        topic();commit("one.txt","one\n","ONE");commit("two.txt","two\n","TWO");var d=draft(Mode.INTERACTIVE,"","main","",0,false);var rows=List.of(d.steps().get(0).action(Action.REWORD).message("FIRST DRAFT\n"),d.steps().get(1).action(Action.REWORD).message("SECOND DRAFT\n"));
        Path hook=f.work.resolve(".git/hooks/commit-msg");Files.writeString(hook,"#!/bin/sh\nexit 1\n");assertTrue(hook.toFile().setExecutable(true));var result=write(plan(d,rows));assertFalse(result.succeeded());assertEquals(RepositoryMerge.Kind.REBASE,state().kind());Files.delete(hook);
        f.service=new GitCliRepositoryService("git",f.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);var continuation=assertInstanceOf(ContinuationReady.class,f.service.rewriteContinuation(state(),()->false)).continuation();assertEquals("FIRST DRAFT\n",continuation.message());result=write(control(RepositoryMerge.Action.CONTINUE,"FIRST AFTER FAILURE\n"));assertTrue(result.succeeded(),result.message());assertEquals("SECOND DRAFT\nFIRST AFTER FAILURE",git("log","-2","--format=%s").strip());
    }
    @Test void aSequenceEditorFailureDoesNotChangeHeadIndexOrFiles() throws Exception {
        topic();commit("one.txt","one\n","ONE");var d=draft(Mode.INTERACTIVE,"","main","",0,false);var p=plan(d,List.of(d.steps().get(0).action(Action.REWORD).message("RENAMED\n")));String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");
        Path hook=f.work.resolve(".git/hooks/pre-rebase");Files.writeString(hook,"#!/bin/sh\nfor file in .git/tuink-rewrite-*/sequence.sh; do\n  if [ -f \"$file\" ]; then printf 'exit 1\\n' > \"$file\"; fi\ndone\n");assertTrue(hook.toFile().setExecutable(true));var result=write(p);assertFalse(result.succeeded());assertNotEquals(RepositoryStage.Outcome.APPLIED,result.outcome());assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals("one\n",Files.readString(f.work.resolve("one.txt")));assertEquals(RepositoryMerge.Kind.NONE,state().kind());
    }
    @Test void stoppingAfterARealCommitKeepsTheNativeOperationForInspectionAndAbort() throws Exception {
        topic();commit("one.txt","one\n","ONE");commit("two.txt","two\n","TWO");var d=draft(Mode.INTERACTIVE,"","main","",0,false);String original=git("rev-parse","HEAD").strip();var steps=List.of(d.steps().get(0).action(Action.REWORD).message("RENAMED\n"),d.steps().get(1));
        Path hook=f.work.resolve(".git/hooks/post-commit");Files.writeString(hook,"#!/bin/sh\nprintf 'TUINK_REPLAY_RUNNING\\n' >&2\nsleep 10\n");assertTrue(hook.toFile().setExecutable(true));var stop=new java.util.concurrent.atomic.AtomicBoolean();var log=new java.io.ByteArrayOutputStream();
        var monitor=new RepositoryOperation.Monitor(){@Override public synchronized void output(RepositoryOperation.Stream stream,byte[] bytes,int offset,int length){log.write(bytes,offset,length);if(log.toString(java.nio.charset.StandardCharsets.UTF_8).contains("TUINK_REPLAY_RUNNING"))stop.set(true);}};
        var result=f.service.write(plan(d,steps),monitor,stop::get);assertTrue(stop.get());assertTrue(result.stopped());assertFalse(result.succeeded());assertEquals(RepositoryMerge.Kind.REBASE,state().kind());assertNotEquals(original,git("rev-parse","HEAD").strip());Files.delete(hook);result=write(control(RepositoryMerge.Action.ABORT,""));assertTrue(result.succeeded(),result.message());assertEquals(original,git("rev-parse","HEAD").strip());assertEquals("topic",git("branch","--show-current").strip());
    }
    @Test void sourceMovementAndExternalAbortRevokeTheCapturedPlans() throws Exception {
        topic();String target=commit("one.txt","one\n","ONE");git("switch","main");var d=draft(Mode.CHERRY_PICK,"topic","","",0,false);var p=plan(d,d.steps());git("update-ref","refs/heads/topic",git("rev-parse","main").strip());assertFalse(write(p).succeeded());assertFalse(Files.exists(f.work.resolve("one.txt")));
        git("update-ref","refs/heads/topic",target);git("switch","topic");commit("file.txt","topic\n","TOPIC");git("switch","main");commit("file.txt","main\n","MAIN");git("switch","topic");d=draft(Mode.REBASE,"","main","",0,false);assertFalse(write(plan(d,d.steps())).succeeded());var old=control(RepositoryMerge.Action.ABORT,"");git("rebase","--abort");assertFalse(write(old).succeeded());assertEquals(RepositoryMerge.Kind.NONE,state().kind());
    }
    @Test void allExplicitDropsAndSquashMarkersUseTheReviewedNativeResult() throws Exception {
        topic();commit("one.txt","one\n","ONE");commit("more.txt","more\n","squash! ONE");var d=draft(Mode.INTERACTIVE,"","main","",0,false);var rows=RepositoryRewrite.autosquash(d);assertEquals(Action.SQUASH,rows.get(1).action());var result=write(plan(d,rows));assertTrue(result.succeeded(),result.message());assertEquals("1",git("rev-list","--count","main..HEAD").strip());assertTrue(git("show","-s","--format=%B").contains("squash! ONE"));
        d=draft(Mode.INTERACTIVE,"","main","",0,false);result=write(plan(d,d.steps().stream().map(s->s.action(Action.DROP)).toList()));assertTrue(result.succeeded(),result.message());assertEquals(git("rev-parse","main"),git("rev-parse","HEAD"));assertFalse(Files.exists(f.work.resolve("one.txt")));
    }
    @Test void pullRebaseUsesTheFetchedCommitAndTheSameRecoverableReplayPlan() throws Exception {
        commit("local.txt","local\n","LOCAL");Files.writeString(f.other.resolve("server.txt"),"server\n");f.git(f.other,"add","server.txt");f.git(f.other,"commit","-m","SERVER");f.git(f.other,"push","origin","main");String server=f.git(f.other,"rev-parse","HEAD").strip();
        var result=f.service.prepareNetwork(f.selection(RepositoryNetwork.Action.PULL_REBASE,"main","main",false,List.of()),RepositoryNetwork.Authentication.NONE,()->false);var plan=assertInstanceOf(RepositoryNetwork.PlanReady.class,result,result.toString()).plan();assertNotNull(plan.rewrite());assertTrue(plan.commits().getFirst().contains("LOCAL"));var written=f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);assertTrue(written.succeeded(),written.message());assertEquals(server,git("rev-parse","HEAD^").strip());assertEquals(server,f.git(f.bare,"rev-parse","main").strip());assertTrue(f.service.checkWrite(plan,written.token()).succeeded());
    }
    @Test void editorPathsWithQuotesAndMessagesWithShellTextAreLiteral() throws Exception {
        f.work=Files.move(f.work,root.resolve("work with ' quote"));git("config","i18n.commitEncoding","ISO-8859-1");topic();commit("one.txt","one\n","ONE");var d=draft(Mode.INTERACTIVE,"","main","",0,false);String message="Literal $(touch SHOULD_NOT_EXIST) `id`\n\nРусский текст · $HOME remains text\n";var result=write(plan(d,List.of(d.steps().getFirst().action(Action.REWORD).message(message))));assertTrue(result.succeeded(),result.message());assertEquals(message,git("cat-file","commit","HEAD").split("\n\n",2)[1]);assertEquals(message.stripTrailing(),git("show","--encoding=UTF-8","-s","--format=%B").stripTrailing());assertFalse(Files.exists(f.work.resolve("SHOULD_NOT_EXIST")));
    }
    @Test void aCombinedMessageBudgetIsCheckedBeforeAnyNativeStateIsCreated() throws Exception {
        topic();commit("one.txt","one\n","ONE\n\n"+"a".repeat(40000));commit("two.txt","two\n","TWO\n\n"+"b".repeat(40000));var d=draft(Mode.INTERACTIVE,"","main","",0,false);String before=git("rev-parse","HEAD");var result=f.service.prepareRewrite(d,List.of(d.steps().get(0),new Step(d.steps().get(1).commit(),Action.SQUASH,"")),()->false);assertInstanceOf(Failure.class,result);assertTrue(((Failure)result).message().contains("64 KiB"));assertEquals(before,git("rev-parse","HEAD"));assertFalse(Files.exists(f.work.resolve(".git/rebase-merge")));assertFalse(Files.exists(f.work.resolve(".git/tuink-rewrite-session")));
    }
    @Test void pullRebaseConflictContinuesThroughTheSameNativeSessionWithoutAnotherFetch() throws Exception {
        commit("file.txt","local\n","LOCAL");Files.writeString(f.other.resolve("file.txt"),"server\n");f.git(f.other,"add","file.txt");f.git(f.other,"commit","-m","SERVER");f.git(f.other,"push","origin","main");String server=f.git(f.other,"rev-parse","HEAD").strip();var result=f.service.prepareNetwork(f.selection(RepositoryNetwork.Action.PULL_REBASE,"main","main",false,List.of()),RepositoryNetwork.Authentication.NONE,()->false);var p=assertInstanceOf(RepositoryNetwork.PlanReady.class,result).plan();assertFalse(f.service.write(p,RepositoryOperation.Monitor.NONE,()->false).succeeded());assertEquals(RepositoryMerge.Kind.REBASE,state().kind());file("file.txt","resolved pull\n");git("add","file.txt");var written=write(control(RepositoryMerge.Action.CONTINUE,"LOCAL RESOLVED\n"));assertTrue(written.succeeded(),written.message());assertEquals(server,git("rev-parse","HEAD^").strip());assertEquals(server,f.git(f.bare,"rev-parse","main").strip());assertEquals("resolved pull\n",Files.readString(f.work.resolve("file.txt")));
    }
    @Test void aCleanRebaseIndexCannotSilentlyIgnoreAnEditedPendingMessage() throws Exception {
        topic();commit("file.txt","topic\n","TOPIC");git("switch","main");String onto=commit("file.txt","main\n","MAIN");git("switch","topic");var d=draft(Mode.REBASE,"","main","",0,false);assertFalse(write(plan(d,d.steps())).succeeded());file("file.txt","main\n");git("add","file.txt");var c=assertInstanceOf(ContinuationReady.class,f.service.rewriteContinuation(state(),()->false)).continuation();assertFalse(c.messageEditable());assertEquals("MAIN",c.message().strip());assertInstanceOf(Failure.class,f.service.prepareRewriteControl(state(),RepositoryMerge.Action.CONTINUE,"SHOULD NOT BE IGNORED\n",()->false));var r=write(control(RepositoryMerge.Action.CONTINUE,c.message()));assertTrue(r.succeeded(),r.message());assertEquals(onto,git("rev-parse","HEAD").strip());assertEquals("MAIN",git("show","-s","--format=%s").strip());
    }
}
