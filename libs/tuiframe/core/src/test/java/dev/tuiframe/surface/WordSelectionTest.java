package dev.tuiframe.surface;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class WordSelectionTest {
    @Test void draggingWithinALongWordReusesItsRangeAndCancellationDropsTheCache() {
        var words = new WordSelection<Integer>(Integer::compare);
        var initial = new TextSurfaceGeometry.Atom<>(0, 100_000);
        words.begin(initial);
        for (int offset = 1; offset < 200; offset++)
            assertSame(initial, words.locate(offset, ignored -> { throw new AssertionError("The word must not be rescanned"); }));
        words.clear();
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        for (int repeat = 0; repeat < 20; repeat++) words.locate(100_000, ignored -> { calls.incrementAndGet(); return initial; });
        assertEquals(1, calls.get(), "An insertion point at EOF is cached too");
    }
    @Test void reverseDragRetainsTheEntireInitialWordAndNeverLosesItsAnchor() {
        var words = new WordSelection<Integer>(Integer::compare);
        assertEquals(new WordSelection.Range<>(4, 9), words.begin(new TextSurfaceGeometry.Atom<>(4, 9)));
        assertEquals(new WordSelection.Range<>(4, 16), words.extend(new TextSurfaceGeometry.Atom<>(10, 16)));
        assertEquals(new WordSelection.Range<>(9, 0), words.extend(new TextSurfaceGeometry.Atom<>(0, 3)));
        assertEquals(new WordSelection.Range<>(4, 9), words.extend(new TextSurfaceGeometry.Atom<>(4, 9)));
        words.clear(); assertFalse(words.active());
    }
}
