package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.RepositoryService.Problem;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

@EnabledOnOs({OS.LINUX, OS.MAC})
class GitProcessTest {
    @TempDir Path directory;
    @Test void stdoutAndStderrAreDrainedIndependentlyBeyondPipeCapacity() throws Exception {
        var runner = runner("i=0; while [ $i -lt 10000 ]; do printf 'output-data\\n'; printf 'error-data\\n' >&2; i=$((i+1)); done", 200000, 200000);
        var result = runner.run(directory, List.of(), System.nanoTime() + Duration.ofSeconds(5).toNanos(), () -> false);
        assertEquals(0, result.exitCode()); assertEquals(120000, result.stdout().length); assertEquals(110000, result.stderr().length);
    }
    @Test void outputAndTimeBudgetsEndTheProcessInsteadOfReturningEmptySuccess() throws Exception {
        var flooding = runner("while :; do printf 'a lot of output\\n'; done", 256, 256);
        var failure = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThrows(GitProcess.Failure.class,
            () -> flooding.run(directory, List.of(), System.nanoTime() + Duration.ofSeconds(2).toNanos(), () -> false)));
        assertEquals(Problem.OUTPUT_LIMIT, failure.problem);
        var slow = runner("sleep 30", 4096, 4096);
        var timeout = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThrows(GitProcess.Failure.class,
            () -> slow.run(directory, List.of(), System.nanoTime() + Duration.ofMillis(100).toNanos(), () -> false)));
        assertEquals(Problem.TIMEOUT, timeout.problem);
    }
    @Test void cancelledRequestsDoNotStartAProcess() throws Exception {
        var runner = runner("touch must-not-exist", 4096, 4096);
        assertThrows(InterruptedException.class, () -> runner.run(directory, List.of(), Long.MAX_VALUE, () -> true));
        assertFalse(Files.exists(directory.resolve("must-not-exist")));
    }
    @Test void writesFeedStdinWhileBothOutputPipesAreDrained() throws Exception {
        var runner = runner("head -c 90000 /dev/zero >&2; cat; exit 7", 400000, 100000);
        byte[] input = new byte[300000]; java.util.Arrays.fill(input, (byte) 'x');
        var result = runner.write(directory, List.of(), input, null,
            System.nanoTime() + Duration.ofSeconds(5).toNanos(), () -> false);
        assertEquals(7, result.exitCode());
        assertArrayEquals(input, result.stdout()); assertEquals(90000, result.stderr().length);
    }
    @Test void writeModeUsesOnlyItsOwnedIndexOverrideAndReadModeKeepsOptionalLocksDisabled() throws Exception {
        var runner = runner("printf '%s|%s' \"$GIT_OPTIONAL_LOCKS\" \"$GIT_INDEX_FILE\"", 4096, 4096);
        var read = runner.run(directory, List.of(), Long.MAX_VALUE, () -> false);
        assertEquals("0|", new String(read.stdout(), java.nio.charset.StandardCharsets.UTF_8));
        Path index = directory.resolve("private-index");
        var write = runner.write(directory, List.of(), new byte[0], index, Long.MAX_VALUE, () -> false);
        assertEquals("1|" + index, new String(write.stdout(), java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test void aProcessNotReadingStdinCannotBlockTheWriteDeadline() throws Exception {
        var runner = runner("sleep 30", 4096, 4096);
        var timeout = assertTimeoutPreemptively(Duration.ofSeconds(3), () -> assertThrows(GitProcess.Failure.class,
            () -> runner.write(directory, List.of(), new byte[1024 * 1024], null,
                System.nanoTime() + Duration.ofMillis(150).toNanos(), () -> false)));
        assertEquals(Problem.TIMEOUT, timeout.problem);
    }
    @Test void anEarlyRefusalPreservesTheGitErrorInsteadOfReportingBrokenPipe() throws Exception {
        var runner = runner("printf 'controlled early refusal' >&2; exit 9", 4096, 4096);
        var result = runner.write(directory, List.of(), new byte[1024 * 1024], null,
            System.nanoTime() + Duration.ofSeconds(3).toNanos(), () -> false);
        assertEquals(9, result.exitCode());
        assertEquals("controlled early refusal", new String(result.stderr(), java.nio.charset.StandardCharsets.UTF_8));
    }
    @Test void aSuccessfulExitCannotHideFailureToDeliverTheCompleteInput() throws Exception {
        var runner = runner("exit 0", 4096, 4096);
        assertThrows(java.io.IOException.class, () -> runner.write(directory, List.of(), new byte[1024 * 1024], null,
            System.nanoTime() + Duration.ofSeconds(3).toNanos(), () -> false));
    }
    @Test void writeDiagnosticsContinueDrainingAfterBothRetentionLimits() throws Exception {
        var runner = runner("i=0; while [ $i -lt 10000 ]; do printf out; printf err >&2; i=$((i+1)); done", 128, 128);
        var out = new java.util.concurrent.atomic.AtomicLong(); var err = new java.util.concurrent.atomic.AtomicLong();
        var monitor = new dev.tuink.project.git.RepositoryOperation.Monitor() {
            @Override public void output(dev.tuink.project.git.RepositoryOperation.Stream stream, byte[] bytes, int offset, int count) {
                (stream == dev.tuink.project.git.RepositoryOperation.Stream.STDOUT ? out : err).addAndGet(count);
            }
        };
        var result = runner.write(directory, List.of(), new byte[0], null,
            System.nanoTime() + Duration.ofSeconds(5).toNanos(), () -> false, monitor);
        assertEquals(0, result.exitCode()); assertEquals(128, result.stdout().length); assertEquals(128, result.stderr().length);
        assertTrue(result.stdoutTruncated()); assertTrue(result.stderrTruncated());
        assertEquals(30000, out.get()); assertEquals(30000, err.get());
    }
    @Test void stoppingAWriteWaitsForTheChildToExit() throws Exception {
        Path ready = directory.resolve("ready");
        var runner = runner("printf '%s' $$ > ready; while :; do sleep 1; done", 128, 128);
        var stop = new java.util.concurrent.atomic.AtomicBoolean();
        var executor = java.util.concurrent.Executors.newSingleThreadExecutor();
        try {
            var future = executor.submit(() -> assertThrows(InterruptedException.class, () -> runner.write(directory,
                List.of(), new byte[0], null, System.nanoTime() + Duration.ofSeconds(20).toNanos(), stop::get)));
            assertTimeoutPreemptively(Duration.ofSeconds(5), () -> { while (!Files.exists(ready)) Thread.sleep(10); });
            long pid = Long.parseLong(Files.readString(ready).strip()); stop.set(true);
            future.get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertFalse(ProcessHandle.of(pid).map(ProcessHandle::isAlive).orElse(false));
        } finally { stop.set(true); executor.shutdownNow(); }
    }
    private GitProcess runner(String body, int out, int err) throws Exception {
        Path executable = Files.createTempFile(directory, "fake-git-", ".sh");
        Files.writeString(executable, "#!/bin/sh\n" + body + "\n"); assertTrue(executable.toFile().setExecutable(true));
        return new GitProcess(executable.toString(), Map.of("PATH", "/usr/bin:/bin"), out, err);
    }
}
