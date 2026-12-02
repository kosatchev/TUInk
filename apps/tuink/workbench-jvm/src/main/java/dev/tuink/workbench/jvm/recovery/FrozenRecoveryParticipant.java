package dev.tuink.workbench.jvm.recovery;

import dev.tuink.core.RecoverySnapshot;
import dev.tuink.core.Position;
import dev.tuink.core.ViewportState;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.session.recovery.RecoveryParticipant;
import dev.tuink.editor.session.recovery.PreparedCheckpoint;
import java.io.IOException;

/** Frozen text needs no editing engine. Only its immutable source envelope crosses to the writer. */
public final class FrozenRecoveryParticipant implements RecoveryParticipant<RecoverySnapshot> {
    private final dev.tuink.editor.session.document.FrozenDocumentSession source;
    public FrozenRecoveryParticipant(dev.tuink.editor.session.document.FrozenDocumentSession source) { this.source = source; }
    @Override public DocumentId documentId() { return source.documentId(); }
    @Override public Status status() { return new Status(source.unsavedExternalChanges(), source.generation()); }
    @Override public Object checkpointIdentity() { return Boolean.TRUE; }
    @Override public PreparedCheckpoint<RecoverySnapshot> prepareCheckpoint() {
        var captured = source.source();
        boolean dirty = source.unsavedExternalChanges();
        var createdAt = java.time.Instant.now();
        return new PreparedCheckpoint<RecoverySnapshot>() {
            @Override public RecoverySnapshot materialize() throws IOException {
                return materialize(dev.tuink.editor.storage.StorageOperation.untracked());
            }
            @Override public RecoverySnapshot materialize(dev.tuink.editor.storage.StorageOperation operation) throws IOException {
                return RecoverySnapshot.fromSourceForRead(captured.text().source(), new Position(0, 0),
                    new ViewportState(0, 0, 0, 0), null, dirty, captured.binding().resource(),
                    captured.binding().disposition(), captured.metadata(), captured.binding().version(), createdAt, operation);
            }
        };
    }
}
