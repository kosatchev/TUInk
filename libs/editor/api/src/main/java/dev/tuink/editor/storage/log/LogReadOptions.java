package dev.tuink.editor.storage.log;

import dev.tuink.editor.storage.DocumentOpenMode;
import java.util.Objects;

/** Captured bounds for a live tail window; no setting changes an already opened reader. */
public record LogReadOptions(DocumentOpenMode openMode, int maximumLines, int maximumBytes, int maximumCodeUnits) {
    public static final LogReadOptions DEFAULT = new LogReadOptions(DocumentOpenMode.DETECT, 2000,
        2 * 1024 * 1024, 1024 * 1024);

    public LogReadOptions {
        Objects.requireNonNull(openMode, "openMode");
        if (maximumLines < 1 || maximumLines > 100_000 || maximumBytes < 16 || maximumBytes > 16 * 1024 * 1024
            || maximumCodeUnits < 2 || maximumCodeUnits > 8 * 1024 * 1024) {
            throw new IllegalArgumentException("Invalid bounded log window");
        }
    }

    public LogReadOptions withOpenMode(DocumentOpenMode mode) {
        return new LogReadOptions(mode, maximumLines, maximumBytes, maximumCodeUnits);
    }
}
