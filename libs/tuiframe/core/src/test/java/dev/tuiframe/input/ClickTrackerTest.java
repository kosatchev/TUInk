package dev.tuiframe.input;

import static org.junit.jupiter.api.Assertions.*;
import org.junit.jupiter.api.Test;

class ClickTrackerTest {
    @Test void keyboardScrollingAndDraggingBreakTheClickSequence() {
        for (TuiInputEvent event : new TuiInputEvent[] {KeyStroke.of(KeyStroke.Key.ARROW_DOWN),
            new PointerEvent(0, 0, PointerEvent.Kind.DRAG, PointerEvent.Button.LEFT, java.util.Set.of()),
            new PointerEvent(0, 0, PointerEvent.Kind.SCROLL_DOWN, PointerEvent.Button.NONE, java.util.Set.of())}) {
            var clicks = new ClickTracker<Integer>();
            assertFalse(clicks.press(1, 100)); clicks.beforeInput(event);
            assertFalse(clicks.press(1, 200));
        }
    }
    @Test void clicksPairOnlyWithinTheSameTargetAndInterval() {
        var clicks = new ClickTracker<String>();
        assertFalse(clicks.press("a", 0));
        assertTrue(clicks.press("a", ClickTracker.DOUBLE_CLICK_NANOS));
        assertFalse(clicks.press("a", ClickTracker.DOUBLE_CLICK_NANOS + 1));
        assertFalse(clicks.press("b", ClickTracker.DOUBLE_CLICK_NANOS + 2));
        assertFalse(clicks.press("b", 2 * ClickTracker.DOUBLE_CLICK_NANOS + 3));
    }
    @Test void cancellationClockRollbackAndTargetChangesCannotCreateADoubleClick() {
        var clicks = new ClickTracker<Integer>();
        assertFalse(clicks.press(1, 100));
        assertFalse(clicks.press(1, 50));
        clicks.cancel(); assertFalse(clicks.press(1, 60));
        assertFalse(clicks.press(2, 70));
        assertTrue(clicks.press(2, 80));
        assertThrows(IllegalArgumentException.class, () -> clicks.press(2, 90, -1));
    }
}
