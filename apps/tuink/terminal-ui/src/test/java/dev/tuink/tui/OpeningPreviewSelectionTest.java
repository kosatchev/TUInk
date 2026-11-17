package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.StorageOperation;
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

class OpeningPreviewSelectionTest {
    private static final Rect BODY = new Rect(0, 0, 70, 8), NOTICE = new Rect(0, 8, 70, 1);

    @Test void mouseAndShiftSelectionCopyWholeUnicodeGraphemes() throws Exception {
        try (var view = view(List.of("a😀éz"), List.of(), false)) {
            var frame = view.prepare(BODY, NOTICE, false);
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
            int x = view.prepare(BODY, NOTICE, false).gutterWidth();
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
            view.prepare(BODY, NOTICE, false);
            view.selectAll();
            assertNotNull(view.selection());
            IOException failure = assertThrows(IOException.class, () -> copy(view.selection(), 100));
            assertTrue(failure.getMessage().contains("still being prepared"));
        }
    }

    @Test void prefixGrowthIsDeferredDuringDragAndKeepsTheCapturedHeadSelection() throws Exception {
        try (var view = view(List.of("abc", "def"), List.of("tail"), true)) {
            view.adoptReady(ready(List.of("abc", "def"), 10, 100));
            var frame = view.prepare(BODY, NOTICE, false);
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
            var frame = view.prepare(BODY, NOTICE, false);
            int x = frame.gutterWidth();
            view.searchHighlight("b", dev.tuink.editor.search.SearchOptions.DEFAULT, 0, 1, 2);
            view.pointer(pointer(0, x + 1, PointerEvent.Kind.PRESS));
            view.pointer(pointer(1, x + 1, PointerEvent.Kind.DRAG));
            view.pointer(pointer(1, x + 1, PointerEvent.Kind.RELEASE));
            frame = view.prepare(BODY, NOTICE, false);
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
            view.prepare(BODY, NOTICE, false);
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

    @Test void followingLogSelectionStartsAtEofWithoutAnInitialMouseClick() throws Exception {
        try (var view = view(List.of("head", "middle", "tail😀"), List.of(), false)) {
            view.logMode();
            view.adoptReady(new DocumentReadyRange(ImmutableLineSources.fromStringBacked(
                List.of("head", "middle", "tail😀")), 100, 100, "UTF-8", 1, 1, true));
            view.prepare(BODY, NOTICE, false);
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
                var frame = view.prepare(BODY, NOTICE, false);
                if (frame.rows().stream().allMatch(row -> row.text() != null)) break;
                assertTrue(System.nanoTime() < deadline);
                java.util.concurrent.locks.LockSupport.parkNanos(1_000_000);
            }
            view.navigate(TuinkCommand.CURSOR_PAGE_DOWN);
            deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (true) {
                view.collect();
                var frame = view.prepare(BODY, NOTICE, false);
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
            view.prepare(BODY, NOTICE, false);
            view.searchHighlight("́", dev.tuink.editor.search.SearchOptions.DEFAULT, 0, 1, 2);
            var frame = view.prepare(BODY, NOTICE, false);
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
            var frame = view.prepare(BODY, NOTICE, false);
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
    private static String copy(OpeningPreviewView.Selection selection, int limit) throws Exception {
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
