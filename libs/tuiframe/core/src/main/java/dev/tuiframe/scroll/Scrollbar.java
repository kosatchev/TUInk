package dev.tuiframe.scroll;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.cell.Canvas;
import dev.tuiframe.geometry.Point;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import java.util.Objects;
import java.util.Optional;

/** Exact-frame scrollbar shared by painters and pointer handlers. */
public record Scrollbar(Axis axis, Rect track, int totalItems, int offset, Projection projection) {
    public enum Axis { VERTICAL, HORIZONTAL }

    /**
     * Immutable geometry for one frame. A partial viewport can reserve track
     * cells for unavailable ranges while retaining the common pointer lifecycle.
     * Coordinates are relative to the track; offsets are content item indices.
     */
    public interface Projection {
        int thumbSize();
        int thumbOffset();
        int scrollFromThumbStart(int position);
        default boolean trackEnabled(int position) { return true; }
    }

    private record Linear(int visible, int total, int offset) implements Projection {
        @Override public int thumbSize() { return ScrollInteraction.thumbSize(visible, total); }
        @Override public int thumbOffset() { return ScrollInteraction.thumbOffset(visible, total, offset); }
        @Override public int scrollFromThumbStart(int position) {
            return ScrollInteraction.scrollFromThumbStart(position, visible, total);
        }
    }

    public Scrollbar(Axis axis, Rect track, int totalItems, int offset) {
        this(axis, track, totalItems, offset, null);
    }

    public Scrollbar {
        Objects.requireNonNull(axis, "axis");
        Objects.requireNonNull(track, "track");
        if (axis == Axis.VERTICAL ? track.width() != 1 : track.height() != 1) {
            throw new IllegalArgumentException("scrollbar must occupy a one-cell-wide track");
        }
        if (totalItems < 0) {
            throw new IllegalArgumentException("totalItems must not be negative");
        }
        int visible = axis == Axis.VERTICAL ? track.height() : track.width();
        offset = ScrollInteraction.clampOffset(offset, visible, totalItems);
        if (projection == null) projection = new Linear(visible, totalItems, offset);
        if (projection.thumbSize() < (visible == 0 ? 0 : 1) || projection.thumbSize() > visible
            || projection.thumbOffset() < 0 || projection.thumbOffset() > visible - projection.thumbSize()) {
            throw new IllegalArgumentException("projected thumb must fit its track");
        }
    }

    public static Scrollbar vertical(Rect track, int totalItems, int offset) {
        return new Scrollbar(Axis.VERTICAL, track, totalItems, offset);
    }

    public static Scrollbar horizontal(Rect track, int totalItems, int offset) {
        return new Scrollbar(Axis.HORIZONTAL, track, totalItems, offset);
    }

    /** Captured pointer input must reach its viewport before parent hit testing. */
    public static boolean captures(PointerEvent event, Drag drag) {
        Objects.requireNonNull(event, "event");
        return drag != null && (event.kind() == PointerEvent.Kind.RELEASE
            || event.kind() == PointerEvent.Kind.DRAG && event.button() == PointerEvent.Button.LEFT);
    }

    public int visibleItems() {
        return axis == Axis.VERTICAL ? track.height() : track.width();
    }

    public int thumbOffset() { return projection.thumbOffset(); }
    public int thumbSize() { return projection.thumbSize(); }

    private int start() {
        return axis == Axis.VERTICAL ? track.y() : track.x();
    }

    private int coordinate(Point point) {
        return axis == Axis.VERTICAL ? point.y() : point.x();
    }

    public ScrollInteraction.Hit hit(Point point) {
        Objects.requireNonNull(point, "point");
        if (!track.contains(point)) return ScrollInteraction.Hit.NONE;
        int at = coordinate(point) - start();
        return at >= thumbOffset() && at < thumbOffset() + thumbSize()
            ? ScrollInteraction.Hit.THUMB : ScrollInteraction.Hit.TRACK;
    }

    public Optional<Drag> grab(Point point) {
        if (visibleItems() < 2 || hit(point) != ScrollInteraction.Hit.THUMB) {
            return Optional.empty();
        }
        int thumbStart = start() + thumbOffset();
        return Optional.of(new Drag(axis, coordinate(point) - thumbStart));
    }

    /** A thumb press captures its grab point; a track press scrolls one page. */
    public Optional<Press> press(Point point) {
        ScrollInteraction.Hit hit = hit(point);
        if (hit == ScrollInteraction.Hit.NONE) {
            return Optional.empty();
        }
        if (hit == ScrollInteraction.Hit.THUMB) {
            return Optional.of(new Press(offset, grab(point).orElse(null)));
        }
        int at = coordinate(point) - start();
        int next = projection.trackEnabled(at)
            ? ScrollInteraction.scrollBy(offset, at < thumbOffset() ? -Math.max(1, visibleItems() - 1)
                : Math.max(1, visibleItems() - 1), visibleItems(), totalItems) : offset;
        return Optional.of(new Press(next, null));
    }

    /** Captured dragging also accepts points outside the track. */
    public int drag(Point point, Drag drag) {
        Objects.requireNonNull(point, "point");
        Objects.requireNonNull(drag, "drag");
        if (axis != drag.axis()) {
            throw new IllegalArgumentException("drag belongs to a different scroll axis");
        }
        if (visibleItems() < 2) {
            return offset;
        }
        long requestedStart = (long) coordinate(point) - start() - drag.grabOffset();
        int currentStart = thumbOffset();
        // Several offsets can map to one terminal cell. A stationary pointer
        // must not quantize the viewport to a different offset on first drag.
        if (requestedStart == currentStart) {
            return offset;
        }
        int boundedStart = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, requestedStart));
        return ScrollInteraction.clampOffset(projection.scrollFromThumbStart(boundedStart), visibleItems(), totalItems);
    }

    public void draw(Canvas canvas, ScrollStyle style) {
        Objects.requireNonNull(canvas, "canvas");
        Objects.requireNonNull(style, "style");
        if (visibleItems() == 0 || totalItems == 0) return;
        int mark = canvas.save();
        try {
            if (!canvas.clip(track)) return;
            for (int i = 0; i < visibleItems(); i++) {
                boolean thumb = i >= thumbOffset() && i < thumbOffset() + thumbSize();
                canvas.put(axis == Axis.VERTICAL ? track.x() : track.x() + i,
                    axis == Axis.VERTICAL ? track.y() + i : track.y(),
                    thumb ? UiSymbols.cell('█') : UiSymbols.current() == UiSymbols.ASCII ? "."
                        : UiSymbols.cell(axis == Axis.VERTICAL ? '│' : '─'), thumb ? style.thumb() : style.track());
            }
        } finally {
            canvas.restore(mark);
        }
    }

    /** Retained by the viewport owner across immutable placements. */
    public record Drag(Axis axis, int grabOffset) {
        public Drag {
            Objects.requireNonNull(axis, "axis");
            if (grabOffset < 0) {
                throw new IllegalArgumentException("grabOffset must not be negative");
            }
        }
    }

    public record Press(int offset, Drag drag) { }
}
