package dev.tuink.editor.session.recovery;

import dev.tuink.editor.document.DocumentId;

/** The owner-thread document boundary; frontend-specific checkpoint data stays opaque. */
public interface RecoveryParticipant<C> {
    DocumentId documentId();
    Status status();
    PreparedCheckpoint<C> prepareCheckpoint();

    /**
     * Optional immutable identity for view fields not covered by Status.revision.
     * Equal non-null values and equal revisions permit reuse of a committed checkpoint.
     * Keep this token small: the coordinator retains it until the next checkpoint or cleanup.
     * Null preserves the conservative final capture for participants without this contract.
     */
    default Object checkpointIdentity() { return null; }

    record Status(boolean dirty, long revision) {}
}
