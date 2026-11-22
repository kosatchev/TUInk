package dev.tuink.unicode;

import java.util.Objects;
import java.util.function.IntUnaryOperator;

/** Word runs over borrowed grapheme boundaries; no copied text or additional segmentation. */
public final class WordBoundaries {
    private WordBoundaries() {}
    public record Range(int start, int end) {
        public Range { if (start < 0 || end < start) throw new IllegalArgumentException("Invalid word range"); }
    }

    /** Whitespace, identifier-like text, or punctuation. A grapheme is always classified as a whole. */
    public static int group(CharSequence text, int start, int end) {
        if (start >= end) return 2;
        boolean whitespace = true;
        for (int at = start; at < end;) {
            int point = Character.codePointAt(text, at);
            if (!Character.isWhitespace(point)) { whitespace = false; break; }
            at += Character.charCount(point);
        }
        if (whitespace) return 0;
        int point = Character.codePointAt(text, start);
        return Character.isLetterOrDigit(point) || point == '_' ? 1 : 2;
    }

    public static boolean lineBreak(CharSequence text, int start, int end) {
        for (int at = start; at < end; at++) {
            char value = text.charAt(at);
            if (value == '\n' || value == '\r' || value == '\u2028' || value == '\u2029') return true;
        }
        return false;
    }

    /** Reuses the caller's admitted index or bounded streaming fallback. Runs never cross line breaks. */
    public static Range at(CharSequence text, int offset, IntUnaryOperator floor,
                           IntUnaryOperator previous, IntUnaryOperator next) {
        Objects.requireNonNull(text); Objects.requireNonNull(floor); Objects.requireNonNull(previous); Objects.requireNonNull(next);
        if (text.length() == 0) return new Range(0, 0);
        int pivot = floor.applyAsInt(Math.max(0, Math.min(offset, text.length() - 1)));
        int end = next.applyAsInt(pivot), start = pivot;
        if (lineBreak(text, pivot, end)) return new Range(pivot, pivot);
        int kind = group(text, pivot, end);
        while (start > 0) {
            int before = previous.applyAsInt(start);
            if (before >= start) throw new IllegalArgumentException("Grapheme boundary did not advance");
            if (lineBreak(text, before, start) || group(text, before, start) != kind) break;
            start = before;
        }
        while (end < text.length()) {
            int after = next.applyAsInt(end);
            if (after <= end) throw new IllegalArgumentException("Grapheme boundary did not advance");
            if (lineBreak(text, end, after) || group(text, end, after) != kind) break;
            end = after;
        }
        return new Range(start, end);
    }
}
