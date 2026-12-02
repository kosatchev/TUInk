package dev.tuink.tui;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;

/** Immutable, disjoint ready ranges. Overlapping pieces of one physical line share one logical row. */
final class AvailableText {
    record Part(ImmutableLineSource source, int first, int count, boolean tail) {}
    record HeadExtension(Object source, int line, long start) {}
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

    AvailableText(ImmutableLineSource prefix, ImmutableLineSource tail, int tailSkip,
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
        return AvailableTextAssembly.capture(preview, ready, live);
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

    boolean sameDecoding(AvailableText other) {
        return other != null && generation == other.generation && decoderRevision == other.decoderRevision
            && encoding.equalsIgnoreCase(other.encoding);
    }

    static boolean incompatibleEncoding(String first, String second) {
        return !first.isEmpty() && !second.isEmpty() && !first.equalsIgnoreCase(second);
    }
}
