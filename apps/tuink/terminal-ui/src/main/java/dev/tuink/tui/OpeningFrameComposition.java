package dev.tuink.tui;

/** Exact-frame opening view; it deliberately has no editing engine or partial DocumentSnapshot. */
record OpeningFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
                               OpeningPreviewView.Frame content, int rows, int cols, boolean fullRedraw) {}
