package dev.tuink.editor.storage.log;

import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;

/** Worker I/O only. Immutable frames may be published to an owner without retaining this reader there. */
public interface LogTailReader extends AutoCloseable {
    DocumentResource resource();
    LogReadOptions options();

    /** Reads only bounded new/tail bytes. An unchanged file may return the identical previous frame. */
    LogFrame poll(StorageOperation operation) throws IOException;

    /**
     * Copies one finite complete-character prefix to independent private backing.
     * Polling may continue concurrently; capture never waits for a growing EOF.
     */
    FrozenLogSnapshot freeze(StorageOperation operation) throws IOException;

    @Override void close() throws IOException;
}
