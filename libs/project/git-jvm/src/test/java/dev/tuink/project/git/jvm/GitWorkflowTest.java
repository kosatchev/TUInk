package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitWorkflowTest {
    @TempDir Path directory;
    private GitCliRepositoryService service() throws Exception { return service("git"); }
    private GitCliRepositoryService service(String executable) throws Exception {
        Path home = Files.createDirectories(directory.resolve("home"));
        var env = new HashMap<>(System.getenv()); env.put("HOME", home.toString());
        env.put("XDG_CONFIG_HOME", home.resolve("config").toString());
        return new GitCliRepositoryService(executable, env, Duration.ofSeconds(20), 4*1024*1024, 65536, 5000);
    }
    private Path repo(boolean commit) throws Exception {
        Path repo = Files.createDirectory(directory.resolve("repo"));
        git(repo,"init","-b","main"); git(repo,"config","user.name","Fixture");
        git(repo,"config","user.email","fixture@example.invalid"); git(repo,"config","commit.gpgsign","false");
        Files.writeString(repo.resolve("file.txt"),"base\n");
        if (commit) { git(repo,"add","."); git(repo,"commit","-m","base"); }
        return repo;
    }
    private RepositorySnapshot status(GitCliRepositoryService s, Path repo) {
        return assertInstanceOf(RepositoryService.Ready.class,s.status(repo.toUri().toString(),()->false)).snapshot();
    }
    private RepositoryStage.Request prepare(GitCliRepositoryService s, Path repo, String name, RepositoryStage.Action action) {
        var snap=status(s,repo); var e=snap.entries().stream().filter(v->v.path().utf8().orElse("").equals(name)).findFirst().orElseThrow();
        var kind=action==RepositoryStage.Action.STAGE?RepositoryComparison.Kind.UNSTAGED:RepositoryComparison.Kind.STAGED;
        return assertInstanceOf(RepositoryStage.Prepared.class,s.prepareStage(new RepositoryComparison.Request(snap.location(),snap.head(),e,kind),action,()->false)).request();
    }
    private RepositoryWrite.Result write(GitCliRepositoryService s, RepositoryWrite.Request r) {
        return s.write(r,RepositoryOperation.Monitor.NONE,()->false);
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void unstagePreservesSavedBytesInFirstAndOrdinaryRepositories(boolean initial) throws Exception {
        Path r=repo(initial); var s=service(); Files.writeString(r.resolve("file.txt"),"staged\n"); git(r,"add","file.txt");
        Files.writeString(r.resolve("file.txt"),"working\n");
        var result=write(s,prepare(s,r,"file.txt",RepositoryStage.Action.UNSTAGE));
        assertEquals(RepositoryStage.Outcome.APPLIED,result.outcome(),result.message());
        assertEquals("working\n",Files.readString(r.resolve("file.txt")));
        if(initial) assertEquals("base\n",git(r,"show",":file.txt")); else assertEquals("",git(r,"ls-files","-z"));
    }
    @Test void deletionRenameAndOddNewPathCanBePreparedAndReversed() throws Exception {
        Path r=repo(true); var s=service(); Files.delete(r.resolve("file.txt"));
        assertEquals(RepositoryStage.Outcome.APPLIED,write(s,prepare(s,r,"file.txt",RepositoryStage.Action.STAGE)).outcome());
        assertEquals(RepositoryStage.Outcome.APPLIED,write(s,prepare(s,r,"file.txt",RepositoryStage.Action.UNSTAGE)).outcome());
        assertFalse(Files.exists(r.resolve("file.txt"))); Files.writeString(r.resolve("file.txt"),"base\n");
        git(r,"mv","file.txt","renamed.txt");
        assertEquals(RepositoryStage.Outcome.APPLIED,write(s,prepare(s,r,"renamed.txt",RepositoryStage.Action.UNSTAGE)).outcome());
        assertEquals("base\n",git(r,"show",":file.txt")); assertFalse(Files.exists(r.resolve("file.txt")));
        String odd=":literal[α]\nfile.txt"; Files.writeString(r.resolve(odd),"odd\n");
        assertEquals(RepositoryStage.Outcome.APPLIED,write(s,prepare(s,r,odd,RepositoryStage.Action.STAGE)).outcome());
        assertEquals("odd\n",git(r,"show",":"+odd));
    }
    @Test void batchReportsIndividualFailuresWithoutLosingOtherStagedEntries() throws Exception {
        Path r=repo(true); var s=service(); Files.writeString(r.resolve("file.txt"),"saved\n");
        Files.writeString(r.resolve("new.txt"),"new\n");
        var batch=assertInstanceOf(RepositoryStage.BatchPrepared.class,s.prepareBatch(r.toUri().toString(),RepositoryStage.Action.STAGE,()->false)).request();
        Files.writeString(r.resolve("file.txt"),"external\n");
        var result=write(s,batch); assertEquals(2,result.items().size()); assertFalse(result.succeeded());
        assertEquals("new\n",git(r,"show",":new.txt")); assertEquals("base\n",git(r,"show",":file.txt"));
        assertEquals("external\n",Files.readString(r.resolve("file.txt")));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void commitUsesIndexAndReturnsActualOidAndAuthor(boolean initial) throws Exception {
        Path r=repo(initial); var s=service(); Files.writeString(r.resolve("file.txt"),"index\n"); git(r,"add",".");
        Files.writeString(r.resolve("file.txt"),"disk\n");
        var p=preview(s,r); assertTrue(p.available(),p.problem());
        var result=write(s,new RepositoryCommit.Request(p,"Subject\n\nDescription α\nsecond line\n"));
        assertTrue(result.succeeded(),result.message()); assertEquals(RepositoryStage.Outcome.APPLIED,result.outcome());
        assertEquals(git(r,"rev-parse","HEAD").strip(),result.objectId()); assertEquals("index\n",git(r,"show","HEAD:file.txt"));
        assertEquals("disk\n",Files.readString(r.resolve("file.txt")));
        assertEquals("Fixture <fixture@example.invalid>",git(r,"show","-s","--format=%an <%ae>").strip());
        assertTrue(git(r,"show","-s","--format=%B").contains("Description α\nsecond line"));
    }
    @Test void staleIndexAndEmptyMessageAreRejectedBeforeCommit() throws Exception {
        Path r=repo(true); var s=service(); Files.writeString(r.resolve("file.txt"),"index\n"); git(r,"add","."); var p=preview(s,r);
        String head=git(r,"rev-parse","HEAD");
        assertFalse(write(s,new RepositoryCommit.Request(p,"  \n")).succeeded());
        Files.writeString(r.resolve("file.txt"),"changed index\n"); git(r,"add",".");
        var result=write(s,new RepositoryCommit.Request(p,"stale")); assertFalse(result.succeeded());
        assertEquals(head,git(r,"rev-parse","HEAD")); assertEquals("changed index\n",git(r,"show",":file.txt"));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void hooksCanRejectOrChangeTheIndexAndAreReportedFactually(boolean reject) throws Exception {
        Path r=repo(true); var s=service(); Files.writeString(r.resolve("file.txt"),"index\n"); git(r,"add",".");
        Path hook=r.resolve(".git/hooks/pre-commit");
        Files.writeString(hook,"#!/bin/sh\necho hook-output >&2\n"+(reject?"exit 7\n":"printf 'hook version\\n' > hook.txt\ngit add hook.txt\n"));
        assertTrue(hook.toFile().setExecutable(true)); var text=new StringBuilder();
        var result=s.write(new RepositoryCommit.Request(preview(s,r),"hook test"),new RepositoryOperation.Monitor(){
            @Override public void output(RepositoryOperation.Stream stream,byte[] b,int offset,int count){text.append(new String(b,offset,count,StandardCharsets.UTF_8));}
        },()->false);
        assertTrue(text.toString().contains("hook-output")); assertEquals(!reject,result.succeeded(),result.message());
        if(!reject) { assertEquals("hook version\n",git(r,"show","HEAD:hook.txt")); assertTrue(result.message().contains("hook"),result.message()); }
        else assertEquals("base",git(r,"show","-s","--format=%s").strip());
        assertFalse(Files.exists(r.resolve(".git/index.lock")));
    }
    @Test void configuredSigningFailureIsNotSilentlyBypassed() throws Exception {
        Path r=repo(true); var s=service(); Files.writeString(r.resolve("file.txt"),"index\n"); git(r,"add",".");
        git(r,"config","commit.gpgsign","true"); git(r,"config","gpg.program",directory.resolve("missing-signing-tool").toString());
        var result=write(s,new RepositoryCommit.Request(preview(s,r),"signed"));
        assertFalse(result.succeeded()); assertEquals("base",git(r,"show","-s","--format=%s").strip());
    }
    @ParameterizedTest @ValueSource(strings={"REPOSITORY","GLOBAL"})
    void identityApplyUsesExplicitScopeAndLeavesTheOtherConfigUntouched(String scope) throws Exception {
        Path r=repo(false); var s=service(); var chosen=RepositoryIdentity.Scope.valueOf(scope);
        if(chosen==RepositoryIdentity.Scope.GLOBAL) {git(r,"config","--unset","user.name");git(r,"config","--unset","user.email");}
        var before=assertInstanceOf(RepositoryIdentity.Ready.class,s.identity(r.toUri().toString(),chosen,()->false)).snapshot();
        byte[] config=Files.readAllBytes(r.resolve(".git/config"));
        var result=write(s,new RepositoryIdentity.Change(before,"New Author","new@example.invalid"));
        assertTrue(result.succeeded(),result.message());
        if(chosen==RepositoryIdentity.Scope.GLOBAL) assertArrayEquals(config,Files.readAllBytes(r.resolve(".git/config")));
        else assertFalse(Files.exists(directory.resolve("home/.gitconfig")));
        git(r,"add","."); var committed=write(s,new RepositoryCommit.Request(preview(s,r),"author")); assertTrue(committed.succeeded(),committed.message());
        assertEquals("New Author <new@example.invalid>",git(r,"show","-s","--format=%an <%ae>").strip());
    }
    @Test void stageRunsCleanFiltersAndPreservesCrLfSavedBytes() throws Exception {
        Path r=repo(true);var s=service();
        Files.writeString(r.resolve(".gitattributes"),"file.txt filter=upper -text\n");
        git(r,"config","filter.upper.clean","tr '[:lower:]' '[:upper:]'");
        git(r,"config","filter.upper.required","true");
        Files.writeString(r.resolve("file.txt"),"saved alpha\r\n");
        var result=write(s,prepare(s,r,"file.txt",RepositoryStage.Action.STAGE));
        assertEquals(RepositoryStage.Outcome.APPLIED,result.outcome(),result.message());
        assertEquals("SAVED ALPHA\r\n",git(r,"show",":file.txt"));
        assertEquals("saved alpha\r\n",Files.readString(r.resolve("file.txt")));
    }
    @Test void executableBitIsPinnedAndUnsupportedSymlinkIsExplicit() throws Exception {
        Path r=repo(true);var s=service();Files.writeString(r.resolve("file.txt"),"saved\n");
        git(r,"config","core.filemode","true");
        var request=prepare(s,r,"file.txt",RepositoryStage.Action.STAGE);
        assertTrue(r.resolve("file.txt").toFile().setExecutable(true));
        assertFalse(write(s,request).succeeded());assertEquals("base\n",git(r,"show",":file.txt"));
        assertTrue(write(s,prepare(s,r,"file.txt",RepositoryStage.Action.STAGE)).succeeded());
        assertTrue(git(r,"ls-files","--stage").startsWith("100755 "));
        Files.createSymbolicLink(r.resolve("link.txt"),Path.of("file.txt"));
        var snap=status(s,r);var e=snap.entries().stream().filter(v->v.path().label().equals("link.txt")).findFirst().orElseThrow();
        assertInstanceOf(RepositoryStage.Failure.class,s.prepareStage(new RepositoryComparison.Request(snap.location(),snap.head(),e,RepositoryComparison.Kind.UNSTAGED),RepositoryStage.Action.STAGE,()->false));
    }
    @Test void indexAndIdentityRefreshAreReadOnlyAndConfigLockIsNeverTakenOver() throws Exception {
        Path r=repo(true);var s=service();byte[] config=Files.readAllBytes(r.resolve(".git/config")),index=Files.readAllBytes(r.resolve(".git/index"));
        var before=assertInstanceOf(RepositoryIdentity.Ready.class,s.identity(r.toUri().toString(),RepositoryIdentity.Scope.REPOSITORY,()->false)).snapshot();
        assertFalse(preview(s,r).available());assertArrayEquals(config,Files.readAllBytes(r.resolve(".git/config")));assertArrayEquals(index,Files.readAllBytes(r.resolve(".git/index")));
        Path lock=r.resolve(".git/config.lock");Files.writeString(lock,"foreign lock");
        var result=write(s,new RepositoryIdentity.Change(before,"Other","other@example.invalid"));assertFalse(result.succeeded());
        assertEquals("foreign lock",Files.readString(lock));assertArrayEquals(config,Files.readAllBytes(r.resolve(".git/config")));
    }
    @Test void referenceTransactionHookIsForwardedAndItsRejectionDoesNotClaimAnUnchangedIndex() throws Exception {
        Path r=repo(true);var s=service();Files.writeString(r.resolve("file.txt"),"index\n");git(r,"add",".");
        Path pre=r.resolve(".git/hooks/pre-commit");Files.writeString(pre,"#!/bin/sh\nprintf 'from hook\\n' > hook.txt\ngit add hook.txt\n");assertTrue(pre.toFile().setExecutable(true));
        Path ref=r.resolve(".git/hooks/reference-transaction");Files.writeString(ref,"#!/bin/sh\necho reference-hook-rejected >&2\nexit 1\n");assertTrue(ref.toFile().setExecutable(true));
        var result=write(s,new RepositoryCommit.Request(preview(s,r),"reference test"));
        assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome(),result.message());
        assertEquals("base",git(r,"show","-s","--format=%s").strip());assertEquals("from hook\n",git(r,"show",":hook.txt"));
        assertTrue(result.message().contains("Index changed"),result.message());
    }
    @Test void postCommitHeadChangeIsNotAttributedToTheCreatedCommit() throws Exception {
        Path r=repo(true);var s=service();String before=git(r,"rev-parse","HEAD").strip();Files.writeString(r.resolve("file.txt"),"index\n");git(r,"add",".");
        Path hook=r.resolve(".git/hooks/post-commit");Files.writeString(hook,"#!/bin/sh\ngit reset --soft HEAD^\n");assertTrue(hook.toFile().setExecutable(true));
        var result=write(s,new RepositoryCommit.Request(preview(s,r),"created before hook"));
        assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome(),result.message());
        assertEquals(before,git(r,"rev-parse","HEAD").strip());assertNotEquals(before,result.objectId());
        assertEquals("created before hook",git(r,"show","-s","--format=%s",result.objectId()).strip());
        assertTrue(result.message().contains("HEAD changed after creating commit"),result.message());
    }
    @Test void anExternalOriginalPathIndexEntryIsNotOverwrittenByUnstageRename() throws Exception {
        Path r=repo(true);var s=service();git(r,"mv","file.txt","renamed.txt");
        var request=prepare(s,r,"renamed.txt",RepositoryStage.Action.UNSTAGE);
        Files.writeString(r.resolve("file.txt"),"external original\n");git(r,"add","file.txt");
        var result=write(s,request);assertFalse(result.succeeded());
        assertEquals("external original\n",git(r,"show",":file.txt"));assertEquals("base\n",git(r,"show",":renamed.txt"));
        assertEquals(RepositoryStage.Outcome.CHANGED,result.outcome());
    }
    @Test void aCleanTrackedSavedVersionCanBePinnedForDirtyDocumentSaveAndStage() throws Exception {
        Path r=repo(true);var s=service();var snap=status(s,r);
        var e=new RepositorySnapshot.Entry(new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),null,RepositorySnapshot.Change.NONE,RepositorySnapshot.Change.NONE,false,RepositorySnapshot.Submodule.NONE);
        var p=s.prepareStage(new RepositoryComparison.Request(snap.location(),snap.head(),e,RepositoryComparison.Kind.UNSTAGED),RepositoryStage.Action.STAGE,()->false);
        var request=assertInstanceOf(RepositoryStage.Prepared.class,p).request();byte[] index=Files.readAllBytes(r.resolve(".git/index"));
        assertTrue(request.applicable());var result=write(s,request);assertTrue(result.succeeded(),result.message());
        assertTrue(result.message().contains("already contains"));assertEquals("",git(r,"diff","--cached","--name-only"));assertEquals("base\n",Files.readString(r.resolve("file.txt")));
    }
    @Test void nativeCommitGuardRefusesAnIndexChangeAfterAdmissionBeforeUserHooks() throws Exception {
        Path r=repo(true);var s=service();Files.writeString(r.resolve("file.txt"),"approved\n");git(r,"add",".");var preview=preview(s,r);
        Path barrier=directory.resolve("commit-ready"),release=directory.resolve("commit-release"),wrapper=directory.resolve("controlled-git.sh");
        String qReady="'"+barrier+"'",qRelease="'"+release+"'";
        Files.writeString(wrapper,"#!/bin/sh\nfor argument do\nif test \"$argument\" = commit; then\n: > "+qReady+"\nwhile test ! -f "+qRelease+"; do sleep 0.01; done\nfi\ndone\nexec git \"$@\"\n");
        assertTrue(wrapper.toFile().setExecutable(true));var controlled=service(wrapper.toString());var worker=java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var future=worker.submit(()->write(controlled,new RepositoryCommit.Request(preview,"guarded")));
            assertTimeoutPreemptively(Duration.ofSeconds(10),()->{while(!Files.exists(barrier))Thread.sleep(10);});
            Files.writeString(r.resolve("file.txt"),"external before native commit\n");git(r,"add",".");Files.writeString(release,"go");
            var result=future.get(15,TimeUnit.SECONDS);assertFalse(result.succeeded(),result.message());
            assertEquals("base",git(r,"show","-s","--format=%s").strip());assertEquals("external before native commit\n",git(r,"show",":file.txt"));
            assertTrue(result.message().contains("Index changed"),result.message());
        }finally{Files.writeString(release,"go");worker.shutdownNow();}
    }
    private RepositoryCommit.Preview preview(GitCliRepositoryService s,Path r){return assertInstanceOf(RepositoryCommit.Ready.class,s.prepareCommit(r.toUri().toString(),()->false)).preview();}
    private String git(Path repo,String... args) throws Exception {
        var command=new ArrayList<>(List.of("git","--no-optional-locks")); command.addAll(List.of(args));
        var builder=new ProcessBuilder(command).directory(repo.toFile());
        builder.environment().keySet().removeIf(k->k.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM","1"); builder.environment().put("HOME",directory.resolve("home").toString());
        builder.environment().put("XDG_CONFIG_HOME",directory.resolve("home/config").toString());
        var p=builder.start(); byte[] out=p.getInputStream().readAllBytes(),err=p.getErrorStream().readAllBytes();
        assertTrue(p.waitFor(15,TimeUnit.SECONDS));assertEquals(0,p.exitValue(),new String(err,StandardCharsets.UTF_8));return new String(out,StandardCharsets.UTF_8);
    }
}
