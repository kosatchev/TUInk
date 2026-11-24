package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;

class GitIgnoreTest {
    @TempDir Path root;GitNetworkTest f;
    @BeforeEach void fixture()throws Exception {f=new GitNetworkTest();f.root=root;f.fixture();}
    RepositoryIgnore.Rule rule(String name,Path rules){var result=f.service.prepareIgnore(f.context(),new GitPath(name.getBytes(StandardCharsets.UTF_8)),rules.toUri().toString(),()->false);return assertInstanceOf(RepositoryIgnore.Ready.class,result,result.toString()).rule();}
    @Test void rulesEscapeLiteralNamesInsteadOfIgnoringTheirGlobNeighbours()throws Exception {
        for(String name:List.of("#literal.txt","!literal.txt","space end ","bracket[1].txt","question?.txt","star*.txt","back\\slash.txt","tab\tname","кириллица.md")) {
            Files.writeString(f.work.resolve(name),"data");var rule=rule(name,f.work.resolve(".gitignore"));assertFalse(rule.tracked());Files.writeString(f.work.resolve(".gitignore"),rule.pattern()+"\n");assertEquals("",f.git(f.work,"check-ignore","--quiet","--",name));
        }
        Files.writeString(f.work.resolve("bracket1.txt"),"neighbour");Files.writeString(f.work.resolve(".gitignore"),rule("bracket[1].txt",f.work.resolve(".gitignore")).pattern()+"\n");assertFalse(f.git(f.work,"ls-files","--others","--exclude-standard").contains("bracket[1].txt\n"));assertTrue(f.git(f.work,"ls-files","--others","--exclude-standard").contains("bracket1.txt\n"));
    }
    @Test void nestedRulesAreRelativeToTheChosenAncestorAndPreparationNeverWrites()throws Exception {
        Path folder=Files.createDirectories(f.work.resolve("nested/child"));Files.writeString(folder.resolve("file name"),"data");Path rules=f.work.resolve("nested/.gitignore");byte[] old="\ufeff# existing\r\nkeep\r\n".getBytes(StandardCharsets.UTF_8);Files.write(rules,old);byte[] index=Files.readAllBytes(f.work.resolve(".git/index"));
        var rule=rule("nested/child/file name",rules);assertEquals("/child/file\\ name",rule.pattern());assertArrayEquals(old,Files.readAllBytes(rules));assertArrayEquals(index,Files.readAllBytes(f.work.resolve(".git/index")));assertEquals("data",Files.readString(folder.resolve("file name")));
        var directory=rule("nested/child",rules);assertTrue(directory.directory());assertEquals("/child/",directory.pattern());Files.writeString(rules,directory.pattern()+"\n");assertEquals("nested/child/file name",f.git(f.work,"check-ignore","--","nested/child/file name").strip());
    }
    @Test void rawNamesAreExplicitlyRefusedInsteadOfProducingARuleForAReplacementSpelling() throws Exception {
        Assumptions.assumeTrue(java.io.File.separatorChar == '/');
        Path raw=Path.of(java.net.URI.create(f.work.toUri()+"raw-%FF"));Files.writeString(raw,"raw");
        Files.writeString(f.work.resolve("raw-\ufffd"),"different file");
        var result=f.service.prepareIgnore(f.context(),new GitPath(new byte[]{'r','a','w','-',(byte)0xff}),f.work.resolve(".gitignore").toUri().toString(),()->false);
        var failure=assertInstanceOf(RepositoryIgnore.Failure.class,result);
        assertTrue(failure.message().contains("requires a UTF-8 path"),failure.message());
        assertFalse(Files.exists(f.work.resolve(".gitignore")));
        assertEquals("raw",Files.readString(raw));assertEquals("different file",Files.readString(f.work.resolve("raw-\ufffd")));
    }

    @Test void trackedPathsAreExplainedAndUnsafeOrUnrepresentableRulesAreRefused()throws Exception {
        assertTrue(rule("file.txt",f.work.resolve(".gitignore")).tracked());
        for(String name:List.of(".git/config","line\nname"))assertInstanceOf(RepositoryIgnore.Failure.class,f.service.prepareIgnore(f.context(),new GitPath(name.getBytes(StandardCharsets.UTF_8)),f.work.resolve(".gitignore").toUri().toString(),()->false));
        assertInstanceOf(RepositoryIgnore.Failure.class,f.service.prepareIgnore(f.context(),new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),root.resolve(".gitignore").toUri().toString(),()->false));
        Path target=root.resolve("outside-rules");Files.writeString(target,"keep\n");Files.createSymbolicLink(f.work.resolve(".gitignore"),target);assertInstanceOf(RepositoryIgnore.Failure.class,f.service.prepareIgnore(f.context(),new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)),f.work.resolve(".gitignore").toUri().toString(),()->false));assertEquals("keep\n",Files.readString(target));
    }
}
