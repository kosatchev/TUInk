package dev.tuink.core;

/** Prepares clipboard text without publishing changes to the model, view or clipboard. */
public final class ClipboardText {
    private static final long OVERHEAD = 16 * 1024;

    private ClipboardText() {}

    /** Read-only projections use the editor's clipboard admission without constructing an editing model. */
    public static String copyLines(java.util.function.IntFunction<String> lines,
                                   int firstLine, int firstOffset, int lastLine, int lastOffset) {
        return copyLines(lines, ignored -> "\n", firstLine, firstOffset, lastLine, lastOffset);
    }

    /** A captured file can preserve its original line terminators while chrome remains excluded. */
    public static String copyLines(java.util.function.IntFunction<String> lines, java.util.function.IntFunction<String> separators,
                                   int firstLine, int firstOffset, int lastLine, int lastOffset) {
        if (firstLine == lastLine) {
            String text = lines.apply(firstLine);
            if (firstOffset == 0 && lastOffset == text.length()) return text;
        }
        try {
            long length = 0;
            for (int line = firstLine; line <= lastLine; line++) {
                length += (line == lastLine ? lastOffset : lines.apply(line).length()) - (line == firstLine ? firstOffset : 0);
                if (line < lastLine) length += separators.apply(line).length();
            }
            if (length > (Integer.MAX_VALUE - 8L) / 2 || 6 * length + OVERHEAD > availableBudget())
                throw new ClipboardLimitException();
            var result = new StringBuilder((int) length);
            for (int line = firstLine; line <= lastLine; line++) {
                if (line != firstLine) result.append(separators.apply(line - 1));
                String text = lines.apply(line);
                result.append(text, line == firstLine ? firstOffset : 0, line == lastLine ? lastOffset : text.length());
            }
            return result.toString();
        } catch (OutOfMemoryError exhausted) { throw new ClipboardLimitException(); }
    }

    private static long availableBudget() {
        Runtime runtime = Runtime.getRuntime();
        long available = Math.max(0, runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory()));
        long reserve = Math.max(1024 * 1024, Math.min(8 * 1024 * 1024, runtime.maxMemory() / 16));
        return Math.max(0, available - reserve);
    }

    static String copy(TextModel model, Position start, Position end) {
        return copy(model, start, end, availableBudget());
    }

    static String copy(TextModel model, Position start, Position end, long budget) {
        try {
            long length = model.textRangeLength(start, end);
            Position a = model.clamp(start);
            Position b = model.clamp(end);
            // An already materialized whole immutable line can be returned by
            // reference. An edited block tree still needs admitted allocation.
            boolean wholeLine = a.line() == b.line() && Math.min(a.col(), b.col()) == 0
                && Math.max(a.col(), b.col()) == model.lineLength(a.line());
            String existing = wholeLine ? model.lineText(a.line()).cachedString() : null;
            if (existing != null) return existing;
            // The exact-capacity builder can widen to UTF-16. Include its old
            // Latin-1 array, the finished String and temporary compression storage.
            if (length != 0 && (length > (Integer.MAX_VALUE - 8L) / 2
                || 6 * length + OVERHEAD > budget)) {
                throw new ClipboardLimitException();
            }
            return model.getTextRange(start, end);
        } catch (OutOfMemoryError exhausted) {
            throw new ClipboardLimitException();
        }
    }
}
