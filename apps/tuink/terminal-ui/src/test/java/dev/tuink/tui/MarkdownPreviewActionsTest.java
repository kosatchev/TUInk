package dev.tuink.tui;

import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class MarkdownPreviewActionsTest {
    @Test void copiesInlineFormulaInsideTableAndRevealsExactTextOffset() {
        var snapshot = new DocumentSnapshot(new DocumentId("table-actions"), 0,
            List.of("A longer paragraph.", "", "| Formula |", "|---|", "| $x_i^2$ |"));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        var formula = MarkdownPreviewActions.source(document, snapshot, document.projection().text().indexOf("x_i"));
        assertEquals("TeX", formula.kind());
        assertEquals("x_i^2", formula.text());
        var position = MarkdownPreviewActions.sourceRange(document, 9).start();
        assertEquals(0, position.line());
        assertEquals(9, position.utf16Offset());
    }

    @Test void copiesExactMathDiagramAndTableContentWithoutRendererDecoration() {
        var snapshot = new DocumentSnapshot(new DocumentId("actions"), 7, List.of(
            "Inline $x_i^{a+b}$.", "", "```mermaid", "flowchart LR", " A-->B", "```", "",
            "| A | B |", "|---|---|", "| left | right |"));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        String text = document.projection().text();
        var formula = MarkdownPreviewActions.source(document, snapshot, text.indexOf("x_i"));
        assertEquals("TeX", formula.kind()); assertEquals("x_i^{a+b}", formula.text());
        var diagram = MarkdownPreviewActions.source(document, snapshot, text.indexOf("flowchart"));
        assertEquals("Mermaid", diagram.kind()); assertEquals("flowchart LR\n A-->B\n", diagram.text());
        assertEquals("A\tB\nleft\tright", MarkdownPreviewActions.table(document, text.indexOf("left")));
        assertNull(MarkdownPreviewActions.table(document, text.indexOf("x_i")));
        assertNull(MarkdownPreviewActions.source(document,
            new DocumentSnapshot(snapshot.documentId(), 8, snapshot.lines()), 0));
        assertEquals("Inline $x_i^{a+b}$.", snapshot.line(0));
    }

    @Test void sourceCaretUsesExactUtf16MappingsWithoutFindingTheWrongRepeatedWord() {
        String raw = "😀 same **same** and [same](target.md) e\u0301";
        var snapshot = new DocumentSnapshot(new DocumentId("exact-caret"), 2, List.of(raw));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        String projected = document.projection().text();
        int rawSecond = raw.indexOf("same", raw.indexOf("same") + 1);
        int projectedSecond = projected.indexOf("same", projected.indexOf("same") + 1);
        int rawThird = raw.indexOf("same", rawSecond + 1), projectedThird = projected.indexOf("same", projectedSecond + 1);
        assertEquals(projectedSecond + 2, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, rawSecond + 2)));
        assertEquals(projectedThird + 3, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, rawThird + 3)));
        assertEquals(new TextPosition(0, rawSecond + 2), MarkdownPreviewActions.sourcePosition(document, projectedSecond + 2));
        assertEquals(2, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, 2)));
        assertEquals(0, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, 1)), "A malformed half-surrogate caret is clamped to a valid UTF-16 boundary");
        assertEquals(projected.length(), MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, raw.length())));
        assertEquals(raw, snapshot.line(0));
    }

    @Test void hiddenFormattingAndLinkDestinationsUseNearbyMappedBoundaries() {
        String raw = "## **bold** [label](dest) tail";
        var snapshot = new DocumentSnapshot(new DocumentId("syntax-caret"), 3, List.of(raw));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        String projected = document.projection().text();
        int bold = raw.indexOf("bold");
        assertEquals(0, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, 0)));
        assertEquals(projected.indexOf("bold"), MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, bold - 1)));
        assertEquals(projected.indexOf("bold") + 4, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, bold + 5)));
        assertEquals(projected.indexOf("label") + 5, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, raw.indexOf("dest"))));
    }

    @Test void maskedFrontmatterAndOutOfRangePositionsClampToTheVisibleBody() {
        var snapshot = new DocumentSnapshot(new DocumentId("masked-caret"), 4,
            List.of("   ", "                    ", "   ", "", "Visible body"));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        assertEquals("Visible body", document.projection().text());
        assertEquals(0, MarkdownPreviewActions.projectionOffset(document, new TextPosition(1, 19)));
        assertEquals(4, MarkdownPreviewActions.projectionOffset(document, new TextPosition(4, 4)));
        assertEquals(12, MarkdownPreviewActions.projectionOffset(document, new TextPosition(4, 100)));
        assertEquals(12, MarkdownPreviewActions.projectionOffset(document, new TextPosition(Integer.MAX_VALUE, Integer.MAX_VALUE)));
        var empty = new CommonmarkMarkdownParser().parse(new DocumentSnapshot(new DocumentId("empty-caret"), 0, List.of("")));
        assertEquals(0, MarkdownPreviewActions.projectionOffset(empty, new TextPosition(0, 10)));
    }

    @Test void exactTextOnLaterPhysicalLinesTakesPriorityOverCoarseParagraphBreakMappings() {
        String first = "**first**", second = "same same";
        var snapshot = new DocumentSnapshot(new DocumentId("multiline-caret"), 5, List.of(first, second));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        String projected = document.projection().text();
        int secondWord = projected.lastIndexOf("same");
        assertEquals(secondWord + 2, MarkdownPreviewActions.projectionOffset(document, new TextPosition(1, 7)));
        assertEquals(new TextPosition(1, 7), MarkdownPreviewActions.sourcePosition(document, secondWord + 2));
        assertEquals(0, MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, 0)),
            "Hidden opening markup cannot jump to a coarse break which inherits the whole paragraph span");
    }

    @Test void sourceCaretsInsideFormulasAndMultilineDiagramsUseTheSemanticAtomStart() {
        var snapshot = new DocumentSnapshot(new DocumentId("atomic-caret"), 6, List.of("Value $x_i^2$ end", "", "```mermaid",
            "flowchart LR", " A-->B", "```"));
        var document = new CommonmarkMarkdownParser().parse(snapshot);
        String projected = document.projection().text();
        assertEquals(projected.indexOf("x_i^2"), MarkdownPreviewActions.projectionOffset(document, new TextPosition(0, 9)));
        assertEquals(projected.indexOf("flowchart"), MarkdownPreviewActions.projectionOffset(document, new TextPosition(4, 4)));
        assertEquals(new TextPosition(2, 0), MarkdownPreviewActions.sourcePosition(document, projected.indexOf("flowchart") + 3));
    }
}
