package dev.tuink.editor.storage;

import java.io.IOException;

/** A finite snapshot exceeds a provider limit. Retrying the same growing file cannot help. */
public final class DocumentSizeLimitException extends IOException {
    private static final long serialVersionUID = 1L;
    private final long limitBytes;
    private final long generation;

    public DocumentSizeLimitException(long limitBytes, long generation) {
        super("File too large to open: exceeds the supported document size");
        this.limitBytes = limitBytes;
        this.generation = generation;
    }

    public long limitBytes() { return limitBytes; }
    /** The captured log generation, or zero for a regular document. */
    public long generation() { return generation; }
}
