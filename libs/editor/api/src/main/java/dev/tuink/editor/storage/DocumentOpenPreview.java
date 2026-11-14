package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.Utf16Text;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Bounded read-only opening fragments, never a document, revision or save authorization. */
public record DocumentOpenPreview(List<String> headLines, List<String> tailLines,
    boolean headTruncated, boolean tailTruncated, String encodingName,
    boolean provisionalEncoding, long observedBytes, boolean reconciled, boolean changed) {
    public static final int MAX_LINES = 200;
    public static final int MAX_BYTES_PER_FRAGMENT = 256 * 1024;
    public static final int MAX_CODE_UNITS_PER_FRAGMENT = 128 * 1024;

    public DocumentOpenPreview {
        headLines = checked(headLines);
        tailLines = checked(tailLines);
        Objects.requireNonNull(encodingName, "encodingName");
        if (encodingName.isBlank() || observedBytes < 0) throw new IllegalArgumentException("Invalid opening preview");
    }

    private static List<String> checked(List<String> lines) {
        List<String> copy = List.copyOf(lines);
        if (copy.size() > MAX_LINES) throw new IllegalArgumentException("Opening preview has too many lines");
        long units = 0;
        for (String line : copy) {
            Utf16Text.requireWellFormed(line, "Opening preview line");
            if (line.indexOf('\r') >= 0 || line.indexOf('\n') >= 0)
                throw new IllegalArgumentException("Opening preview must contain logical lines");
            units += line.length();
        }
        if (units > MAX_CODE_UNITS_PER_FRAGMENT) throw new IllegalArgumentException("Opening preview exceeds its text budget");
        return copy;
    }

    /** Detached worker reconciliation against the exact validated immutable load result. */
    public static DocumentOpenPreview fromLoaded(DocumentLoad loaded, DocumentOpenPreview previous,
        StorageOperation operation) throws IOException {
        Objects.requireNonNull(loaded, "loaded");
        Objects.requireNonNull(previous, "previous");
        operation.checkCancelled();
        ImmutableLineSource source = ImmutableLineSources.sourceOfStrings(loaded.lines());
        Fragment head = fragment(loaded.lines(), source, true, operation);
        Fragment tail = fragment(loaded.lines(), source, false, operation);
        String encoding = loaded.metadata().charset().name();
        boolean changed = previous.changed() || !encoding.equalsIgnoreCase(previous.encodingName())
            || !compatible(previous.headLines(), head.lines(), true, previous.headTruncated())
            || !compatible(previous.tailLines(), tail.lines(), false, previous.tailTruncated());
        return new DocumentOpenPreview(head.lines(), tail.lines(), head.truncated(), tail.truncated(),
            encoding, false, previous.observedBytes(), true, changed);
    }

    private static Fragment fragment(List<String> resident, ImmutableLineSource source, boolean head,
        StorageOperation operation)
        throws IOException {
        List<String> result = new ArrayList<>();
        int remaining = MAX_CODE_UNITS_PER_FRAGMENT;
        int count = resident.size();
        int selected = Math.min(MAX_LINES, count);
        boolean truncated = count > selected;
        for (int offset = 0; offset < selected; offset++) {
            operation.checkCancelled();
            int index = head ? offset : count - 1 - offset;
            // Imported resident Strings are already validated. Slice before any text conversion:
            // wrapping a huge resident line in ImmutableText would build its entire block tree.
            CharSequence text = source == null ? resident.get(index) : source.readLine(index, operation);
            int length = Math.min(remaining, text.length());
            int start = head ? 0 : text.length() - length;
            int end = head ? length : text.length();
            if (end > start && end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) end--;
            if (start > 0 && start < end && Character.isLowSurrogate(text.charAt(start))) start++;
            String line = text.subSequence(start, end).toString();
            result.add(line);
            remaining -= line.length();
            if (start != 0 || end != text.length() || remaining == 0) {
                truncated |= start != 0 || end != text.length() || offset + 1 < count;
                break;
            }
        }
        if (!head) Collections.reverse(result);
        return new Fragment(List.copyOf(result), truncated);
    }

    private static boolean compatible(List<String> earlier, List<String> complete, boolean head, boolean clipped) {
        if (earlier.size() > complete.size()) return false;
        for (int offset = 0; offset < earlier.size(); offset++) {
            String oldLine = earlier.get(head ? offset : earlier.size() - 1 - offset);
            String line = complete.get(head ? offset : complete.size() - 1 - offset);
            boolean boundary = offset + 1 == earlier.size() && clipped;
            if (boundary ? !(head ? line.startsWith(oldLine) : line.endsWith(oldLine)) : !line.equals(oldLine))
                return false;
        }
        return true;
    }

    private record Fragment(List<String> lines, boolean truncated) {}
}
