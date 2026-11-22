package dev.tuiframe.screen;

import dev.tuiframe.geometry.Point;
import java.util.Objects;

/** Desired zero-based cursor position and visibility for a completed frame. */
public record ScreenCursor(Point position, boolean visible, boolean cellInverted) {
    public ScreenCursor(Point position, boolean visible) { this(position, visible, false); }
    public ScreenCursor {
        Objects.requireNonNull(position, "position");
    }

    public static ScreenCursor visibleAt(Point position) {
        return new ScreenCursor(position, true);
    }

    public static ScreenCursor hidden() {
        return new ScreenCursor(Point.ORIGIN, false);
    }
}
