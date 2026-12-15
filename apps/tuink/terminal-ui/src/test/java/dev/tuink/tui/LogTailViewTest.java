package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.Cell;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.text.TerminalText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.Utf16Text;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class LogTailViewTest {
    private static final Rect BOUNDS = new Rect(2, 1, 60, 4);
    private static final Rect NOTIFICATION = new Rect(2, 5, 60, 1);

    @Test void startsAtEofAndFollowingAdoptsTheNextBoundedWindow() {
        var view = new LogTailView();
        var initial = snapshot(1, 1, lines("line-", 20), LogFrame.Change.INITIAL);
        assertTrue(view.adopt(initial));
        var before = view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(view.following());
        assertEquals(16, before.first());
        assertEquals(List.of("line-17", "line-18", "line-19", "line-20"),
            before.rows().stream().map(LogTailView.Row::text).toList());

        var appended = snapshot(1, 2, lines("line-", 21), LogFrame.Change.APPEND);
        assertTrue(view.adopt(appended));
        var after = view.prepare(BOUNDS, NOTIFICATION, true);
        assertSame(appended, view.snapshot());
        assertSame(appended, view.latest());
        assertEquals(17, after.first());
        assertEquals("line-21", after.rows().get(3).text());
        assertSame(initial, before.snapshot());
        assertEquals("line-20", before.rows().get(3).text());
        assertTrue(view.status().contains("слежение"));
    }

    @Test void pageUpPinsTheDisplayedFrameAcrossAppendAndRotationUntilCtrlEnd() {
        var view = new LogTailView();
        var initial = snapshot(1, 1, lines("old-", 20), LogFrame.Change.INITIAL);
        view.adopt(initial);
        view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(view.navigate(TuinkCommand.CURSOR_PAGE_UP));
        var pinned = view.prepare(BOUNDS, NOTIFICATION, true);
        assertFalse(view.following());
        assertEquals(12, pinned.first());

        var appended = snapshot(1, 2, lines("old-", 24), LogFrame.Change.APPEND);
        view.adopt(appended);
        assertSame(initial, view.snapshot());
        assertSame(appended, view.latest());
        assertEquals(pinned.first(), view.prepare(BOUNDS, NOTIFICATION, true).first());
        var rotated = snapshot(2, 1, lines("new-", 7), LogFrame.Change.ROTATED);
        view.adopt(rotated);
        var stillPinned = view.prepare(BOUNDS, NOTIFICATION, true);
        assertSame(initial, stillPinned.snapshot());
        assertEquals(pinned.rows().stream().map(LogTailView.Row::text).toList(),
            stillPinned.rows().stream().map(LogTailView.Row::text).toList());
        assertTrue(view.status().contains("пауза"));
        assertTrue(view.status().contains("новые данные"));

        assertTrue(view.navigate(TuinkCommand.CURSOR_DOCUMENT_END));
        var resumed = view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(view.following());
        assertSame(rotated, resumed.snapshot());
        assertEquals(3, resumed.first());
        assertEquals("new-7", resumed.rows().get(3).text());
        assertEquals("", view.selectedText());
    }

    @Test void homeClearsTheTailSelectionAndResetsBothAxesAndTheCaret() {
        var view = new LogTailView();
        view.adopt(snapshot(1, 1, lines("line-", 20), LogFrame.Change.INITIAL));
        view.prepare(BOUNDS, NOTIFICATION, true);
        view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
        view.navigate(TuinkCommand.CURSOR_RIGHT);
        view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
        var atStart = view.prepare(BOUNDS, NOTIFICATION, true);
        assertEquals(0, atStart.first());
        assertEquals(0, atStart.left());
        assertEquals("", view.selectedText());
        view.navigate(TuinkCommand.CURSOR_SELECT_RIGHT);
        assertEquals("l", view.selectedText());
    }

    @Test void pagingAndWheelClampWithinTheLoadedWindowAndNeverAcceptMutationCommands() {
        var view = new LogTailView();
        view.adopt(snapshot(1, 1, lines("line-", 20), LogFrame.Change.INITIAL));
        view.prepare(BOUNDS, NOTIFICATION, true);
        view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
        view.navigate(TuinkCommand.CURSOR_UP);
        assertEquals(0, view.prepare(BOUNDS, NOTIFICATION, true).first());
        assertTrue(view.pointer(pointer(2, 20, PointerEvent.Kind.SCROLL_DOWN, PointerEvent.Button.NONE)));
        assertEquals(3, view.prepare(BOUNDS, NOTIFICATION, true).first());
        assertFalse(view.following());
        for (int i = 0; i < 20; i++) view.navigate(TuinkCommand.CURSOR_PAGE_DOWN);
        assertEquals(16, view.prepare(BOUNDS, NOTIFICATION, true).first());
        assertFalse(view.following(), "PageDown at EOF must keep the pinned snapshot");
        assertFalse(view.navigate(TuinkCommand.EDIT_PASTE));
        assertFalse(view.navigate(TuinkCommand.EDIT_CUT));
        assertFalse(view.navigate(TuinkCommand.DOCUMENT_SAVE));
        assertFalse(view.navigate(null));
    }

    @Test void pointerSelectionCopiesWholeUnicodeGraphemesAcrossLogicalLinesAndPinsTheFrame() {
        var view = new LogTailView();
        var initial = snapshot(1, 1, List.of("ab😀", "é漢cd"), LogFrame.Change.INITIAL);
        view.adopt(initial);
        Rect bounds = new Rect(2, 1, 40, 2);
        var frame = view.prepare(bounds, new Rect(2, 3, 40, 1), true);
        int text = frame.content().x();
        assertTrue(view.pointer(pointer(1, text + 2, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        assertTrue(view.pointer(pointer(2, text + 3, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals("😀\né漢", view.selectedText());
        assertDoesNotThrow(() -> Utf16Text.requireWellFormed(view.selectedText(), "copied log"));
        assertFalse(view.following());
        assertTrue(view.dragging());
        assertTrue(view.pointer(pointer(20, 70, PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT)));
        assertFalse(view.dragging());

        view.adopt(snapshot(1, 2, List.of("replacement"), LogFrame.Change.APPEND));
        assertSame(initial, view.snapshot());
        assertEquals("😀\né漢", view.selectedText());
        view.selectAll();
        assertEquals("ab😀\né漢cd", view.selectedText());
        view.clearSelection();
        assertEquals("", view.selectedText());
    }

    @Test void keyboardSelectionUsesGraphemeBoundariesAndResumeClearsTheSelection() {
        var view = new LogTailView();
        view.adopt(snapshot(1, 1, List.of("A😀é漢Z"), LogFrame.Change.INITIAL));
        view.prepare(BOUNDS, NOTIFICATION, true);
        view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
        assertEquals("Z", view.selectedText());
        view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
        assertEquals("漢Z", view.selectedText());
        view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
        assertEquals("é漢Z", view.selectedText());
        view.navigate(TuinkCommand.CURSOR_SELECT_LEFT);
        assertEquals("😀é漢Z", view.selectedText());
        assertFalse(view.following());
        view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
        assertTrue(view.following());
        assertEquals("", view.selectedText());
    }

    @Test void literalSearchStaysInThePinnedWindowWrapsAndSupportsCaseAndOverlappingHits() {
        var view = new LogTailView();
        var initial = snapshot(1, 1, List.of("Alpha 😀", "beta ALPHA", "alpha ababa é"), LogFrame.Change.INITIAL);
        view.adopt(initial);
        view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(view.search("alpha", false));
        assertEquals("Alpha", view.selectedText());
        assertTrue(view.findNext(false));
        assertEquals("ALPHA", view.selectedText());
        assertTrue(view.findNext(false));
        assertEquals("alpha", view.selectedText());
        assertTrue(view.findNext(false));
        assertEquals("Alpha", view.selectedText());
        assertTrue(view.findNext(true));
        assertEquals("alpha", view.selectedText());
        assertFalse(view.following());
        view.adopt(snapshot(1, 2, List.of("not in the pinned search window"), LogFrame.Change.APPEND));
        assertSame(initial, view.snapshot());

        assertTrue(view.search("Alpha", true));
        assertEquals("Alpha", view.selectedText());
        assertTrue(view.findNext(false));
        assertEquals("Alpha", view.selectedText());
        assertTrue(view.search("aba", true));
        var first = view.prepare(BOUNDS, NOTIFICATION, true).selectionStart();
        assertEquals(new TextPosition(2, 6), first);
        assertTrue(view.findNext(false));
        assertEquals(new TextPosition(2, 8), view.prepare(BOUNDS, NOTIFICATION, true).selectionStart());
        assertTrue(view.search("😀", true));
        assertEquals("😀", view.selectedText());
        assertTrue(view.search("́", true));
        assertEquals("é", view.selectedText(), "copying a combining-mark hit includes its complete grapheme");
        assertFalse(view.search("missing", true));
        assertEquals("", view.selectedText());
        assertFalse(view.search("", false));
    }

    @Test void ignoresLateFramesFromOldGenerationsAndDuplicateSequences() {
        var view = new LogTailView();
        var current = snapshot(2, 3, List.of("current"), LogFrame.Change.ROTATED);
        assertTrue(view.adopt(current));
        assertFalse(view.adopt(snapshot(1, 999, List.of("old file"), LogFrame.Change.APPEND)));
        assertFalse(view.adopt(snapshot(2, 2, List.of("old poll"), LogFrame.Change.APPEND)));
        assertFalse(view.adopt(snapshot(2, 3, List.of("duplicate"), LogFrame.Change.APPEND)));
        assertFalse(view.adopt(current));
        assertSame(current, view.snapshot());
        assertSame(current, view.latest());
        var next = snapshot(2, 4, List.of("next"), LogFrame.Change.APPEND);
        assertTrue(view.adopt(next));
        assertSame(next, view.snapshot());
    }

    @Test void paintsNegativeWindowNumbersAndPartialMarkersWithoutReplacingLogText() {
        var view = new LogTailView();
        view.adopt(new LogFrame(1, 1, 900, 1000, 1200, List.of("FIRST", "LAST"),
            true, true, true, LogFrame.Change.INITIAL));
        var frame = view.prepare(new Rect(2, 1, 40, 2), new Rect(2, 3, 40, 1), true);
        var cells = paint(frame, 5, 46);
        assertTrue(cells(cells, 1, frame.body().x(), frame.content().x()).contains("-2"));
        assertEquals("-1", cells(cells, 2, frame.body().x(), frame.content().x()).strip());
        assertEquals("‹", cells.get(1, frame.body().x()).grapheme());
        assertTrue(cells(cells, 1, frame.content().x(), frame.content().rightExclusive()).startsWith("FIRST"));
        assertTrue(cells(cells, 2, frame.content().x(), frame.content().rightExclusive()).startsWith("LAST›"));
        assertTrue(view.status().contains("неполная строка"));
        assertTrue(view.status().contains("догружается"));
    }

    @Test void disableButtonHasExactlyTheVisibleHitboxForEveryNotificationWidth() {
        for (int width = 0; width <= 160; width++) {
            var view = new LogTailView();
            view.adopt(snapshot(1, 1, List.of("text"), LogFrame.Change.INITIAL));
            Rect notification = new Rect(2, 3, width, 1);
            var frame = view.prepare(new Rect(2, 1, Math.max(1, width), 2), notification, true);
            String text = LogTailView.warning("Подготовка файла", width);
            assertTrue(CellText.width(text) <= width, "warning exceeds " + width + " columns");
            var cells = new CellBuffer(5, width + 5);
            CellText.drawClipped(new Canvas(cells), notification.x(), notification.y(), text, CellStyle.DEFAULT, width);
            if (text.contains("[Disable log]")) {
                assertFalse(frame.disable().isEmpty());
                assertTrue(notification.contains(frame.disable()));
                assertEquals("[Disable log]", cells(cells, notification.y(), frame.disable().x(), frame.disable().rightExclusive()));
                assertTrue(view.disablePressed(pointer(notification.y(), frame.disable().x(), PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
                assertFalse(view.disablePressed(pointer(notification.y(), frame.disable().x(), PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT)));
                assertFalse(view.disablePressed(pointer(notification.y(), frame.disable().x(), PointerEvent.Kind.PRESS, PointerEvent.Button.RIGHT)));
            } else assertTrue(frame.disable().isEmpty(), "invisible button at width " + width);
            assertTrue(view.prepare(new Rect(2, 1, width, 2), notification, false).disable().isEmpty());
        }
        assertTrue(LogTailView.warning(160).contains("Лог: только чтение"));
        assertTrue(LogTailView.warning(160).contains("Вид → Лог"));
    }

    @Test void tinyViewportsClipPaintingAndScrollbarDragCanBeCancelledOrReleasedOutside() {
        for (int width = 0; width <= 4; width++) {
            for (int height = 0; height <= 4; height++) {
                var view = new LogTailView();
                view.adopt(snapshot(1, 1, List.of("ab😀", "é漢", "tail"), LogFrame.Change.INITIAL));
                Rect bounds = new Rect(2, 1, width, height);
                var frame = view.prepare(bounds, new Rect(2, height + 1, width, 1), true);
                if (!frame.scrollbar().isEmpty())
                    assertTrue(frame.scrollbar().contains(frame.scrollbar().x(), frame.thumbRow()));
                var cells = new CellBuffer(height + 4, width + 5);
                cells.fill(new Cell("·", CellStyle.DEFAULT));
                LogTailView.paint(new Canvas(cells), frame, UiStyles.forTheme(UiStyles.Theme.CYAN), false);
                for (int row = 0; row < cells.rows(); row++) for (int column = 0; column < cells.cols(); column++)
                    if (!bounds.contains(column, row)) assertEquals("·", cells.get(row, column).grapheme());
            }
        }
        var view = new LogTailView();
        view.adopt(snapshot(1, 1, lines("line-", 20), LogFrame.Change.INITIAL));
        assertFalse(view.pointer(pointer(1, 1, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        var frame = view.prepare(BOUNDS, NOTIFICATION, true);
        int bar = frame.scrollbar().x();
        assertTrue(view.pointer(pointer(frame.thumbRow(), bar, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        assertTrue(view.dragging());
        assertFalse(view.following());
        assertEquals(16, view.prepare(BOUNDS, NOTIFICATION, true).first(), "grabbing does not jump");
        assertTrue(view.pointer(pointer(1, bar, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals(0, view.prepare(BOUNDS, NOTIFICATION, true).first());
        assertTrue(view.pointer(pointer(30, 70, PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT)));
        assertFalse(view.dragging());
        assertFalse(view.pointer(pointer(30, 70, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertTrue(view.pointer(pointer(4, bar, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        assertFalse(view.dragging(), "track clicks page without acquiring capture");
        assertEquals(3, view.prepare(BOUNDS, NOTIFICATION, true).first());
        frame = view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(view.pointer(pointer(frame.thumbRow(), bar, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        view.cancelDrag();
        assertFalse(view.dragging());
    }

    @Test void millionUnitUnicodeLinesPrepareOnlyVisibleGlyphsAndReuseThemAcrossFrames() {
        String longLine = "😀é漢\t".repeat(174_762);
        var view = new LogTailView();
        view.adopt(snapshot(1, 1, List.of(longLine), LogFrame.Change.INITIAL));
        var initial = view.prepare(BOUNDS, NOTIFICATION, true);
        var visible = initial.rows().getFirst().visible();
        assertSame(longLine, initial.rows().getFirst().text());
        assertEquals(-1, visible.endColumn(), "the hidden suffix has no eagerly calculated width");
        assertTrue(visible.glyphs().size() <= initial.content().width());
        assertTrue(visible.glyphs().stream().mapToInt(glyph -> glyph.display().length()).sum()
            <= initial.content().width() * TerminalText.MAX_DISPLAY_GRAPHEME_LENGTH);
        for (int i = 0; i < 20; i++) {
            var next = view.prepare(BOUNDS, NOTIFICATION, true);
            assertSame(visible, next.rows().getFirst().visible(), "ordinary repaint must not segment the line again");
            var cells = paint(next, 8, 70);
            assertTrue(cells(cells, BOUNDS.y(), next.content().x(), next.content().rightExclusive()).contains("😀é漢"));
        }
        view.selectAll();
        assertEquals(longLine, view.selectedText(), "copy uses original source coordinates and complete text");
        assertSame(visible, view.prepare(BOUNDS, NOTIFICATION, true).rows().getFirst().visible());
    }

    @Test void farSearchAndEndKeepOriginalOffsetsAndCacheTheBoundedHorizontalViewport() {
        String prefix = "😀é漢".repeat(209_700);
        String longLine = prefix + "TARGET😀é";
        var view = new LogTailView();
        view.adopt(snapshot(1, 1, List.of(longLine), LogFrame.Change.INITIAL));
        view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(view.search("TARGET😀", true));
        var found = view.prepare(BOUNDS, NOTIFICATION, true);
        assertEquals(new TextPosition(0, prefix.length()), found.selectionStart());
        assertEquals("TARGET😀", view.selectedText());
        assertTrue(found.left() > 100_000);
        assertTrue(found.rows().getFirst().visible().glyphs().getFirst().from() > 100_000);
        assertTrue(cells(paint(found, 8, 70), BOUNDS.y(), found.content().x(), found.content().rightExclusive()).contains("TARGET😀"));
        assertSame(found.rows().getFirst().visible(), view.prepare(BOUNDS, NOTIFICATION, true).rows().getFirst().visible());
        view.clearSelection();
        view.navigate(TuinkCommand.CURSOR_END);
        var end = view.prepare(BOUNDS, NOTIFICATION, true);
        assertTrue(end.rows().getFirst().visible().endColumn() > 100_000);
        assertTrue(cells(paint(end, 8, 70), BOUNDS.y(), end.content().x(), end.content().rightExclusive()).contains("TARGET😀é"));
        assertSame(end.rows().getFirst().visible(), view.prepare(BOUNDS, NOTIFICATION, true).rows().getFirst().visible());
    }

    private static LogFrame snapshot(long generation, long sequence, List<String> lines, LogFrame.Change change) {
        return new LogFrame(generation, sequence, 0, 1000, 1000, lines, false, false, false, change);
    }

    private static List<String> lines(String prefix, int count) {
        return IntStream.rangeClosed(1, count).mapToObj(number -> prefix + number).toList();
    }

    private static PointerEvent pointer(int row, int column, PointerEvent.Kind kind, PointerEvent.Button button) {
        return new PointerEvent(row, column, kind, button, Set.of());
    }

    private static CellBuffer paint(LogTailView.Frame frame, int rows, int columns) {
        var cells = new CellBuffer(rows, columns);
        LogTailView.paint(new Canvas(cells), frame, UiStyles.forTheme(UiStyles.Theme.CYAN), true);
        return cells;
    }

    private static String cells(CellBuffer cells, int row, int start, int end) {
        StringBuilder text = new StringBuilder();
        for (int column = start; column < end; column++) {
            Cell cell = cells.get(row, column);
            if (!cell.continuation()) text.append(cell.grapheme());
        }
        return text.toString();
    }
}
