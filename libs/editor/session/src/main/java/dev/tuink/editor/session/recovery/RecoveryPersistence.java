package dev.tuink.editor.session.recovery;

import java.io.IOException;
import dev.tuink.editor.storage.StorageOperation;

/** Host persistence boundary. A failed write may have published a checkpoint. */
public interface RecoveryPersistence<C> {
    void save(String entryId, C checkpoint) throws IOException;
    /** Hosts may share the staging/publication fence with the checkpoint reader. */
    default void save(String entryId, C checkpoint, StorageOperation operation) throws IOException {
        operation.checkCancelled();
        operation.beginPublication();
        save(entryId, checkpoint);
    }
    void delete(String entryId) throws IOException;
    void release(String entryId) throws IOException;
}
