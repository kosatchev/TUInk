package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.GitPath;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitPathsTest {
    @TempDir Path directory;

    @Test void unicodeAndUriPunctuationKeepTheirLiteralFilesystemIdentity() throws Exception {
        Path root = Files.createDirectory(directory.resolve("work # % +"));
        for (String name : List.of("nested/кириллица # % +.md", "literal%FF", "replacement-\ufffd", "space name")) {
            var git = new GitPath(name.getBytes(StandardCharsets.UTF_8));
            Path expected = root.resolve(name);
            assertEquals(expected, GitPaths.resolve(root, git));
            assertEquals(git, GitPaths.relative(root, expected));
        }
    }

    @Test void rawNamesCannotAliasEachOtherOrTheirReplacementAndPercentSpellings() throws Exception {
        Assumptions.assumeTrue(File.separatorChar == '/');
        Path root = Files.createDirectory(directory.resolve("work # %"));
        var cases = List.of(new byte[]{'x', (byte) 0xff}, new byte[]{'x', (byte) 0xfe},
            new byte[]{'x', (byte) 0xc3, '('}, "x\ufffd".getBytes(StandardCharsets.UTF_8), "x%FF".getBytes(StandardCharsets.UTF_8));
        var paths = new HashSet<Path>();
        for (int index = 0; index < cases.size(); index++) {
            var git = new GitPath(cases.get(index));
            Path file = GitPaths.resolve(root, git);
            assertTrue(paths.add(file));
            Files.writeString(file, "file-" + index);
            assertArrayEquals(cases.get(index), GitPaths.relative(root, file).bytes());
        }
        assertEquals(Path.of(URI.create(root.toUri().toASCIIString() + "x%FF")), GitPaths.resolve(root, new GitPath(cases.getFirst())));
        for (int index = 0; index < cases.size(); index++)
            assertEquals("file-" + index, Files.readString(GitPaths.resolve(root, new GitPath(cases.get(index)))));
    }

    @Test void aRawWorktreeDirectoryAndNestedRawComponentsRoundTrip() throws Exception {
        Assumptions.assumeTrue(File.separatorChar == '/');
        Path root = Path.of(URI.create(directory.toUri().toASCIIString() + "work-%FE"));
        Files.createDirectory(root);
        var name = new GitPath(new byte[]{'d', (byte) 0xff, '/', 'f', (byte) 0xfe});
        Path file = GitPaths.resolve(root, name);
        Files.createDirectory(file.getParent()); Files.writeString(file, "content");
        assertEquals(name, GitPaths.relative(root, file));
        assertEquals("content", Files.readString(GitPaths.resolve(root, GitPaths.relative(root, file))));
        var ordinary = new GitPath("ordinary.txt".getBytes(StandardCharsets.UTF_8));
        assertEquals(root.resolve("ordinary.txt"), GitPaths.resolve(root, ordinary));
    }

    @Test void relativePathsCannotSelectTheWorktreeRootOrASibling() {
        assertThrows(IllegalArgumentException.class, () -> GitPaths.relative(directory, directory));
        assertThrows(IllegalArgumentException.class, () -> GitPaths.relative(directory, directory.resolveSibling(directory.getFileName() + "-other").resolve("file")));
    }

    @Test void unsupportedHistoricalNamesHaveNoPhysicalAlias() {
        var raw = new GitPath(new byte[]{'x', (byte) 0xff});
        var path = GitPaths.resolveIfSupported(directory, raw);
        if (File.separatorChar == '/') assertEquals(GitPaths.resolve(directory, raw), path.orElseThrow());
        else {
            assertTrue(path.isEmpty());
            assertThrows(IllegalArgumentException.class, () -> GitPaths.resolve(directory, raw));
        }
    }
}
