package dev.tuink.editor.document;

import java.util.Objects;

/**
 * A nonresident immutable text range. No storage is accessed by constructing or throwing this signal.
 * The host prepares {@link #work()} away from its owner thread and retries against the same revision.
 */
public final class TextReadPendingException extends RuntimeException {
    private final PreparedTextRead work;

    public TextReadPendingException(PreparedTextRead work) {
        super("Document text is not resident", null, false, false);
        this.work = Objects.requireNonNull(work, "work");
    }

    public PreparedTextRead work() { return work; }
}
