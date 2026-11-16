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
    boolean provisionalEncoding, long observedBytes, boolean reconciled, boolean changed,
    long headEndByteOffset, List<Long> tailLineByteOffsets, long sourceGeneration, HeadBoundary headBoundary) {
    public static final int MAX_LINES = 2000;
    public static final int MAX_BYTES_PER_FRAGMENT = 2 * 1024 * 1024;
    public static final int MAX_CODE_UNITS_PER_FRAGMENT = 1024 * 1024;

    /** Whether the byte endpoint still addresses the last represented row or follows its separator. */
    public enum HeadBoundary { UNKNOWN, WITHIN_LINE, NEXT_LINE }

    public DocumentOpenPreview(List<String> headLines, List<String> tailLines,
        boolean headTruncated, boolean tailTruncated, String encodingName,
        boolean provisionalEncoding, long observedBytes, boolean reconciled, boolean changed,
        long headEndByteOffset, List<Long> tailLineByteOffsets, long sourceGeneration) {
        this(headLines, tailLines, headTruncated, tailTruncated, encodingName, provisionalEncoding,
            observedBytes, reconciled, changed, headEndByteOffset, tailLineByteOffsets, sourceGeneration, HeadBoundary.UNKNOWN);
    }

    public DocumentOpenPreview(List<String> headLines, List<String> tailLines,
        boolean headTruncated, boolean tailTruncated, String encodingName,
        boolean provisionalEncoding, long observedBytes, boolean reconciled, boolean changed) {
        this(headLines, tailLines, headTruncated, tailTruncated, encodingName, provisionalEncoding,
            observedBytes, reconciled, changed, -1, List.of());
    }

    public DocumentOpenPreview(List<String> headLines, List<String> tailLines,
        boolean headTruncated, boolean tailTruncated, String encodingName,
        boolean provisionalEncoding, long observedBytes, boolean reconciled, boolean changed,
        long headEndByteOffset, List<Long> tailLineByteOffsets) {
        this(headLines, tailLines, headTruncated, tailTruncated, encodingName, provisionalEncoding,
            observedBytes, reconciled, changed, headEndByteOffset, tailLineByteOffsets, 0);
    }

    /** The detached read context stamps one physical generation before volatile publication. */
    public DocumentOpenPreview withSourceGeneration(long generation) {
        return sourceGeneration == generation ? this : new DocumentOpenPreview(headLines, tailLines,
            headTruncated, tailTruncated, encodingName, provisionalEncoding, observedBytes, reconciled, changed,
            headEndByteOffset, tailLineByteOffsets, generation, headBoundary);
    }

    public DocumentOpenPreview {
        headLines = checked(headLines);
        tailLines = checked(tailLines);
        tailLineByteOffsets = List.copyOf(tailLineByteOffsets);
        Objects.requireNonNull(encodingName, "encodingName");
        Objects.requireNonNull(headBoundary, "headBoundary");
        if (encodingName.isBlank() || observedBytes < 0 || sourceGeneration < 0)
            throw new IllegalArgumentException("Invalid opening preview");
        if (headEndByteOffset < -1 || headEndByteOffset > observedBytes
            || !tailLineByteOffsets.isEmpty() && tailLineByteOffsets.size() != tailLines.size()
            || headBoundary != HeadBoundary.UNKNOWN && (headEndByteOffset < 0 || headLines.isEmpty()))
            throw new IllegalArgumentException("Invalid preview byte boundaries");
        long prior = -1;
        for (long offset : tailLineByteOffsets) {
            if (offset < 0 || offset > observedBytes || offset < prior)
                throw new IllegalArgumentException("Invalid preview line offset");
            prior = offset;
        }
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
        return fromLoaded(loaded, previous, operation, DocumentPreviewPolicy.STANDARD);
    }

    public static DocumentOpenPreview fromLoaded(DocumentLoad loaded, DocumentOpenPreview previous,
        StorageOperation operation, DocumentPreviewPolicy policy) throws IOException {
        Objects.requireNonNull(loaded, "loaded");
        Objects.requireNonNull(previous, "previous");
        operation.checkCancelled();
        ImmutableLineSource source = ImmutableLineSources.sourceOfStrings(loaded.lines());
        Fragment head = fragment(loaded.lines(), source, true, policy.headLines(), operation);
        Fragment tail = fragment(loaded.lines(), source, false, policy.tailLines(), operation);
        String encoding = loaded.metadata().charset().name();
        boolean changed = previous.changed() || !encoding.equalsIgnoreCase(previous.encodingName())
            || !compatible(previous.headLines(), head.lines(), true, previous.headTruncated())
            || !compatible(previous.tailLines(), tail.lines(), false, previous.tailTruncated());
        boolean sameBytes = encoding.equalsIgnoreCase(previous.encodingName());
        return new DocumentOpenPreview(head.lines(), tail.lines(), head.truncated(), tail.truncated(),
            encoding, false, previous.observedBytes(), true, changed,
            sameBytes && head.lines().equals(previous.headLines()) ? previous.headEndByteOffset() : -1,
            sameBytes && tail.lines().equals(previous.tailLines()) ? previous.tailLineByteOffsets() : List.of(),
            previous.sourceGeneration(), sameBytes && head.lines().equals(previous.headLines())
                ? previous.headBoundary() : HeadBoundary.UNKNOWN);
    }

    private static Fragment fragment(List<String> resident, ImmutableLineSource source, boolean head, int maximumLines,
        StorageOperation operation)
        throws IOException {
        List<String> result = new ArrayList<>();
        int remaining = MAX_CODE_UNITS_PER_FRAGMENT;
        int count = resident.size();
        int selected = Math.min(maximumLines, count);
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
