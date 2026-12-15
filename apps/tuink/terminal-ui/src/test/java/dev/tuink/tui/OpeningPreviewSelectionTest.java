package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.render.EditorStyleAdapter;
import dev.tuink.tui.style.UiStyles;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class OpeningPreviewSelectionTest {
    private static final Rect BODY = new Rect(0, 0, 70, 8);

    private static final LogFrame ORIGINAL = new LogFrame(1, 1, 0, 21, 21,
        List.of("FIRST", "middle", "LASTLINE"), false, true, false, LogFrame.Change.INITIAL,
        List.of(0L, 6L, 13L), "UTF-8");

    private static DocumentReadyRange history(LogFrame frame) {
        return new DocumentReadyRange(ImmutableLineSources.fromStringBacked(frame.lines()), frame.endByteOffset(),
            frame.observedBytes(), frame.encodingName(), frame.generation(), 1, true);
    }

    private static OpeningPreviewView following() {
        var view = new OpeningPreviewView();
        view.logMode();
        view.adoptLive(ORIGINAL);
        view.adoptReady(history(ORIGINAL));
        view.prepare(BODY);
        return view;
    }

    @Test void newSelectionStartsOnTheSameVisibleRowFromEitherScrollDirection() throws Exception {
        var lines = java.util.stream.IntStream.range(0, 24).mapToObj(i -> "row-" + i).toList();
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(lines, 200, 200));
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_PAGE_UP);
            assertEquals(8, view.first());
            view.navigate(TuinkCommand.CURSOR_SELECT_END);
            assertEquals(8, view.first());
            assertEquals("row-8", copy(view.selection(), 100));

            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            view.navigate(TuinkCommand.CURSOR_PAGE_DOWN);
            view.navigate(TuinkCommand.CURSOR_SELECT_END);
            assertEquals(8, view.first());
            assertEquals("row-8", copy(view.selection(), 100));
        }
    }

    @Test void scrollingAwayFromACollapsedSelectionDoesNotReuseItsHiddenColumn() throws Exception {
        try (var view = following()) {
            var small = new Rect(0, 0, 70, 2);
            view.prepare(small);
            view.navigate(TuinkCommand.CURSOR_SELECT_END);
            assertNull(view.selection());
            assertTrue(view.pointer(pointer(0, 8, PointerEvent.Kind.SCROLL_UP)));
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            assertNotNull(view.selection());
            assertEquals("F", copy(view.selection(), 100));
            assertEquals(0, view.first());
        }
    }

    @Test void scrollingAwayFromAnActiveSelectionKeepsItsAnchor() throws Exception {
        try (var view = following()) {
            view.prepare(new Rect(0, 0, 70, 2));
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            view.navigate(TuinkCommand.CURSOR_UP);
            assertEquals(0, view.first());
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            assertEquals("NE", copy(view.selection(), 100));
            assertEquals(1, view.first());
        }
    }

    @Test void homeOnAnUnchangedLogStartsANewSelectionAtTheFirstCharacter() throws Exception {
        try (var view = following()) {
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertFalse(view.following());
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            await(view, frame -> frame.selection() != null);
            assertEquals("F", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertNull(view.selection());
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            assertNull(view.selection());
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            await(view, frame -> frame.selection() != null);
            assertEquals("E", copy(view.selection(), 100));
        }
    }

    @ParameterizedTest
    @EnumSource(value = TuinkCommand.class, names = {"CURSOR_SELECT_END", "CURSOR_SELECT_DOCUMENT_END"})
    void selectingToTheCurrentEndDoesNotCreateAnEmptyRange(TuinkCommand end) throws Exception {
        try (var view = following()) {
            view.navigate(end);
            assertNull(view.selection());
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            assertEquals("E", copy(view.selection(), 100));
            view.navigate(end);
            assertNull(view.selection());
            assertNull(view.prepare(BODY).selection());
        }
    }

    @Test void selectingOnlyTheBreakBetweenEmptyLinesStillCopiesIt() throws Exception {
        try (var view = view(List.of("", ""), List.of(), false)) {
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            assertEquals("\n", copy(view.selection(), 100));
        }
    }

    @Test void previewJumpsSelectFromTheRequestedEndOfTheDocument() throws Exception {
        try (var view = view(List.of("head", "tail😀"), List.of(), false)) {
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            await(view, frame -> frame.selection() != null);
            assertEquals("😀", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertNull(view.selection());
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            await(view, frame -> frame.selection() != null);
            assertEquals("h", copy(view.selection(), 100));
        }
    }

    @Test void homeCancelsAPendingShiftMoveAndLeavesAnAlreadyCapturedSelectionIntact() throws Exception {
        try (var view = following()) {
            view.selectAll();
            var captured = view.selection();
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            await(view, frame -> visible(frame).contains("FIRST"));
            assertNull(view.selection());
            assertEquals("FIRST\nmiddle\nLASTLINE", copy(captured, 100));
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            await(view, frame -> frame.selection() != null);
            assertEquals("F", copy(view.selection(), 100));
        }
    }

    @ParameterizedTest
    @EnumSource(value = LogFrame.Change.class, names = {"TRUNCATED", "ROTATED"})
    void homeOnAShorterLogStartsANewSelectionAtTheFirstCharacter(LogFrame.Change change) throws Exception {
        try (var view = following()) {
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            await(view, frame -> frame.selection() != null);
            var old = view.selection();
            var next = new LogFrame(2, 2, 0, 13, 13, List.of("FRESH", "NEWLINE"), false, true, false,
                change, List.of(0L, 6L), "UTF-8");
            view.adoptLive(next);
            view.adoptReady(history(next));
            assertEquals("E", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            var shown = await(view, frame -> visible(frame).contains("FRESH"));
            assertNull(shown.selection());
            assertTrue(shown.available().complete, "the deferred history is available immediately");
            assertEquals("E", copy(old, 100), "an earlier clipboard operation still owns its snapshot");
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            await(view, frame -> frame.selection() != null);
            assertEquals("F", copy(view.selection(), 100));
        }
    }

    @Test void selectingAllDoesNotPaintOrCopyAnEqualSizeReplacementUsingOldCoordinates() throws Exception {
        try (var view = following()) {
            view.selectAll();
            var next = new LogFrame(2, 2, 0, 21, 21, List.of("FRESH", "second", "NEWLINE!"), false, true,
                false, LogFrame.Change.ROTATED, List.of(0L, 6L, 13L), "UTF-8");
            view.adoptReady(history(next));
            view.adoptLive(next);
            assertEquals("FIRST\nmiddle\nLASTLINE", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertNull(view.prepare(BODY).selection());
            assertNull(view.selection());
            view.selectAll();
            assertEquals("FRESH\nsecond\nNEWLINE!", copy(view.selection(), 100));
        }
    }

    @Test void searchInAnotherDecodeReleasesTheOldMouseAnchorAndCopiesOnlyTheHit() throws Exception {
        try (var view = following()) {
            int x = view.prepare(BODY).gutterWidth();
            view.pointer(pointer(2, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(2, x + 4, PointerEvent.Kind.RELEASE));
            assertEquals("AST", copy(view.selection(), 100));
            var next = new LogFrame(1, 2, 0, 28, 28, List.of("FIRST", "middle", "LASTLINE", "FRESHя"), false, true,
                false, LogFrame.Change.APPEND, List.of(0L, 6L, 13L, 22L), "windows-1251");
            view.adoptLive(next);
            view.adoptReady(history(next));
            view.enableSearchReveal();
            view.displaySearchProjection(view.searchAvailable());
            view.searchHighlight("RE", dev.tuink.editor.search.SearchOptions.DEFAULT, 3, 1, 3);
            var hit = await(view, frame -> visible(frame).contains("FRESH"));
            assertNull(hit.selection());
            assertEquals("RE", copy(view.selection(), 100));
            x = hit.gutterWidth();
            view.pointer(new PointerEvent(3, x + 2, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT,
                Set.of(KeyStroke.Modifier.SHIFT)));
            view.pointer(pointer(3, x + 4, PointerEvent.Kind.RELEASE));
            assertEquals("ES", copy(view.selection(), 100));
        }
    }

    @Test void searchCanRevealNewlyIndexedRowsWhileATailSelectionPinsTheDisplay() throws Exception {
        try (var view = new OpeningPreviewView()) {
            var tail = new LogFrame(1, 1, 8, 12, 12, List.of("tail"), false, true, false,
                LogFrame.Change.INITIAL, List.of(8L), "UTF-8");
            view.logMode();
            view.adoptLive(tail);
            view.adoptReady(ready(List.of("a"), 2, 12));
            int x = view.prepare(BODY).gutterWidth();
            view.pointer(pointer(2, x, PointerEvent.Kind.PRESS));
            view.adoptReady(AvailableTextTest.ready(List.of("a", "b", "ccc", "tail"), 12, 12, true, 1));
            view.pointer(pointer(2, x + 4, PointerEvent.Kind.RELEASE));
            assertEquals("tail", copy(view.selection(), 100));
            assertTrue(view.available().gap);
            assertTrue(view.searchAvailable().complete);
            view.enableSearchReveal();
            view.displaySearchProjection(view.searchAvailable());
            view.searchHighlight("ccc", dev.tuink.editor.search.SearchOptions.DEFAULT, 2, 0, 3);
            assertTrue(view.available().complete);
            assertEquals("ccc", copy(view.selection(), 100));
        }
    }

    @Test void mouseAndShiftSelectionCopyWholeUnicodeGraphemes() throws Exception {
        try (var view = view(List.of("a😀éz"), List.of(), false)) {
            var frame = view.prepare(BODY);
            int x = frame.gutterWidth();
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(0, x + 4, PointerEvent.Kind.DRAG));
            view.pointer(pointer(0, x + 4, PointerEvent.Kind.RELEASE));
            assertEquals("😀é", copy(view.selection(), 100));
            assertFalse(view.dragging());
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.RELEASE));
            assertNull(view.selection());
            assertTrue(view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT));
            assertEquals("😀", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            assertEquals("😀é", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            assertEquals("😀", copy(view.selection(), 100));
        }
    }

    @Test void multilineCopyPreservesLineBreaksAndEnforcesItsExactBudget() throws Exception {
        try (var view = view(List.of("first", "second", "third"), List.of(), false)) {
            int x = view.prepare(BODY).gutterWidth();
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(1, x + 3, PointerEvent.Kind.DRAG));
            view.pointer(pointer(1, x + 3, PointerEvent.Kind.RELEASE));
            var capture = view.selection();
            assertEquals("irst\nsec", copy(capture, 8));
            assertThrows(IOException.class, () -> copy(capture, 7));
            view.clearSelection();
            assertNull(view.selection());
            assertEquals("irst\nsec", copy(capture, 8), "clipboard capture survives later owner selection changes");
        }
    }

    @Test void selectAllRejectsTheUnpreparedMiddleAndNeverFabricatesItsText() {
        try (var view = view(List.of("head"), List.of("tail"), true)) {
            view.prepare(BODY);
            view.selectAll();
            assertNotNull(view.selection());
            IOException failure = assertThrows(IOException.class, () -> copy(view.selection(), 100));
            assertTrue(failure.getMessage().contains("still being prepared"));
        }
    }

    @Test void prefixGrowthIsDeferredDuringDragAndKeepsTheCapturedHeadSelection() throws Exception {
        try (var view = view(List.of("abc", "def"), List.of("tail"), true)) {
            view.adoptReady(ready(List.of("abc", "def"), 10, 100));
            var frame = view.prepare(BODY);
            int x = frame.gutterWidth();
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(1, x + 2, PointerEvent.Kind.DRAG));
            var oldText = view.available();
            view.adoptReady(ready(List.of("abc", "def", "ghi", "jkl"), 20, 100));
            assertSame(oldText, view.available());
            assertTrue(view.dragging());
            view.pointer(pointer(1, x + 2, PointerEvent.Kind.RELEASE));
            assertEquals(4, view.available().headCount());
            assertEquals("bc\nde", copy(view.selection(), 100));
        }
    }

    @Test void selectionPaintTakesPriorityOverSearchDecorationAndIncludesTheSelectedNewline() {
        try (var view = view(List.of("abc", "def"), List.of(), false)) {
            var frame = view.prepare(BODY);
            int x = frame.gutterWidth();
            view.searchHighlight("b", dev.tuink.editor.search.SearchOptions.DEFAULT, 0, 1, 2);
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(1, x + 1, PointerEvent.Kind.DRAG));
            view.pointer(pointer(1, x + 1, PointerEvent.Kind.RELEASE));
            frame = view.prepare(BODY);
            var cells = new CellBuffer(10, 75);
            var palette = UiStyles.forTheme(UiStyles.Theme.CYAN);
            OpeningPreviewView.paint(new Canvas(cells), frame, palette, true);
            var selected = EditorStyleAdapter.toCell(palette.windows().renderSelection());
            assertEquals(selected, cells.get(0, x + 1).style());
            assertEquals(selected, cells.get(0, x + 3).style(), "selected line break is visible after the line");
            assertEquals(selected, cells.get(1, x).style());
            assertNotEquals(selected, cells.get(1, x + 1).style());
        }
    }

    @Test void selectAllCapturesImmutableContentAndReadsTheProviderOnlyOnTheClipboardWorker() throws Exception {
        Thread owner = Thread.currentThread();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) {
                throw new AssertionError("the clipboard capture must use explicit worker reads");
            }
            @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) {
                assertNotSame(owner, Thread.currentThread());
                return ImmutableText.of(line == 0 ? "saved" : "snapshot");
            }
        };
        try (var view = new OpeningPreviewView()) {
            view.adoptReady(new DocumentReadyRange(source, 14, 14, "UTF-8", 1, 1, true));
            view.selectAll();
            assertEquals("saved\nsnapshot", copy(view.selection(), 100));
            var op = new StorageOperation(StorageOperation.Phase.STAGING);
            op.requestCancellation();
            assertThrows(IOException.class, () -> view.selection().selectedText(op, 100));
        }
    }

    @Test void longResidentLineKeepsItsSharedSourceAndCanRevealTheFarSearchHitThroughAPrefix() throws Exception {
        ImmutableText value = ImmutableText.of("x".repeat(200000)).replace(199996, 200000, "TAIL");
        assertNull(value.cachedString());
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 1; }
            @Override public ImmutableText lineText(int line) { return value; }
        };
        try (var view = new OpeningPreviewView()) {
            view.adoptReady(new DocumentReadyRange(source, 200000, 200000, "UTF-8", 1, 1, true));
            view.prepare(BODY);
            var frame = await(view, next -> next.rows().getFirst().text() != null);
            assertSame(source, frame.available().source(0));
            assertTrue(frame.rows().getFirst().text().length() < 16_384);
            assertTrue(frame.rows().getFirst().text().length() > BODY.width());
            assertTrue(frame.rows().getFirst().clipped());
            assertEquals(-1, frame.rows().getFirst().visible().endColumn(), "prefix is not the real EOL");
            view.enableSearchReveal();
            view.searchHighlight("TAIL", dev.tuink.editor.search.SearchOptions.DEFAULT, 0, 199996, 200000);
            frame = await(view, next -> visible(next).contains("TAIL"));
            assertTrue(frame.left() > 131072);
            assertSame(value, frame.rows().getFirst().text(), "far-end reveal reuses the complete resident value when required");
            assertNull(value.cachedString(), "geometry and paint must not flatten the immutable line");
            view.selectAll();
            assertThrows(IOException.class, () -> copy(view.selection(), 100));
            String copied = copy(view.selection(), 250_000);
            assertEquals(200_000, copied.length());
            assertTrue(copied.endsWith("TAIL"), "copy must use the complete captured source, never the display prefix");
        }
    }

    @Test void aFullQueueResumesInBatchesAndCapturesTheExactBoundaryWithoutMoreFrames() throws Exception {
        String text = "x".repeat(100_000) + "-END";
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(List.of(text), text.length(), text.length()));
            view.prepare(BODY);
            for (int i = 0; i < 4; i++) view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            var captures = new java.util.ArrayList<PreviewRange>();
            view.captureSelection(captures::add);
            int count = 4;
            while (view.acceptsInput()) {
                assertTrue(++count < 1000);
                view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            }
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (view.selectionPending()) {
                view.collect();
                if (!captures.isEmpty()) assertTrue(view.acceptsInput());
                assertTrue(System.nanoTime() < deadline);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
            assertEquals(1, captures.size());
            assertEquals("-END", copy(captures.getFirst(), 100));
            assertEquals(text.length() - count, view.selection().firstOffset());
        }
    }

    @Test void returningToLiveTextDetachesTheCopyWithoutRetainingTheVisibleSelection() throws Exception {
        String text = "x".repeat(100_000) + "é";
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(List.of(text), text.length(), text.length()));
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            var captures = new java.util.ArrayList<PreviewRange>();
            var capture = view.captureSelection(captures::add);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            view.resumeFollowing();
            assertFalse(view.selectionPending());
            assertTrue(view.following());
            view.adoptReady(ready(List.of("other"), 5, 5));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (captures.isEmpty()) {
                capture.collect();
                assertTrue(System.nanoTime() < deadline);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
            assertEquals(1, captures.size());
            assertEquals("é", copy(captures.getFirst(), 100));
            assertNull(view.selection());
        }
    }

    @Test void resizingBetweenSelectionReadsDoesNotReplayOldHorizontalPositions() throws Exception {
        String text = "x".repeat(100_000) + "-END";
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(List.of(text), text.length(), text.length()));
            await(view, frame -> !view.busy());
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            var captures = new java.util.ArrayList<PreviewRange>();
            view.captureSelection(captures::add);

            view.prepare(new Rect(0, 0, 45, 8));
            var narrow = new Rect(0, 0, 20, 8);
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            int completions = 0;
            while (view.selectionPending()) {
                if (view.collect()) {
                    assertTrue(++completions < 16, "the same offsets keep being prepared");
                    view.prepare(narrow);
                }
                assertTrue(System.nanoTime() < deadline);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
            assertEquals(1, captures.size());
            assertEquals("ND", copy(captures.getFirst(), 100));
            assertTrue(view.acceptsInput());
        }
    }

    @Test void verticalSelectionRemembersTheVisualColumnAcrossShortRowsAndDirectionChanges() throws Exception {
        try (var view = view(List.of("0123456789", "x", "\t😀Z"), List.of(), false)) {
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            assertEquals("789\nx\n\t😀Z", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            assertNull(view.selection());
        }
    }

    @Test void horizontalMovementAndPointerPlacementStartANewVerticalColumn() throws Exception {
        try (var view = view(List.of("abcde", "x", "0123456789"), List.of(), false)) {
            int x = view.prepare(BODY).gutterWidth();
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            assertEquals("0123456789", copy(view.selection(), 100));

            view.pointer(pointer(0, x + 3, PointerEvent.Kind.PRESS));
            view.pointer(pointer(0, x + 3, PointerEvent.Kind.RELEASE));
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            assertEquals("de\nx\n012", copy(view.selection(), 100));
        }
    }

    @Test void thePreferredColumnDoesNotScrollShortRowsOutOfSight() {
        try (var view = view(List.of("second", "x", "z".repeat(150)), List.of(), false)) {
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            assertEquals(0, await(view, next -> !view.busy()).left());
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            assertTrue(visible(await(view, next -> !view.busy())).startsWith("second"));
        }
    }

    @Test void queuedVerticalMovesPrepareThePreferredColumnBeyondTheDestinationPrefix() {
        String text = "a".repeat(1_100_000);
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(List.of(text + "more", "x", text), 2_200_007, 2_200_007));
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            var frame = await(view, next -> !view.busy());
            assertEquals(0, frame.selection().firstRow());
            assertEquals(text.length(), frame.selection().firstOffset());
            assertTrue(frame.left() > 1_000_000);
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            view.navigate(TuinkCommand.CURSOR_SELECT_DOWN);
            await(view, next -> !view.busy());
            assertNull(view.selection());
        }
    }

    @Test void verticalMoveWaitsForTheDestinationRowBeforeApplyingTheNextMove() throws Exception {
        String text = "x".repeat(100_000);
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(List.of(text, "short"), text.length() + 6, text.length() + 6));
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_SELECT_UP);
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            await(view, frame -> frame.selection() != null && !view.busy());
            assertEquals(0, view.selection().firstRow());
            assertEquals(6, view.selection().firstOffset());
        }
    }

    @Test void rapidSelectionKeepsRepeatedAndMixedMovesWhileTheEndOfALineLoads() throws Exception {
        String text = "x".repeat(100_000) + "😀-END";
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptReady(ready(List.of(text), text.length(), text.length()));
            view.prepare(BODY);
            for (int i = 0; i < 5; i++) view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
            await(view, frame -> frame.selection() != null && !view.busy());
            assertEquals("-END", copy(view.selection(), 100));
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            assertEquals("😀-END", copy(view.selection(), 100));
        }
    }

    @Test void followingLogSelectionStartsAtEofWithoutAnInitialMouseClick() throws Exception {
        try (var view = view(List.of("head", "middle", "tail😀"), List.of(), false)) {
            view.logMode();
            view.adoptReady(new DocumentReadyRange(ImmutableLineSources.fromStringBacked(
                List.of("head", "middle", "tail😀")), 100, 100, "UTF-8", 1, 1, true));
            view.prepare(BODY);
            view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
            await(view, next -> view.selection() != null);
            assertEquals(2, view.selection().firstRow());
            assertEquals("😀", copy(view.selection(), 100));
        }
    }

    @Test void pagingToTheNinthLongLineKeepsItsPrefixAndCompleteCopyableSource() throws Exception {
        String suffix = "x".repeat(131073);
        List<String> lines = java.util.stream.IntStream.range(0, 9)
            .mapToObj(i -> (char) ('A' + i) + suffix).toList();
        try (var view = new OpeningPreviewView()) {
            view.adoptReady(new DocumentReadyRange(ImmutableLineSources.fromStringBacked(lines),
                2_000_000, 2_000_000, "UTF-8", 1, 1, true));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (true) {
                view.collect();
                var frame = view.prepare(BODY);
                if (frame.rows().stream().allMatch(row -> row.text() != null)) break;
                assertTrue(System.nanoTime() < deadline);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
            view.navigate(TuinkCommand.CURSOR_PAGE_DOWN);
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (true) {
                view.collect();
                var frame = view.prepare(BODY);
                var ninth = frame.rows().stream().filter(row -> row.index() == 8).findFirst();
                if (ninth.isPresent() && ninth.get().text() != null) {
                    assertEquals('I', ninth.get().text().charAt(0));
                    assertTrue(ninth.get().text().length() > BODY.width());
                    assertTrue(ninth.get().text().length() < 16_384);
                    assertTrue(ninth.get().clipped());
                    assertEquals(-1, ninth.get().visible().endColumn());
                    view.selectAll();
                    assertEquals(String.join("\n", lines), copy(view.selection(), 2_000_000));
                    break;
                }
                assertTrue(System.nanoTime() < deadline);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
        }
    }

    @Test void currentSearchHitCopiesCompleteGraphemesAndRetainsItsOwnPaintStyle() throws Exception {
        try (var view = view(List.of("éx"), List.of(), false)) {
            view.prepare(BODY);
            view.searchHighlight("́", dev.tuink.editor.search.SearchOptions.DEFAULT, 0, 1, 2);
            var frame = view.prepare(BODY);
            assertEquals("é", copy(view.selection(), 100));
            assertNull(frame.selection(), "search hit remains distinct from manual selection decoration");
            var cells = new CellBuffer(10, 75);
            var palette = UiStyles.forTheme(UiStyles.Theme.CYAN);
            OpeningPreviewView.paint(new Canvas(cells), frame, palette, true);
            assertEquals(EditorStyleAdapter.toCell(palette.windows().renderCurrentSearchMatch()),
                cells.get(0, frame.gutterWidth()).style());
        }
    }

    private static String visible(OpeningPreviewView.Frame frame) {
        StringBuilder result = new StringBuilder();
        for (var row : frame.rows()) for (var glyph : row.visible().glyphs()) result.append(glyph.display());
        return result.toString();
    }
    private static OpeningPreviewView.Frame await(OpeningPreviewView view,
            java.util.function.Predicate<OpeningPreviewView.Frame> ready) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            view.collect();
            var frame = view.prepare(BODY);
            if (ready.test(frame)) return frame;
            assertTrue(System.nanoTime() < deadline, "preview did not prepare its requested viewport");
            java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
        }
    }

    private static OpeningPreviewView view(List<String> head, List<String> tail, boolean gap) {
        var view = new OpeningPreviewView();
        view.adopt(new DocumentOpenPreview(head, tail, gap, gap, "UTF-8", false, 1000, false, false));
        return view;
    }
    private static DocumentReadyRange ready(List<String> lines, long bytes, long total) {
        return new DocumentReadyRange(ImmutableLineSources.fromStringBacked(lines), bytes, total, "UTF-8", 1, 1, false);
    }
    private static PointerEvent pointer(int row, int column, PointerEvent.Kind kind) {
        return new PointerEvent(row, column, kind, PointerEvent.Button.LEFT, Set.of());
    }
    private static String copy(PreviewRange selection, int limit) throws Exception {
        var work = new FutureTask<>(() -> selection.selectedText(new StorageOperation(StorageOperation.Phase.STAGING), limit));
        Thread thread = new Thread(work, "preview-clipboard-test");
        thread.start(); thread.join(5000);
        assertFalse(thread.isAlive());
        try { return work.get(); }
        catch (ExecutionException failed) {
            if (failed.getCause() instanceof Exception exception) throw exception;
            if (failed.getCause() instanceof Error error) throw error;
            throw failed;
        }
    }
}
