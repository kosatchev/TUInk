package dev.tuink.tui;

import dev.tuiframe.geometry.Rect;
import dev.tuiframe.scroll.Scrollbar;

/** Shared geometry of available head, unavailable middle and available tail. */
final class RangeScrollbar {
    private RangeScrollbar() {}
    private record Layout(int head, int bottom) {}
    private static Layout layout(int height, boolean gap, long observed, long covered) {
        int minimum = Math.max(1, height / 3);
        int maximumGap = Math.max(0, height - 2 * minimum);
        double missing = observed <= 0 || covered < 0 ? 1.0 : Math.max(0, Math.min(1, (double) (observed - covered) / observed));
        int middle = gap ? Math.min(maximumGap, Math.max(1, (int) Math.ceil(maximumGap * missing))) : 0;
        int head = Math.max(1, (height - middle) / 2);
        return new Layout(head, head + middle);
    }
    static Scrollbar bar(Rect track, int first, int head, int tail, int rows, AvailableText text) {
        if (!text.gap) return Scrollbar.vertical(track, head + tail, first);
        return new Scrollbar(Scrollbar.Axis.VERTICAL, track, head + 1 + tail, first,
            new Partial(head, tail, rows, track.height(), first,
                layout(track.height(), true, text.observedBytes, text.coveredBytes)));
    }
    private record Partial(int head, int tail, int rows, int height, int previous, Layout layout)
        implements Scrollbar.Projection {
        @Override public int thumbSize() { return height == 0 ? 0 : 1; }
        @Override public int thumbOffset() {
            return position(previous, head, tail, rows, height, true, layout);
        }
        @Override public int scrollFromThumbStart(int position) {
            return first(position, head, tail, rows, height, true, previous, layout);
        }
        @Override public boolean trackEnabled(int position) {
            return position < layout.head || position >= layout.bottom;
        }
    }
    static int position(int first, int head, int tail, int rows, int height, AvailableText text) {
        var track = layout(height, text.gap, text.observedBytes, text.coveredBytes);
        return position(first, head, tail, rows, height, text.gap, track);
    }
    static int first(int at, int head, int tail, int rows, int height, AvailableText text, int previous) {
        return first(at, head, tail, rows, height, text.gap, previous,
            layout(height, text.gap, text.observedBytes, text.coveredBytes));
    }
    static boolean unavailable(int at, int height, AvailableText text) {
        var track = layout(height, text.gap, text.observedBytes, text.coveredBytes);
        return text.gap && at >= track.head && at < track.bottom;
    }
    static int headHeight(int height) { return Math.max(1, height / 3); }
    static int tailStart(int height) { return Math.max(headHeight(height), height - Math.max(1, height / 3)); }
    static boolean unavailable(int at, int height) {
        return at >= headHeight(height) && at < tailStart(height);
    }
    static int position(int first, int head, int tail, int rows, int height, boolean gap) {
        return position(first, head, tail, rows, height, gap, layout(height, gap, 0, -1));
    }
    private static int position(int first, int head, int tail, int rows, int height, boolean gap, Layout track) {
        if (height <= 1) return 0;
        if (!gap) return fraction(first, Math.max(1, head + tail - rows), height - 1);
        int h = track.head, bottom = track.bottom;
        if (first < head) return fraction(first, Math.max(1, head - rows), h - 1);
        return bottom + fraction(Math.max(0, first - head - 1), Math.max(1, tail - rows), height - bottom - 1);
    }
    static int first(int at, int head, int tail, int rows, int height, boolean gap, int previous) {
        return first(at, head, tail, rows, height, gap, previous, layout(height, gap, 0, -1));
    }
    private static int first(int at, int head, int tail, int rows, int height, boolean gap, int previous, Layout track) {
        at = Math.max(0, Math.min(height - 1, at));
        if (!gap) return fraction(at, Math.max(1, height - 1), Math.max(0, head + tail - rows));
        int h = track.head, bottom = track.bottom;
        if (at < h) return fraction(at, Math.max(1, h - 1), Math.max(0, head - rows));
        if (at >= bottom) return head + 1
            + fraction(at - bottom, Math.max(1, height - bottom - 1), Math.max(0, tail - rows));
        return previous;
    }
    private static int fraction(int value, int maximum, int extent) {
        return (int) Math.min(extent, Math.max(0, (long) value * extent / maximum));
    }
}
