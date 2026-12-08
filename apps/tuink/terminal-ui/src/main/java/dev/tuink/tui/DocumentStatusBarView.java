package dev.tuink.tui;

import dev.tuiframe.geometry.Rect;
import dev.tuiframe.text.UiSymbols;
import java.util.List;
import static dev.tuink.tui.StatusBarLayout.Field;
import static dev.tuink.tui.StatusBarLayout.Key;

/** Footer text and complete-label hit regions are prepared together. */
final class DocumentStatusBarView {
    private DocumentStatusBarView() {}

    record Reading(String position, String compactPosition, String tabs, String shortcut, Search search) {}

    record Search(String text, String compact) {
        private static final Search EMPTY = new Search("");
        Search(String text) { this(text, null); }

        static Search describe(SearchPresentation.Snapshot result, TabSearchScope scope, boolean limited) {
            if (!limited && result.summary().isEmpty()) return EMPTY;
            String text = limited ? result.summary() + UiSymbols.label(" · подсветка ограничена") : result.summary();
            if (scope == null || !scope.partial() || !"".equals(result.error())) return new Search(text);
            String count = result.matchCount() < 0 ? "Searching" : "Find " + result.matchCount();
            return new Search(text, count + scope.compactLabel());
        }

        Field field() {
            if (compact == null) return Field.required(Key.DETAIL, text, text, 65);
            // Shorten after the position. Keep a partial count and its scope together even in a split pane.
            return Field.required(Key.DETAIL, text, compact, 85, 75);
        }
    }

    static String indentationLabel(dev.tuink.editor.language.IndentationSummary summary) {
        return switch (summary.style()) {
            case SPACES -> (summary.confidentStep() > 0 ? Integer.toString(summary.confidentStep()) : "?") + "Sp";
            case TABS -> "Tabs";
            case MIXED -> "Mix";
            case NONE -> "-";
            case UNKNOWN -> "?";
        };
    }

    static Placement place(Reading left, String access, String indentation, String encoding, String endings, boolean reading,
                           int columns, int row) {
        var fields = List.of(
            Field.required(Key.POSITION, left.position(), left.compactPosition(), 70),
            Field.required(Key.TABS, left.tabs(), left.tabs(), 80),
            Field.required(Key.SWITCH, left.shortcut(), left.shortcut().isEmpty() ? "" : "Ctrl+P", 100, 20),
            left.search().field());
        var right = List.of(
            Field.optional(Key.ACCESS, access, 40),
            Field.optional(Key.INDENTATION, "TAB:" + indentation, 35),
            Field.optional(Key.ENCODING, "ENC:" + encoding, 60),
            Field.optional(Key.ENDINGS, "EOL:" + endings, 30),
            Field.required(Key.MODE, reading ? "READ" : "INS", reading ? "READ" : "INS", 90));
        var placed = StatusBarLayout.place(fields, right, columns, row);
        return new Placement(placed.text(), placed.bounds(Key.INDENTATION, row),
            placed.bounds(Key.ENCODING, row), placed.bounds(Key.ENDINGS, row));
    }
    record Placement(String text, Rect indentation, Rect encoding, Rect endings) {}
}
