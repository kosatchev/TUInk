package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryStage;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class GitStageTest {
    @TempDir Path directory;

    @Test void stagesOnlyThePinnedSavedFileAndPreservesUnrelatedIndexEntriesHeadAndWorkingFiles() throws Exception {
        Path repo = repository();
        Files.writeString(repo.resolve("file.txt"), "previously staged\n"); git(repo, "add", "file.txt");
        byte[] saved = "saved α\r\nsecond line\n".getBytes(StandardCharsets.UTF_8);
        Files.write(repo.resolve("file.txt"), saved);
        Files.writeString(repo.resolve("other.txt"), "other staged\n"); git(repo, "add", "other.txt");
        Files.writeString(repo.resolve("other.txt"), "other unstaged\n");
        Files.delete(repo.resolve("deleted.txt"));
        git(repo, "mv", "old.txt", "renamed.txt");
        var service = service("git");
        var request = request(service, repo, "file.txt");
        byte[] otherIndex = git(repo, "show", ":other.txt");
        byte[] otherDisk = Files.readAllBytes(repo.resolve("other.txt"));
        String head = text(git(repo, "rev-parse", "HEAD"));
        byte[] otherEntries = git(repo, "ls-files", "--stage", "-z", "--", "other.txt", "deleted.txt", "old.txt", "renamed.txt");
        var result = assertInstanceOf(RepositoryStage.Staged.class, service.stage(request, () -> false));
        assertArrayEquals(saved, git(repo, "show", ":file.txt"));
        assertEquals(text(git(repo, "rev-parse", ":file.txt")).strip(), result.objectId());
        assertArrayEquals(saved, Files.readAllBytes(repo.resolve("file.txt")));
        assertEquals(head, text(git(repo, "rev-parse", "HEAD")));
        assertArrayEquals(otherIndex, git(repo, "show", ":other.txt"));
        assertArrayEquals(otherDisk, Files.readAllBytes(repo.resolve("other.txt")));
        assertArrayEquals(otherEntries, git(repo, "ls-files", "--stage", "-z", "--", "other.txt", "deleted.txt", "old.txt", "renamed.txt"));
        assertFalse(Files.exists(repo.resolve("deleted.txt")));
        assertEquals("old\n", Files.readString(repo.resolve("renamed.txt")));
        assertNoTemporaryIndex(repo);
    }

    @Test void anOccupiedIndexLockIsReportedAndNeverRemoved() throws Exception {
        Path repo = repository();
        Files.writeString(repo.resolve("file.txt"), "saved change\n");
        var service = service("git");
        var request = request(service, repo, "file.txt");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        Path lock = repo.resolve(".git/index.lock"); Files.writeString(lock, "foreign lock");
        var failure = assertInstanceOf(RepositoryStage.Failure.class, service.stage(request, () -> false));
        assertTrue(failure.message().contains("index is locked"), failure.message());
        assertEquals("foreign lock", Files.readString(lock));
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertEquals("saved change\n", Files.readString(repo.resolve("file.txt")));
    }

    @ParameterizedTest @ValueSource(strings = {"disk", "index", "head", "branch"})
    void changedInputsRevokeTheRequestWithoutOverwritingTheExternalVersion(String change) throws Exception {
        Path repo = repository();
        Files.writeString(repo.resolve("file.txt"), "saved change\n");
        var service = service("git");
        var request = request(service, repo, "file.txt");
        switch (change) {
            case "disk" -> Files.writeString(repo.resolve("file.txt"), "external disk\n");
            case "index" -> {
                Files.writeString(repo.resolve("file.txt"), "external index\n"); git(repo, "add", "file.txt");
                Files.writeString(repo.resolve("file.txt"), "saved change\n");
            }
            case "head" -> git(repo, "commit", "--allow-empty", "-m", "external");
            case "branch" -> { git(repo, "branch", "other"); git(repo, "symbolic-ref", "HEAD", "refs/heads/other"); }
            default -> throw new AssertionError(change);
        }
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        byte[] disk = Files.readAllBytes(repo.resolve("file.txt"));
        byte[] head = git(repo, "rev-parse", "HEAD");
        var failure = assertInstanceOf(RepositoryStage.Failure.class, service.stage(request, () -> false));
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, failure.problem());
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertArrayEquals(disk, Files.readAllBytes(repo.resolve("file.txt")));
        assertArrayEquals(head, git(repo, "rev-parse", "HEAD"));
        assertNoTemporaryIndex(repo);
    }

    @ParameterizedTest @ValueSource(strings = {"new file.txt", "-dash.txt", ":[literal]*.txt", "line\nname.txt"})
    void nulDelimitedInputStagesTheExactNewPathInAnUnbornRepository(String name) throws Exception {
        Path repo = Files.createDirectory(directory.resolve("new-repo"));
        git(repo, "init", "-b", "main"); git(repo, "config", "core.autocrlf", "false");
        byte[] saved = new byte[] {0, 1, 2, 10, 13, 10}; Files.write(repo.resolve(name), saved);
        var service = service("git");
        var outcome = service.stage(request(service, repo, name), () -> false);
        var result = assertInstanceOf(RepositoryStage.Staged.class, outcome, outcome.toString());
        assertArrayEquals(saved, git(repo, "cat-file", "blob", result.objectId()));
        assertTrue(text(git(repo, "ls-files", "--stage", "-z")).contains("\t" + name + "\0"));
        assertArrayEquals(saved, Files.readAllBytes(repo.resolve(name)));
        assertNoTemporaryIndex(repo);
    }

    @Test void anUntrackedFileThatBecameIgnoredIsNotForceAdded() throws Exception {
        Path repo = repository(); Files.writeString(repo.resolve("new.txt"), "new\n");
        var service = service("git"); var request = request(service, repo, "new.txt");
        Files.writeString(repo.resolve(".gitignore"), "new.txt\n");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var failure = assertInstanceOf(RepositoryStage.Failure.class, service.stage(request, () -> false));
        assertTrue(failure.message().contains("ignored"), failure.message());
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertNoTemporaryIndex(repo);
    }

    @ParameterizedTest @ValueSource(strings = {"disk", "index"})
    @EnabledOnOs({OS.LINUX, OS.MAC})
    void anExternalChangeDuringCandidatePreparationIsNotPublished(String change) throws Exception {
        Path repo = repository(); Files.writeString(repo.resolve("file.txt"), "selected saved bytes\n");
        var real = service("git"); var request = request(real, repo, "file.txt");
        byte[] original = Files.readAllBytes(repo.resolve(".git/index"));
        Files.writeString(repo.resolve("other.txt"), "external other index\n"); git(repo, "add", "other.txt");
        byte[] external = Files.readAllBytes(repo.resolve(".git/index")); Files.write(repo.resolve(".git/index"), original);
        Path ready = directory.resolve("hash-ready"), release = directory.resolve("hash-release");
        var blocking = service(wrapper("hash-block", "for argument do\nif test \"$argument\" = hash-object; then\n"
            + ": > " + quote(ready) + "\nwhile test ! -f " + quote(release) + "; do sleep 0.01; done\nfi\ndone\n"));
        var executor = Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> blocking.stage(request, () -> false));
            awaitFile(ready);
            if (change.equals("disk")) Files.writeString(repo.resolve("file.txt"), "external during preparation\n");
            else Files.write(repo.resolve(".git/index"), external); // Deliberately model a writer ignoring index.lock.
            Files.writeString(release, "go");
            var failure = assertInstanceOf(RepositoryStage.Failure.class, future.get(15, TimeUnit.SECONDS));
            assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, failure.problem(), failure.message());
            assertArrayEquals(change.equals("index") ? external : original, Files.readAllBytes(repo.resolve(".git/index")));
            assertEquals(change.equals("disk") ? "external during preparation\n" : "selected saved bytes\n", Files.readString(repo.resolve("file.txt")));
            assertNoTemporaryIndex(repo);
        } finally { Files.writeString(release, "go"); executor.shutdownNow(); }
    }

    @ParameterizedTest @ValueSource(booleans = {false, true}) @EnabledOnOs({OS.LINUX, OS.MAC})
    void twoServicesEnterTheCommonWriteGateSequentiallyWithoutLosingEitherIndexUpdate(boolean linkedWorktree) throws Exception {
        Path repo = repository(); Path linked = linkedWorktree ? directory.resolve("linked") : repo;
        if (linkedWorktree) git(repo, "worktree", "add", "-b", "linked", linked.toString());
        String secondPath = linkedWorktree ? "file.txt" : "other.txt";
        Files.writeString(repo.resolve("file.txt"), "main saved\n");
        Files.writeString(linked.resolve(secondPath), "second saved\n");
        var real = service("git");
        var firstRequest = request(real, repo, "file.txt"); var secondRequest = request(real, linked, secondPath);
        assertEquals(firstRequest.comparison().location().commonDirectory(), secondRequest.comparison().location().commonDirectory());
        Path ready = directory.resolve("first-ready"), release = directory.resolve("first-release"), entered = directory.resolve("second-process");
        var first = service(wrapper("first", "for argument do\nif test \"$argument\" = hash-object; then\n"
            + ": > " + quote(ready) + "\nwhile test ! -f " + quote(release) + "; do sleep 0.01; done\nfi\ndone\n"));
        var second = service(wrapper("second", ": > " + quote(entered) + "\n"));
        var waiting = new CountDownLatch(1); var inspect = new CountDownLatch(1); var checks = new AtomicInteger();
        var executor = Executors.newFixedThreadPool(2);
        try {
            var a = executor.submit(() -> first.stage(firstRequest, () -> false)); awaitFile(ready);
            var b = executor.submit(() -> second.stage(secondRequest, () -> {
                if (checks.incrementAndGet() == 9) {
                    waiting.countDown();
                    try { if (!inspect.await(10, TimeUnit.SECONDS)) return true; }
                    catch (InterruptedException stopped) { Thread.currentThread().interrupt(); return true; }
                }
                return false;
            }));
            assertTrue(waiting.await(10, TimeUnit.SECONDS), "Second request reached its controlled gate checkpoint");
            assertFalse(Files.exists(entered), "No Git process for the second worktree starts inside the first write");
            Files.writeString(release, "go"); inspect.countDown();
            assertInstanceOf(RepositoryStage.Staged.class, a.get(15, TimeUnit.SECONDS));
            assertInstanceOf(RepositoryStage.Staged.class, b.get(15, TimeUnit.SECONDS));
            assertEquals("main saved\n", text(git(repo, "show", ":file.txt")));
            assertEquals("second saved\n", text(git(linked, "show", ":" + secondPath)));
            assertNoTemporaryIndex(repo);
        } finally { Files.writeString(release, "go"); inspect.countDown(); executor.shutdownNow(); }
    }

    @Test void cancellationBeforeAdmissionDoesNotCreateAnIndexLock() throws Exception {
        Path repo = repository(); Files.writeString(repo.resolve("file.txt"), "saved\n");
        var service = service("git"); var request = request(service, repo, "file.txt");
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        try { assertInstanceOf(RepositoryStage.Failure.class, service.stage(request, () -> true)); }
        finally { Thread.interrupted(); }
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertNoTemporaryIndex(repo);
    }

    @Test @EnabledOnOs({OS.LINUX, OS.MAC})
    void anActivePostIndexHookRunsOnlyAfterTheRealIndexIsPublished() throws Exception {
        Path repo = repository(); Files.writeString(repo.resolve("file.txt"), "saved\n");
        var service = service("git"); var request = request(service, repo, "file.txt");
        Path hooks = Files.createDirectories(repo.resolve("custom-hooks"));
        Path marker = directory.resolve("hook-result");
        Path hook = hooks.resolve("post-index-change");
        Files.writeString(hook, "#!/bin/sh\ngit show :file.txt > " + quote(marker) + "\n"); assertTrue(hook.toFile().setExecutable(true));
        git(repo, "config", "core.hooksPath", hooks.toString());
        assertInstanceOf(RepositoryStage.Staged.class, service.stage(request, () -> false));
        assertEquals("saved\n", Files.readString(marker));
        assertEquals("saved\n", text(git(repo, "show", ":file.txt")));
        assertNoTemporaryIndex(repo);
    }

    @Test @EnabledOnOs({OS.LINUX, OS.MAC})
    void aFailedWriteCommandReturnsItsErrorAndDiscardsTheCandidateIndex() throws Exception {
        Path repo = repository(); Files.writeString(repo.resolve("file.txt"), "saved\n");
        var real = service("git"); var request = request(real, repo, "file.txt");
        var failing = service(wrapper("failed-write", "for argument do\nif test \"$argument\" = hash-object; then\n"
            + "printf 'controlled write failure' >&2\nexit 9\nfi\ndone\n"));
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var failure = assertInstanceOf(RepositoryStage.Failure.class, failing.stage(request, () -> false));
        assertEquals(RepositoryService.Problem.COMMAND_FAILED, failure.problem());
        assertTrue(failure.message().contains("controlled write failure"), failure.message());
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
        assertEquals("saved\n", Files.readString(repo.resolve("file.txt"))); assertNoTemporaryIndex(repo);
    }

    private Path repository() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("repo")); git(repo, "init", "-b", "main");
        git(repo, "config", "core.autocrlf", "false");
        Files.writeString(repo.resolve("file.txt"), "base\n"); Files.writeString(repo.resolve("other.txt"), "other\n");
        Files.writeString(repo.resolve("deleted.txt"), "deleted\n"); Files.writeString(repo.resolve("old.txt"), "old\n");
        git(repo, "add", "."); git(repo, "commit", "-m", "base"); return repo;
    }
    private GitCliRepositoryService service(String executable) throws Exception {
        Path home = directory.resolve("home"); Files.createDirectories(home);
        var env = new HashMap<>(System.getenv()); env.put("HOME", home.toString()); env.put("XDG_CONFIG_HOME", home.resolve("config").toString());
        return new GitCliRepositoryService(executable, env, Duration.ofSeconds(20), 4 * 1024 * 1024, 64 * 1024, 5000);
    }
    private RepositoryStage.Request request(GitCliRepositoryService service, Path repo, String path) {
        var state = assertInstanceOf(RepositoryService.Ready.class, service.status(repo.toUri().toString(), () -> false)).snapshot();
        var entry = state.entries().stream().filter(value -> value.path().utf8().orElse("").equals(path)).findFirst().orElseThrow();
        var comparison = new RepositoryComparison.Request(state.location(), state.head(), entry, RepositoryComparison.Kind.UNSTAGED);
        return new RepositoryStage.Request(assertInstanceOf(RepositoryComparison.Ready.class, service.compare(comparison, () -> false)).snapshot());
    }
    private byte[] git(Path repo, String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments));
        var builder = new ProcessBuilder(args).directory(repo.toFile());
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1"); builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); var output = process.getInputStream().readAllBytes(); var error = process.getErrorStream().readAllBytes();
        assertTrue(process.waitFor(15, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), text(error)); return output;
    }
    private String wrapper(String name, String body) throws Exception {
        Path script = directory.resolve(name + ".sh"); Files.writeString(script, "#!/bin/sh\n" + body + "exec git \"$@\"\n");
        assertTrue(script.toFile().setExecutable(true)); return script.toString();
    }
    private static String quote(Path path) { return "'" + path.toString().replace("'", "'\\''") + "'"; }
    private static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    private static void awaitFile(Path file) {
        assertTimeoutPreemptively(Duration.ofSeconds(10), () -> { while (!Files.exists(file)) Thread.sleep(10); });
    }
    private static void assertNoTemporaryIndex(Path repo) throws Exception {
        assertFalse(Files.exists(repo.resolve(".git/index.lock")));
        try (var paths = Files.walk(repo.resolve(".git"))) {
            assertFalse(paths.anyMatch(path -> path.getFileName().toString().startsWith("tuink-stage-")
                || path.getFileName().toString().equals("index.lock")));
        }
    }
}
