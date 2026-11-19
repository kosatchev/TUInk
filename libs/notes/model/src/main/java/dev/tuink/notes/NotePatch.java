package dev.tuink.notes;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;

/** Non-overlapping replacements in the original complete document's UTF-16 coordinates. */
public record NotePatch(List<Edit> edits) {
    public record Edit(int start, int end, String text) {
        public Edit {
            if (start < 0 || end < start) throw new IllegalArgumentException("Invalid note edit range");
            Objects.requireNonNull(text, "text");
        }
    }

    public NotePatch {
        var ordered = new ArrayList<>(Objects.requireNonNull(edits, "edits"));
        ordered.sort(Comparator.comparingInt(Edit::start).thenComparingInt(Edit::end));
        for (int index = 1; index < ordered.size(); index++) {
            Edit previous = ordered.get(index - 1), next = ordered.get(index);
            if (previous.end() > next.start() || previous.start() == next.start())
                throw new IllegalArgumentException("Overlapping note edits");
        }
        edits = List.copyOf(ordered);
    }

    public boolean isEmpty() { return edits.isEmpty(); }

    /** A host still validates document identity/revision before publishing these edits. */
    public String applyTo(String raw) {
        Objects.requireNonNull(raw, "raw");
        StringBuilder result = new StringBuilder(raw);
        for (int index = edits.size() - 1; index >= 0; index--) {
            Edit edit = edits.get(index);
            if (edit.end() > raw.length() || splitsSurrogate(raw, edit.start()) || splitsSurrogate(raw, edit.end()))
                throw new IllegalArgumentException("Note edit is outside a UTF-16 boundary");
            result.replace(edit.start(), edit.end(), edit.text());
        }
        return result.toString();
    }

    private static boolean splitsSurrogate(String text, int offset) {
        return offset > 0 && offset < text.length() && Character.isHighSurrogate(text.charAt(offset - 1))
            && Character.isLowSurrogate(text.charAt(offset));
    }
}
