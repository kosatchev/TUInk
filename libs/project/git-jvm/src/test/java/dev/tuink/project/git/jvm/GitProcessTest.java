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
    private GitProcess runner(String body, int out, int err) throws Exception {
        Path executable = Files.createTempFile(directory, "fake-git-", ".sh");
        Files.writeString(executable, "#!/bin/sh\n" + body + "\n"); assertTrue(executable.toFile().setExecutable(true));
        return new GitProcess(executable.toString(), Map.of("PATH", "/usr/bin:/bin"), out, err);
    }
}
