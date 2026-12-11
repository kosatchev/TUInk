package dev.tuink.workbench.log;

import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.Objects;

/** Owner-side validity of one reader's text. A tail poll cannot verify an older prefix. */
public final class LogSnapshotState {
    private record PollFailure(String message, boolean missingOnly) {}
    private record Rejection(long generation, String message) {}

    private PollFailure pollFailure;
    private Rejection rejection;
    private long generation, prefixRevision;
    private String encoding;

    /** A byte page can survive appends and temporary absence, but never a rejected prefix. */
    public long prefixRevision() { return prefixRevision; }

    public void pollFailed(String message, boolean missing) {
        boolean missingOnly = missing && (pollFailure == null || pollFailure.missingOnly());
        pollFailure = new PollFailure(Objects.requireNonNullElse(message, "Cannot read log"), missingOnly);
    }

    public void polled(LogFrame frame) {
        pollFailure = null;
        if (generation != frame.generation() || !frame.encodingName().equals(encoding)) {
            generation = frame.generation();
            encoding = frame.encodingName();
            prefixRevision++;
        }
        if (rejection != null && frame.generation() > rejection.generation()) rejection = null;
    }

    public void verificationFailed(long generation, String message) {
        rejection = new Rejection(generation, Objects.requireNonNullElse(message, "Cannot verify log"));
    }

    public void verified(long generation, boolean replacedPrefix) {
        if (rejection != null && generation < rejection.generation()) return;
        if (replacedPrefix || rejection != null) prefixRevision++;
        rejection = null;
    }

    public boolean needsVerification() { return rejection != null; }
    public boolean liveAvailable() { return pollFailure == null && rejection == null; }

    public String problem() {
        if (pollFailure != null) return pollFailure.message();
        return rejection == null ? null : rejection.message();
    }

    /** A simple disappearance can leave a draft only if the prepared text covers every observed byte. */
    public boolean canRecoverDraft(LogFrame latest, DocumentReadyRange prepared) {
        if (rejection != null || pollFailure != null && !pollFailure.missingOnly()) return false;
        if (latest == null || prepared == null || !prepared.complete() || latest.moreAvailable()
            || latest.generation() != prepared.generation() || latest.observedBytes() > prepared.readyBytes()) return false;
        return latest.encodingName().isEmpty() || prepared.encodingName().isEmpty()
            || latest.encodingName().equalsIgnoreCase(prepared.encodingName());
    }
}
