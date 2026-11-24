package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryStash.*;
import java.nio.file.*;
import java.util.*;
import java.util.stream.*;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.*;

/** The oracle runs native operations in a physical copy of the original repository. */
class GitPreparedMetadataTest {
    @TempDir Path root;
    static Stream<Arguments> cases(){return Stream.of(false,true).flatMap(packed->IntStream.range(0,3).boxed().flatMap(selected->Stream.of(Action.DROP,Action.APPLY_DROP).map(action->Arguments.of(packed,selected,action))));}
    @ParameterizedTest @MethodSource("cases")
    void exactNativeMetadataAndSavedLayersSurviveDuplicateObjectsAndPackedRefs(boolean packed,int selected,Action action)throws Exception {
        var t=new GitStashTest();t.root=root;t.fixture();
        t.file("file.txt","first saved\n");var first=t.stash("first");
        t.file("file.txt","second saved\n");t.stash("second");
        t.git("stash","store","-m","duplicate first",first.objectId());
        if(packed)t.git("pack-refs","--all","--prune");
        Path oracle=root.resolve("oracle");
        try(var files=Files.walk(t.f.work)){
            for(Path file:files.toList()){
                Path target=oracle.resolve(t.f.work.relativize(file));
                if(Files.isDirectory(file))Files.createDirectories(target);
                else Files.copy(file,target,StandardCopyOption.COPY_ATTRIBUTES);
            }
        }
        var catalog=t.catalog();var entry=catalog.entries().get(selected);
        if(action==Action.APPLY_DROP)t.f.git(oracle,"stash","apply","--index",entry.objectId());
        t.f.git(oracle,"stash","drop","--quiet",entry.selector());
        var result=t.write(t.plan(new Selection(catalog,entry,action,"",List.of(),false,false,true,"")));
        assertTrue(result.succeeded(),result.message());
        for(String name:List.of("packed-refs","logs/refs/stash","refs/stash")){
            Path actual=t.f.work.resolve(".git").resolve(name),expected=oracle.resolve(".git").resolve(name);
            assertEquals(Files.exists(expected),Files.exists(actual),name);
            if(Files.exists(expected))assertArrayEquals(Files.readAllBytes(expected),Files.readAllBytes(actual),name);
        }
        assertArrayEquals(Files.readAllBytes(oracle.resolve("file.txt")),Files.readAllBytes(t.f.work.resolve("file.txt")));
        assertEquals(t.f.git(oracle,"ls-files","--stage","-z"),t.git("ls-files","--stage","-z"));
        assertFalse(Files.exists(t.f.work.resolve(".git/index.lock")));
        assertFalse(Files.exists(t.f.work.resolve(".git/packed-refs.lock")));
        assertFalse(Files.exists(t.f.work.resolve(".git/refs/stash.lock")));
    }
}
