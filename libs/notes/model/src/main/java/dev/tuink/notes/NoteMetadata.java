package dev.tuink.notes;

import java.time.Instant;
import java.util.List;
import java.util.Objects;

/** Decoded known properties. Missing title/dates remain null; unknown YAML stays in NoteDocument. */
public record NoteMetadata(String title, List<String> tags, Instant created, Instant modified,
                           boolean favorited, boolean deleted, List<String> attachments) {
    public static final int MAX_TAG_LEVELS = 64;

    public NoteMetadata {
        tags = List.copyOf(Objects.requireNonNull(tags, "tags"));
        for (String tag : tags) if (!validTagDepth(tag))
            throw new IllegalArgumentException("A tag must not exceed " + MAX_TAG_LEVELS + " slash-separated levels");
        attachments = List.copyOf(Objects.requireNonNull(attachments, "attachments"));
    }

    /** Hierarchy bound only; lexical validation of names and empty segments belongs to the input form. */
    public static boolean validTagDepth(String tag) {
        Objects.requireNonNull(tag, "tag");
        int levels = 1;
        for (int index = 0; index < tag.length(); index++)
            if (tag.charAt(index) == '/' && ++levels > MAX_TAG_LEVELS) return false;
        return true;
    }

    public static NoteMetadata empty() {
        return new NoteMetadata(null, List.of(), null, null, false, false, List.of());
    }

    public NoteMetadata withModified(Instant value) {
        return new NoteMetadata(title, tags, created, value, favorited, deleted, attachments);
    }
}
