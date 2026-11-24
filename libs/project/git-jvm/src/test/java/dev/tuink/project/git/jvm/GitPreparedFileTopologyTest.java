package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

class GitPreparedFileTopologyTest {
    @TempDir Path root;
    private GitStashTest fixture(boolean directory)throws Exception {
        var t=new GitStashTest();t.root=root;t.fixture();shape(t,directory,"base\n");t.git("add",".");t.git("commit","-m","BASE SHAPE");return t;
    }
    private void shape(GitStashTest t,boolean directory,String content)throws Exception {
        if(directory)Files.createDirectories(t.f.work.resolve("node/sub/deep"));
        t.file(directory?"node/sub/deep/child.txt":"node",content);
    }
    private void replace(GitStashTest t,boolean directory)throws Exception {t.git("rm","-r","node");shape(t,directory,"replacement\n");t.git("add",".");}
    static Stream<Arguments> imports(){return Stream.of(RepositoryPatchTransfer.Scope.values()).flatMap(scope->Stream.of(false,true).map(directory->Arguments.of(scope,directory)));}
    @ParameterizedTest @MethodSource("imports")
    void patchImportHandlesBothShapesInEveryDestination(RepositoryPatchTransfer.Scope scope,boolean directory)throws Exception {
        var t=fixture(!directory);replace(t,directory);Path input=root.resolve("shape.patch");
        Files.writeString(input,t.git("diff","--cached","--binary","--full-index","--no-renames"));t.git("reset","--hard","HEAD");
        var spec=new RepositoryPatchTransfer.Spec(t.f.context(),RepositoryPatchTransfer.Action.IMPORT_PATCH,input.toUri().toString(),scope,"","",null);
        var prepared=t.f.service.preparePatchTransfer(spec,()->false);
        var plan=assertInstanceOf(RepositoryPatchTransfer.PlanReady.class,prepared,prepared.toString()).plan();
        var result=t.f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);assertTrue(result.succeeded(),result.message());
        boolean diskDirectory=scope==RepositoryPatchTransfer.Scope.INDEX?!directory:directory;
        assertEquals(scope==RepositoryPatchTransfer.Scope.INDEX?"base\n":"replacement\n",Files.readString(t.f.work.resolve(diskDirectory?"node/sub/deep/child.txt":"node")));
        boolean indexDirectory=scope==RepositoryPatchTransfer.Scope.WORKING?!directory:directory;
        assertEquals(scope==RepositoryPatchTransfer.Scope.WORKING?"base\n":"replacement\n",t.git("show",indexDirectory?":node/sub/deep/child.txt":":node"));
        assertTrue(t.f.service.checkWrite(plan,result.token()).succeeded());
    }
    @ParameterizedTest @ValueSource(booleans={false,true})
    void stashBranchRestoresEitherShapeAndDropsOnlyAfterVerification(boolean directory)throws Exception {
        var t=fixture(directory);t.file("file.txt","saved edit\n");var entry=t.stash("saved");replace(t,!directory);t.git("commit","-m","NEW SHAPE");
        if(!directory)Files.createDirectories(t.f.work.resolve("node/extra/empty"));
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),entry,RepositoryStash.Action.BRANCH,"",List.of(),false,false,true,"recovered"));
        var result=t.write(plan);assertTrue(result.succeeded(),result.message());assertEquals("recovered",t.git("branch","--show-current").strip());
        assertEquals("base\n",Files.readString(t.f.work.resolve(directory?"node/sub/deep/child.txt":"node")));
        assertEquals("saved edit\n",Files.readString(t.f.work.resolve("file.txt")));assertTrue(t.catalog().entries().isEmpty());
    }
    @Test void anIgnoredDescendantArrivingAfterPatchReviewRefusesBeforeDisplacingAnyFile()throws Exception {
        var t=fixture(true);replace(t,false);Path input=root.resolve("shape.patch");Files.writeString(input,t.git("diff","--cached","--binary","--full-index","--no-renames"));t.git("reset","--hard","HEAD");
        Files.writeString(t.f.work.resolve(".git/info/exclude"),"precious.txt\n");
        var spec=new RepositoryPatchTransfer.Spec(t.f.context(),RepositoryPatchTransfer.Action.IMPORT_PATCH,input.toUri().toString(),RepositoryPatchTransfer.Scope.BOTH,"","",null);
        var prepared=t.f.service.preparePatchTransfer(spec,()->false);var plan=assertInstanceOf(RepositoryPatchTransfer.PlanReady.class,prepared,prepared.toString()).plan();
        t.file("node/sub/precious.txt","unique local data\n");byte[] index=Files.readAllBytes(t.f.work.resolve(".git/index"));String head=t.git("rev-parse","HEAD");
        var result=t.f.service.write(plan,RepositoryOperation.Monitor.NONE,()->false);assertFalse(result.succeeded());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());
        assertEquals("base\n",Files.readString(t.f.work.resolve("node/sub/deep/child.txt")));assertEquals("unique local data\n",Files.readString(t.f.work.resolve("node/sub/precious.txt")));
        assertArrayEquals(index,Files.readAllBytes(t.f.work.resolve(".git/index")));assertEquals(head,t.git("rev-parse","HEAD"));
    }
}
