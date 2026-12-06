package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.widget.TextField;

/** Exact-frame read-only ranges, separate from a complete editing document. */
record OpeningFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
    OpeningPreviewView.Frame content, Rect searchBounds, String searchText, int rows, int cols, boolean fullRedraw,
    SearchLine searchLine) {
    OpeningFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
        OpeningPreviewView.Frame content, Rect searchBounds, String searchText, int rows, int cols, boolean fullRedraw) {
        this(surface, layers, content, searchBounds, searchText, rows, cols, fullRedraw, null);
    }

    OpeningFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
        OpeningPreviewView.Frame content, int rows, int cols, boolean fullRedraw) {
        this(surface, layers, content, new Rect(0, 0, 0, 0), "", rows, cols, fullRedraw);
    }

    static SearchLine prepareSearch(Rect bounds, TextField query, String fullHint, boolean focused) {
        return prepareField(bounds, query, "Find: ", focused, fullHint,
            UiSymbols.label("Enter · F5 обновить · F6 область"), UiSymbols.label("F5 · F6"));
    }

    static SearchLine prepareField(Rect bounds, TextField query, String caption, boolean focused, String... hints) {
        if (bounds.isEmpty()) return null;
        int labelWidth = Math.min(6, Math.max(0, bounds.width() - 3));
        int available = bounds.width() - labelWidth;
        String hint = "";
        for (String candidate : hints) {
            if (available - CellText.width(candidate) - 2 >= 24) {
                hint = candidate;
                break;
            }
        }
        int hintWidth = CellText.width(hint);
        int fieldWidth = available - (hintWidth == 0 ? 0 : hintWidth + 2);
        var label = new Rect(bounds.x(), bounds.y(), labelWidth, 1);
        var field = query.layout(new Rect(bounds.x() + labelWidth, bounds.y(), fieldWidth, 1));
        var hintBounds = new Rect(bounds.x() + bounds.width() - hintWidth, bounds.y(), hintWidth, 1);
        return new SearchLine(label, field, hintBounds, hint, focused, caption);
    }

    record SearchLine(Rect labelBounds, TextField.Placement field, Rect hintBounds, String hint, boolean focused, String caption) {}
}
