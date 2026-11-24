package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBisect.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class GitBisectTest {
    @TempDir Path root;GitNetworkTest f;List<String> ids;
    @BeforeEach void fixture()throws Exception {
        f=new GitNetworkTest();f.root=root;f.fixture();ids=new ArrayList<>();
        for(int i=0;i<7;i++){Files.writeString(f.work.resolve("file.txt"),i+"\n");git("add","file.txt");git("commit","-m","REV "+i);ids.add(git("rev-parse","HEAD").strip());}
    }
    String git(String...args)throws Exception{return f.git(f.work,args);}
    State state(){var r=f.service.bisectState(f.context(),()->false);return assertInstanceOf(StateReady.class,r,r.toString()).state();}
    Spec spec(Action action){return new Spec(f.context(),action,ids.getFirst(),ids.getLast());}
    Plan plan(Action action){var r=f.service.prepareBisect(spec(action),()->false);return assertInstanceOf(PlanReady.class,r,r.toString()).plan();}
    RepositoryWrite.Result write(Plan p){return f.service.write(p,RepositoryOperation.Monitor.NONE,()->false);}
    void run(Action action){var r=write(plan(action));assertTrue(r.succeeded(),r.message());}
    @Test void manualMarksFindTheKnownBadRevisionAndResetRestoresTheActualOriginalCheckout()throws Exception {
        Files.writeString(f.work.resolve("untracked.keep"),"kept\n");run(Action.START);assertTrue(state().active());assertEquals(RepositoryMerge.Kind.BISECT,state().operation().kind());
        for(int i=0;i<12&&state().found().isBlank();i++){int value=Integer.parseInt(Files.readString(f.work.resolve("file.txt")).strip());run(value>=4?Action.BAD:Action.GOOD);}
        assertEquals(ids.get(4),state().found());assertEquals(ids.getLast(),git("rev-parse","main").strip());assertEquals("kept\n",Files.readString(f.work.resolve("untracked.keep")));
        var reset=plan(Action.RESET);var r=write(reset);assertTrue(r.succeeded(),r.message());assertTrue(f.service.checkWrite(reset,r.token()).succeeded());assertFalse(state().active());assertEquals("main",git("branch","--show-current").strip());assertEquals(ids.getLast(),git("rev-parse","HEAD").strip());assertEquals("6\n",git("show",":file.txt"));assertEquals("6\n",Files.readString(f.work.resolve("file.txt")));
    }
    @ParameterizedTest
    @CsvSource({"bad,good,false","bad,good,true","broken,working,false","broken,working,true"})
    void completedBisectRecognizesNativeResultFormatsAndRequiresExplicitReset(String badTerm,String goodTerm,boolean quoted)throws Exception {
        git("bisect","start","--term-new="+badTerm,"--term-old="+goodTerm,ids.get(4),ids.get(3),"--");
        Path logPath=f.work.resolve(".git/BISECT_LOG");String log=Files.readString(logPath);
        String resultLine=log.lines().filter(line->line.startsWith("# first ")).findFirst().orElseThrow();
        assertTrue(resultLine.contains("["+ids.get(4)+"]"));
        String nativePrefix=resultLine.substring(0,resultLine.indexOf('['));
        String renderedTerm=quoted?"'"+badTerm+"'":badTerm;
        Files.writeString(logPath,log.replace(nativePrefix,"# possible first "+renderedTerm+" commit: "));
        assertTrue(state().active());assertEquals("",state().found());
        Files.writeString(logPath,log.replace(nativePrefix,"# first "+renderedTerm+" commit: "));
        var completed=state();assertEquals(ids.get(4),completed.found());assertEquals(badTerm,completed.badTerm());assertEquals(goodTerm,completed.goodTerm());assertTrue(completed.active());
        assertInstanceOf(Failure.class,f.service.prepareBisect(spec(Action.BAD),()->false));
        run(Action.RESET);assertFalse(state().active());assertEquals("main",git("branch","--show-current").strip());assertEquals(ids.getLast(),git("rev-parse","HEAD").strip());
    }
    @Test void skipAndAReopenedServiceKeepNativeStateAndDoNotRunAnAutomaticTest()throws Exception {
        run(Action.START);String skipped=git("rev-parse","HEAD").strip();run(Action.SKIP);assertTrue(state().skipped().contains(skipped));
        f.service=new GitCliRepositoryService("git",f.env,java.time.Duration.ofSeconds(15),8*1024*1024,65536,5000);assertTrue(state().active());assertTrue(state().skipped().contains(skipped));run(Action.RESET);assertFalse(state().active());
    }
    @Test void dirtySavedFilesAndUnsuitableBoundsNeverStartAHiddenCheckout()throws Exception {
        Files.writeString(f.work.resolve("file.txt"),"dirty\n");assertInstanceOf(Failure.class,f.service.prepareBisect(spec(Action.START),()->false));assertEquals(ids.getLast(),git("rev-parse","HEAD").strip());assertEquals("dirty\n",Files.readString(f.work.resolve("file.txt")));git("restore","file.txt");
        assertInstanceOf(Failure.class,f.service.prepareBisect(new Spec(f.context(),Action.START,ids.getLast(),ids.getFirst()),()->false));assertFalse(state().active());assertInstanceOf(Failure.class,f.service.prepareBisect(new Spec(f.context(),Action.START,"missing-ref",ids.getLast()),()->false));
    }
    @Test void ignoredObstructionsArePreservedBeforeNativeBisectCanOverwriteThem()throws Exception {
        String good=ids.getLast();Files.writeString(f.work.resolve("incoming.txt"),"tracked\n");git("add","incoming.txt");git("commit","-m","INCOMING");String bad=git("rev-parse","HEAD").strip();git("reset","--hard",good);Files.writeString(f.work.resolve(".git/info/exclude"),"incoming.txt\n");Files.writeString(f.work.resolve("incoming.txt"),"ignored draft\n");
        assertInstanceOf(Failure.class,f.service.prepareBisect(new Spec(f.context(),Action.START,good,bad),()->false));assertEquals("ignored draft\n",Files.readString(f.work.resolve("incoming.txt")));assertEquals(good,git("rev-parse","HEAD").strip());assertFalse(state().active());
    }
    @Test void externalMarksAndResetInvalidateTheReviewedCurrentRevision()throws Exception {
        run(Action.START);var p=plan(Action.GOOD);git("bisect","good");String head=git("rev-parse","HEAD").strip();assertFalse(write(p).succeeded());assertEquals(head,git("rev-parse","HEAD").strip());
        p=plan(Action.BAD);git("bisect","reset");assertFalse(write(p).succeeded());assertEquals(ids.getLast(),git("rev-parse","HEAD").strip());assertFalse(state().active());
    }
    @Test void cancellationAndIndexLockFailureReportTheActualStateInsteadOfRollback()throws Exception {
        var p=plan(Action.START);assertFalse(f.service.write(p,RepositoryOperation.Monitor.NONE,()->true).succeeded());assertFalse(state().active());Files.writeString(f.work.resolve(".git/index.lock"),"external");
        var r=write(p);assertFalse(r.succeeded());assertEquals("external",Files.readString(f.work.resolve(".git/index.lock")));assertEquals("6\n",Files.readString(f.work.resolve("file.txt")));assertEquals(ids.getLast(),git("rev-parse","HEAD").strip());Files.delete(f.work.resolve(".git/index.lock"));if(state().active())run(Action.RESET);
    }
    @Test void existingCustomTermsAndDetachedStartReturnToTheirOwnOriginalRevision()throws Exception {
        git("switch","--detach",ids.getLast());git("bisect","start","--term-new=broken","--term-old=working",ids.getLast(),ids.getFirst(),"--");var s=state();assertEquals("working",s.goodTerm());assertEquals("broken",s.badTerm());run(Action.GOOD);run(Action.RESET);assertEquals(RepositorySnapshot.HeadKind.DETACHED,f.state().head().kind());assertEquals(ids.getLast(),git("rev-parse","HEAD").strip());
    }
}
