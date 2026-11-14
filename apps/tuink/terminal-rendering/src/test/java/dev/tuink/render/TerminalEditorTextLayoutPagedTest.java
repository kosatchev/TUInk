package dev.tuink.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.EditorState;
import dev.tuink.core.PersistentLineBuffer;
import dev.tuink.core.Position;
import dev.tuink.core.TextModel;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TerminalEditorTextLayoutPagedTest {
    private static final int LINES = 100_000_000;

    @Test
    void globalQueriesDoNotReadOrIndexAHundredMillionOriginalLines() {
        Source source = new Source("short");
        source.text.put(42, ImmutableText.of("中\tx"));
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);

        assertEquals(0, layout.maxVisualLineWidth(4));
        assertEquals(LINES, layout.totalWrappedRows(10, false, 4));
        assertEquals(50_000_000, layout.wrappedRowsBefore(50_000_000, 10, false, 4));
        assertEquals(50_000_000, layout.lineIndexFromWrappedOffset(50_000_000, 10, false, 4));
        assertEquals(0, source.reads);
        assertEquals(5, layout.visualWidth(42, 4));
        assertEquals(5, layout.maxVisualLineWidth(4));
        assertEquals(Set.of(42), source.queried);
    }

    @Test
    void firstColdMiddleViewportMeasuresOnlyVisibleLinesAndNegotiatesItsWideRowImmediately() {
        int middle = 50_000_000;
        Source source = new Source("short");
        source.text.put(middle + 15, ImmutableText.of("x".repeat(200)));
        source.requireResident = true;
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);
        EditorState state = new EditorState();
        state.setCursor(new Position(middle, 0));
        state.setTopLine(middle);

        assertThrows(TextReadPendingException.class,
            () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        assertEquals(0, source.preparations);
        for (int line = middle; line < middle + 24; line++) source.resident.add(line);
        EditorLayout resolved = EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4);

        assertEquals(1, resolved.horizontalScrollbarHeight());
        assertEquals(200, layout.maxVisualLineWidth(4));
        assertEquals(middle, state.getTopLine());
        assertEquals(new Position(middle, 0), state.getCursor());
        assertTrue(source.reads < 200, "Viewport metrics walked offscreen text: " + source.reads);
        assertTrue(source.queried.stream().allMatch(line -> line >= middle && line < middle + 24));
    }

    @Test
    void observedWrapCountsCorrectSparsePrefixAndInverseQueries() {
        Source source = new Source("short");
        source.text.put(10, ImmutableText.of("01234567890123456789"));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(new TextModel(new PersistentLineBuffer(source)));
        assertEquals(3, layout.wrapStarts(10, 10, false, 4).size());
        assertEquals(LINES + 2, layout.totalWrappedRows(10, false, 4));
        assertEquals(10, layout.wrappedRowsBefore(10, 10, false, 4));
        assertEquals(13, layout.wrappedRowsBefore(11, 10, false, 4));
        for (int offset = 10; offset < 13; offset++) assertEquals(10, layout.lineIndexFromWrappedOffset(offset, 10, false, 4));
        assertEquals(11, layout.lineIndexFromWrappedOffset(13, 10, false, 4));
        assertEquals(Set.of(10), source.queried);
    }

    @Test
    void viewportAndCursorAnchorsStayExactWhenEarlierWrapEstimatesChange() {
        int middle = 50_000_000;
        Source source = new Source("short");
        source.text.put(middle, ImmutableText.of("01234567890123456789"));
        source.text.put(10, ImmutableText.of("01234567890123456789"));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(new TextModel(new PersistentLineBuffer(source)));
        EditorViewCoordinates coordinates = new EditorViewCoordinates(layout, 10, true, false, 4);
        EditorViewCoordinates.Top top = new EditorViewCoordinates.Top(middle, 1);
        Position anchor = coordinates.anchor(top);
        assertEquals(new Position(middle, 10), anchor);
        int before = coordinates.rowOffset(top);
        layout.wrapStarts(10, 10, false, 4);

        assertEquals(before + 2, coordinates.rowOffset(top));
        assertEquals(anchor, coordinates.anchor(top));
        assertEquals(top, coordinates.topForAnchor(anchor));
        assertEquals(top, coordinates.topAtRow(coordinates.rowOffset(top)));
        assertEquals(Set.of(10, middle), source.queried);
    }

    @Test
    void localLineInsertionRemapsObservedDistantWidthsAndWraps() {
        Source source = new Source("short");
        source.text.put(100, ImmutableText.of("01234567890123456789"));
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);
        assertEquals(20, layout.visualWidth(100, 4));
        assertEquals(3, layout.wrapStarts(100, 10, false, 4).size());

        model.insertNewline(new Position(0, 0));

        assertEquals(20, layout.maxVisualLineWidth(4));
        assertEquals(LINES + 3, layout.totalWrappedRows(10, false, 4));
        assertEquals(101, layout.wrappedRowsBefore(101, 10, false, 4));
        assertEquals(104, layout.wrappedRowsBefore(102, 10, false, 4));
        assertEquals(101, layout.lineIndexFromWrappedOffset(103, 10, false, 4));
        assertTrue(source.queried.stream().allMatch(line -> line == 0 || line == 100));
    }

    @Test
    void wrapObservationsRemainBoundedAfterVisitingThousandsOfLines() {
        Source source = new Source("01234567890123456789");
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(new TextModel(new PersistentLineBuffer(source)));
        for (int line = 0; line < 6000; line++) layout.wrapStarts(line, 10, false, 4);
        assertEquals(LINES + 4096 * 2, layout.totalWrappedRows(10, false, 4));
        assertEquals(0, layout.wrappedRowsBefore(0, 10, false, 4));
        assertEquals(100, layout.wrappedRowsBefore(100, 10, false, 4), "Evicted observations must not accumulate forever");
    }

    @Test
    void oversizedSavedWrapSegmentJumpsWithoutWalkingMillionsOfColdLines() {
        Source source = new Source("short");
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(new TextModel(new PersistentLineBuffer(source)));
        EditorViewCoordinates coordinates = new EditorViewCoordinates(layout, 80, true, false, 4);
        assertEquals(new EditorViewCoordinates.Top(LINES - 1, 0),
            coordinates.normalizeTop(new EditorViewCoordinates.Top(0, Integer.MAX_VALUE)));
        assertEquals(Set.of(0, LINES - 1), source.queried);
        assertTrue(source.reads < 20);
    }

    @Test
    void wrappedOffsetsSaturateWithoutTurningAValidViewportNegative() {
        int count = Integer.MAX_VALUE - 8;
        Source source = new Source("short", count);
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(new TextModel(new PersistentLineBuffer(source)));
        for (int line = 0; line < 4; line++) layout.wrapStarts(line, 1, false, 4);
        EditorViewCoordinates coordinates = new EditorViewCoordinates(layout, 1, true, false, 4);
        EditorViewCoordinates.Top top = new EditorViewCoordinates.Top(count - 1, 1);
        assertEquals(Integer.MAX_VALUE, coordinates.rowOffset(top));
        assertEquals(new Position(count - 1, 1), coordinates.anchor(top));
    }

    private static final class Source implements ImmutableLineSource {
        private final ImmutableText ordinary;
        private final int count;
        private final Map<Integer, ImmutableText> text = new HashMap<>();
        private final Set<Integer> queried = new HashSet<>(), resident = new HashSet<>();
        private int reads, preparations;
        private boolean requireResident;
        Source(String ordinary) { this(ordinary, LINES); }
        Source(String ordinary, int count) { this.ordinary = ImmutableText.of(ordinary); this.count = count; }
        @Override public int lineCount() { return count; }
        @Override public ImmutableText lineText(int line) {
            Objects.checkIndex(line, count);
            reads++; queried.add(line);
            if (requireResident && !resident.contains(line)) throw new TextReadPendingException(operation -> {
                operation.checkCancelled(); preparations++; resident.add(line);
            });
            return text.getOrDefault(line, ordinary);
        }
    }
}
