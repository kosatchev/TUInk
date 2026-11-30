package dev.tuink.core;

/**
 * Resolved gutter marker for a rendered line.
 * Historical markers use the muted style for saved changes or changes since opening.
 */
public record GutterDiffMarker(GutterDiffFlag flag, boolean historical) {
    public static final GutterDiffMarker NONE = new GutterDiffMarker(GutterDiffFlag.NONE, false);

    public GutterDiffMarker {
        flag = flag == null ? GutterDiffFlag.NONE : flag;
    }
}
