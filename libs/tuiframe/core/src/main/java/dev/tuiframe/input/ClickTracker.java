package dev.tuiframe.input;

import java.util.Objects;
import java.util.function.BiPredicate;

/** Paired clicks on a stable semantic target. Drag, keyboard and lifecycle cancellation reset the sequence. */
public final class ClickTracker<T> {
    public static final long DOUBLE_CLICK_NANOS = 450_000_000L;
    private final BiPredicate<T, T> adjacent;
    private T previous;
    private long pressedAt;

    public ClickTracker() { this(Objects::equals); }
    public ClickTracker(BiPredicate<T, T> adjacent) { this.adjacent = Objects.requireNonNull(adjacent); }
    public boolean press(T target, long now) { return press(target, now, DOUBLE_CLICK_NANOS); }
    public boolean press(T target, long now, long interval) {
        Objects.requireNonNull(target);
        boolean twice = matches(previous, pressedAt, target, now, interval, adjacent);
        previous = twice ? null : target; pressedAt = now;
        return twice;
    }
    public void cancel() { previous = null; pressedAt = 0; }
    public void beforeInput(TuiInputEvent event) {
        if (!(event instanceof PointerEvent pointer)) { cancel(); return; }
        if (pointer.kind() == PointerEvent.Kind.DRAG
            || pointer.kind() == PointerEvent.Kind.MOVE && pointer.button() == PointerEvent.Button.LEFT
            || pointer.kind() == PointerEvent.Kind.PRESS && pointer.button() != PointerEvent.Button.LEFT
            || pointer.kind() == PointerEvent.Kind.SCROLL_UP || pointer.kind() == PointerEvent.Kind.SCROLL_DOWN
            || pointer.kind() == PointerEvent.Kind.SCROLL_LEFT || pointer.kind() == PointerEvent.Kind.SCROLL_RIGHT) cancel();
    }
    public static <T> boolean matches(T previous, long pressedAt, T target, long now, long interval,
                                      BiPredicate<T, T> adjacent) {
        if (interval < 0) throw new IllegalArgumentException("Negative double-click interval");
        long elapsed = now - pressedAt;
        return previous != null && target != null && elapsed >= 0 && elapsed <= interval && adjacent.test(previous, target);
    }
}
