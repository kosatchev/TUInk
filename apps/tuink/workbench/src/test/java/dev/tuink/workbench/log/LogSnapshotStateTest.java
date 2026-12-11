package dev.tuink.workbench.log;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;
import org.junit.jupiter.api.Test;

class LogSnapshotStateTest {
    private final LogSnapshotState state = new LogSnapshotState();

    @Test void onlyFullVerificationCanRestoreARejectedGeneration() {
        var first = frame(2, 4);
        state.polled(first);
        state.verificationFailed(2, "invalid prefix");
        state.polled(first);
        state.polled(frame(2, 8));
        state.verified(1, false);
        assertFalse(state.liveAvailable());
        assertTrue(state.needsVerification());
        assertEquals("invalid prefix", state.problem());
        state.pollFailed("gone", true);
        assertFalse(state.canRecoverDraft(frame(2, 8), ready(2, 8)));
        state.polled(frame(2, 8));
        assertEquals("invalid prefix", state.problem());
        state.verified(2, true);
        assertTrue(state.liveAvailable());
        assertNull(state.problem());
        assertTrue(state.canRecoverDraft(frame(2, 8), ready(2, 8)));
    }

    @Test void aRepairedPrefixCannotReviveAPageFromBeforeRejection() {
        state.polled(frame(1, 4));
        long original = state.prefixRevision();
        state.pollFailed("absent", true);
        state.polled(frame(1, 8));
        state.verified(1, false);
        assertEquals(original, state.prefixRevision());
        state.verificationFailed(1, "invalid");
        state.verificationFailed(1, "still invalid");
        state.polled(frame(1, 8));
        state.verified(1, true);
        long repaired = state.prefixRevision();
        assertNotEquals(original, repaired);
        state.polled(frame(1, 12));
        assertEquals(repaired, state.prefixRevision());
        state.polled(frame(2, 12));
        assertNotEquals(repaired, state.prefixRevision());
    }

    @Test void rotationAllowsNewTextButNeverThePreviousDraft() {
        state.verificationFailed(1, "invalid");
        var next = frame(2, 4);
        state.polled(next);
        assertNull(state.problem());
        assertFalse(state.canRecoverDraft(next, ready(1, 4)));
        assertFalse(state.canRecoverDraft(next, ready(2, 3)));
        assertTrue(state.canRecoverDraft(next, ready(2, 4)));
    }

    @Test void missingAfterAReadErrorRemainsUnsafeUntilASuccessfulPoll() {
        var latest = frame(1, 4);
        state.pollFailed("read error", false);
        state.pollFailed("missing", true);
        assertFalse(state.canRecoverDraft(latest, ready(1, 4)));
        state.polled(latest);
        state.pollFailed("missing", true);
        assertTrue(state.canRecoverDraft(latest, ready(1, 4)));
    }

    private static LogFrame frame(long generation, long bytes) {
        return new LogFrame(generation, bytes, 0, bytes, bytes, List.of("tail"),
            false, true, false, LogFrame.Change.APPEND);
    }

    private static DocumentReadyRange ready(long generation, long bytes) {
        return new DocumentReadyRange(ImmutableLineSources.fromStringBacked(List.of("text")), bytes, bytes,
            "UTF-8", generation, 1, true);
    }
}
