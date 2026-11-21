package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryService.*;
import dev.tuink.project.git.RepositorySnapshot;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitCliRepositoryServiceTest {
    @TempDir Path directory;
    @Test void savedIndexAndWorktreeAreSeparateAndStatusDoesNotRewriteTheIndex() throws Exception {
        Path repo = repository("ordinary");
        Files.writeString(repo.resolve("both.txt"), "base\n"); git(repo, "add", "--", "both.txt"); git(repo, "commit", "-m", "initial");
        Files.writeString(repo.resolve("both.txt"), "staged\n"); git(repo, "add", "--", "both.txt");
        Files.writeString(repo.resolve("both.txt"), "saved after staging\n");
        Files.writeString(repo.resolve("untracked\tline\n名字.txt"), "new");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var modified = Files.getLastModifiedTime(repo.resolve(".git/index"));
        Files.createDirectories(repo.resolve("src/deep"));
        var result = status(repo.resolve("src/deep"));
        assertEquals(repo.toRealPath().toUri().toString(), result.location().workTree());
        var both = result.entries().stream().filter(entry -> entry.path().label().equals("both.txt")).findFirst().orElseThrow();
        assertTrue(both.staged()); assertTrue(both.unstaged());
        assertTrue(result.entries().stream().anyMatch(entry -> entry.untracked() && entry.path().utf8().orElseThrow().contains("\tline\n")));
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertEquals(modified, Files.getLastModifiedTime(repo.resolve(".git/index")));
    }
    @Test void unbornDetachedAndLinkedWorktreesHaveExplicitHeadAndIndependentIdentity() throws Exception {
        Path repo = repository("main");
        assertEquals(RepositorySnapshot.HeadKind.UNBORN, status(repo).head().kind());
        Files.writeString(repo.resolve("file"), "initial"); git(repo, "add", "."); git(repo, "commit", "-m", "initial");
        var main = status(repo);
        Path linked = directory.resolve("linked tree"); git(repo, "worktree", "add", "-b", "topic", linked.toString());
        assertTrue(Files.isRegularFile(linked.resolve(".git")));
        var other = status(linked);
        assertEquals("topic", other.head().name());
        assertEquals(main.location().commonDirectory(), other.location().commonDirectory());
        assertNotEquals(main.location().gitDirectory(), other.location().gitDirectory());
        assertNotEquals(main.location().workTree(), other.location().workTree());
        git(linked, "checkout", "--detach");
        assertEquals(RepositorySnapshot.HeadKind.DETACHED, status(linked).head().kind());
    }
    @Test void renameConflictAndSubmoduleStateAreNotFlattenedIntoOrdinaryModifications() throws Exception {
        Path repo = repository("conflicts");
        Files.writeString(repo.resolve("file"), "base\n"); git(repo, "add", "."); git(repo, "commit", "-m", "base");
        git(repo, "checkout", "-b", "topic"); Files.writeString(repo.resolve("file"), "topic\n");
        git(repo, "commit", "-am", "topic"); git(repo, "checkout", "main"); Files.writeString(repo.resolve("file"), "main\n");
        git(repo, "commit", "-am", "main");
        assertNotEquals(0, command(repo, "merge", "topic").exitCode());
        assertTrue(status(repo).entries().stream().anyMatch(RepositorySnapshot.Entry::conflict));
        git(repo, "merge", "--abort"); git(repo, "mv", "file", "renamed\tfile");
        var renamed = status(repo).entries().get(0);
        assertEquals(RepositorySnapshot.Change.RENAMED, renamed.index()); assertEquals("file", renamed.originalPath().utf8().orElseThrow());
        git(repo, "commit", "-am", "rename");
        Path sub = repository("sub"); Files.writeString(sub.resolve("nested"), "nested"); git(sub, "add", "."); git(sub, "commit", "-m", "sub");
        git(repo, "-c", "protocol.file.allow=always", "submodule", "add", sub.toString(), "module"); git(repo, "commit", "-am", "module");
        Files.writeString(repo.resolve("module/nested"), "dirty nested"); Files.writeString(repo.resolve("module/new"), "untracked");
        var entry = status(repo).entries().stream().filter(value -> value.path().label().equals("module")).findFirst().orElseThrow();
        assertTrue(entry.submodule().present()); assertTrue(entry.submodule().trackedDirty()); assertTrue(entry.submodule().untrackedDirty());
    }
    @Test void missingGitCancellationAndNonRepositoryHaveDifferentResults() throws Exception {
        var normal = service();
        assertInstanceOf(NotRepository.class, normal.status(directory.toUri().toString(), () -> false));
        assertInstanceOf(Cancelled.class, normal.status(directory.toUri().toString(), () -> true));
        assertTrue(Thread.interrupted());
        var missing = new GitCliRepositoryService(directory.resolve("missing-git").toString(), Map.of(), Duration.ofSeconds(2), 4096, 4096, 10);
        assertEquals(Problem.MISSING_GIT, assertInstanceOf(Failure.class, missing.status(directory.toUri().toString(), () -> false)).problem());
    }
    @Test void inheritedRepositoryOverridesCannotRedirectTheSelectedWorkingFolder() throws Exception {
        Path selected = repository("selected"), other = repository("other");
        Files.writeString(selected.resolve("selected-only"), "selected");
        var environment = new java.util.HashMap<>(System.getenv());
        environment.put("HOME", directory.resolve("git-home").toString());
        environment.put("XDG_CONFIG_HOME", directory.resolve("git-config").toString());
        environment.put("GIT_DIR", other.resolve(".git").toString()); environment.put("GIT_WORK_TREE", other.toString());
        environment.put("GIT_INDEX_FILE", other.resolve("wrong-index").toString());
        var service = new GitCliRepositoryService("git", environment, Duration.ofSeconds(10), 1024 * 1024, 65536, 100);
        var snapshot = assertInstanceOf(Ready.class, service.status(selected.toUri().toString(), () -> false)).snapshot();
        assertEquals(selected.toRealPath().toUri().toString(), snapshot.location().workTree());
        assertEquals("selected-only", snapshot.entries().get(0).path().utf8().orElseThrow());
        assertFalse(Files.exists(other.resolve("wrong-index")));
    }
    @Test @org.junit.jupiter.api.condition.EnabledOnOs({org.junit.jupiter.api.condition.OS.LINUX, org.junit.jupiter.api.condition.OS.MAC})
    void discoveryPreservesDirectoryNewlinesAndIncompleteListsAreExplicit() throws Exception {
        Path repo = repository("repo with\nnewline\n");
        Files.writeString(repo.resolve("first"), "one"); Files.writeString(repo.resolve("second"), "two");
        assertEquals(repo.toRealPath().toUri().toString(), status(repo).location().workTree());
        var service = new GitCliRepositoryService("git", System.getenv(), Duration.ofSeconds(10), 1024 * 1024, 65536, 1);
        var limited = assertInstanceOf(Ready.class, service.status(repo.toUri().toString(), () -> false)).snapshot();
        assertTrue(limited.truncated()); assertEquals(1, limited.entries().size());
    }
    private RepositorySnapshot status(Path folder) {
        return assertInstanceOf(Ready.class, service().status(folder.toUri().toString(), () -> false)).snapshot();
    }
    private GitCliRepositoryService service() {
        var environment = new java.util.HashMap<>(System.getenv());
        environment.put("HOME", directory.resolve("git-home").toString());
        environment.put("XDG_CONFIG_HOME", directory.resolve("git-config").toString());
        return new GitCliRepositoryService("git", environment, Duration.ofSeconds(10), 4 * 1024 * 1024, 65536, 5000);
    }
    private Path repository(String name) throws Exception {
        Path path = Files.createDirectories(directory.resolve(name)); git(path, "init", "-b", "main"); return path;
    }
    private record Command(int exitCode, String text) {}
    private Command command(Path repo, String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true);
        process.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        process.environment().put("GIT_CONFIG_NOSYSTEM", "1"); process.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-global-config").toString());
        var running = process.start(); running.getOutputStream().close();
        String output = new String(running.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(running.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); return new Command(running.exitValue(), output);
    }
    private void git(Path repo, String... args) throws Exception {
        var result = command(repo, args); assertEquals(0, result.exitCode(), result.text());
    }
}
