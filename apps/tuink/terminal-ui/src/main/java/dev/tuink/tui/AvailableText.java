package dev.tuink.tui;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;

/** Immutable, disjoint ready ranges. Overlapping pieces of one physical line share one logical row. */
final class AvailableText {
    record Part(ImmutableLineSource source, int first, int count, boolean tail) {}
    private record HeadExtension(Object source, int line, long start) {}
    private final HeadExtension headExtension;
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
        ImmutableLineSource indexedPrefix, List<Long> tailOffsets, HeadExtension headExtension) {
        this.prefix = prefix; this.tail = tail; this.tailSkip = tailSkip;
        this.gap = gap && tail.lineCount() > tailSkip;
        this.complete = complete; this.generation = generation; this.decoderRevision = decoderRevision;
        this.readyBytes = readyBytes; this.observedBytes = observedBytes; this.encoding = encoding;
        this.coveredBytes = coveredBytes; this.tailIdentity = tailIdentity; this.headIdentity = headIdentity;
        this.indexedPrefix = indexedPrefix; this.tailOffsets = List.copyOf(tailOffsets);
        this.headExtension = headExtension;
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
        Object tailIdentity = live == null ? preview == null ? List.of() : preview.tailLines() : live;
        String encoding = ready != null ? ready.encodingName() : live != null && !live.encodingName().isEmpty()
            ? live.encodingName() : preview == null ? "" : preview.encodingName();
        List<Long> offsets = live != null ? live.lineByteOffsets() : preview == null ? List.of() : preview.tailLineByteOffsets();
        boolean done = ready != null && ready.complete() && bytes >= observed;
        boolean gap = !done;
        long coveredPrefixBytes = bytes;
        HeadExtension extension = null;
        if (done) skip = bottom.size();
        else if (!offsets.isEmpty()) {
            boolean withinLine = ready == null && preview != null
                && preview.headBoundary() == DocumentOpenPreview.HeadBoundary.WITHIN_LINE && prefix.lineCount() > 0;
            while (skip < bottom.size() && (offsets.get(skip) < bytes || offsets.get(skip) == bytes && withinLine)) {
                long end = skip + 1 < offsets.size() ? offsets.get(skip + 1) : live == null ? observed : live.endByteOffset();
                if (end > bytes) {
                    // Preserve one physical line's full matching context. The extension
                    // retains the bounded tail; it neither reads nor copies the prefix here.
                    int from = utf16AtByteOffset(bottom.get(skip), bytes - offsets.get(skip), encoding);
                    if (from < bottom.get(skip).length()) {
                        prefix = new ExtendedPreviewSource(prefix, bottom.get(skip), from);
                        extension = new HeadExtension(tailIdentity, skip, bytes);
                    }
                    coveredPrefixBytes = end;
                }
                skip++;
            }
            if (skip > 0 || !bottom.isEmpty() && offsets.get(0) <= bytes) gap = false;
        } else if (ready == null && preview != null && !preview.headTruncated() && !preview.tailTruncated()) {
            skip = bottom.size(); gap = false; done = true;
        }
        long covered = done ? observed : skip >= bottom.size() ? coveredPrefixBytes : offsets.isEmpty() ? -1
            : coveredPrefixBytes + Math.max(0, (live == null ? observed : live.endByteOffset())
                - Math.max(coveredPrefixBytes, offsets.get(skip)));
        return new AvailableText(prefix, ImmutableLineSources.fromStringBacked(bottom), skip, gap, done,
            ready != null ? ready.generation() : live != null ? live.generation()
                : preview != null ? Math.max(1, preview.sourceGeneration()) : 1,
            ready == null ? 1 : ready.decoderRevision(), bytes, observed,
            encoding, covered, tailIdentity,
            ready != null ? ready.source().contentIdentity() : preview == null ? List.of() : preview.headLines(),
            indexedPrefix, offsets, extension);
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
        return other != null && samePrefix(other)
            && tailCount() == other.tailCount() && (tailCount() == 0 || sameTail(other) && tailSkip == other.tailSkip)
            && sameDecoding(other)
            && headCount() == other.headCount() && readyBytes == other.readyBytes
            && observedBytes == other.observedBytes && complete == other.complete;
    }

    boolean sameTail(AvailableText other) {
        return tailIdentity == other.tailIdentity;
    }

    boolean samePrefix(AvailableText other) {
        return headIdentity == other.headIdentity && (headExtension == other.headExtension
            || headExtension != null && other.headExtension != null
                && headExtension.source() == other.headExtension.source()
                && headExtension.line() == other.headExtension.line() && headExtension.start() == other.headExtension.start());
    }

    private static int utf16AtByteOffset(String text, long bytes, String encoding) {
        boolean utf8 = encoding.equalsIgnoreCase("UTF-8");
        boolean utf16 = encoding.equalsIgnoreCase("UTF-16LE") || encoding.equalsIgnoreCase("UTF-16BE");
        long position = 0;
        int offset = 0;
        while (position < bytes && offset < text.length()) {
            int value = text.codePointAt(offset), units = Character.charCount(value);
            position += utf16 ? 2L * units : !utf8 ? 1 : value < 0x80 ? 1 : value < 0x800 ? 2 : value < 0x10000 ? 3 : 4;
            offset += units;
        }
        // A byte boundary may follow the text inside CR/LF, which logical lines omit.
        if (position > bytes) throw new IllegalArgumentException("Preview byte boundary does not address complete text");
        return offset;
    }

    boolean sameDecoding(AvailableText other) {
        return other != null && generation == other.generation && decoderRevision == other.decoderRevision
            && encoding.equalsIgnoreCase(other.encoding);
    }

    static boolean incompatibleEncoding(String first, String second) {
        return !first.isEmpty() && !second.isEmpty() && !first.equalsIgnoreCase(second);
    }
}
