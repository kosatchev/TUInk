package dev.tuink.tui;

record GitFrameComposition(FrameComposition.Surface surface, FrameComposition.Layers layers,
    GitTextTab.Placement content, int rows, int cols, boolean fullRedraw) {}
