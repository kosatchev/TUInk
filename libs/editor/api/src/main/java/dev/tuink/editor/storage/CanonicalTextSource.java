package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableLineSource;
import java.io.IOException;
import java.io.OutputStream;

/** Optional detached-worker serialization capability; no filesystem handle crosses this port. */
public interface CanonicalTextSource extends ImmutableLineSource {
    /**
     * Writes the selected logical lines as UTF-8 with LF separators and no BOM.
     * A trailing separator is included only when requested. Returning false must
     * leave the output untouched; the caller then uses ordinary line reads.
     */
    boolean writeCanonical(OutputStream output, int firstLine, int lineCount,
                           boolean trailingSeparator, StorageOperation operation) throws IOException;
}
