package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs({OS.LINUX, OS.MAC})
class GitOperationTest {
    @TempDir Path directory;

    @Test void successIsVerifiedByASeparateStatusAndIndexRead() throws Exception {
        Path repo = repository(); var service = service("git", 4096); var request = request(service, repo);
        var monitor = new Trace(ignored -> {});
        var result = service.stageOperation(request, monitor, () -> false);
        assertInstanceOf(RepositoryStage.Staged.class, result.result());
        assertEquals(RepositoryStage.Outcome.APPLIED, result.state().outcome());
        assertNotNull(result.state().snapshot()); assertEquals(result.desiredIndexEntry(), result.state().indexEntry());
        assertEquals(List.of(RepositoryOperation.Phase.QUEUED, RepositoryOperation.Phase.PREPARING,
            RepositoryOperation.Phase.RUNNING, RepositoryOperation.Phase.PUBLISHING,
            RepositoryOperation.Phase.RECONCILING, RepositoryOperation.Phase.FINISHED), monitor.phases);
        assertEquals("working\n", git(repo, "show", ":file.txt"));
        assertEquals("working\n", Files.readString(repo.resolve("file.txt")));
    }

    @Test void stopBeforeAdmissionStillReadsTheActualStateWithIndependentCancellation() throws Exception {
        Path repo = repository(); var service = service("git", 4096); var request = request(service, repo);
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        RepositoryStage.Execution result;
        try { result = service.stageOperation(request, new Trace(ignored -> {}), () -> true); }
        finally { Thread.interrupted(); }
        assertTrue(result.stopRequested()); assertEquals(RepositoryStage.Outcome.UNCHANGED, result.state().outcome());
        assertNotNull(result.state().snapshot()); assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
    }

    @Test void stopDuringARealChildProcessDiscardsTheCandidateAndVerifiesTheIndex() throws Exception {
        Path repo = repository(); var real = service("git", 4096); var request = request(real, repo);
        Path ready = directory.resolve("ready");
        var service = service(wrapper("blocking", "if test \"$argument\" = hash-object; then\n: > " + quote(ready)
            + "\nwhile :; do sleep 1; done\nfi\n"), 4096);
        byte[] index = Files.readAllBytes(repo.resolve(".git/index")); String head = git(repo, "rev-parse", "HEAD");
        var stop = new AtomicBoolean(); var executor = Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> service.stageOperation(request, new Trace(ignored -> {}), stop::get));
            await(ready); stop.set(true);
            var result = future.get(8, TimeUnit.SECONDS);
            assertTrue(result.stopRequested()); assertEquals(RepositoryStage.Outcome.UNCHANGED, result.state().outcome());
            assertNotNull(result.state().snapshot()); assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
            assertEquals(head, git(repo, "rev-parse", "HEAD")); assertEquals("working\n", Files.readString(repo.resolve("file.txt")));
            assertFalse(Files.exists(repo.resolve(".git/index.lock")));
        } finally { stop.set(true); executor.shutdownNow(); }
    }

    @Test void stopAfterIndexPublicationCannotBeReportedAsRollback() throws Exception {
        Path repo = repository(); var service = service("git", 4096); var request = request(service, repo);
        var stop = new AtomicBoolean();
        var monitor = new Trace(phase -> {
            if (phase == RepositoryOperation.Phase.RECONCILING) {
                try { assertEquals("working\n", git(repo, "show", ":file.txt")); }
                catch (Exception failure) { throw new AssertionError(failure); }
                stop.set(true);
            }
        });
        var result = service.stageOperation(request, monitor, stop::get);
        assertTrue(result.stopRequested()); assertEquals(RepositoryStage.Outcome.APPLIED, result.state().outcome());
        assertInstanceOf(RepositoryStage.Staged.class, result.result());
        assertEquals("working\n", git(repo, "show", ":file.txt"));
    }

    @Test void largeStderrIsRetainedOnlyToItsLimitButDoesNotAbortSuccessfulStaging() throws Exception {
        Path repo = repository(); var real = service("git", 4096); var request = request(real, repo);
        var service = service(wrapper("diagnostics", "if test \"$argument\" = hash-object; then\n"
            + "i=0; while test $i -lt 10000; do printf 'diagnostic-data\\n' >&2; i=$((i+1)); done\nfi\n"), 128);
        var monitor = new Trace(ignored -> {});
        var result = service.stageOperation(request, monitor, () -> false);
        assertEquals(RepositoryStage.Outcome.APPLIED, result.state().outcome());
        assertInstanceOf(RepositoryStage.Staged.class, result.result()); assertEquals(160000, monitor.stderr.get());
        assertEquals("working\n", git(repo, "show", ":file.txt"));
    }

    @Test void ordinaryRefusalIncludesItsDiagnosticAndVerifiedUnchangedState() throws Exception {
        Path repo = repository(); var real = service("git", 4096); var request = request(real, repo);
        var service = service(wrapper("refusal", "if test \"$argument\" = hash-object; then\nprintf 'operation refused' >&2\nexit 7\nfi\n"), 4096);
        byte[] index = Files.readAllBytes(repo.resolve(".git/index"));
        var result = service.stageOperation(request, new Trace(ignored -> {}), () -> false);
        assertTrue(assertInstanceOf(RepositoryStage.Failure.class, result.result()).message().contains("operation refused"));
        assertEquals(RepositoryStage.Outcome.UNCHANGED, result.state().outcome());
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
    }

    @Test void anUnverifiedPublicationIsUnknownUntilExplicitReadOnlyVerificationSucceeds() throws Exception {
        Path repo = repository(); var real = service("git", 4096); var request = request(real, repo);
        Path unavailable = directory.resolve("unavailable");
        var service = service(wrapper("verification", "if test \"$argument\" = status && test -f " + quote(unavailable) + "; then\nexit 9\nfi\n"), 4096);
        var result = service.stageOperation(request, new Trace(phase -> {
            if (phase == RepositoryOperation.Phase.RECONCILING) try { Files.writeString(unavailable, "fail"); }
            catch (Exception failure) { throw new AssertionError(failure); }
        }), () -> false);
        assertInstanceOf(RepositoryStage.Staged.class, result.result());
        assertEquals(RepositoryStage.Outcome.UNKNOWN, result.state().outcome());
        assertEquals("working\n", git(repo, "show", ":file.txt"));
        byte[] index = Files.readAllBytes(repo.resolve(".git/index")); Files.delete(unavailable);
        var checked = service.stageState(request, result.desiredIndexEntry());
        assertEquals(RepositoryStage.Outcome.APPLIED, checked.outcome());
        assertArrayEquals(index, Files.readAllBytes(repo.resolve(".git/index")));
    }

    @Test void externalChangesAfterPublicationAreDistinguishedFromTheRequestedResult() throws Exception {
        Path repo = repository(); var service = service("git", 4096); var request = request(service, repo);
        var result = service.stageOperation(request, new Trace(phase -> {
            if (phase == RepositoryOperation.Phase.RECONCILING) try {
                Files.writeString(repo.resolve("file.txt"), "external version\n"); git(repo, "add", "file.txt");
            } catch (Exception failure) { throw new AssertionError(failure); }
        }), () -> false);
        assertInstanceOf(RepositoryStage.Staged.class, result.result());
        assertEquals(RepositoryStage.Outcome.CHANGED, result.state().outcome());
        assertEquals("external version\n", git(repo, "show", ":file.txt"));
    }

    private static final class Trace implements RepositoryOperation.Monitor {
        final List<RepositoryOperation.Phase> phases = new ArrayList<>();
        final AtomicLong stderr = new AtomicLong(); final Consumer<RepositoryOperation.Phase> hook;
        Trace(Consumer<RepositoryOperation.Phase> hook) { this.hook = hook; }
        @Override public void phase(RepositoryOperation.Phase phase) { phases.add(phase); hook.accept(phase); }
        @Override public void output(RepositoryOperation.Stream stream, byte[] bytes, int offset, int count) {
            if (stream == RepositoryOperation.Stream.STDERR) stderr.addAndGet(count);
        }
    }
    private Path repository() throws Exception {
        Path repo = Files.createDirectory(directory.resolve("repo")); git(repo, "init", "-b", "main");
        git(repo, "config", "core.autocrlf", "false"); Files.writeString(repo.resolve("file.txt"), "base\n");
        git(repo, "add", "."); git(repo, "commit", "-m", "base"); Files.writeString(repo.resolve("file.txt"), "working\n"); return repo;
    }
    private GitCliRepositoryService service(String executable, int stderr) throws Exception {
        Path home = Files.createDirectories(directory.resolve("home")); var env = new HashMap<>(System.getenv());
        env.put("HOME", home.toString()); env.put("XDG_CONFIG_HOME", home.resolve("config").toString());
        return new GitCliRepositoryService(executable, env, Duration.ofSeconds(20), 4 * 1024 * 1024, stderr, 5000);
    }
    private RepositoryStage.Request request(GitCliRepositoryService service, Path repo) {
        var state = assertInstanceOf(RepositoryService.Ready.class, service.status(repo.toUri().toString(), () -> false)).snapshot();
        var comparison = new RepositoryComparison.Request(state.location(), state.head(), state.entries().getFirst(), RepositoryComparison.Kind.UNSTAGED);
        return new RepositoryStage.Request(assertInstanceOf(RepositoryComparison.Ready.class, service.compare(comparison, () -> false)).snapshot());
    }
    private String wrapper(String name, String body) throws Exception {
        Path script = directory.resolve(name + ".sh"); Files.writeString(script, "#!/bin/sh\nfor argument do\n" + body + "done\nexec git \"$@\"\n");
        assertTrue(script.toFile().setExecutable(true)); return script.toString();
    }
    private String git(Path repo, String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "--no-optional-locks", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(repo.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1"); builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-global").toString());
        var process = builder.start(); var output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
    private static String quote(Path path) { return "'" + path.toString().replace("'", "'\\''") + "'"; }
    private static void await(Path file) { assertTimeoutPreemptively(Duration.ofSeconds(5), () -> { while (!Files.exists(file)) Thread.sleep(10); }); }
}
