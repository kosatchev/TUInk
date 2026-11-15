package dev.tuiframe.widget;

import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerDragPolicy;
import dev.tuiframe.input.PointerEvent;
import java.util.List;
import java.util.Objects;

/**
 * Owner-thread tab reordering with stable caller-owned item identities. Uses the same
 * stationary hold contract as palette, file and text movement; capture delivery belongs to
 * {@link PointerCaptureManager}. The caller adopts viewport updates and drop requests.
 */
public final class TabBarDrag<K> {
    private static final long SCROLL_NANOS = 100_000_000L;
    private K source;
    private List<K> order;
    private Rect bounds;
    private PointerDragPolicy.Gesture hold;
    private Point pointer;
    private int scrollDirection;
    private long nextScrollAt;

    public record Drop<K>(K source, int insertionIndex) {}
    public record Update(TabBar.State state, boolean changed) {}

    public boolean active() { return hold != null; }
    public K source() { return source; }
    public boolean dragging() { return hold != null && hold.dragging(); }

    /** Begin only on an unmodified left press on the tab body, after ordinary activation. */
    public void begin(K source, List<K> order, TabBar.Placement placement, PointerEvent event, long now) {
        cancel();
        Objects.requireNonNull(source, "source");
        var snapshot = List.copyOf(order);
        int sourceIndex = snapshot.indexOf(source);
        if (sourceIndex < 0 || snapshot.size() != placement.itemCount())
            throw new IllegalArgumentException("Source must belong to the placed tab order");
        if (event.kind() != PointerEvent.Kind.PRESS || event.button() != PointerEvent.Button.LEFT
            || !event.modifiers().isEmpty() || !placement.reorderStart(sourceIndex, new Point(event.column(), event.row()))) return;
        this.source = source;
        this.order = snapshot;
        bounds = placement.bounds();
        pointer = new Point(event.column(), event.row());
        hold = PointerDragPolicy.Gesture.begin(event.row(), event.column(), now);
    }

    /** Label/viewport changes are allowed; geometry and item-lifetime changes cancel the gesture. */
    public void synchronize(TabBar.Placement placement, List<K> order) {
        if (active() && (!current(placement) || !this.order.equals(order))) cancel();
    }

    public Drop<K> handle(TabBar.Placement placement, PointerEvent event, long now) {
        if (!active()) return null;
        if (!event.modifiers().isEmpty() || !current(placement)) {
            cancel(); return null;
        }
        if (event.kind() != PointerEvent.Kind.RELEASE
            && !(event.kind() == PointerEvent.Kind.DRAG && event.button() == PointerEvent.Button.LEFT)) return null;
        pointer = new Point(event.column(), event.row());
        hold = hold.move(event.row(), event.column(), now);
        if (event.kind() == PointerEvent.Kind.RELEASE) {
            int insertion = insertionIndex(placement);
            Drop<K> drop = dragging() && insertion >= 0 ? new Drop<>(source, insertion) : null;
            cancel();
            return drop;
        }
        updateScroll(placement, now);
        return null;
    }

    public Update tick(TabBar.Placement placement, long now) {
        if (!active()) return new Update(placement == null ? TabBar.State.initial() : placement.state(), false);
        if (!current(placement)) {
            cancel();
            return new Update(placement == null ? TabBar.State.initial() : placement.state(), true);
        }
        var next = hold.tick(now);
        boolean changed = next != hold;
        hold = next;
        updateScroll(placement, now);
        TabBar.State state = placement.state();
        if (scrollDirection != 0 && now - nextScrollAt >= 0L) {
            state = placement.scrollState(scrollDirection);
            changed |= !state.equals(placement.state());
            nextScrollAt = now + SCROLL_NANOS;
        }
        return new Update(state, changed);
    }

    private void updateScroll(TabBar.Placement placement, long now) {
        int direction = dragging() ? placement.edgeScrollDirection(pointer) : 0;
        if (direction != scrollDirection) {
            scrollDirection = direction;
            nextScrollAt = direction == 0 ? 0L : now + SCROLL_NANOS;
        }
    }

    public int insertionIndex(TabBar.Placement placement) {
        return dragging() && current(placement) ? placement.insertionIndex(pointer) : -1;
    }

    private boolean current(TabBar.Placement placement) {
        return placement != null && placement.reorderable() && bounds.equals(placement.bounds()) && order.size() == placement.itemCount();
    }

    public long nanosUntilWakeup(long now) {
        if (!active()) return -1L;
        long holdDelay = hold.nanosUntilWakeup(now);
        long scrollDelay = scrollDirection == 0 ? -1L : Math.max(0L, nextScrollAt - now);
        return holdDelay < 0 ? scrollDelay : scrollDelay < 0 ? holdDelay : Math.min(holdDelay, scrollDelay);
    }

    public void cancel() {
        source = null; order = null; bounds = null; hold = null; pointer = null;
        scrollDirection = 0; nextScrollAt = 0L;
    }
}
