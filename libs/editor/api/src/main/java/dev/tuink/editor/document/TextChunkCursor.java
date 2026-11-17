package dev.tuink.editor.document;

import java.io.IOException;

/**
 * Worker-only chunks of one logical line. Text is borrowed until the next advance or close;
 * chunks contain well-formed UTF-16 without separators. An empty line emits one complete chunk.
 */
public interface TextChunkCursor extends AutoCloseable {
    boolean next() throws IOException;
    int startUtf16();
    CharSequence text();
    /** True only for the chunk reaching this logical line's actual end. */
    boolean complete();
    @Override void close() throws IOException;
}
