package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.style.CellStyle;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class TabBarDragTest {
    private static final Rect BOUNDS = new Rect(5, 2, 26, 1);
    private static final List<String> ORDER = List.of("a", "b", "c");

    @Test
    void aStationaryHoldArmsAndMovingThenDroppingRequestsAnInsertionBoundary() {
        var placement = place(ORDER, BOUNDS, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        drag.begin("a", ORDER, placement, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
        assertTrue(drag.active());
        assertEquals(1L, drag.nanosUntilWakeup(499_999_999L));
        assertFalse(drag.tick(placement, 499_999_999L).changed());
        assertTrue(drag.tick(placement, 500_000_000L).changed());
        assertFalse(drag.dragging());
        assertEquals(-1L, drag.nanosUntilWakeup(500_000_000L));
        drag.handle(placement, pointer(2, 21, PointerEvent.Kind.DRAG), 510_000_000L);
        assertTrue(drag.dragging());
        assertEquals(3, drag.insertionIndex(placement));
        assertEquals(new TabBarDrag.Drop<>("a", 3),
            drag.handle(placement, pointer(2, 21, PointerEvent.Kind.RELEASE), 520_000_000L));
        assertFalse(drag.active());
    }

    @Test
    void earlyMotionNeverRearmsEvenAfterReturningToTheOriginAndWaiting() {
        var placement = place(ORDER, BOUNDS, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        drag.begin("a", ORDER, placement, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
        drag.handle(placement, pointer(2, 8, PointerEvent.Kind.DRAG), 499_999_999L);
        drag.handle(placement, pointer(2, 7, PointerEvent.Kind.DRAG), 1_000_000_000L);
        assertFalse(drag.tick(placement, 2_000_000_000L).changed());
        drag.handle(placement, pointer(2, 21, PointerEvent.Kind.DRAG), 3_000_000_000L);
        assertFalse(drag.dragging());
        assertEquals(-1L, drag.nanosUntilWakeup(3_000_000_000L));
        assertNull(drag.handle(placement, pointer(2, 21, PointerEvent.Kind.RELEASE), 3_100_000_000L));
        assertFalse(drag.active());
    }

    @Test
    void movementAtTheDeadlineStartsWithoutATickAndRemainsADragOnReturning() {
        var placement = place(ORDER, BOUNDS, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        drag.begin("a", ORDER, placement, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
        drag.handle(placement, pointer(2, 21, PointerEvent.Kind.DRAG), 500_000_000L);
        assertTrue(drag.dragging());
        drag.handle(placement, pointer(2, 7, PointerEvent.Kind.DRAG), 600_000_000L);
        assertTrue(drag.dragging());
        drag.handle(placement, pointer(2, 21, PointerEvent.Kind.DRAG), 700_000_000L);
        assertEquals(new TabBarDrag.Drop<>("a", 3), drag.handle(placement, pointer(2, 21, PointerEvent.Kind.RELEASE), 800_000_000L));
    }

    @Test
    void neitherClickNorStationaryLongPressNorDroppingOutsideReorders() {
        var placement = place(ORDER, BOUNDS, TabBar.State.initial());
        for (long duration : new long[] {10_000_000L, 800_000_000L}) {
            var drag = new TabBarDrag<String>();
            drag.begin("a", ORDER, placement, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
            assertNull(drag.handle(placement, pointer(2, 7, PointerEvent.Kind.RELEASE), duration));
            assertFalse(drag.active());
        }
        var drag = new TabBarDrag<String>();
        drag.begin("a", ORDER, placement, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
        drag.handle(placement, pointer(3, 21, PointerEvent.Kind.DRAG), 600_000_000L);
        assertEquals(-1, drag.insertionIndex(placement));
        assertNull(drag.handle(placement, pointer(3, 21, PointerEvent.Kind.RELEASE), 700_000_000L));
    }

    @Test
    void aDisabledInstanceAndTheCloseButtonNeverStartADrag() {
        var disabled = place(ORDER, BOUNDS, TabBar.State.initial(), false);
        var enabled = place(ORDER, BOUNDS, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        drag.begin("a", ORDER, disabled, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
        assertFalse(drag.active());
        assertEquals(-1, disabled.insertionIndex(new Point(21, 2)));
        assertEquals(0, disabled.edgeScrollDirection(new Point(BOUNDS.rightExclusive(), 2)));
        assertNull(drag.handle(enabled, pointer(2, 21, PointerEvent.Kind.RELEASE), 1L));
        drag.begin("a", ORDER, enabled, pointer(2, 8, PointerEvent.Kind.PRESS), 2L);
        assertFalse(drag.active(), "The visible close button is not a reorder handle");
    }

    @Test
    void disablingThroughSynchronizeTickOrHandleCancelsTheGestureAndCannotRearmOnLateRelease() {
        var enabled = place(ORDER, BOUNDS, TabBar.State.initial());
        var disabled = place(ORDER, BOUNDS, TabBar.State.initial(), false);
        var drag = new TabBarDrag<String>();
        for (int phase = 0; phase < 3; phase++) for (int gesture = 0; gesture < 4; gesture++) {
            drag.begin("a", ORDER, enabled, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
            if (gesture == 1) drag.tick(enabled, 500_000_000L);
            if (gesture == 2) drag.handle(enabled, pointer(2, 21, PointerEvent.Kind.DRAG), 1L);
            if (gesture == 3) drag.handle(enabled, pointer(2, 21, PointerEvent.Kind.DRAG), 500_000_000L);
            switch (phase) {
                case 0 -> drag.synchronize(disabled, ORDER);
                case 1 -> assertTrue(drag.tick(disabled, 600_000_000L).changed());
                default -> assertNull(drag.handle(disabled, pointer(2, 21, PointerEvent.Kind.RELEASE), 600_000_000L));
            }
            assertFalse(drag.active()); assertNull(drag.source());
            assertEquals(-1L, drag.nanosUntilWakeup(3L));
            assertEquals(-1, drag.insertionIndex(enabled));
            assertNull(drag.handle(enabled, pointer(2, 21, PointerEvent.Kind.RELEASE), 1_000_000_000L));
        }
    }

    @Test
    void aResizeObservedByTickAloneCancelsAutoscroll() {
        var bounds = new Rect(5, 2, 14, 1);
        var order = List.of("a", "b", "c", "d");
        var placement = place(order, bounds, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        drag.begin("a", order, placement, pointer(2, 8, PointerEvent.Kind.PRESS), 0L);
        drag.handle(placement, pointer(2, 18, PointerEvent.Kind.DRAG), 500_000_000L);
        assertTrue(drag.dragging()); assertTrue(drag.nanosUntilWakeup(500_000_000L) >= 0);
        assertTrue(drag.tick(place(order, new Rect(5, 2, 15, 1), TabBar.State.initial()), 510_000_000L).changed());
        assertFalse(drag.active()); assertEquals(-1L, drag.nanosUntilWakeup(510_000_000L));
    }

    @Test
    void edgeScrollingRepeatsWithoutPointerMotionAndStopsAtTheEnd() {
        var order = IntStream.range(0, 10).mapToObj(Integer::toString).toList();
        var bounds = new Rect(5, 2, 14, 1);
        var placement = place(order, bounds, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        drag.begin("0", order, placement, pointer(2, 8, PointerEvent.Kind.PRESS), 0L);
        drag.handle(placement, pointer(2, 18, PointerEvent.Kind.DRAG), 500_000_000L);
        assertEquals(1L, drag.nanosUntilWakeup(599_999_999L));
        assertFalse(drag.tick(placement, 599_999_999L).changed());
        long now = 600_000_000L;
        for (int first = 1; first <= 8; first++, now += 100_000_000L) {
            var update = drag.tick(placement, now);
            assertTrue(update.changed());
            assertEquals(new TabBar.State(first), update.state());
            placement = place(order, bounds, update.state());
            drag.synchronize(placement, order);
        }
        assertFalse(drag.tick(placement, now).changed());
        assertEquals(-1L, drag.nanosUntilWakeup(now));
        assertEquals(new TabBarDrag.Drop<>("0", 10),
            drag.handle(placement, pointer(2, 18, PointerEvent.Kind.RELEASE), now));
    }

    @Test
    void leftEdgeScrollingUsesThePlacedViewportAndInsertionGeometry() {
        var order = List.of("a", "b", "c", "d", "e");
        var placement = place(order, new Rect(5, 2, 14, 1), new TabBar.State(2));
        assertEquals(2, placement.insertionIndex(new Point(6, 2)));
        var drag = new TabBarDrag<String>();
        drag.begin("c", order, placement, pointer(2, 8, PointerEvent.Kind.PRESS), 0L);
        drag.handle(placement, pointer(2, 5, PointerEvent.Kind.DRAG), 500_000_000L);
        assertEquals(new TabBar.State(1), drag.tick(placement, 600_000_000L).state());
    }

    @Test
    void orderChangesGeometryChangesHidingAndExplicitCancellationDiscardTheGesture() {
        var placement = place(ORDER, BOUNDS, TabBar.State.initial());
        var drag = new TabBarDrag<String>();
        for (int reason = 0; reason < 4; reason++) {
            drag.begin("a", ORDER, placement, pointer(2, 7, PointerEvent.Kind.PRESS), 0L);
            drag.handle(placement, pointer(2, 21, PointerEvent.Kind.DRAG), 500_000_000L);
            switch (reason) {
                case 0 -> drag.synchronize(placement, List.of("c", "b", "a"));
                case 1 -> drag.synchronize(place(ORDER, new Rect(0, 2, 26, 1), TabBar.State.initial()), ORDER);
                case 2 -> drag.synchronize(null, ORDER);
                default -> drag.cancel();
            }
            assertFalse(drag.active());
            assertNull(drag.handle(placement, pointer(2, 21, PointerEvent.Kind.RELEASE), 800_000_000L));
        }
    }

    @Test
    void insertionMarkerKeepsArrowCellsAndUsesTranslatedCanvasClipping() {
        var placement = place(List.of("a", "b", "c", "d"), new Rect(0, 0, 14, 1), new TabBar.State(1));
        var buffer = new CellBuffer(3, 20);
        var canvas = new Canvas(buffer);
        canvas.translate(2, 1);
        Theme theme = role -> CellStyle.DEFAULT;
        placement.paint(canvas, theme, WidgetState.NORMAL);
        placement.paintInsertion(canvas, theme, 3);
        assertEquals("◀", buffer.get(1, 2).grapheme());
        assertEquals("▶", buffer.get(1, 15).grapheme());
        assertEquals("│", buffer.get(1, 14).grapheme());
    }

    private static TabBar.Placement place(List<String> order, Rect bounds, TabBar.State state) {
        return place(order, bounds, state, true);
    }

    private static TabBar.Placement place(List<String> order, Rect bounds, TabBar.State state, boolean reorderable) {
        return new TabBar(order.stream().map(label -> new TabBar.Item(label, true)).toList(), -1, state, reorderable).layout(bounds);
    }

    private static PointerEvent pointer(int row, int column, PointerEvent.Kind kind) {
        return new PointerEvent(row, column, kind, PointerEvent.Button.LEFT, Set.of());
    }
}
