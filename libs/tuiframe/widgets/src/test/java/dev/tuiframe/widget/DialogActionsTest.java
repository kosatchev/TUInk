package dev.tuiframe.widget;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuiframe.geometry.Rect;
import java.util.List;
import org.junit.jupiter.api.Test;

class DialogActionsTest {
    @Test void mainActionsAreAlwaysRightAlignedWithDismissLast() {
        var frame = new Rect(10, 4, 50, 12);
        var buttons = List.of(new Button("Apply"), new Button("Cancel"));
        var positions = DialogActions.layout(frame, buttons);
        assertEquals(frame.rightExclusive() - 1, positions.get(1).rightExclusive());
        assertEquals(positions.get(0).rightExclusive() + 2, positions.get(1).x());
        for (int i = 0; i < positions.size(); i++) {
            assertEquals(frame.bottomExclusive() - 1, positions.get(i).y());
            assertEquals(buttons.get(i).width(), positions.get(i).width());
        }
        var close = DialogActions.layout(frame, List.of(new Button("Close"))).get(0);
        assertEquals(frame.rightExclusive() - 1, close.rightExclusive());
    }
    @Test void secondaryActionsWrapBeforeTheMainPair() {
        var main = List.of(new Button("Apply"), new Button("Cancel"));
        var extra = List.of(new Button("Refresh"), new Button("Details"));
        var frame = new Rect(7, 3, 34, 8);
        var positions = DialogActions.layout(frame, extra, main);
        assertEquals(positions.get(2).y(), positions.get(3).y());
        assertEquals(frame.bottomExclusive() - 1, positions.get(3).y());
        assertTrue(positions.get(0).y() < positions.get(2).y());
        assertEquals(frame.x() + 1, positions.get(0).x());
        var wide = DialogActions.layout(new Rect(7, 3, 80, 8), extra, main);
        assertEquals(wide.get(0).y(), wide.get(3).y());
        assertTrue(wide.get(1).rightExclusive() + 2 <= wide.get(2).x());
    }
    @Test void narrowLayoutsKeepDismissVisibleWithoutClippingOrOverlappingButtons() {
        var buttons = List.of(new Button("Apply"), new Button("Cancel"));
        for (int width = 10; width <= 80; width++) {
            var frame = new Rect(2, 3, width, 8);
            var positions = DialogActions.layout(frame, buttons);
            var apply = positions.get(0); var cancel = positions.get(1);
            assertEquals(frame.bottomExclusive() - 1, cancel.y());
            assertEquals(8, cancel.width());
            assertTrue(apply.y() < cancel.y() || apply.rightExclusive() + 2 <= cancel.x());
            for (var position : positions) {
                assertTrue(position.x() > frame.x());
                assertTrue(position.rightExclusive() < frame.rightExclusive());
            }
        }
        var positions = DialogActions.layout(new Rect(2, 3, 12, 4),
            List.of(new Button("A very long action"), new Button("Cancel")));
        assertTrue(positions.get(0).isEmpty());
        assertEquals(8, positions.get(1).width());
    }
}
