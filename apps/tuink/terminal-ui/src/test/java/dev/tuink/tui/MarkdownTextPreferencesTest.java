package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;
import static dev.tuink.tui.PreviewSelectionTest.*;
import static dev.tuink.tui.flow.TextViewPreferences.Feature.*;
import dev.tuiframe.cell.*;
import dev.tuiframe.geometry.Rect;
import dev.tuink.tui.flow.TextViewPreferences;
import dev.tuink.tui.style.UiStyles;
import org.junit.jupiter.api.Test;

class MarkdownTextPreferencesTest {
    @Test void sourceNumbersReserveARealGutterAndColumnEmphasisLeavesTheOtherGlyphsAlone() {
        try (var state = ready("alpha\nbeta", line("alpha", 0, 5, 0, 5), line("beta", 0, 4, 6, 10))) {
            state.textOptions(TextViewPreferences.defaults(TextViewPreferences.View.MARKDOWN)
                .with(LINE_NUMBERS, true).with(ACTIVE_LINE_NUMBER, true).with(CURSOR_COLUMN, true));
            state.selection.selectAtColumn(state.result, 0, 1, false);
            var placement = state.placement(MarkdownPreviewState.Placement.Focus.CONTENT);
            assertEquals(state.bounds.x() + 3, placement.contentBounds().x());
            assertEquals(1, placement.lineNumber(0));
            assertEquals(0, placement.lineNumber(1), "Repeated source lines are continuation rows");
            var cells = new CellBuffer(12, 80);
            MarkdownPreviewPainter.paint(new Canvas(cells), placement, UiStyles.forTheme(UiStyles.Theme.CYAN), true);
            int x = placement.contentBounds().x(), y = placement.contentBounds().y();
            assertTrue(cells.get(y, x + 1).style().underline());
            assertTrue(cells.get(y + 1, x + 1).style().underline());
            assertFalse(cells.get(y, x + 2).style().underline());
            assertEquals(UiStyles.forTheme(UiStyles.Theme.CYAN).windows().renderGutterActive(), cells.get(y, state.bounds.x()).style());
        }
    }

    @Test void theEditorMatcherHighlightsOnlyThePartnerAndSelectionOccurrencesAreIndependent() {
        try (var state = ready("(foo) foo", line("(foo) foo", 0, 9, 0, 9))) {
            state.textOptions(TextViewPreferences.defaults(TextViewPreferences.View.MARKDOWN).with(BRACKET_PAIR, true));
            var placement = state.placement(MarkdownPreviewState.Placement.Focus.CONTENT);
            assertEquals(new dev.tuink.core.Position(0, 4), placement.decorations().bracket());
            var cells = new CellBuffer(12, 80); var palette = UiStyles.forTheme(UiStyles.Theme.CYAN);
            MarkdownPreviewPainter.paint(new Canvas(cells), placement, palette, true);
            int x = placement.contentBounds().x(), y = placement.contentBounds().y();
            assertNotEquals(cells.get(y, x).style().bg(), cells.get(y, x + 4).style().bg());
            state.textOptions(TextViewPreferences.defaults(TextViewPreferences.View.MARKDOWN).with(SELECTION_MATCHES, true));
            state.selection.selectAtColumn(state.result, 0, 1, false);
            state.selection.selectAtColumn(state.result, 0, 4, true);
            placement = state.placement(MarkdownPreviewState.Placement.Focus.CONTENT);
            assertEquals(2, placement.decorations().automatic().size());
            MarkdownPreviewPainter.paint(new Canvas(cells), placement, palette, true);
            assertEquals(dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderSelection()), cells.get(y, x + 1).style());
            assertEquals(dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderSearchMatch()), cells.get(y, x + 6).style());
        }
    }

    private static MarkdownPreviewState ready(String text, dev.tuink.render.markdown.MarkdownLayout.Line... lines) {
        var state = new MarkdownPreviewState(); state.active = true; state.result = result(text, lines);
        state.bounds = new Rect(4, 2, 30, 6); state.requestedId = ID;
        state.requestedRevision = state.result.document().revision(); state.requestedWidth = state.result.columns();
        return state;
    }
}
