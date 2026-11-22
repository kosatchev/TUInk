package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.file.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitDeletedFileTest {
    @TempDir Path root;
    private final GitCliRepositoryService service = new GitCliRepositoryService();

    @Test void unstagedDeletionUsesTheIndexAndRestorationKeepsItsBytesUnchanged() throws Exception {
        init(); Path file = root.resolve("file.txt");
        Files.writeString(file, "committed\n"); commit();
        Files.writeString(file, "staged\n"); git("add", "--", "file.txt"); Files.delete(file);
        var saved = saved("file.txt");
        assertEquals(RepositoryDeletedFile.Source.INDEX, saved.source());
        assertEquals("staged\n", String.join("", saved.lines()));
        byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        assertInstanceOf(RepositoryDeletedFile.Restored.class, service.restoreDeletedFile(saved, () -> false));
        assertEquals("staged\n", Files.readString(file));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
        try (var files = Files.list(root)) { assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".tuink-restore-"))); }
    }

    @Test void stagedDeletionUsesHeadAndDoesNotUndoTheIndexDeletion() throws Exception {
        init(); Path file = root.resolve("file.txt"); Files.writeString(file, "original\n"); commit();
        git("rm", "--", "file.txt");
        var saved = saved("file.txt"); assertEquals(RepositoryDeletedFile.Source.HEAD, saved.source());
        byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        assertInstanceOf(RepositoryDeletedFile.Restored.class, service.restoreDeletedFile(saved, () -> false));
        assertEquals("original\n", Files.readString(file));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
    }

    @Test void recreatedFilesAndChangedIndexVersionsAreNeverOverwritten() throws Exception {
        init(); Path file = root.resolve("file.txt"); Files.writeString(file, "original\n"); commit(); Files.delete(file);
        var saved = saved("file.txt");
        Files.writeString(file, "newer\n");
        assertInstanceOf(RepositoryDeletedFile.Failure.class, service.restoreDeletedFile(saved, () -> false));
        assertEquals("newer\n", Files.readString(file));
        git("add", "--", "file.txt"); Files.delete(file);
        assertInstanceOf(RepositoryDeletedFile.Failure.class, service.restoreDeletedFile(saved, () -> false));
        assertFalse(Files.exists(file));
    }

    @Test void checkoutConversionAndExecutableModeArePreservedWhenMissingParentsAreRecreated() throws Exception {
        init(); git("config", "core.autocrlf", "true");
        Path file = Files.createDirectories(root.resolve("gone")).resolve("file.txt");
        Files.writeString(file, "line\n");
        var mode = Files.getPosixFilePermissions(file); mode.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);
        Files.setPosixFilePermissions(file, mode); commit(); Files.delete(file); Files.delete(file.getParent());
        var saved = saved("gone/file.txt");
        assertEquals("100755", saved.mode());
        assertInstanceOf(RepositoryDeletedFile.Restored.class, service.restoreDeletedFile(saved, () -> false));
        assertArrayEquals("line\r\n".getBytes(java.nio.charset.StandardCharsets.UTF_8), Files.readAllBytes(file));
        assertTrue(Files.isExecutable(file));
    }

    @Test void binaryDataCanBeRestoredWithoutPretendingItIsAnEmptyTextFile() throws Exception {
        init(); Path file = root.resolve("file.bin"); byte[] bytes = new byte[] {0, 1, -1, 10, 42};
        Files.write(file, bytes); commit(); Files.delete(file);
        var saved = saved("file.bin"); assertFalse(saved.notice().isBlank()); assertTrue(saved.lines().isEmpty());
        assertInstanceOf(RepositoryDeletedFile.Restored.class, service.restoreDeletedFile(saved, () -> false));
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test void filesLargerThanTheTextPreviewLimitRestoreThroughStreaming() throws Exception {
        init(); Path file = root.resolve("large.txt");
        String text = "x".repeat(GitComparison.MAX_BYTES + 128); Files.writeString(file, text); commit(); Files.delete(file);
        var saved = saved("large.txt"); assertFalse(saved.notice().isBlank()); assertTrue(saved.lines().isEmpty());
        assertInstanceOf(RepositoryDeletedFile.Restored.class, service.restoreDeletedFile(saved, () -> false));
        assertEquals(text, Files.readString(file));
    }

    @Test void retargetedParentsCannotRestoreOutsideTheWorktree() throws Exception {
        init(); Path parent = Files.createDirectory(root.resolve("gone")), file = parent.resolve("file.txt");
        Files.writeString(file, "original"); commit(); Files.delete(file); Files.delete(parent);
        var saved = saved("gone/file.txt");
        Path outside = Files.createTempDirectory(root.getParent(), "outside-restore-");
        try {
            Files.createSymbolicLink(parent, outside);
            assertInstanceOf(RepositoryDeletedFile.Failure.class, service.restoreDeletedFile(saved, () -> false));
            assertFalse(Files.exists(outside.resolve("file.txt")));
        } finally { Files.delete(parent); Files.delete(outside); }
    }

    private RepositoryDeletedFile.Content saved(String name) {
        var snapshot = assertInstanceOf(RepositoryService.Ready.class, service.status(root.toUri().toString(), () -> false)).snapshot();
        var entry = snapshot.entries().stream().filter(value -> value.path().utf8().orElse("").equals(name)).findFirst().orElseThrow();
        var kind = entry.index() == RepositorySnapshot.Change.DELETED ? RepositoryComparison.Kind.STAGED : RepositoryComparison.Kind.UNSTAGED;
        var request = new RepositoryComparison.Request(snapshot.location(), snapshot.head(), entry, kind);
        return assertInstanceOf(RepositoryDeletedFile.Ready.class, service.deletedFile(request, () -> false)).content();
    }
    private void init() throws Exception { git("init", "-b", "main"); git("config", "core.autocrlf", "false"); }
    private void commit() throws Exception { git("add", "."); git("commit", "-m", "fixture"); }
    private void git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + root.resolve("no-hooks")));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true).start();
        process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output);
    }
}
