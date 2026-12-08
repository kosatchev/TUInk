package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.Cell;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.cell.CellText;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import dev.tuink.editor.document.Utf16Text;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.tui.command.TuinkCommand;
import dev.tuink.tui.style.UiStyles;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OpeningPreviewViewTest {
    @Test void openingFindAndRevealingTheLastHitTogetherUsesTheNewBodyHeight() {
        try (var view = view(20, 20)) {
            view.prepare(new Rect(0, 0, 90, 20));
            int row = view.available().count() - 2;
            view.searchHighlight("TAIL", dev.tuink.editor.search.SearchOptions.DEFAULT, row, 0, 4);
            var frame = view.prepare(new Rect(0, 2, 90, 18));
            assertTrue(frame.rows().stream().anyMatch(line -> line.index() == row));
        }
    }

    @Test void paintsBothBoundedFragmentsWithPositiveAndNegativeNumbersAndAnExplicitGap() {
        var view = view(200, 200);
        Rect bounds = new Rect(2, 1, 90, 401);
        var frame = view.prepare(bounds);
        CellBuffer cells = paint(frame, 404, 96);

        assertEquals("1", gutter(cells, frame, 0));
        assertTrue(row(cells, bounds.y()).contains("HEAD-1"));
        assertEquals("200", gutter(cells, frame, 199));
        assertTrue(row(cells, bounds.y() + 199).contains("HEAD-200"));
        assertTrue(row(cells, bounds.y() + 200).contains("фрагменты ограничены"));
        assertEquals("-200", gutter(cells, frame, 201));
        assertTrue(row(cells, bounds.y() + 201).contains("TAIL-1"));
        assertEquals("-1", gutter(cells, frame, 400));
        assertTrue(row(cells, bounds.y() + 400).contains("TAIL-200"));
    }

    @Test void pageAndDocumentCommandsCrossTheGapAndClampWithoutAcceptingEditCommands() {
        var view = view(200, 200);
        Rect bounds = new Rect(2, 1, 70, 8);
        view.prepare(bounds);
        for (int page = 0; page < 25; page++) assertTrue(view.navigate(TuinkCommand.CURSOR_PAGE_DOWN));
        var gap = view.prepare(bounds);
        assertTrue(row(paint(gap, 12, 75), bounds.y()).contains("фрагменты ограничены"));

        assertTrue(view.navigate(TuinkCommand.CURSOR_DOCUMENT_END));
        var end = view.prepare(bounds);
        assertEquals("-8", gutter(paint(end, 12, 75), end, 0));
        assertEquals(new OpeningPreviewView.Anchor(true, -8), view.anchor());
        assertTrue(view.navigate(TuinkCommand.CURSOR_PAGE_UP));
        assertTrue(view.navigate(TuinkCommand.CURSOR_PAGE_DOWN));
        assertEquals(end.first(), view.prepare(bounds).first());
        assertTrue(view.navigate(TuinkCommand.CURSOR_DOWN));
        assertEquals(end.first(), view.prepare(bounds).first());

        assertTrue(view.navigate(TuinkCommand.CURSOR_DOCUMENT_START));
        assertTrue(view.navigate(TuinkCommand.CURSOR_UP));
        assertFalse(view.navigate(TuinkCommand.EDIT_PASTE));
        assertFalse(view.navigate(TuinkCommand.DOCUMENT_SAVE));
        assertFalse(view.navigate(null));
        assertEquals(0, view.prepare(bounds).first());
    }

    @Test void draggingTheThreeScrollbarRangesVisitsHeadAndTailWhileTheMiddleIsUnavailable() {
        var view = view(200, 200);
        Rect bounds = new Rect(4, 3, 48, 10);
        var frame = view.prepare(bounds);
        int bar = frame.scrollbar().x();

        assertTrue(view.pointer(pointer(bounds.y(), bar, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        assertTrue(view.dragging());
        assertEquals(new OpeningPreviewView.Anchor(false, 0), view.anchor());
        view.prepare(bounds);
        assertTrue(view.pointer(pointer(bounds.y() + 2, bar, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals(new OpeningPreviewView.Anchor(false, 190), view.anchor());
        assertTrue(view.status().contains("начало"));
        view.prepare(bounds);
        assertTrue(view.pointer(pointer(bounds.y() + 4, bar, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals(new OpeningPreviewView.Anchor(false, 190), view.anchor(), "Unavailable middle keeps the loaded position");
        view.prepare(bounds);
        assertTrue(view.pointer(pointer(bounds.y() + 7, bar, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals(new OpeningPreviewView.Anchor(true, -200), view.anchor());
        assertTrue(view.status().contains("конец"));
        view.prepare(bounds);
        assertTrue(view.pointer(pointer(bounds.bottomExclusive() - 1, bar, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals(new OpeningPreviewView.Anchor(true, -10), view.anchor());
        view.prepare(bounds);
        assertTrue(view.pointer(pointer(99, 0, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertEquals(new OpeningPreviewView.Anchor(true, -10), view.anchor());
    }

    @Test void partialTrackPagesAvailableRangesAndIgnoresTheUnavailableMiddleWithoutCapture() {
        var view = view(200, 200);
        Rect bounds = new Rect(4, 3, 48, 10);
        var frame = view.prepare(bounds);
        int bar = frame.scrollbar().x();
        assertTrue(view.pointer(pointer(bounds.y() + 4, bar, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        assertFalse(view.dragging());
        assertEquals(new OpeningPreviewView.Anchor(false, 0), view.anchor());
        view.prepare(bounds);
        assertTrue(view.pointer(pointer(bounds.y() + 2, bar, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        assertFalse(view.dragging());
        assertEquals(new OpeningPreviewView.Anchor(false, 9), view.anchor());
        view.prepare(bounds);
        assertFalse(view.pointer(pointer(99, 0, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
    }

    @Test void horizontalClippingKeepsUnicodeGraphemesAndTheGapExplainsTruncatedFragments() {
        var preview = preview(List.of("ab😀漢éTAIL"), List.of("終😀é"));
        var view = new OpeningPreviewView();
        view.adopt(preview);
        Rect narrow = new Rect(0, 0, 14, 3);
        var initial = view.prepare(narrow);
        String first = row(paint(initial, 5, 20), 0);
        assertTrue(first.contains("😀"));
        assertTrue(first.contains("漢"));
        assertTrue(first.contains("é"));
        assertFalse(first.contains("TAIL"));
        assertFalse(first.contains("�"));
        assertDoesNotThrow(() -> Utf16Text.requireWellFormed(first, "painted preview"));

        assertTrue(view.navigate(TuinkCommand.CURSOR_RIGHT));
        String panned = row(paint(view.prepare(narrow), 5, 20), 0);
        assertFalse(panned.contains("😀"));
        assertTrue(panned.contains("漢éTAIL"));
        assertDoesNotThrow(() -> Utf16Text.requireWellFormed(panned, "panned preview"));

        Rect wide = new Rect(0, 0, 100, 3);
        assertTrue(row(paint(view.prepare(wide), 5, 102), 1)
            .contains("фрагменты ограничены"));
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void progressButtonsMatchTheirHitboxesAcrossNotificationWidths(boolean log) {
        var progress = new StorageOperation.Progress(StorageOperation.Phase.STAGING, 1L << 29, 1L << 30, true);
        assertTrue(OpeningPreviewView.progress(progress, true, false, 160).contains("0,5 / 1,0 ГиБ"));
        assertTrue(OpeningPreviewView.progress(progress, true, false, 160).contains("предпросмотр"));

        var host = new TerminalEditorApp();
        var owner = host.new NotificationState();
        var other = host.new NotificationState();
        for (int width = 0; width <= 160; width++) {
            Rect notification = new Rect(2, 3, width, 1);
            String text = OpeningPreviewView.progress(progress, true, log, width);
            assertTrue(CellText.width(text) <= width, "progress exceeds " + width + " columns");
            CellBuffer cells = new CellBuffer(5, width + 5);
            CellText.drawClipped(new Canvas(cells), notification.x(), notification.y(), text, CellStyle.DEFAULT, width);
            var placement = new WindowChrome.NoticePlacement(owner, text, notification);
            var cancel = placement.button(OpeningPreviewView.CANCEL_LABEL);
            var disable = placement.button(LogTailView.DISABLE_LABEL);
            if (log && width >= CellText.width(" [Disable log] [Cancel]")) {
                assertTrue(disable.rightExclusive() < cancel.x());
                assertEquals("[Disable log]", cells(cells, notification.y(), disable.x(), disable.rightExclusive()));
            } else assertTrue(disable.isEmpty());
            if (text.contains("[Cancel]")) {
                assertFalse(cancel.isEmpty());
                assertTrue(notification.contains(cancel));
                assertEquals("[Cancel]", cells(cells, notification.y(), cancel.x(), cancel.rightExclusive()),
                    "button and hitbox diverge at width " + width);
                var click = pointer(notification.y(), cancel.x(), PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT);
                assertTrue(placement.pressed(owner, OpeningPreviewView.CANCEL_LABEL, click));
                assertFalse(placement.pressed(other, OpeningPreviewView.CANCEL_LABEL, click));
                assertFalse(placement.pressed(owner, OpeningPreviewView.CANCEL_LABEL,
                    pointer(notification.y(), cancel.x(), PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT)));
                assertFalse(placement.pressed(owner, OpeningPreviewView.CANCEL_LABEL,
                    pointer(notification.y(), cancel.x(), PointerEvent.Kind.PRESS, PointerEvent.Button.RIGHT)));
            } else {
                assertTrue(cancel.isEmpty(), "invisible Cancel hitbox at width " + width);
            }
        }
    }

    @Test void tinyViewportsClipPaintAndKeepAnExistingScrollbarThumbInsideItsTrack() {
        for (int width = 0; width <= 4; width++) {
            for (int height = 0; height <= 4; height++) {
                var view = view(200, 200);
                Rect bounds = new Rect(2, 1, width, height);
                view.prepare(bounds);
                view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
                var frame = view.prepare(bounds);
                if (!frame.scrollbar().isEmpty()) {
                    assertTrue(frame.scrollbar().contains(frame.scrollbar().x(), frame.thumbRow()),
                        "thumb outside " + width + "x" + height);
                }
                var cells = new CellBuffer(height + 4, width + 5);
                cells.fill(new Cell("·", CellStyle.DEFAULT));
                OpeningPreviewView.paint(new Canvas(cells), frame, UiStyles.forTheme(UiStyles.Theme.CYAN), false);
                for (int row = 0; row < cells.rows(); row++) {
                    for (int column = 0; column < cells.cols(); column++) {
                        if (!bounds.contains(column, row)) assertEquals("·", cells.get(row, column).grapheme());
                    }
                }
            }
        }
    }

    @Test void adoptingReconciledFragmentsPreservesTailDistanceAndHorizontalPan() {
        var view = view(200, 200);
        Rect bounds = new Rect(2, 1, 70, 8);
        var oldFrame = view.prepare(bounds);
        view.navigate(TuinkCommand.CURSOR_RIGHT);
        view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
        OpeningPreviewView.Anchor anchor = view.anchor();
        assertEquals(992, anchor.line(1000));

        var next = new DocumentOpenPreview(lines("NEW-HEAD-", 3), lines("NEW-TAIL-", 12),
            true, true, "UTF-16LE", false, 50_000, true, true);
        assertTrue(view.adopt(next));
        assertFalse(view.adopt(next));
        var reconciled = view.prepare(bounds);
        assertSame(next, view.preview());
        assertSame(next, reconciled.preview());
        assertNotSame(next, oldFrame.preview());
        assertEquals(anchor, view.anchor());
        assertEquals(4, reconciled.left());
        assertTrue(view.status().contains("UTF-16LE"));
        assertFalse(view.status().contains("?"));
    }

    @Test void releaseOutsideTheViewportEndsDragAndStopsCapturingUnrelatedPointerInput() {
        var view = view(200, 200);
        assertFalse(view.pointer(pointer(1, 1, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT)));
        var frame = view.prepare(new Rect(2, 2, 40, 8));
        PointerEvent press = pointer(frame.scrollbar().y(), frame.scrollbar().x(), PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT);
        PointerEvent outsideRelease = pointer(30, 60, PointerEvent.Kind.RELEASE, PointerEvent.Button.LEFT);
        assertTrue(view.pointer(press));
        assertTrue(view.dragging());
        assertTrue(view.pointer(outsideRelease));
        assertFalse(view.dragging());
        assertFalse(view.pointer(outsideRelease));
        assertFalse(view.pointer(pointer(30, 60, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT)));
        assertFalse(view.pointer(pointer(frame.scrollbar().y(), frame.scrollbar().x(), PointerEvent.Kind.PRESS, PointerEvent.Button.RIGHT)));
        assertTrue(view.pointer(press));
        view.cancelDrag();
        assertFalse(view.dragging());
        assertFalse(view.pointer(outsideRelease));
    }

    private static OpeningPreviewView view(int head, int tail) {
        var view = new OpeningPreviewView();
        assertTrue(view.adopt(preview(lines("HEAD-", head), lines("TAIL-", tail))));
        return view;
    }

    private static DocumentOpenPreview preview(List<String> head, List<String> tail) {
        return new DocumentOpenPreview(head, tail, true, true, "UTF-8", true, 1L << 30, false, false);
    }

    private static List<String> lines(String prefix, int count) {
        return IntStream.rangeClosed(1, count).mapToObj(number -> prefix + number).toList();
    }

    private static PointerEvent pointer(int row, int column, PointerEvent.Kind kind, PointerEvent.Button button) {
        return new PointerEvent(row, column, kind, button, Set.of());
    }

    private static CellBuffer paint(OpeningPreviewView.Frame frame, int rows, int columns) {
        var cells = new CellBuffer(rows, columns);
        OpeningPreviewView.paint(new Canvas(cells), frame, UiStyles.forTheme(UiStyles.Theme.CYAN), true);
        return cells;
    }

    private static String gutter(CellBuffer cells, OpeningPreviewView.Frame frame, int row) {
        return cells(cells, frame.body().y() + row, frame.body().x(), frame.body().x() + frame.gutterWidth()).strip();
    }

    private static String row(CellBuffer cells, int row) { return cells(cells, row, 0, cells.cols()); }

    private static String cells(CellBuffer cells, int row, int start, int end) {
        StringBuilder text = new StringBuilder();
        for (int column = start; column < end; column++) {
            Cell cell = cells.get(row, column);
            if (!cell.continuation()) text.append(cell.grapheme());
        }
        return text.toString();
    }
}
