package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Native Git and the filesystem are independent result oracles, never reverse-patch applicability. */
class GitPreparedStashRegressionTest {
    @TempDir Path root;
    private GitStashTest fixture() throws Exception {var t=new GitStashTest();t.root=root;t.fixture();return t;}
    private void commit(GitStashTest t,String text)throws Exception {t.file("file.txt",text);t.git("add",".");t.git("commit","-m","BASE");}
    @ParameterizedTest @ValueSource(ints={2,3})
    void aNativeMergeMayChangeContextAroundTheSavedHunk(int offset) throws Exception {
        var t=fixture();String base=String.join("\n",java.util.stream.IntStream.range(0,20).mapToObj(i->"line "+i).toList())+"\n";
        commit(t,base);t.file("file.txt",base.replace("line 4\n","saved 4\n"));var entry=t.stash("saved");
        t.file("file.txt",base.replace("line "+(4+offset)+"\n","newer "+(4+offset)+"\n"));t.git("commit","-am","NEWER");String head=t.git("rev-parse","HEAD").strip();
        t.git("stash","apply","--index",entry.objectId());byte[] expected=Files.readAllBytes(t.f.work.resolve("file.txt"));String index=t.git("ls-files","--stage","-z");t.git("reset","--hard",head);
        var result=t.write(t.plan(new Selection(t.catalog(),entry,Action.APPLY_DROP,"",List.of(),false,false,true,"")));
        assertTrue(result.succeeded(),result.message());assertArrayEquals(expected,Files.readAllBytes(t.f.work.resolve("file.txt")));assertEquals(index,t.git("ls-files","--stage","-z"));assertTrue(t.catalog().entries().isEmpty());
    }
    @Test void trackedEmulatedLinksAreVerifiedAsRawFilesystemEntries() throws Exception {
        var t=fixture();t.file(".gitattributes","selected text\n");Path file=t.f.work.resolve("selected");Files.createSymbolicLink(file,Path.of("base-target"));t.git("add",".");t.git("commit","-m","LINK BASE");
        Files.delete(file);Files.createSymbolicLink(file,Path.of("changed\r\ntarget"));var entry=t.stash("saved link");t.git("config","core.symlinks","false");Files.delete(file);Files.writeString(file,"base-target");
        t.git("stash","apply","--index",entry.objectId());byte[] expected=Files.readAllBytes(file);t.git("reset","--hard","HEAD");
        var result=t.write(t.plan(new Selection(t.catalog(),entry,Action.APPLY_DROP,"",List.of(),false,false,true,"")));
        assertTrue(result.succeeded(),result.message());assertFalse(Files.isSymbolicLink(file));assertArrayEquals(expected,Files.readAllBytes(file));assertTrue(t.catalog().entries().isEmpty());
    }
    @Test void aMatchingHunkInAnotherSectionCannotAuthorizeDrop() throws Exception {
        var t=fixture();String a="SECTION A\nctx1\nctx2\nctx3\nctx4\nold-value\nctx6\nctx7\nctx8\nctx9\n";
        String base=a+a.replace("SECTION A","SECTION B").replace("old-value","saved-value");commit(t,base);t.file("file.txt",base.replace("old-value","saved-value"));var entry=t.stash("first section only");
        t.git("config","core.hooksPath",t.f.work.resolve(".git/hooks").toString());Path hook=t.f.work.resolve(".git/hooks/post-index-change");
        Files.writeString(hook,"#!/bin/sh\nif test \"$(grep -c '^saved-value$' file.txt)\" = 2; then\n sed -i '0,/saved-value/s//old-value/' file.txt\nfi\n");assertTrue(hook.toFile().setExecutable(true));
        var result=t.write(t.plan(new Selection(t.catalog(),entry,Action.APPLY_DROP,"",List.of(),false,false,false,"")));
        assertFalse(result.succeeded(),result.message());assertEquals(RepositoryStage.Outcome.UNCHANGED,result.outcome());assertEquals(entry.objectId(),t.catalog().entries().getFirst().objectId());
        assertEquals(base,Files.readString(t.f.work.resolve("file.txt")));assertTrue(result.message().contains("retained"));
    }
}
