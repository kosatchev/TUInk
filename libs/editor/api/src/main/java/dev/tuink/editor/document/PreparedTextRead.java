package dev.tuink.editor.document;

import java.io.IOException;

/** Detached preparation of immutable text. The host executes this work on its I/O worker. */
@FunctionalInterface
public interface PreparedTextRead {
    void read(TextReadOperation operation) throws IOException;
}
