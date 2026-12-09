package dev.tuink.editor.storage.log;

import dev.tuink.editor.document.Utf16Text;
import dev.tuink.editor.storage.BomKind;
import java.util.List;
import java.util.Objects;

/**
 * Immutable tail text, neither a document revision nor a save authorization.
 * encodingName is the actual decoder, or empty when unknown.
 * Byte offsets are absolute. The first text byte follows the decoded BOM.
 */
public record LogFrame(long generation, long sequence, long startByteOffset, long endByteOffset,
    long observedBytes, List<String> lines, boolean leadingPartial, boolean trailingPartial,
    boolean moreAvailable, Change change, List<Long> lineByteOffsets, String encodingName, BomKind bomKind) {
    public enum Change { INITIAL, APPEND, TRUNCATED, ROTATED, UNCHANGED }

    public LogFrame(long generation, long sequence, long startByteOffset, long endByteOffset,
        long observedBytes, List<String> lines, boolean leadingPartial, boolean trailingPartial,
        boolean moreAvailable, Change change) {
        this(generation, sequence, startByteOffset, endByteOffset, observedBytes, lines, leadingPartial,
            trailingPartial, moreAvailable, change, List.of(), "");
    }

    public LogFrame(long generation, long sequence, long startByteOffset, long endByteOffset,
        long observedBytes, List<String> lines, boolean leadingPartial, boolean trailingPartial,
        boolean moreAvailable, Change change, List<Long> lineByteOffsets) {
        this(generation, sequence, startByteOffset, endByteOffset, observedBytes, lines, leadingPartial,
            trailingPartial, moreAvailable, change, lineByteOffsets, "");
    }

    public LogFrame(long generation, long sequence, long startByteOffset, long endByteOffset,
        long observedBytes, List<String> lines, boolean leadingPartial, boolean trailingPartial,
        boolean moreAvailable, Change change, List<Long> lineByteOffsets, String encodingName) {
        this(generation, sequence, startByteOffset, endByteOffset, observedBytes, lines, leadingPartial,
            trailingPartial, moreAvailable, change, lineByteOffsets, encodingName, BomKind.NONE);
    }

    /** A last line without a newline is complete text when all observed bytes were decoded. */
    public boolean coversAllText() {
        return startByteOffset == bomKind.byteLength() && !leadingPartial && !moreAvailable
            && endByteOffset == observedBytes;
    }

    public LogFrame {
        Objects.requireNonNull(change, "change");
        Objects.requireNonNull(encodingName, "encodingName");
        Objects.requireNonNull(bomKind, "bomKind");
        lines = List.copyOf(lines);
        lineByteOffsets = List.copyOf(lineByteOffsets);
        if (generation < 1 || sequence < 1 || startByteOffset < bomKind.byteLength() || endByteOffset < startByteOffset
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
        if (!lineByteOffsets.isEmpty()) {
            if (lineByteOffsets.size() != lines.size()) throw new IllegalArgumentException("Invalid log line offsets");
            long prior = -1;
            for (long offset : lineByteOffsets) {
                if (offset < startByteOffset || offset > endByteOffset || offset < prior)
                    throw new IllegalArgumentException("Invalid log line offset");
                prior = offset;
            }
        }
    }
}
