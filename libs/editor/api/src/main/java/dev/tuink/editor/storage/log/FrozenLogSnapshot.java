package dev.tuink.editor.storage.log;

import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import java.io.IOException;

/** Private immutable finite prefix. Closing a capture never closes its live tail reader. */
public interface FrozenLogSnapshot extends AutoCloseable {
    DocumentResource resource();
    long generation();
    long byteCount();

    /**
     * One worker preparation with ordinary strict validation. The result keeps original resource
     * identity and a prefix byte baseline, so appends must conflict with an ordinary later Save.
     * On success the returned immutable document owns its backing independently of this capture.
     */
    DocumentLoad prepare(DocumentOpenMode mode, DocumentOpenContext context) throws IOException;

    @Override void close() throws IOException;
}
