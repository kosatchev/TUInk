package dev.tuink.tui;

import dev.tuiframe.geometry.Rect;

/** Render input for a live log window, independent of the editing model. */
record LogFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
    LogTailView.Frame content, Rect searchBounds, String searchText,
    int rows, int cols, boolean fullRedraw) {}
