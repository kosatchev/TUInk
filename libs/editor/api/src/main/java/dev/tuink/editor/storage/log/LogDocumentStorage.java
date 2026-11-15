package dev.tuink.editor.storage.log;

import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;

/** Optional worker-only live-log capability, separate from ordinary validated document loading. */
public interface LogDocumentStorage {
    long size(DocumentResource resource, StorageOperation operation) throws IOException;
    LogTailReader openLog(DocumentResource resource, LogReadOptions options, StorageOperation operation) throws IOException;
}
