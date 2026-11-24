package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

/** Native Git is the oracle for graph, signatures, gitlinks and retained bytes. */
class GitAdvancedTest {
    @TempDir Path root;GitNetworkTest f;
    @BeforeEach void setup()throws Exception {f=new GitNetworkTest();f.root=root;f.fixture();git("config","user.name","Fixture");git("config","user.email","fixture@example.invalid");}
    String git(String...args)throws Exception{return f.git(f.work,args);}
    RepositoryWrite.Result write(RepositoryWrite.Request p){return f.service.write(p,RepositoryOperation.Monitor.NONE,()->false);}
    String commit(String path,String contents,String message)throws Exception {Files.writeString(f.work.resolve(path),contents);git("add","--",path);git("commit","-m",message);return git("rev-parse","HEAD").strip();}
    RepositorySigning.Settings settings(){var r=f.service.signing(f.context(),()->false);return assertInstanceOf(RepositorySigning.Ready.class,r,r.toString()).settings();}
    RepositoryRefs.Target target(String oid){var c=f.context();return new RepositoryRefs.Target(c.location(),c.head(),"",oid,oid);}
    RepositorySigning.Verification verify(RepositoryRefs.Target target){var r=f.service.verifySignature(target,()->false);return assertInstanceOf(RepositorySigning.Verified.class,r,r.toString()).verification();}
    RepositoryCommit.Request commitRequest(RepositorySigning.Options options){var r=f.service.prepareCommit(f.work.toUri().toString(),()->false);var preview=assertInstanceOf(RepositoryCommit.Ready.class,r,r.toString()).preview();return new RepositoryCommit.Request(preview,"Signed native commit\n",RepositoryCommit.Mode.NORMAL,null,options);}
    String object(String type,String text)throws Exception {
        var builder=new ProcessBuilder("git","hash-object","-t",type,"-w","--stdin").directory(f.work.toFile());builder.environment().clear();builder.environment().putAll(f.env);var process=builder.start();process.getOutputStream().write(text.getBytes(StandardCharsets.UTF_8));process.getOutputStream().close();String id=new String(process.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();assertEquals(0,process.waitFor());return id;
    }
    @Test void changedTextSearchFindsAddedRemovedAndReplacedTextWithLiteralSyntaxAndBounds()throws Exception {
        String base=git("rev-parse","HEAD").strip();String added=commit("file.txt","[x].a+ first\n","ADDED");String replaced=commit("file.txt","[x].a+ second\n","REPLACED");String removed=commit("file.txt","nothing\n","REMOVED");commit("other.txt","different\n","[x].a+ message only");
        var request=new RepositoryChangedText.Request(f.context(),"[x].a+",base,"HEAD",null,100,100);var r=f.service.searchChangedText(request,()->false);var page=assertInstanceOf(RepositoryChangedText.Ready.class,r,r.toString()).page();
        assertEquals(Set.of(added,replaced,removed),page.hits().stream().map(RepositoryChangedText.Hit::objectId).collect(java.util.stream.Collectors.toSet()));assertFalse(page.limited());
        r=f.service.searchChangedText(new RepositoryChangedText.Request(f.context(),"[x].a+","","HEAD",new GitPath("other.txt".getBytes(StandardCharsets.UTF_8)),100,100),()->false);assertTrue(assertInstanceOf(RepositoryChangedText.Ready.class,r,r.toString()).page().hits().isEmpty());
        r=f.service.searchChangedText(new RepositoryChangedText.Request(f.context(),"[x].a+","","HEAD",null,1,1),()->false);page=assertInstanceOf(RepositoryChangedText.Ready.class,r,r.toString()).page();assertTrue(page.limited());assertEquals(1,page.examined());
        try{assertInstanceOf(RepositoryChangedText.Failure.class,f.service.searchChangedText(request,()->true));}finally{Thread.interrupted();}var stale=request;String latest=commit("other.txt","another\n","NEXT");assertInstanceOf(RepositoryChangedText.Failure.class,f.service.searchChangedText(stale,()->false));assertEquals(latest,git("rev-parse","HEAD").strip());
    }
    @Test void signingSettingsAreAtomicScopedAndPreserveUnrelatedConfigurationAndData()throws Exception {
        git("config","remote.origin.extra","kept");String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");var before=settings();
        var spec=new RepositorySigning.Spec(before,"ssh",root.resolve("public-key").toString(),RepositorySigning.Policy.SIGN,RepositorySigning.Policy.UNSIGNED);var r=f.service.prepareSigning(spec,()->false);var plan=assertInstanceOf(RepositorySigning.Prepared.class,r,r.toString()).plan();var result=write(plan);assertTrue(result.succeeded(),result.message());assertTrue(f.service.checkWrite(plan,result.token()).succeeded());
        assertEquals("ssh\n",git("config","gpg.format"));assertEquals("true\n",git("config","--local","--get","commit.gpgsign"));assertEquals("false\n",git("config","--local","--get","tag.gpgsign"));assertEquals("kept\n",git("config","remote.origin.extra"));assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals("base\n",Files.readString(f.work.resolve("file.txt")));
        spec=new RepositorySigning.Spec(settings(),"inherit","",RepositorySigning.Policy.INHERIT,RepositorySigning.Policy.INHERIT);plan=assertInstanceOf(RepositorySigning.Prepared.class,f.service.prepareSigning(spec,()->false)).plan();assertTrue(write(plan).succeeded());assertEquals("openpgp",settings().format());assertFalse(settings().commits());
    }
    @Test void signingSettingsRefuseStaleConfigurationAndKeepAnExternalLock()throws Exception {
        var spec=new RepositorySigning.Spec(settings(),"ssh","",RepositorySigning.Policy.SIGN,RepositorySigning.Policy.SIGN);var plan=assertInstanceOf(RepositorySigning.Prepared.class,f.service.prepareSigning(spec,()->false)).plan();git("config","user.name","Changed");String config=Files.readString(f.work.resolve(".git/config"));assertFalse(write(plan).succeeded());assertEquals(config,Files.readString(f.work.resolve(".git/config")));
        spec=new RepositorySigning.Spec(settings(),"ssh","",RepositorySigning.Policy.SIGN,RepositorySigning.Policy.SIGN);plan=assertInstanceOf(RepositorySigning.Prepared.class,f.service.prepareSigning(spec,()->false)).plan();Path lock=f.work.resolve(".git/config.lock");Files.writeString(lock,"external lock");assertFalse(write(plan).succeeded());assertEquals("external lock",Files.readString(lock));assertEquals(config,Files.readString(f.work.resolve(".git/config")));
    }
    private Path sshKey()throws Exception {
        Path key=root.resolve("signing-key");var p=new ProcessBuilder("ssh-keygen","-q","-t","ed25519","-N","","-f",key.toString()).redirectErrorStream(true).start();String diagnostic=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8);assertEquals(0,p.waitFor(),diagnostic);
        Path allowed=root.resolve("allowed-signers");Files.writeString(allowed,"fixture@example.invalid "+Files.readString(key.resolveSibling("signing-key.pub")));git("config","gpg.format","ssh");git("config","user.signingkey",key.toString());git("config","gpg.ssh.allowedSignersFile",allowed.toString());return key;
    }
    @Test void nativeSshCommitTagAndUnsignedOverrideHaveIndependentVerificationAndTrust()throws Exception {
        sshKey();Files.writeString(f.work.resolve("file.txt"),"signed bytes\n");git("add","file.txt");var result=write(commitRequest(new RepositorySigning.Options(RepositorySigning.Policy.SIGN,"")));assertTrue(result.succeeded(),result.message());String signed=git("rev-parse","HEAD").strip();var verification=verify(target(signed));assertEquals(RepositorySigning.Status.VALID,verification.status(),verification.toString());assertFalse(verification.fingerprint().isBlank());
        var preview=assertInstanceOf(RepositoryRefs.Ready.class,f.service.refPreview(target(signed),()->false)).preview();result=write(new RepositoryRefs.Change(preview,RepositoryRefs.Action.CREATE_TAG,"signed-tag",null,true,"Signed tag\n",false,false,new RepositorySigning.Options(RepositorySigning.Policy.SIGN,"")));assertTrue(result.succeeded(),result.message());
        String tag=git("rev-parse","signed-tag").strip();var c=f.context();verification=verify(new RepositoryRefs.Target(c.location(),c.head(),"refs/tags/signed-tag",tag,signed));assertEquals(RepositorySigning.Status.VALID,verification.status(),verification.toString());assertFalse(verification.fingerprint().isBlank());assertTrue(verification.trust().contains("allowed signers"));
        String damaged=object("tag",git("cat-file","tag","signed-tag").replace("Signed tag\n","Tampered tag\n"));git("update-ref","refs/tags/tampered-tag",damaged);
        assertEquals(RepositorySigning.Status.INVALID,verify(new RepositoryRefs.Target(c.location(),c.head(),"refs/tags/tampered-tag",damaged,signed)).status());
        git("config","commit.gpgsign","true");Files.writeString(f.work.resolve("file.txt"),"unsigned bytes\n");git("add","file.txt");result=write(commitRequest(new RepositorySigning.Options(RepositorySigning.Policy.UNSIGNED,"")));assertTrue(result.succeeded(),result.message());assertEquals(RepositorySigning.Status.UNSIGNED,verify(target(git("rev-parse","HEAD").strip())).status());
        Files.writeString(root.resolve("allowed-signers"),"");assertNotEquals(RepositorySigning.Status.VALID,verify(target(signed)).status());
        assertEquals(RepositorySigning.Status.UNVERIFIED,verify(new RepositoryRefs.Target(f.context().location(),f.context().head(),"refs/tags/signed-tag",tag,signed)).status());
    }
    @Test void missingSigningKeyDoesNotPublishAndTamperedSignaturesAreInvalid()throws Exception {
        sshKey();Files.writeString(f.work.resolve("file.txt"),"signed bytes\n");git("add","file.txt");String before=git("rev-parse","HEAD"),index=git("ls-files","--stage");var result=write(commitRequest(new RepositorySigning.Options(RepositorySigning.Policy.SIGN,root.resolve("missing-key").toString())));assertFalse(result.succeeded());assertEquals(before,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));
        assertTrue(write(commitRequest(new RepositorySigning.Options(RepositorySigning.Policy.SIGN,""))).succeeded());String raw=git("cat-file","commit","HEAD");String altered=raw.replace("Signed native commit","Tampered native commit");
        var builder=new ProcessBuilder("git","hash-object","-t","commit","-w","--stdin").directory(f.work.toFile());builder.environment().clear();builder.environment().putAll(f.env);var p=builder.start();p.getOutputStream().write(altered.getBytes(StandardCharsets.UTF_8));p.getOutputStream().close();String oid=new String(p.getInputStream().readAllBytes(),StandardCharsets.UTF_8).strip();assertEquals(0,p.waitFor());assertEquals(RepositorySigning.Status.INVALID,verify(target(oid)).status());
    }
    private List<String> bisectHistory()throws Exception {var ids=new ArrayList<String>();for(int i=0;i<7;i++)ids.add(commit("file.txt",i+"\n","REV "+i));var r=f.service.prepareBisect(new RepositoryBisect.Spec(f.context(),RepositoryBisect.Action.START,ids.getFirst(),ids.getLast()),()->false);assertTrue(write(assertInstanceOf(RepositoryBisect.PlanReady.class,r,r.toString()).plan()).succeeded());return ids;}
    private RepositoryBisectRun.Plan automatic(String command,int seconds,int steps){var r=f.service.prepareBisectRun(new RepositoryBisectRun.Spec(f.context(),command,"",seconds,steps),()->false);return assertInstanceOf(RepositoryBisectRun.Prepared.class,r,r.toString()).plan();}
    private RepositoryBisect.State bisect(){return assertInstanceOf(RepositoryBisect.StateReady.class,f.service.bisectState(f.context(),()->false)).state();}
    @Test void automaticBisectFindsTheKnownBadCommitAndResetRemainsExplicit()throws Exception {
        var ids=bisectHistory();var result=write(automatic("test \"$(cat file.txt)\" -lt 4",5,30));assertTrue(result.succeeded(),result.message());assertEquals(ids.get(4),bisect().found());assertTrue(bisect().active());assertEquals(ids.getLast(),git("rev-parse","main").strip());
        var reset=assertInstanceOf(RepositoryBisect.PlanReady.class,f.service.prepareBisect(new RepositoryBisect.Spec(f.context(),RepositoryBisect.Action.RESET,"",""),()->false)).plan();assertTrue(write(reset).succeeded());assertEquals("main\n",git("branch","--show-current"));
    }
    @Test void automaticBisectUnknownExitSkipAndModifiedFilesNeverInventMarksOrRollback()throws Exception {
        bisectHistory();var before=bisect();var result=write(automatic("exit 200",5,10));assertFalse(result.succeeded());assertEquals(before.version(),bisect().version());assertTrue(result.message().contains("200"));
        result=write(automatic("exit 125",5,1));assertFalse(result.succeeded());assertTrue(bisect().skipped().contains(before.operation().snapshot().head().objectId()));
        before=bisect();result=write(automatic("printf changed > file.txt; exit 0",5,10));assertFalse(result.succeeded());assertEquals("changed",Files.readString(f.work.resolve("file.txt")));assertEquals(before.operation().snapshot().head(),bisect().operation().snapshot().head());assertEquals(before.good(),bisect().good());
    }
    @Test void testTimeoutKillsTheOwnedDescendantBeforeResultVerification()throws Exception {
        bisectHistory();Path marker=root.resolve("late-write");var before=bisect();String command="(sleep 3; printf unsafe > '"+marker+"') & wait";var result=write(automatic(command,1,10));assertFalse(result.succeeded());assertEquals(before.version(),bisect().version());Thread.sleep(3200);assertFalse(Files.exists(marker),"Timed-out descendant was still able to write");
    }
    @Test void explicitStopKillsTheRunningTestAndDoesNotMarkTheCandidate()throws Exception {
        bisectHistory();var before=bisect();AtomicBoolean stop=new AtomicBoolean();var monitor=new RepositoryOperation.Monitor(){public void phase(RepositoryOperation.Phase p){}public void output(RepositoryOperation.Stream channel,byte[] bytes,int offset,int length){if(new String(bytes,offset,length,StandardCharsets.UTF_8).contains("RUNNING_TEST"))stop.set(true);}};
        var result=f.service.write(automatic("printf RUNNING_TEST; sleep 100",10,10),monitor,stop::get);assertFalse(result.succeeded());assertTrue(result.stopped());assertEquals(before.version(),bisect().version());
    }
    private RepositoryRewrite.Draft preserveFixture(boolean conflict)throws Exception {
        String base=git("rev-parse","HEAD").strip();git("branch","side");commit(conflict?"file.txt":"a.txt","local\n","TOPIC A");git("switch","side");commit("b.txt","side\n","TOPIC B");git("switch","main");git("merge","--no-ff","side","-m","TOPIC MERGE");git("branch","topic");git("switch","-c","target",base);commit(conflict?"file.txt":"upstream.txt","upstream\n","UPSTREAM");git("switch","topic");var r=f.service.rewriteDraft(new RepositoryRewrite.Spec(f.context(),RepositoryRewrite.Mode.PRESERVE,"",base,"target",0,false),()->false);return assertInstanceOf(RepositoryRewrite.DraftReady.class,r,r.toString()).draft();
    }
    @Test void preserveRebaseRetainsOrderedParentLinksAndAllBranchContents()throws Exception {
        var draft=preserveFixture(false);assertEquals(3,draft.commits().size());assertTrue(draft.flattened().isEmpty());var r=f.service.prepareRewrite(draft,draft.steps(),()->false);var plan=assertInstanceOf(RepositoryRewrite.PlanReady.class,r,r.toString()).plan();var result=write(plan);assertTrue(result.succeeded(),result.message());assertEquals(2,git("show","-s","--format=%P","HEAD").strip().split(" ").length);assertEquals("TOPIC A\n",git("show","-s","--format=%s","HEAD^1"));assertEquals("TOPIC B\n",git("show","-s","--format=%s","HEAD^2"));assertEquals(git("rev-parse","target"),git("rev-parse","HEAD^1^"));assertEquals(git("rev-parse","target"),git("rev-parse","HEAD^2^"));assertEquals("local\n",Files.readString(f.work.resolve("a.txt")));assertEquals("side\n",Files.readString(f.work.resolve("b.txt")));assertEquals("upstream\n",Files.readString(f.work.resolve("upstream.txt")));
    }
    @Test void preserveRebaseConflictSurvivesReopeningAndContinueKeepsTheMerge()throws Exception {
        var draft=preserveFixture(true);var plan=assertInstanceOf(RepositoryRewrite.PlanReady.class,f.service.prepareRewrite(draft,draft.steps(),()->false)).plan();var result=write(plan);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome());git("checkout","--theirs","file.txt");git("add","file.txt");f.service=new GitCliRepositoryService("git",f.env,Duration.ofSeconds(15),8*1024*1024,65536,5000);var state=assertInstanceOf(RepositoryMerge.StateReady.class,f.service.mergeState(f.context(),()->false)).state();var continuation=assertInstanceOf(RepositoryRewrite.ContinuationReady.class,f.service.rewriteContinuation(state,()->false)).continuation();var resumed=assertInstanceOf(RepositoryRewrite.PlanReady.class,f.service.prepareRewriteControl(state,RepositoryMerge.Action.CONTINUE,continuation.message(),()->false)).plan();result=write(resumed);assertTrue(result.succeeded(),result.message());assertEquals(2,git("show","-s","--format=%P","HEAD").strip().split(" ").length);assertFalse(Files.exists(f.work.resolve(".git/tuink-rewrite-session")));
    }
    @Test void stoppingASigningProviderKeepsTheStagedIndexAndDoesNotPublish()throws Exception {
        sshKey();Path provider=root.resolve("waiting-signing-provider"),started=root.resolve("provider-started");
        Files.writeString(provider,"#!/bin/sh\nprintf started > '"+started+"'\nsleep 100\n");assertTrue(provider.toFile().setExecutable(true));
        git("config","gpg.ssh.program",provider.toString());Files.writeString(f.work.resolve("file.txt"),"staged signing bytes\n");git("add","file.txt");
        String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");
        var result=f.service.write(commitRequest(new RepositorySigning.Options(RepositorySigning.Policy.SIGN,"")),RepositoryOperation.Monitor.NONE,()->Files.exists(started));
        assertFalse(result.succeeded());assertTrue(result.stopped());assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));
    }
    @Test void octopusMergeIsRefusedWithoutChangingTheGraphOrData()throws Exception {
        String base=git("rev-parse","HEAD").strip();git("branch","side-one");git("branch","side-two");commit("a.txt","a\n","A");
        git("switch","side-one");commit("b.txt","b\n","B");git("switch","side-two");commit("c.txt","c\n","C");
        git("switch","main");git("merge","--no-ff","side-one","side-two","-m","OCTOPUS");String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");
        var result=f.service.rewriteDraft(new RepositoryRewrite.Spec(f.context(),RepositoryRewrite.Mode.PRESERVE,"",base,base,0,false),()->false);
        assertInstanceOf(RepositoryRewrite.Failure.class,result);assertEquals(head,git("rev-parse","HEAD"));assertEquals(index,git("ls-files","--stage"));assertEquals(3,git("show","-s","--format=%P","HEAD").strip().split(" ").length);
    }
}
