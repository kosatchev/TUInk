package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.FrozenDocumentSource;
import dev.tuink.editor.storage.ResourceBinding;
import dev.tuink.markdown.commonmark.CommonmarkMarkdownParser;
import dev.tuink.tui.style.UiStyles;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class MarkdownResultIntentTest {
    enum Dismiss { NONE, NAVIGATION, FIND, EDIT }

    @ParameterizedTest @EnumSource(Dismiss.class)
    void delayedHighlightRequiresExactTextAndAnUnchangedNavigationIntent(Dismiss dismiss) throws Exception {
        var input = input(); var started = new CountDownLatch(1); var release = new CountDownLatch(1);
        var parser = new CommonmarkMarkdownParser();
        try (var service = new MarkdownPreviewService((snapshot, limits, control) -> {
            started.countDown();
            try { if (!release.await(3, TimeUnit.SECONDS)) throw new AssertionError("Preview gate timed out"); }
            catch (InterruptedException interrupted) { throw new java.util.concurrent.CancellationException(); }
            return parser.parse(snapshot, limits, control);
        }, () -> {}); var state = new MarkdownPreviewState()) {
            state.activate(input, 1, new Rect(0, 1, 30, 5), service);
            assertTrue(started.await(3, TimeUnit.SECONDS));
            var target = target(input.text(), dismiss == Dismiss.EDIT ? 1 : 0, 2, 7, 13);
            state.revealResult(target);
            if (dismiss == Dismiss.NAVIGATION) state.moveSelection(PreviewSelection.Move.DOWN, false);
            if (dismiss == Dismiss.FIND) state.beginSearch();
            assertNull(state.resultProjection());
            release.countDown(); state.pending.get(3, TimeUnit.SECONDS);
            state.collect(input.text().documentId(), input.text().revision());
            assertTrue(state.ready());
            if (dismiss == Dismiss.NONE) {
                assertSame(target, state.resultTarget());
                assertEquals(MarkdownPreviewActions.ProjectionKind.EXACT, state.resultProjection().kind());
                assertEquals("second target", input.text().line(2));
                assertFalse(state.selection.snapshot().selected());
                assertEquals("", state.searchQuery); assertTrue(state.searchMatches.isEmpty());
            } else assertNull(state.resultProjection());
        } finally { release.countDown(); }
    }

    @Test void reflowKeepsTheSemanticTargetAndDoesNotReplaceCopySelectionOrFindState() throws Exception {
        var input = input();
        try (var service = new MarkdownPreviewService(new CommonmarkMarkdownParser(), () -> {});
             var state = new MarkdownPreviewState()) {
            state.activate(input, 1, new Rect(0, 1, 40, 6), service); ready(state, input.text());
            state.selection.selectRange(state.result.document().projection().text(), 0, 5);
            var copied = state.selection.snapshot();
            state.setSearchQuery("first");
            var matches = state.searchMatches;
            var target = target(input.text(), 0, 2, 7, 13);
            state.revealResult(target);
            assertEquals(copied, state.selection.snapshot()); assertEquals(matches, state.searchMatches);
            var ranges = state.resultProjection().ranges();
            state.refresh(input, 1, new Rect(0, 1, 10, 6), service); ready(state, input.text());
            assertSame(target, state.resultTarget()); assertEquals(ranges, state.resultProjection().ranges());
            assertEquals(copied, state.selection.snapshot()); assertEquals("first", state.searchQuery);
            state.refresh(input, 1, new Rect(0, 1, 10, 6), service);
            assertEquals(copied, state.selection.snapshot(), "A repeated frame must not move the independent copy selection");
        }
    }

    @Test void zeroWidthResultPaintsAnEolMarkerWithoutSelectingOrSearchingText() throws Exception {
        var text = new DocumentSnapshot(new DocumentId("zero-result"), 0, List.of("alpha"));
        var input = envelope(text);
        try (var service = new MarkdownPreviewService(new CommonmarkMarkdownParser(), () -> {});
             var state = new MarkdownPreviewState()) {
            state.activate(input, 1, new Rect(0, 1, 20, 5), service); ready(state, text);
            var selection = state.selection.snapshot();
            state.revealResult(target(text, 0, 0, 5, 5));
            var placement = state.placement(MarkdownPreviewState.Placement.Focus.CONTENT);
            assertNotNull(placement.resultMarker()); assertEquals(selection, state.selection.snapshot());
            var cells = new CellBuffer(8, 22); var palette = UiStyles.forTheme(UiStyles.Theme.CYAN);
            MarkdownPreviewPainter.paint(new Canvas(cells), placement, palette, true);
            assertEquals(dev.tuink.tui.render.EditorStyleAdapter.toCell(palette.windows().renderCurrentSearchMatch()).bg(),
                cells.get(1, 5).style().bg());
            assertTrue(cells.get(1, 5).style().underline());
            state.moveSelection(PreviewSelection.Move.LEFT, false);
            assertNull(state.resultTarget()); assertEquals(4, state.cursorOffset());
        }
    }

    private static SearchResultTarget target(DocumentSnapshot text, long revision, int line, int start, int end) {
        return new SearchResultTarget(text.documentId(), revision,
            new TextRange(new TextPosition(line, start), new TextPosition(line, end)), "target", SearchOptions.DEFAULT);
    }
    private static FrozenDocumentSource input() {
        return envelope(new DocumentSnapshot(new DocumentId("result-intent"), 0, List.of("first row", "", "second target")));
    }
    private static FrozenDocumentSource envelope(DocumentSnapshot text) {
        return new FrozenDocumentSource(text, DocumentFileMetadata.newDocument(text.lineCount()), ResourceBinding.unbound());
    }
    private static void ready(MarkdownPreviewState state, DocumentSnapshot text) throws Exception {
        state.pending.get(3, TimeUnit.SECONDS); state.collect(text.documentId(), text.revision()); assertTrue(state.ready());
    }
}
