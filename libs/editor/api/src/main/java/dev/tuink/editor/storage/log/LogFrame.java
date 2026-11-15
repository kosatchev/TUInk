package dev.tuink.editor.storage.log;

import dev.tuink.editor.document.Utf16Text;
import java.util.List;
import java.util.Objects;

/** Immutable tail text only; neither a document revision nor a save authorization. */
public record LogFrame(long generation, long sequence, long startByteOffset, long endByteOffset,
    long observedBytes, List<String> lines, boolean leadingPartial, boolean trailingPartial,
    boolean moreAvailable, Change change) {
    public enum Change { INITIAL, APPEND, TRUNCATED, ROTATED, UNCHANGED }

    public LogFrame {
        Objects.requireNonNull(change, "change");
        lines = List.copyOf(lines);
        if (generation < 1 || sequence < 1 || startByteOffset < 0 || endByteOffset < startByteOffset
            || observedBytes < endByteOffset || lines.isEmpty() || lines.size() > 100_000) {
            throw new IllegalArgumentException("Invalid log frame");
        }
        long units = 0;
        for (String line : lines) {
            Utf16Text.requireWellFormed(line, "Log line");
            if (line.indexOf('\r') >= 0 || line.indexOf('\n') >= 0)
                throw new IllegalArgumentException("Log frames contain logical lines");
            units += line.length();
        }
        if (units > 8 * 1024 * 1024L) throw new IllegalArgumentException("Log frame exceeds its text bound");
    }
}
