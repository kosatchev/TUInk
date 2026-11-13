package dev.tuink.core;

import java.util.Arrays;

/**
 * One view's diff layer. An unchanged document has a logical size but no per-line storage.
 * Small changed layers pack flags and deletion anchors into bytes. Large documents
 * retain sorted primitive intervals and anchors, proportional to their changed ranges.
 */
final class GutterDiffLayer {
    private static final byte[] EMPTY = new byte[0];
    private static final int[] EMPTY_INTS = new int[0];
    private static final int SPARSE_THRESHOLD = 1_000_000;
    private static final int FLAG_MASK = 3;
    private static final int DELETED_ANCHOR = 4;
    private static final GutterDiffFlag[] FLAGS = GutterDiffFlag.values();

    private int lineCount;
    private byte[] markers = EMPTY;
    private boolean hasDeletedAnchors;
    private int[] boundaries = EMPTY_INTS;
    private byte[] boundaryFlags = EMPTY;
    private int boundaryCount;
    private int[] deletedLines = EMPTY_INTS;
    private int deletedCount;

    int size() { return lineCount; }

    /** Reset is allocation-free, including after publication of an opened/recovered document. */
    void reset(int lines) {
        lineCount = Math.max(1, lines);
        markers = EMPTY;
        hasDeletedAnchors = false;
        boundaries = EMPTY_INTS;
        boundaryFlags = EMPTY;
        boundaryCount = 0;
        deletedLines = EMPTY_INTS;
        deletedCount = 0;
    }

    GutterDiffFlag flag(int line) {
        if (line < 0 || line >= lineCount) return GutterDiffFlag.NONE;
        if (lineCount > SPARSE_THRESHOLD) return FLAGS[sparseFlag(line)];
        return line >= 0 && line < markers.length ? FLAGS[markers[line] & FLAG_MASK] : GutterDiffFlag.NONE;
    }

    boolean deleted(int line) {
        if (lineCount > SPARSE_THRESHOLD) return Arrays.binarySearch(deletedLines, 0, deletedCount, line) >= 0;
        return line >= 0 && line < markers.length && (markers[line] & DELETED_ANCHOR) != 0;
    }

    void markDeleted(int line) {
        if (line < 0 || line >= lineCount) return;
        if (lineCount > SPARSE_THRESHOLD) {
            int found = Arrays.binarySearch(deletedLines, 0, deletedCount, line);
            if (found >= 0) return;
            int at = -found - 1;
            if (deletedCount == deletedLines.length) deletedLines = Arrays.copyOf(deletedLines, capacity(deletedCount + 1));
            System.arraycopy(deletedLines, at, deletedLines, at + 1, deletedCount - at);
            deletedLines[at] = line;
            deletedCount++;
            return;
        }
        ensureMarkers();
        markers[line] |= DELETED_ANCHOR;
        hasDeletedAnchors = true;
    }

    /** Later flag ranges replace earlier flags while retaining independent deletion anchors. */
    void markRange(long first, long last, GutterDiffFlag flag) {
        int from = (int) Math.max(0L, Math.min(lineCount, first));
        int to = (int) Math.max(0L, Math.min(lineCount, last));
        if (from >= to) return;
        if (lineCount > SPARSE_THRESHOLD) {
            sparseRange(from, to, (byte) flag.ordinal());
            return;
        }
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

    private byte sparseFlag(int line) {
        if (line < 0 || line >= lineCount) return 0;
        int found = Arrays.binarySearch(boundaries, 0, boundaryCount, line);
        int at = found >= 0 ? found : -found - 2;
        return at < 0 ? 0 : boundaryFlags[at];
    }

    private void sparseRange(int from, int to, byte value) {
        byte previous = sparseFlag(from - 1), following = sparseFlag(to);
        int first = Arrays.binarySearch(boundaries, 0, boundaryCount, from);
        if (first < 0) first = -first - 1;
        int end = Arrays.binarySearch(boundaries, 0, boundaryCount, to);
        end = end < 0 ? -end - 1 : end + 1;
        boolean start = previous != value;
        boolean restore = to < lineCount && following != value;
        int inserted = (start ? 1 : 0) + (restore ? 1 : 0);
        int size = boundaryCount - (end - first) + inserted;
        if (size > boundaries.length) {
            int capacity = capacity(size);
            boundaries = Arrays.copyOf(boundaries, capacity);
            boundaryFlags = Arrays.copyOf(boundaryFlags, capacity);
        }
        System.arraycopy(boundaries, end, boundaries, first + inserted, boundaryCount - end);
        System.arraycopy(boundaryFlags, end, boundaryFlags, first + inserted, boundaryCount - end);
        if (start) {
            boundaries[first] = from;
            boundaryFlags[first++] = value;
        }
        if (restore) {
            boundaries[first] = to;
            boundaryFlags[first] = following;
        }
        boundaryCount = size;
    }

    private static int capacity(int required) { return Math.max(8, required + required / 2); }
}
