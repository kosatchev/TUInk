package dev.tuink.editor.document;

import java.io.IOException;
import java.util.Objects;

/** Optional bounded worker read of a logical line's beginning; the result is never a full-line claim. */
public interface PrefixLineSource extends ImmutableLineSource {
    /**
     * Reads at most maximumUtf16Units plus one unit when needed to finish a surrogate pair.
     * Text is well formed and starts at source offset zero. complete is true only when this
     * read actually reached the logical line's end. A clipped prefix carries no implied length.
     */
    LinePrefix readLinePrefix(int line, int maximumUtf16Units, TextReadOperation operation) throws IOException;

    record LinePrefix(ImmutableText text, boolean complete) {
        public LinePrefix {
            Objects.requireNonNull(text, "text");
            if (!text.isWellFormedUtf16() || text.containsLineSeparator())
                throw new IllegalArgumentException("A line prefix must be well-formed logical text");
        }
    }
}
