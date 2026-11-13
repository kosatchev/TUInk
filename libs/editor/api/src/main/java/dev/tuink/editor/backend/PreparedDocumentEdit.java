package dev.tuink.editor.backend;

import dev.tuink.editor.command.DocumentCommandTarget;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;

/**
 * Detached work over one captured immutable document revision. Implementations
 * retain no live editor or view; only the originating owner may accept a result.
 */
public interface PreparedDocumentEdit {
    DocumentCommandTarget target();

    /** Performs at most once on a host worker; publication belongs to owner acceptance. */
    Completion perform(StorageOperation operation) throws IOException;

    /** Opaque result whose immutable text remains private to its producing backend. */
    interface Completion {
        DocumentCommandTarget target();
        boolean textChanged();
        boolean performed();
        int affectedCount();
        default boolean cancelled() { return false; }
    }
}
