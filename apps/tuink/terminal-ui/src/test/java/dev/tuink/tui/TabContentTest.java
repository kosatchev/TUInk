package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogFrame;
import java.util.List;
import org.junit.jupiter.api.Test;

class TabContentTest {
    @Test void denseRowsRetainTailCoordinatesWithoutInsertingTheGap() throws Exception {
        try (var view = new OpeningPreviewView()) {
            assertNull(view.content().snapshot());
            view.adoptReady(new DocumentReadyRange(ImmutableLineSources.fromStrings(List.of("head")),
                5, 120, "UTF-8", 1, 1, false));
            view.adoptLive(new LogFrame(1, 1, 116, 120, 120, List.of("tail"),
                false, true, false, LogFrame.Change.INITIAL, List.of(116L), "UTF-8"));
            var captured = view.content();
            assertSame(captured, view.content());
            assertFalse(captured.complete());
            assertTrue(captured.ranges().gap);
            assertEquals(2, captured.snapshot().lineCount());
            var operation = new StorageOperation(StorageOperation.Phase.STAGING);
            try (var cursor = captured.snapshot().source().openLineCursor(0, 2, operation)) {
                assertTrue(cursor.next());
                assertEquals("head", cursor.line().toString());
                assertTrue(cursor.next());
                assertEquals("tail", cursor.line().toString());
                assertFalse(cursor.next());
            }
            assertEquals(new PartialSearchController.Hit(true, 0, 1, 3), captured.hit(1, 1, 3));
            assertEquals(new PartialSearchController.Hit(false, 0, 0, 4), captured.hit(0, 0, 4));
            var complete = ImmutableLineSources.fromStrings(List.of("head", "middle", "tail"));
            view.adoptReady(new DocumentReadyRange(complete, 120, 120, "UTF-8", 1, 1, true));
            var later = view.content();
            assertTrue(later.complete());
            assertSame(complete, later.snapshot().source());
            assertEquals(captured.snapshot().documentId(), later.snapshot().documentId());
            assertNotEquals(captured.snapshot().revision(), later.snapshot().revision());
            assertEquals("tail", captured.snapshot().line(1));
        }
    }

    @Test void overlapsKeepOnlyTheUncoveredTailAndRotationRetiresTheOldPrefix() {
        try (var view = new OpeningPreviewView()) {
            view.adoptReady(new DocumentReadyRange(ImmutableLineSources.fromStrings(List.of("one")),
                4, 7, "UTF-8", 1, 1, false));
            view.adoptLive(new LogFrame(1, 1, 0, 7, 7, List.of("one", "two"),
                false, true, false, LogFrame.Change.APPEND, List.of(0L, 4L), "UTF-8"));
            var captured = view.content();
            assertEquals(2, captured.snapshot().lineCount());
            assertEquals("two", captured.snapshot().line(1));
            assertEquals(new PartialSearchController.Hit(true, 1, 0, 3), captured.hit(1, 0, 3));
            view.adoptLive(new LogFrame(2, 1, 0, 3, 3, List.of("new"),
                false, true, false, LogFrame.Change.ROTATED, List.of(0L), "UTF-8"));
            assertEquals(1, view.content().snapshot().lineCount());
            assertEquals("new", view.content().snapshot().line(0));
            assertEquals("one", captured.snapshot().line(0));
        }
    }
}
