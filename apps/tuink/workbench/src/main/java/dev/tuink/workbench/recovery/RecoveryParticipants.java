package dev.tuink.workbench.recovery;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.recovery.RecoveryParticipant;
import dev.tuink.editor.session.recovery.PreparedCheckpoint;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Keeps checkpoint ownership stable while a document switches between live and frozen hosts. */
public final class RecoveryParticipants<C> {
    private final Thread owner = Thread.currentThread();
    private final Map<DocumentId, Participant> participants = new HashMap<>();

    public RecoveryParticipant<C> bind(Object ownerIdentity, RecoveryParticipant<C> delegate) {
        requireOwner(); Objects.requireNonNull(ownerIdentity); Objects.requireNonNull(delegate);
        var participant = participants.computeIfAbsent(delegate.documentId(), Participant::new);
        if (participant.ownerIdentity != ownerIdentity) {
            participant.ownerIdentity = ownerIdentity;
            participant.observed = false;
            participant.revision++;
        }
        participant.delegate = delegate;
        return participant;
    }
    public void retain(Set<DocumentId> documents) { requireOwner(); participants.keySet().retainAll(documents); }
    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Recovery participant owner thread required");
    }
    private final class Participant implements RecoveryParticipant<C> {
        private final DocumentId documentId;
        private Object ownerIdentity;
        private RecoveryParticipant<C> delegate;
        private long revision, observedRevision;
        private boolean observed, observedDirty;
        private Participant(DocumentId documentId) { this.documentId = documentId; }
        @Override public DocumentId documentId() { return documentId; }
        @Override public Status status() {
            Status next = delegate.status();
            if (!observed || next.revision() != observedRevision || next.dirty() != observedDirty) {
                if (observed) revision++;
                observed = true; observedRevision = next.revision(); observedDirty = next.dirty();
            }
            return new Status(next.dirty(), revision);
        }
        @Override public PreparedCheckpoint<C> prepareCheckpoint() { return delegate.prepareCheckpoint(); }
        @Override public Object checkpointIdentity() { return delegate.checkpointIdentity(); }
    }
}
