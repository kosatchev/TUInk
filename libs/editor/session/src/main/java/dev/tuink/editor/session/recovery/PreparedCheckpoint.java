package dev.tuink.editor.session.recovery;

import java.io.IOException;
import dev.tuink.editor.storage.StorageOperation;

/** An immutable owner capture; materialization may run on the host's I/O worker. */
@FunctionalInterface
public interface PreparedCheckpoint<C> {
    C materialize() throws IOException;

    /** Optional cooperative worker read; implementations must not read live owner state. */
    default C materialize(StorageOperation operation) throws IOException {
        operation.checkCancelled();
        return materialize();
    }
}
