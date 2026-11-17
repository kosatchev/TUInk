package dev.tuink.editor.document;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;

class ResidentLineLengthTest {
    @Test void oneHugeStringAmongEmptyRowsCannotBeMistakenForAnAverageTinyLine() {
        var lines = new ArrayList<>(Collections.nCopies(10001, ""));
        lines.set(5000, "a".repeat(1_000_000));
        ImmutableLineSource source = ImmutableLineSources.fromStringBacked(lines);
        assertTrue(source.utf16Length() / source.lineCount() < 8192,
            "the average is deliberately misleading for the only expensive row");
        var before = ImmutableText.work();
        assertEquals(0, ImmutableLineSources.residentLineLength(source, 0));
        assertEquals(1_000_000, ImmutableLineSources.residentLineLength(source, 5000));
        assertEquals(0, ImmutableLineSources.residentLineLength(source, 10000));
        assertEquals(before, ImmutableText.work(), "a length hint must not build the huge row's ImmutableText tree");
    }

    @Test void immutableTextLengthsAndNestedSlicesKeepExactUtf16CoordinatesWithoutWork() {
        ImmutableLineSource texts = ImmutableLineSources.fromImmutableLines(
            List.of(ImmutableText.of("e\u0301🙂"), ImmutableText.of("")));
        var before = ImmutableText.work();
        assertEquals(4, ImmutableLineSources.residentLineLength(texts, 0));
        assertEquals(0, ImmutableLineSources.residentLineLength(texts, 1));
        assertEquals(before, ImmutableText.work());

        ImmutableLineSource strings = ImmutableLineSources.fromStringBacked(
            List.of("", "small", "z".repeat(100_000), "🙂", "last"));
        ImmutableLineSource slice = ImmutableLineSources.slice(ImmutableLineSources.slice(strings, 1, 5), 1, 3);
        before = ImmutableText.work();
        assertEquals(100_000, ImmutableLineSources.residentLineLength(slice, 0));
        assertEquals(2, ImmutableLineSources.residentLineLength(slice, 1));
        assertEquals(before, ImmutableText.work());
    }

    @Test void unknownProvidersNeverReadTextOrTrustTheAggregateHintAndBoundsStayStrict() {
        ImmutableLineSource unknown = new ImmutableLineSource() {
            @Override public int lineCount() { return 3; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("No provider reads for a hint"); }
            @Override public long utf16Length() { return 1; }
        };
        assertEquals(-1, ImmutableLineSources.residentLineLength(unknown, 2));
        ImmutableLineSource slice = ImmutableLineSources.slice(unknown, 1, 3);
        assertEquals(-1, ImmutableLineSources.residentLineLength(slice, 0));
        assertThrows(IndexOutOfBoundsException.class, () -> ImmutableLineSources.residentLineLength(slice, -1));
        assertThrows(IndexOutOfBoundsException.class, () -> ImmutableLineSources.residentLineLength(slice, 2));
        assertThrows(NullPointerException.class, () -> ImmutableLineSources.residentLineLength(null, 0));
    }

    @Test void aProviderCanExposeExactCachedLengthsThroughSlicesWithoutReadingItsText() {
        ImmutableLineSource cached = new ImmutableLineSource() {
            @Override public int lineCount() { return 3; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Length hints cannot read text"); }
            @Override public int residentLineLength(int line) {
                return switch (java.util.Objects.checkIndex(line, lineCount())) {
                    case 0 -> 1_000_000;
                    case 1 -> 5;
                    default -> -1;
                };
            }
        };
        var slice = ImmutableLineSources.slice(cached, 1, 3);
        var before = ImmutableText.work();
        assertEquals(1_000_000, ImmutableLineSources.residentLineLength(cached, 0));
        assertEquals(5, ImmutableLineSources.residentLineLength(slice, 0));
        assertEquals(-1, ImmutableLineSources.residentLineLength(slice, 1));
        assertEquals(before, ImmutableText.work());
    }
}
