package dev.tuink.editor.diff;

import java.util.List;
import java.util.Objects;

/** Immutable comparison of captured text. Coordinates are zero based; -1 means absent. */
public record TextComparison(List<Row> rows, List<Integer> hunks, boolean detailLimited, String notice) {
    public TextComparison {
        rows = List.copyOf(rows); hunks = List.copyOf(hunks); Objects.requireNonNull(notice);
    }
    public record Row(char marker, int before, int after, int sourceLine, String text) {
        public Row { Objects.requireNonNull(text); }
        public String label() {
            return marker == '@' || marker == 'h' ? text
                : String.format("%5s %5s %c %s", before < 0 ? "" : before + 1, after < 0 ? "" : after + 1,
                    marker, displayText(text));
        }
    }
    private static String displayText(String text) {
        StringBuilder safe = new StringBuilder();
        text.codePoints().forEach(value -> {
            if (value == '\t') safe.append("\\t");
            else if (Character.isISOControl(value) || value == 0x2028 || value == 0x2029) safe.append(String.format("\\u%04x", value));
            else safe.appendCodePoint(value);
        });
        return safe.toString();
    }
}
