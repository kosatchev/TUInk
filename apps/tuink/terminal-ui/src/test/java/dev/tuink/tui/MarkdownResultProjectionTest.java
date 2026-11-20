package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.markdown.MarkdownDocument;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import java.util.List;
import org.junit.jupiter.api.Test;

class MarkdownResultProjectionTest {
    @Test void exactRepeatedTextUsesOnlyItsSourceRangeAndKeepsUtf16Coordinates() {
        String raw = "😀 same **same** [same](destination)";
        var document = parse(raw);
        int source = raw.lastIndexOf("same"), projected = document.projection().text().lastIndexOf("same");
        var result = MarkdownPreviewActions.projectRange(document, range(0, source + 1, source + 4));
        assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, result.kind());
        assertEquals(List.of(new PreviewSelection.Range(projected + 1, projected + 4)), result.ranges());
        assertEquals(projected + 1, result.revealOffset());
        assertEquals("", result.notice());
    }

    @Test void markupAndLinkDestinationNeverProduceAFakeExactHighlight() {
        String raw = "**bold** [label](destination) tail";
        var document = parse(raw);
        var partial = MarkdownPreviewActions.projectRange(document, range(0, 0, 8));
        assertEquals(MarkdownPreviewActions.ProjectionKind.PARTIAL, partial.kind());
        assertEquals(List.of(new PreviewSelection.Range(0, 4)), partial.ranges());
        assertFalse(partial.notice().isEmpty());
        int destination = raw.indexOf("destination");
        var hidden = MarkdownPreviewActions.projectRange(document, range(0, destination, destination + 5));
        assertEquals(MarkdownPreviewActions.ProjectionKind.HIDDEN, hidden.kind());
        assertTrue(hidden.ranges().isEmpty());
        assertEquals(document.projection().text().indexOf("label") + 5, hidden.revealOffset());
    }

    @Test void exactVisibleFragmentsCanCrossFormattingWithoutPaintingHiddenSyntax() {
        var document = parse("a **bold** tail");
        var result = MarkdownPreviewActions.projectRange(document, range(0, 0, 15));
        assertEquals(MarkdownPreviewActions.ProjectionKind.PARTIAL, result.kind());
        assertEquals(List.of(new PreviewSelection.Range(0, document.projection().text().length())), result.ranges());
    }

    @Test void codeMathAndDiagramsUseCoarseNavigationWithoutInventingCharacterMaps() {
        var document = parse("Value $x_i^2$ end", "", "```mermaid", "flowchart LR", " A-->B", "```");
        var math = MarkdownPreviewActions.projectRange(document, range(0, 8, 10));
        assertEquals(MarkdownPreviewActions.ProjectionKind.COARSE, math.kind());
        assertTrue(math.ranges().isEmpty());
        assertEquals(document.projection().text().indexOf("x_i"), math.revealOffset());
        var diagram = MarkdownPreviewActions.projectRange(document, range(4, 2, 5));
        assertEquals(MarkdownPreviewActions.ProjectionKind.COARSE, diagram.kind());
        assertTrue(diagram.ranges().isEmpty());
        assertEquals(document.projection().text().indexOf("flowchart"), diagram.revealOffset());
    }

    @Test void paragraphBreakMapsCannotMasqueradeAsExactTextOnAnotherLine() {
        var document = parse("**first**", "same same");
        var hidden = MarkdownPreviewActions.projectRange(document, range(0, 0, 2));
        assertEquals(MarkdownPreviewActions.ProjectionKind.HIDDEN, hidden.kind());
        var exact = MarkdownPreviewActions.projectRange(document, range(1, 5, 9));
        assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, exact.kind());
        assertEquals(document.projection().text().lastIndexOf("same"), exact.revealOffset());
    }

    @Test void zeroWidthAtAnExactBoundaryIsDistinctFromHiddenSyntaxOrMaskedFrontmatter() {
        var document = parse("   ", "                    ", "   ", "", "Visible body");
        var exact = MarkdownPreviewActions.projectRange(document, range(4, 12, 12));
        assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, exact.kind());
        assertTrue(exact.zeroWidth()); assertTrue(exact.ranges().isEmpty());
        assertEquals(12, exact.revealOffset());
        var hidden = MarkdownPreviewActions.projectRange(document, range(1, 4, 4));
        assertEquals(MarkdownPreviewActions.ProjectionKind.HIDDEN, hidden.kind());
        assertTrue(hidden.zeroWidth()); assertTrue(hidden.ranges().isEmpty());
        assertEquals(0, hidden.revealOffset());
    }

    private static TextRange range(int line, int start, int end) {
        return new TextRange(new TextPosition(line, start), new TextPosition(line, end));
    }
    private static MarkdownDocument parse(String... lines) {
        return new CommonmarkMarkdownParser().parse(new DocumentSnapshot(new DocumentId("result-map"), 4, List.of(lines)));
    }
}
