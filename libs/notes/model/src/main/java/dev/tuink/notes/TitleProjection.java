package dev.tuink.notes;

import java.util.Objects;
import java.util.Optional;

/** A title match uses this decoded value, not a fabricated range in the raw document. */
public record TitleProjection(String value, Origin origin, Optional<NoteDocument.Span> rawSpan) {
    public enum Origin { YAML, H1, FILE }
    public TitleProjection {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(origin, "origin");
        Objects.requireNonNull(rawSpan, "rawSpan");
    }
}
