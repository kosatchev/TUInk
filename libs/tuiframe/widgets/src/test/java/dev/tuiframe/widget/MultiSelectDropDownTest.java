package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TextInput;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.style.CellStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class MultiSelectDropDownTest {
    private static final Rect VIEW = new Rect(0, 0, 45, 12);
    private static final Rect CONTROL = new Rect(3, 1, 24, 1);
    private static final FocusContext FOCUS = new FocusContext(true, true, FocusSpace.root(VIEW));

    @Test void enterSpaceAndPointerToggleCheckboxesWithoutClosingAndAllowAnEmptySelection() {
        var widget = selector(); var placed = widget.layout(CONTROL, VIEW);
        assertEquals(MultiSelectDropDown.Action.OPENED, placed.handle(key(KeyStroke.Key.ENTER), FOCUS).output().orElseThrow());
        assertEquals(MultiSelectDropDown.Action.SELECTION_CHANGED, placed.handle(new TextInput(" "), FOCUS).output().orElseThrow());
        assertTrue(widget.selectedValues().isEmpty()); assertEquals("No areas", widget.summary()); assertTrue(widget.popupOpen());
        placed.handle(key(KeyStroke.Key.ARROW_DOWN), FOCUS);
        placed.handle(key(KeyStroke.Key.ENTER), FOCUS);
        placed = widget.layout(CONTROL, VIEW);
        Rect popup = placed.popupBounds();
        assertEquals(MultiSelectDropDown.Action.SELECTION_CHANGED,
            placed.handle(press(popup.y() + 2, popup.x() + 2), FOCUS).output().orElseThrow());
        assertEquals(Set.of(2, 3), widget.selectedValues()); assertTrue(widget.popupOpen());
        assertEquals("Favorite, Trash", widget.summary());
    }

    @Test void leftEscapeTabAndOutsidePressDismissWithoutChangingValuesAndConsumeThePhysicalInput() {
        var widget = selector();
        for (var dismiss : List.<TuiInputEvent>of(key(KeyStroke.Key.ARROW_LEFT), key(KeyStroke.Key.ESCAPE), key(KeyStroke.Key.TAB), press(11, 44))) {
            var placed = widget.layout(CONTROL, VIEW);
            placed.handle(key(KeyStroke.Key.ENTER), FOCUS);
            var result = placed.handle(dismiss, FOCUS);
            assertTrue(result.consumed()); assertEquals(MultiSelectDropDown.Action.CLOSED, result.output().orElseThrow());
            assertFalse(widget.popupOpen()); assertEquals(Set.of(1), widget.selectedValues());
        }
    }

    @Test void popupCoordinatesRespectParentOriginAndFitAboveTheAnchor() {
        var widget = selector();
        var placed = widget.layout(new Rect(4, 10, 20, 1), new Rect(2, 2, 25, 9));
        assertTrue(placed.popupBounds().bottomExclusive() <= placed.bounds().y());
        assertTrue(new Rect(2, 2, 25, 9).contains(placed.popupBounds()));
        Point origin = new Point(7, 4);
        var context = new FocusContext(true, true, new FocusSpace(origin, placed.bounds()));
        placed.handle(key(KeyStroke.Key.ENTER), context);
        Rect popup = placed.popupBounds();
        placed.handle(press(popup.y() + 2 + origin.y(), popup.x() + 2 + origin.x()), context);
        assertEquals(Set.of(1, 3), widget.selectedValues()); assertTrue(widget.popupOpen());
    }

    @Test void choicesAndOptionRefreshPreserveTheHighlightedValueAndTheVisibleWindow() {
        var options = IntStream.range(0, 20).mapToObj(index -> new MultiSelectDropDown.Option<>(index, "Area " + index)).toList();
        var widget = new MultiSelectDropDown<>(options, Set.of(0));
        Rect view = new Rect(0, 0, 30, 5), control = new Rect(2, 0, 20, 1);
        var context = new FocusContext(true, true, FocusSpace.root(view));
        var placed = widget.layout(control, view);
        placed.handle(key(KeyStroke.Key.ENTER), context);
        for (int step = 0; step < 19; step++) widget.layout(control, view).handle(
            new PointerEvent(2, 4, PointerEvent.Kind.SCROLL_DOWN, PointerEvent.Button.NONE, Set.of()), context);
        placed = widget.layout(control, view);
        String first = popupRow(placed, 0, view);
        placed.handle(key(KeyStroke.Key.SPACE), context);
        assertEquals(19, widget.highlightedValue()); assertTrue(widget.popupOpen());
        assertEquals(first, popupRow(widget.layout(control, view), 0, view));

        var refreshed = new ArrayList<MultiSelectDropDown.Option<Integer>>();
        refreshed.add(new MultiSelectDropDown.Option<>(-1, "New area")); refreshed.addAll(options);
        widget.options(refreshed);
        assertEquals(19, widget.highlightedValue()); assertEquals(Set.of(0, 19), widget.selectedValues()); assertTrue(widget.popupOpen());
        assertEquals(first, popupRow(widget.layout(control, view), 0, view));
        assertTrue(placed.handle(key(KeyStroke.Key.ENTER), context).consumed());
        assertEquals(Set.of(0, 19), widget.selectedValues(), "An older placement must not toggle a newly indexed option");
        widget.layout(control, view).handle(key(KeyStroke.Key.ENTER), context);
        assertEquals(Set.of(0), widget.selectedValues()); assertTrue(widget.popupOpen());
    }

    @Test void immutableSelectionsAndOptionsAreValidatedAndSummaryTracksLabelChanges() {
        assertThrows(IllegalArgumentException.class, () -> new MultiSelectDropDown<Integer>(List.of(), Set.of()));
        assertThrows(IllegalArgumentException.class, () -> new MultiSelectDropDown<>(List.of(
            new MultiSelectDropDown.Option<>(1, "One"), new MultiSelectDropDown.Option<>(1, "Duplicate")), Set.of(1)));
        var mutable = new HashSet<>(Set.of(1));
        var widget = new MultiSelectDropDown<>(List.of(new MultiSelectDropDown.Option<>(1, "One")), mutable);
        mutable.clear(); assertEquals(Set.of(1), widget.selectedValues());
        assertThrows(UnsupportedOperationException.class, () -> widget.selectedValues().clear());
        assertThrows(IllegalArgumentException.class, () -> widget.setSelectedValues(Set.of(2)));
        widget.options(List.of(new MultiSelectDropDown.Option<>(1, "Renamed")));
        assertEquals("Renamed", widget.summary());
        widget.setSelectedValues(Set.of()); assertEquals("None", widget.summary());
        widget.layout(new Rect(0, 0, 0, 0), new Rect(0, 0, 0, 0));
        assertDoesNotThrow(() -> widget.options(List.of(new MultiSelectDropDown.Option<>(2, "Replacement"))));
    }

    @Test void narrowAndDisabledControlsPaintWithinTheirBoundsAndDisabledPopupsClose() {
        var widget = new MultiSelectDropDown<>(List.of(new MultiSelectDropDown.Option<>(1, "界😀e\u0301 long label")), Set.of(1));
        for (int width = 0; width <= 12; width++) {
            Rect control = new Rect(2, 1, width, 1);
            var placed = widget.layout(control, VIEW);
            var cells = new CellBuffer(VIEW.height(), VIEW.width());
            assertDoesNotThrow(() -> placed.paint(new Canvas(cells), role -> CellStyle.DEFAULT, WidgetState.NORMAL));
            var result = placed.handle(key(KeyStroke.Key.ENTER), FOCUS);
            assertEquals(width >= 4, result.consumed());
            if (width >= 4) {
                assertTrue(widget.popupOpen());
                assertDoesNotThrow(() -> placed.paintPopup(new Canvas(cells), role -> CellStyle.DEFAULT, WidgetState.FOCUSED));
                assertEquals(MultiSelectDropDown.Action.CLOSED, placed.handle(key(KeyStroke.Key.SPACE),
                    new FocusContext(false, false, FocusSpace.root(VIEW))).output().orElseThrow());
            }
            assertFalse(widget.popupOpen()); assertEquals(Set.of(1), widget.selectedValues());
        }
        var clipped = widget.layout(new Rect(40, 1, 10, 1), VIEW);
        assertFalse(clipped.handle(key(KeyStroke.Key.ENTER), FOCUS).consumed());
    }

    private static MultiSelectDropDown<Integer> selector() {
        return new MultiSelectDropDown<>(List.of(new MultiSelectDropDown.Option<>(1, "All"),
            new MultiSelectDropDown.Option<>(2, "Favorite"), new MultiSelectDropDown.Option<>(3, "Trash")), Set.of(1), "No areas");
    }
    private static KeyStroke key(KeyStroke.Key key) { return KeyStroke.of(key); }
    private static PointerEvent press(int row, int column) { return new PointerEvent(row, column, PointerEvent.Kind.PRESS, PointerEvent.Button.LEFT, Set.of()); }
    private static <T> String popupRow(MultiSelectDropDown<T>.Placement placed, int offset, Rect viewport) {
        var cells = new CellBuffer(viewport.bottomExclusive(), viewport.rightExclusive());
        placed.paintPopup(new Canvas(cells), role -> CellStyle.DEFAULT, WidgetState.FOCUSED);
        var row = new StringBuilder(); Rect popup = placed.popupBounds();
        for (int x = popup.x(); x < popup.rightExclusive(); x++) row.append(cells.get(popup.y() + offset, x).grapheme());
        return row.toString();
    }
}
