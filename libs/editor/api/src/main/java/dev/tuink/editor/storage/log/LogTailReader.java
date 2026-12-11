package dev.tuink.editor.storage.log;

import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;

/** Worker I/O only. Immutable frames may be published to an owner without retaining this reader there. */
public interface LogTailReader extends AutoCloseable {
    DocumentResource resource();
    LogReadOptions options();

    /** No I/O. Access is tied to this reader's lifetime and may run alongside polling. */
    default java.util.Optional<LogByteAccess> byteAccess() { return java.util.Optional.empty(); }

    /** Reads only bounded new/tail bytes. An unchanged file may return the identical previous frame. */
    LogFrame poll(StorageOperation operation) throws IOException;

    /**
     * Worker-side check after preparing an editable capture. A fresh capture can supersede an
     * observed prefix even at the same generation and size. Return false to request a new poll
     * and retire previously opened byte pages. Providers without this information are conservative.
     */
    default boolean retainsPrefix(LogFrame frame) { return false; }

    /** Optional bounded initial head/tail publication, before capturing the full history. */
    default void preview(DocumentOpenContext context) throws IOException { }

    /**
     * Copies one finite complete-character prefix to independent private backing.
     * Polling may continue concurrently; capture never waits for a growing EOF.
     */
    FrozenLogSnapshot freeze(StorageOperation operation) throws IOException;

    /** Prepares the next finite history version; providers may reuse an unchanged private prefix. */
    default DocumentLoad extend(DocumentLoad previous, DocumentOpenMode mode, DocumentOpenContext context)
        throws IOException {
        try (FrozenLogSnapshot snapshot = freeze(context.operation())) {
            context.generation(snapshot.generation());
            return snapshot.prepare(mode, context);
        }
    }

    /**
     * Prepares an editable capture with or without a reusable previous version. Providers that
     * trim incomplete characters for display must reject such a boundary here with
     * {@link IncompleteLogCharacterException}. After a fresh capture the next poll must
     * reflect any corrected bytes in the cached tail. Bytes appended after the capture
     * are ordinary external changes.
     */
    default DocumentLoad prepareForEditing(DocumentLoad previous, DocumentOpenMode mode, DocumentOpenContext context)
        throws IOException {
        try (FrozenLogSnapshot snapshot = freeze(context.operation())) {
            context.generation(snapshot.generation());
            return snapshot.prepare(mode, context);
        }
    }

    @Override void close() throws IOException;
}
