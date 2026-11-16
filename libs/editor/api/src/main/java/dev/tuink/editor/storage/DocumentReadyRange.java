package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableLineSource;
import java.util.Objects;

/** Immutable prepared prefix, separate from a complete document and save authorization. */
public record DocumentReadyRange(ImmutableLineSource source, long readyBytes, long observedBytes,
    String encodingName, long generation, long decoderRevision, boolean complete, long lastLineStartByteOffset) {
    public DocumentReadyRange(ImmutableLineSource source, long readyBytes, long observedBytes,
        String encodingName, long generation, long decoderRevision, boolean complete) {
        this(source, readyBytes, observedBytes, encodingName, generation, decoderRevision, complete, -1);
    }

    public DocumentReadyRange {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(encodingName, "encodingName");
        if (readyBytes < 0 || observedBytes < readyBytes || encodingName.isBlank()
            || generation < 1 || decoderRevision < 1 || lastLineStartByteOffset < -1
            || lastLineStartByteOffset > readyBytes)
            throw new IllegalArgumentException("Invalid prepared document range");
    }
}
