package dev.tuink.tui;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;

/** Immutable, disjoint ready ranges. A missing middle is metadata, never a text line. */
final class AvailableText {
    record Part(ImmutableLineSource source, int first, int count, boolean tail) {}
    final ImmutableLineSource prefix;
    final ImmutableLineSource indexedPrefix;
    final List<Long> tailOffsets;
    final ImmutableLineSource tail;
    final int tailSkip;
    final boolean gap;
    final boolean complete;
    final long generation, decoderRevision, readyBytes, observedBytes;
    final String encoding;
    final long coveredBytes;
    final Object tailIdentity, headIdentity;

    private AvailableText(ImmutableLineSource prefix, ImmutableLineSource tail, int tailSkip,
        boolean gap, boolean complete, long generation, long decoderRevision,
        long readyBytes, long observedBytes, String encoding, long coveredBytes, Object tailIdentity, Object headIdentity,
        ImmutableLineSource indexedPrefix, List<Long> tailOffsets) {
        this.prefix = prefix; this.tail = tail; this.tailSkip = tailSkip;
        this.gap = gap && tail.lineCount() > tailSkip;
        this.complete = complete; this.generation = generation; this.decoderRevision = decoderRevision;
        this.readyBytes = readyBytes; this.observedBytes = observedBytes; this.encoding = encoding;
        this.coveredBytes = coveredBytes; this.tailIdentity = tailIdentity; this.headIdentity = headIdentity;
        this.indexedPrefix = indexedPrefix; this.tailOffsets = List.copyOf(tailOffsets);
    }

    static AvailableText capture(DocumentOpenPreview preview, DocumentReadyRange ready, LogFrame live) {
        if (preview != null && live != null && preview.sourceGeneration() > 0
            && preview.sourceGeneration() != live.generation()) preview = null;
        if (ready != null && live != null && ready.generation() != live.generation()) {
            ready = null;
            if (preview != null && preview.sourceGeneration() == 0) preview = null;
        }
        // A complete fallback decode can be published before the bounded live
        // window has been decoded again. Keep a coherent preview/live pair
        // until that window catches up, never join two known incompatible codecs.
        if (ready != null && live != null && incompatibleEncoding(ready.encodingName(), live.encodingName())) ready = null;
        if (preview != null && live != null && incompatibleEncoding(preview.encodingName(), live.encodingName())) preview = null;
        if (preview != null && ready != null && (preview.sourceGeneration() > 0
                && preview.sourceGeneration() != ready.generation()
            || incompatibleEncoding(preview.encodingName(), ready.encodingName()))) preview = null;
        ImmutableLineSource prefix = ready == null
            ? ImmutableLineSources.fromStringBacked(preview == null ? List.of() : preview.headLines()) : ready.source();
        ImmutableLineSource indexedPrefix = prefix;
        List<String> bottom = live != null ? live.lines() : preview == null ? List.of() : preview.tailLines();
        long observed = live != null ? live.observedBytes() : ready != null ? ready.observedBytes()
            : preview == null ? 0 : preview.observedBytes();
        long bytes = ready == null ? preview == null ? 0 : Math.max(0, preview.headEndByteOffset()) : ready.readyBytes();
        if (ready != null && ready.complete() && live != null && live.observedBytes() > ready.readyBytes()
            && ready.lastLineStartByteOffset() >= 0 && prefix.lineCount() > 0) {
            prefix = ImmutableLineSources.slice(prefix, 0, prefix.lineCount() - 1);
            bytes = ready.lastLineStartByteOffset();
        }
        int skip = 0;
        boolean done = ready != null && ready.complete() && bytes >= observed;
        boolean gap = !done;
        if (done) skip = bottom.size();
        else if (live != null && !live.lineByteOffsets().isEmpty()
            || live == null && preview != null && !preview.tailLineByteOffsets().isEmpty()) {
            var offsets = live == null ? preview.tailLineByteOffsets() : live.lineByteOffsets();
            while (skip < bottom.size() && offsets.get(skip) < bytes) skip++;
            if (skip > 0 || !bottom.isEmpty() && offsets.get(0) <= bytes) gap = false;
        } else if (ready == null && preview != null && !preview.headTruncated() && !preview.tailTruncated()) {
            skip = bottom.size(); gap = false; done = true;
        }
        var offsets = live != null ? live.lineByteOffsets() : preview == null ? List.<Long>of() : preview.tailLineByteOffsets();
        long covered = done ? observed : skip >= bottom.size() ? bytes : offsets.isEmpty() ? -1
            : bytes + Math.max(0, (live == null ? observed : live.endByteOffset()) - Math.max(bytes, offsets.get(skip)));
        return new AvailableText(prefix, ImmutableLineSources.fromStringBacked(bottom), skip, gap, done,
            ready != null ? ready.generation() : live != null ? live.generation()
                : preview != null ? Math.max(1, preview.sourceGeneration()) : 1,
            ready == null ? 1 : ready.decoderRevision(), bytes, observed,
            ready != null ? ready.encodingName() : live != null && !live.encodingName().isEmpty() ? live.encodingName()
                : preview == null ? "" : preview.encodingName(), covered,
            live == null ? preview == null ? List.of() : preview.tailLines() : live,
            ready != null ? ready.source().contentIdentity() : preview == null ? List.of() : preview.headLines(),
            indexedPrefix, offsets);
    }

    int headCount() { return prefix.lineCount(); }
    int tailCount() { return tail.lineCount() - tailSkip; }
    int tailFirst() { return headCount() + (gap ? 1 : 0); }
    int count() { return tailFirst() + tailCount(); }
    boolean isGap(int row) { return gap && row == headCount(); }
    boolean isTail(int row) { return row >= tailFirst() && row < count(); }
    int number(int row) { return isTail(row) ? row - count() : row + 1; }
    ImmutableLineSource source(int row) { return isTail(row) ? tail : prefix; }
    int sourceLine(int row) { return isTail(row) ? tailSkip + row - tailFirst() : row; }
    List<Part> parts() {
        var parts = new java.util.ArrayList<Part>(2);
        if (headCount() > 0) parts.add(new Part(prefix, 0, headCount(), false));
        if (tailCount() > 0) parts.add(new Part(tail, tailSkip, tailCount(), true));
        return List.copyOf(parts);
    }

    boolean sameContent(AvailableText other) {
        return other != null && headIdentity == other.headIdentity
            && tailCount() == other.tailCount() && (tailCount() == 0 || tailIdentity == other.tailIdentity && tailSkip == other.tailSkip)
            && sameDecoding(other)
            && headCount() == other.headCount() && readyBytes == other.readyBytes
            && observedBytes == other.observedBytes && complete == other.complete;
    }

    boolean sameDecoding(AvailableText other) {
        return other != null && generation == other.generation && decoderRevision == other.decoderRevision
            && encoding.equalsIgnoreCase(other.encoding);
    }

    static boolean incompatibleEncoding(String first, String second) {
        return !first.isEmpty() && !second.isEmpty() && !first.equalsIgnoreCase(second);
    }
}
