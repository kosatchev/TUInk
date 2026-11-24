package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitPreparedHooksTest {
    @TempDir Path root;
    private GitStashTest fixture()throws Exception {var t=new GitStashTest();t.root=root;t.fixture();return t;}
    private Path hook(GitStashTest t,String name)throws Exception {
        Path marker=root.resolve("hook-called"),hook=t.f.work.resolve(".git/hooks").resolve(name);
        Files.writeString(hook,"#!/bin/sh\ncat >/dev/null\nprintf 'called\\n' >> '"+marker.toString().replace("'","'\\''")+"'\n");
        assertTrue(hook.toFile().setExecutable(true));return marker;
    }
    @ParameterizedTest @ValueSource(strings={"pre-commit","post-index-change","post-checkout","reference-transaction"})
    void explicitDropDoesNotRunUnrelatedPublicationHooks(String name)throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("drop");Path marker=hook(t,name);
        byte[] index=Files.readAllBytes(t.f.work.resolve(".git/index"));var plan=t.plan(t.selection(RepositoryStash.Action.DROP,entry,false));
        assertEquals("",plan.preparation().notice());var result=t.write(plan);assertTrue(result.succeeded(),result.message());
        assertTrue(t.catalog().entries().isEmpty());assertFalse(Files.exists(marker));assertEquals("base\n",Files.readString(t.f.work.resolve("file.txt")));
        assertArrayEquals(index,Files.readAllBytes(t.f.work.resolve(".git/index")));assertTrue(t.f.service.checkWrite(plan,result.token()).succeeded());
    }
    @ParameterizedTest @ValueSource(strings={"pre-commit","post-checkout","reference-transaction"})
    void applyAndDropIgnoresHooksOutsideItsActualEffects(String name)throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("apply");Path marker=hook(t,name);
        var plan=t.plan(t.selection(RepositoryStash.Action.APPLY_DROP,entry,false));assertEquals("",plan.preparation().notice());
        var result=t.write(plan);assertTrue(result.succeeded(),result.message());assertTrue(t.catalog().entries().isEmpty());
        assertEquals("saved\n",Files.readString(t.f.work.resolve("file.txt")));assertFalse(Files.exists(marker));
    }
    @ParameterizedTest @ValueSource(strings={"post-index-change","post-checkout","reference-transaction"})
    void hooksThatActuallyRunStillDisableAutomaticRemoval(String name)throws Exception {
        var t=fixture();t.file("file.txt","saved\n");var entry=t.stash("branch");Path marker=hook(t,name);
        var plan=t.plan(new RepositoryStash.Selection(t.catalog(),entry,RepositoryStash.Action.BRANCH,"",List.of(),false,false,true,"recovered"));
        assertFalse(plan.preparation().notice().isEmpty());var result=t.write(plan);assertFalse(result.succeeded(),result.message());
        assertTrue(Files.exists(marker));assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
        assertEquals("saved\n",Files.readString(t.f.work.resolve("file.txt")));
    }
}
