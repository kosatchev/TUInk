package dev.tuink.workbench.git;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class RepositoryOperationSessionTest {
    private static final RepositorySnapshot.Location LOCATION = new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/");
    private static final RepositorySnapshot.Head HEAD = new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", "a".repeat(40), "", 0, 0);
    private static final RepositorySnapshot SNAPSHOT = new RepositorySnapshot(LOCATION, HEAD, List.of(), false);
    private static final RepositoryStage.Request REQUEST = new RepositoryStage.Request(new RepositoryComparison.Request(LOCATION, HEAD,
        new RepositorySnapshot.Entry(new GitPath("file.txt".getBytes(StandardCharsets.UTF_8)), null,
            RepositorySnapshot.Change.NONE, RepositorySnapshot.Change.MODIFIED, false, RepositorySnapshot.Submodule.NONE), RepositoryComparison.Kind.UNSTAGED),
        new RepositoryComparison.Version(HEAD.objectId(), "100644 " + "a".repeat(40) + " 0", "d".repeat(64), 5));

    @Test void boundedStreamsKeepTheTailAndByteCountsWithoutFloodingTheOwnerWithWakeups() {
        var wakes = new AtomicInteger();
        try (var session = new RepositoryOperationSession(wakes::incrementAndGet)) {
            var run = session.start(REQUEST);
            byte[] block = ("line\u001b[31m diagnostic\r\n").repeat(1000).getBytes(StandardCharsets.UTF_8);
            for (int i = 0; i < 100; i++) run.output(RepositoryOperation.Stream.STDERR, block, 0, block.length);
            byte[] tail = "FINAL_DIAGNOSTIC\n".getBytes(StandardCharsets.UTF_8); run.output(RepositoryOperation.Stream.STDERR, tail, 0, tail.length);
            var snapshot = session.capture(run.id());
            assertEquals((long) block.length * 100 + tail.length, snapshot.stderrBytes());
            assertTrue(snapshot.lines().size() <= RepositoryOperationSession.MAX_LINES);
            assertTrue(snapshot.lines().stream().mapToInt(String::length).sum() <= RepositoryOperationSession.MAX_CHARACTERS);
            String text = String.join("\n", snapshot.lines());
            assertTrue(text.contains("FINAL_DIAGNOSTIC")); assertTrue(text.contains("omitted")); assertFalse(text.contains("\u001b"));
            assertEquals(0, wakes.get(), "Diagnostic volume must not schedule one frame per chunk");
        }
    }
    @Test void fragmentedUtf8AndAnAlreadyCapturedSnapshotRemainIntact() {
        try (var session = new RepositoryOperationSession(() -> {})) {
            var run = session.start(REQUEST); byte[] text = "Привет 🙂\n".getBytes(StandardCharsets.UTF_8);
            for (byte b : text) run.output(RepositoryOperation.Stream.STDOUT, new byte[]{b}, 0, 1);
            var captured = session.capture(run.id());
            assertTrue(String.join("\n", captured.lines()).contains("Привет 🙂"));
            byte[] later = "later output".getBytes(StandardCharsets.UTF_8); run.output(RepositoryOperation.Stream.STDOUT, later, 0, later.length);
            assertFalse(String.join("\n", captured.lines()).contains("later output"));
            assertTrue(String.join("\n", session.capture(run.id()).lines()).contains("later output"));
        }
    }
    @Test void stopIsOneShotAndUnavailableDuringPublicationAndVerification() {
        try (var session = new RepositoryOperationSession(() -> {})) {
            var run = session.start(REQUEST); assertTrue(session.stop(run.id())); assertFalse(session.stop(run.id()));
            assertTrue(run.stopRequested()); assertFalse(session.view().canStop());
            session.finish(run, result(RepositoryStage.Outcome.UNCHANGED, true));
            var second = session.start(REQUEST);
            second.phase(RepositoryOperation.Phase.PUBLISHING); assertFalse(session.stop(second.id()));
            second.phase(RepositoryOperation.Phase.RECONCILING); assertFalse(session.stop(second.id()));
            assertFalse(second.stopRequested());
        }
    }
    @Test void oldCommandsAndLateWorkersCannotTargetTheReplacementOperation() {
        try (var session = new RepositoryOperationSession(() -> {})) {
            var first = session.start(REQUEST); session.finish(first, result(RepositoryStage.Outcome.APPLIED, false));
            var second = session.start(REQUEST);
            assertFalse(session.stop(first.id())); assertNull(session.capture(first.id()));
            byte[] old = "OLD RESULT".getBytes(StandardCharsets.UTF_8); first.output(RepositoryOperation.Stream.STDERR, old, 0, old.length);
            first.phase(RepositoryOperation.Phase.PUBLISHING); assertFalse(session.finish(first, result(RepositoryStage.Outcome.UNKNOWN, false)));
            assertEquals(RepositoryOperation.Phase.QUEUED, session.view().phase());
            assertFalse(String.join("\n", session.capture(second.id()).lines()).contains("OLD RESULT"));
            assertFalse(second.stopRequested());
        }
    }
    @Test void closingRevokesAllLateProgressAndReceiptPublication() {
        var wakes = new AtomicInteger(); var session = new RepositoryOperationSession(wakes::incrementAndGet);
        var run = session.start(REQUEST); session.close(); int before = wakes.get();
        run.phase(RepositoryOperation.Phase.FINISHED); byte[] text = "late".getBytes(StandardCharsets.UTF_8);
        run.output(RepositoryOperation.Stream.STDERR, text, 0, text.length);
        assertFalse(session.finish(run, result(RepositoryStage.Outcome.APPLIED, true)));
        assertFalse(session.view().available()); assertNull(session.capture(run.id())); assertEquals(before, wakes.get());
        assertTrue(run.stopRequested());
    }
    @Test void unknownResultCanBeRecheckedWithoutEnablingStopOrPretendingItWasRolledBack() {
        try (var session = new RepositoryOperationSession(() -> {})) {
            var run = session.start(REQUEST); session.finish(run, result(RepositoryStage.Outcome.UNKNOWN, true));
            assertTrue(session.view().canCheck()); assertTrue(session.view().message().contains("unknown"));
            assertSame(run, session.recheck(run.id())); assertFalse(session.view().canStop());
            assertThrows(IllegalStateException.class, () -> session.start(REQUEST));
            session.finish(run, result(RepositoryStage.Outcome.APPLIED, true));
            assertFalse(session.view().canCheck()); assertTrue(session.view().message().contains("saved version is staged"));
            assertFalse(session.view().message().contains("unchanged"));
        }
    }
    @Test void observedExternalIndexChangeTakesPrecedenceOverSuccessfulProcessExit() {
        var execution = new RepositoryStage.Execution(new RepositoryStage.Staged(REQUEST, "b".repeat(40)),
            new RepositoryStage.State(RepositoryStage.Outcome.CHANGED, SNAPSHOT, "other", ""), false, "desired");
        String message = RepositoryOperationSession.resultMessage(execution, "file.txt");
        assertTrue(message.contains("changed")); assertFalse(message.contains("Staged saved version"));
    }
    @Test void journalRetentionIsPinnedForEachOperationAndStillCountsDiscardedBytes() {
        byte[] output = ("LOG_BEGIN\n" + ("x".repeat(120) + "\n").repeat(80) + "LOG_END\n").getBytes(StandardCharsets.UTF_8);
        try (var session = new RepositoryOperationSession(() -> {})) {
            var small = session.start(REQUEST, 4096); small.output(RepositoryOperation.Stream.STDERR, output, 0, output.length);
            var captured = session.capture(small.id()); String text = String.join("\n", captured.lines());
            assertFalse(text.contains("LOG_BEGIN")); assertTrue(text.contains("LOG_END")); assertTrue(text.contains("earlier bytes omitted"));
            assertEquals(output.length, captured.stderrBytes());
            session.finish(small, result(RepositoryStage.Outcome.UNCHANGED, false));
            var large = session.start(REQUEST, 16384); large.output(RepositoryOperation.Stream.STDERR, output, 0, output.length);
            assertTrue(String.join("\n", session.capture(large.id()).lines()).contains("LOG_BEGIN"));
        }
    }
    private static RepositoryStage.Execution result(RepositoryStage.Outcome outcome, boolean stopped) {
        return new RepositoryStage.Execution(outcome == RepositoryStage.Outcome.APPLIED ? new RepositoryStage.Staged(REQUEST, "b".repeat(40))
            : new RepositoryStage.Failure(RepositoryService.Problem.COMMAND_FAILED, "controlled refusal"),
            new RepositoryStage.State(outcome, outcome == RepositoryStage.Outcome.UNKNOWN ? null : SNAPSHOT, "entry", ""), stopped, "desired");
    }
}
