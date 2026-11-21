package dev.tuink.tui;

record DiffFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
    DiffTab.Placement content, int rows, int cols, boolean fullRedraw) {}
