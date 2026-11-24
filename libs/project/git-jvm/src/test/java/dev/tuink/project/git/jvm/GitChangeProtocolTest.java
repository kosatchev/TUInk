package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import com.github.openjson.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitChangeProtocolTest {
    @TempDir Path root;
    private GitStashTest fixture()throws Exception{var t=new GitStashTest();t.root=root;t.fixture();return t;}
    private static GitProcess process(GitStashTest t){return new GitProcess("git",t.f.env,32*1024*1024,65536);}
    private static GitReadContext read(GitStashTest t){return new GitReadContext(process(t),Duration.ofSeconds(30).toNanos(),t.f.state().location(),()->false);}
    private Path journal(GitStashTest t)throws Exception {
        try(var files=Files.list(t.f.work.resolve(".git/tuink/operations"))){return files.findFirst().orElseThrow();}
    }
    private RepositoryOperation.Monitor at(RepositoryOperation.Phase phase,Runnable run){
        var once=new AtomicBoolean();return new RepositoryOperation.Monitor(){@Override public void phase(RepositoryOperation.Phase p){if(p==phase&&once.compareAndSet(false,true))run.run();}};
    }
    private static void unchecked(Throwing run){try{run.run();}catch(Exception failure){throw new IllegalStateException(failure);}}
    @FunctionalInterface private interface Throwing{void run()throws Exception;}

    @Test void interruptionAfterFilePublicationRetainsDurableBeforeAndSavedStashBytes()throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");var plan=t.plan(t.selection(Action.APPLY_DROP,entry,true));
        var result=t.f.service.write(plan,at(RepositoryOperation.Phase.PUBLISHING,()->{throw new IllegalStateException("injected interruption");}),()->false);
        assertFalse(result.succeeded());assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
        Path journal=journal(t);var data=new JSONObject(Files.readString(journal.resolve("manifest.json")));
        assertEquals("INTERRUPTED",data.getString("state"));assertTrue(result.message().contains(journal.toUri().toString()));
        var before=data.getJSONArray("before");boolean found=false;
        for(int i=0;i<before.length();i++){var row=before.getJSONObject(i);if(Arrays.equals("file.txt".getBytes(StandardCharsets.UTF_8),Base64.getDecoder().decode(row.getString("path")))){assertEquals("base\n",Files.readString(journal.resolve("before").resolve(row.getString("artifact"))));found=true;}}
        assertTrue(found);assertTrue(Files.exists(journal.resolve("before.index")));assertFalse(Files.exists(t.f.work.resolve(".git/index.lock")));
        assertTrue(Files.isDirectory(journal.resolve("metadata-before")));assertTrue(Files.isDirectory(journal.resolve("saved-blobs")));
    }
    @Test void completeResultVerificationRejectsAByteChangeAtPublication()throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");var plan=t.plan(t.selection(Action.APPLY_DROP,entry,true));
        var result=t.f.service.write(plan,at(RepositoryOperation.Phase.RECONCILING,()->unchecked(()->t.file("file.txt","external\n"))),()->false);
        assertFalse(result.succeeded());assertEquals("external\n",Files.readString(t.f.work.resolve("file.txt")));assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
        assertEquals("DIVERGED",new JSONObject(Files.readString(journal(t).resolve("manifest.json"))).getString("state"));
        assertFalse(t.f.service.checkWrite(plan,result.token()).succeeded());
    }
    @Test void aChangedReflogWithTheSameTipCannotAuthorizeRemovalOfAnotherEntry()throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("original");var plan=t.plan(t.selection(Action.APPLY_DROP,entry,true));
        var result=t.f.service.write(plan,at(RepositoryOperation.Phase.RECONCILING,()->unchecked(()->{
            // Git suppresses a no-op ref update; two native updates append valid records and restore the same tip.
            t.git("update-ref","--create-reflog","-m","concurrent intermediate","refs/stash",t.git("rev-parse","HEAD").strip());
            t.git("update-ref","--create-reflog","-m","concurrent identical object","refs/stash",entry.objectId());
        })),()->false);
        assertFalse(result.succeeded());assertEquals(3,t.catalog().entries().size());assertEquals("concurrent identical object",t.catalog().entries().getFirst().message());assertEquals("saved\n",Files.readString(t.f.work.resolve("file.txt")));
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void nativeRefLeaseExcludesConcurrentWritersForLooseAndPackedRefs(boolean packed)throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");if(packed)t.git("pack-refs","--all","--prune");
        var read=read(t);var process=process(t);long deadline=System.nanoTime()+Duration.ofSeconds(10).toNanos();
        try(var lease=process.lockRef(read.root(),read.gitDirectory(),"refs/stash",entry.objectId(),root.resolve("no-hooks"),deadline,()->false)){
            assertTrue(Files.exists(t.f.work.resolve(".git/refs/stash.lock")));
            var result=process.readInput(read.root(),List.of("update-ref","-d","refs/stash",entry.objectId()),new byte[0],deadline,()->false);
            assertNotEquals(0,result.exitCode());assertEquals(entry.objectId(),t.git("rev-parse","refs/stash").strip());
        }
        assertFalse(Files.exists(t.f.work.resolve(".git/refs/stash.lock")));
    }
    @Test void externalFiltersAreRefusedWithoutExecutingThemDuringReview()throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");
        var selection=t.selection(Action.APPLY_DROP,entry,false);
        t.file(".gitattributes","file.txt filter=sideeffect\n");t.git("config","filter.sideeffect.clean","touch review-ran-filter; cat");
        var result=t.f.service.prepareStash(selection,()->false);
        assertInstanceOf(Failure.class,result);assertFalse(Files.exists(t.f.work.resolve("review-ran-filter")));
    }
    @Test void nativeStagesAndSemanticFlagsArePartOfTheVerificationIdentity()throws Exception {
        String object="a".repeat(40);String path="file\twith\nraw";
        String debug="  ctime: 1:2\n  mtime: 3:4\n  dev: 1\tino: 2\n  uid: 1\tgid: 2\n  size: 8\tflags: ";
        var ordinary=GitChangeState.Index.read(("100644 "+object+" 0\t"+path+"\0"+debug+"0\n").getBytes(StandardCharsets.UTF_8));
        for(String flags:List.of("8000","20004000","40004000"))assertNotEquals(ordinary,GitChangeState.Index.read(("100644 "+object+" 0\t"+path+"\0"+debug+flags+"\n").getBytes(StandardCharsets.UTF_8)));
        var conflict=GitChangeState.Index.read(("100644 "+object+" 1\t"+path+"\0"+debug+"1000\n"+"100644 "+object+" 2\t"+path+"\0"+debug+"2000\n").getBytes(StandardCharsets.UTF_8));
        assertEquals(2,conflict.entries().size());assertNotEquals(ordinary,conflict);
        assertThrows(java.io.IOException.class,()->GitChangeState.Index.read(("100644 "+object+" 0\t"+path+"\0"+debug+"80000000\n").getBytes(StandardCharsets.UTF_8)));
    }
    @Test void closingAReviewReleasesArtifactsAndRevokesPublication()throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("saved");var plan=t.plan(t.selection(Action.APPLY_DROP,entry,false));var prepared=assertInstanceOf(GitPreparedChange.class,plan.preparation());
        assertTrue(Files.exists(prepared.directory));plan.close();assertFalse(Files.exists(prepared.directory));
        assertFalse(t.write(plan).succeeded());assertEquals("base\n",Files.readString(t.f.work.resolve("file.txt")));assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
    }
    @Test void undeclaredReferenceChangesAreRefusedBeforePublication()throws Exception {
        var t=fixture();var read=read(t);String head=t.git("rev-parse","HEAD");
        assertThrows(java.io.IOException.class,()->GitPreparedChange.prepare(process(t),read,List.of(),List.of(),Duration.ofSeconds(20).toNanos(),sandbox->{
            sandbox.command("update-ref","refs/heads/unreviewed",head.strip());return new GitPreparedChange.Candidate("",false,true);
        }));
        assertEquals(head,t.git("rev-parse","HEAD"));assertFalse(t.git("for-each-ref","--format=%(refname)").contains("unreviewed"));
    }
    @Test void aSymbolicAliasOfStashFollowsThePreparedDirectUpdate()throws Exception {
        var t=fixture();t.file("file.txt","first\n");t.stash("first");t.git("symbolic-ref","refs/tuink-test/stash-alias","refs/stash");t.file("file.txt","second\n");
        var result=t.write(t.plan(new Selection(t.catalog(),null,Action.CREATE,"second",List.of(t.path("file.txt")),false,false,false,"")));
        assertTrue(result.succeeded(),result.message());assertEquals(t.git("rev-parse","refs/stash"),t.git("rev-parse","refs/tuink-test/stash-alias"));assertEquals("base\n",Files.readString(t.f.work.resolve("file.txt")));
    }
}
