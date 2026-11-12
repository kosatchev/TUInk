package dev.tuink.core;

import java.util.Arrays;

/**
 * One view's diff layer. An unchanged document has a logical size but no per-line storage.
 * Changed layers pack a flag and an independent deletion anchor into one byte per line.
 */
final class GutterDiffLayer {
    private static final byte[] EMPTY = new byte[0];
    private static final int FLAG_MASK = 3;
    private static final int DELETED_ANCHOR = 4;
    private static final GutterDiffFlag[] FLAGS = GutterDiffFlag.values();

    private int lineCount;
    private byte[] markers = EMPTY;
    private boolean hasDeletedAnchors;

    int size() { return lineCount; }

    /** Reset is allocation-free, including after publication of an opened/recovered document. */
    void reset(int lines) {
        lineCount = Math.max(1, lines);
        markers = EMPTY;
        hasDeletedAnchors = false;
    }

    GutterDiffFlag flag(int line) {
        return line >= 0 && line < markers.length ? FLAGS[markers[line] & FLAG_MASK] : GutterDiffFlag.NONE;
    }

    boolean deleted(int line) {
        return line >= 0 && line < markers.length && (markers[line] & DELETED_ANCHOR) != 0;
    }

    void markDeleted(int line) {
        if (line < 0 || line >= lineCount) return;
        ensureMarkers();
        markers[line] |= DELETED_ANCHOR;
        hasDeletedAnchors = true;
    }

    /** Later flag ranges replace earlier flags while retaining independent deletion anchors. */
    void markRange(long first, long last, GutterDiffFlag flag) {
        int from = (int) Math.max(0L, Math.min(lineCount, first));
        int to = (int) Math.max(0L, Math.min(lineCount, last));
        if (from >= to) return;
        if (flag == GutterDiffFlag.NONE && markers.length == 0) return;
        ensureMarkers();
        byte value = (byte) flag.ordinal();
        if (!hasDeletedAnchors) {
            Arrays.fill(markers, from, to, value);
        } else {
            for (int line = from; line < to; line++) {
                markers[line] = (byte) ((markers[line] & DELETED_ANCHOR) | value);
            }
        }
    }

    private void ensureMarkers() {
        if (markers.length == 0) markers = new byte[lineCount];
    }
}
