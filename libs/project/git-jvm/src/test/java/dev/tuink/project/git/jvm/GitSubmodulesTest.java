package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositorySubmodules.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitSubmodulesTest {
    @TempDir Path root;GitNetworkTest f;Path child,checkout;String initial,next;
    @BeforeEach void setup()throws Exception {
        f=new GitNetworkTest();f.root=root;f.fixture();Files.writeString(f.home.resolve(".gitconfig"),"[protocol \"file\"]\n allow = always\n");
        child=root.resolve("child-source");checkout=f.work.resolve("child space");f.git(root,"init","--initial-branch=main",child.toString());Files.writeString(child.resolve("file.txt"),"child base\n");f.git(child,"add",".");f.git(child,"commit","-m","CHILD BASE");initial=f.git(child,"rev-parse","HEAD").strip();
        git("submodule","add",child.toString(),"child space");git("commit","-am","ADD CHILD");Files.writeString(child.resolve("incoming.txt"),"incoming\n");f.git(child,"add",".");f.git(child,"commit","-m","CHILD NEXT");next=f.git(child,"rev-parse","HEAD").strip();
    }
    String git(String...args)throws Exception{return f.git(f.work,args);}
    Catalog catalog(){var r=f.service.submodules(f.context(),()->false);return assertInstanceOf(Ready.class,r,r.toString()).catalog();}
    Plan plan(Action action){var catalog=catalog();var r=f.service.prepareSubmodule(new Spec(catalog,catalog.entries().getFirst(),action),()->false);return assertInstanceOf(Prepared.class,r,r.toString()).plan();}
    RepositoryWrite.Result write(Plan plan){return f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);}
    void targetNext()throws Exception{git("update-index","--cacheinfo","160000,"+next+",child space");}
    @Test void updateFetchesTheExactStagedTargetWithoutStagingOrCommittingTheParent()throws Exception {
        targetNext();String head=git("rev-parse","HEAD"),index=git("ls-files","--stage");var entry=catalog().entries().getFirst();assertTrue(entry.initialized());assertEquals(initial,entry.currentId());assertEquals(next,entry.targetId());
        var p=plan(Action.UPDATE);var result=write(p);assertTrue(result.succeeded(),result.message());assertTrue(f.service.checkWrite(p,result.token()).succeeded());assertEquals(next,f.git(checkout,"rev-parse","HEAD").strip());assertEquals(index,git("ls-files","--stage"));assertEquals(head,git("rev-parse","HEAD"));assertEquals("incoming\n",Files.readString(checkout.resolve("incoming.txt")));
    }
    @Test void initializeAndUpdateAnUninitializedCheckoutKeepSeparateNativeStates()throws Exception {
        git("submodule","deinit","--","child space");var entry=catalog().entries().getFirst();assertFalse(entry.initialized());assertFalse(entry.registered());String index=git("ls-files","--stage");
        var result=write(plan(Action.INITIALIZE));assertTrue(result.succeeded(),result.message());entry=catalog().entries().getFirst();assertTrue(entry.registered());assertFalse(entry.initialized());
        result=write(plan(Action.UPDATE));assertTrue(result.succeeded(),result.message());assertEquals(initial,f.git(checkout,"rev-parse","HEAD").strip());assertEquals(index,git("ls-files","--stage"));
    }
    @Test void dirtyChildAndIgnoredFuturePathAreKeptInsteadOfForcedCheckout()throws Exception {
        targetNext();Files.writeString(checkout.resolve("file.txt"),"dirty child\n");var catalog=catalog();assertTrue(catalog.entries().getFirst().dirty());assertInstanceOf(Failure.class,f.service.prepareSubmodule(new Spec(catalog,catalog.entries().getFirst(),Action.UPDATE),()->false));assertEquals("dirty child\n",Files.readString(checkout.resolve("file.txt")));f.git(checkout,"restore","file.txt");
        Path admin=Path.of(f.git(checkout,"rev-parse","--absolute-git-dir").strip());Files.writeString(admin.resolve("info/exclude"),"incoming.txt\n");Files.writeString(checkout.resolve("incoming.txt"),"ignored draft\n");var p=plan(Action.UPDATE);var result=write(p);assertFalse(result.succeeded(),result.message());assertEquals("ignored draft\n",Files.readString(checkout.resolve("incoming.txt")));assertEquals(initial,f.git(checkout,"rev-parse","HEAD").strip());
    }
    @Test void staleChildAndParentConfigurationRevokeTheReviewedUpdate()throws Exception {
        targetNext();var p=plan(Action.UPDATE);Files.writeString(checkout.resolve("file.txt"),"external edit\n");assertFalse(write(p).succeeded());assertEquals("external edit\n",Files.readString(checkout.resolve("file.txt")));f.git(checkout,"restore","file.txt");p=plan(Action.UPDATE);git("config","submodule.child space.url",root.resolve("other-child").toString());assertFalse(write(p).succeeded());assertEquals(initial,f.git(checkout,"rev-parse","HEAD").strip());
    }
    @Test void unavailableRemoteCancellationAndChildIndexLockPreserveBothRepositories()throws Exception {
        targetNext();var p=plan(Action.UPDATE);assertFalse(f.service.write(p,RepositoryOperation.Monitor.NONE,()->true).succeeded());assertEquals(initial,f.git(checkout,"rev-parse","HEAD").strip());
        Path admin=Path.of(f.git(checkout,"rev-parse","--absolute-git-dir").strip());Files.writeString(admin.resolve("index.lock"),"external lock");var r=write(p);assertFalse(r.succeeded());assertEquals("external lock",Files.readString(admin.resolve("index.lock")));assertEquals(initial,f.git(checkout,"rev-parse","HEAD").strip());Files.delete(admin.resolve("index.lock"));
        Files.writeString(child.resolve("third.txt"),"new target\n");f.git(child,"add",".");f.git(child,"commit","-m","THIRD");next=f.git(child,"rev-parse","HEAD").strip();targetNext();f.git(checkout,"remote","set-url","origin",root.resolve("missing-server").toString());p=plan(Action.UPDATE);r=write(p);assertFalse(r.succeeded());assertEquals(initial,f.git(checkout,"rev-parse","HEAD").strip());assertEquals(next,catalog().entries().getFirst().targetId());
    }
}
