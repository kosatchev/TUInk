package dev.tuink.tui;

import java.nio.file.Path;

/** Window-owned working folder. Dock attachment and visibility do not change its lifetime. */
final class ProjectContext {
    private Path root;
    private long generation;
    Path root() { return root; }
    long generation() { return generation; }
    void open(Path value) { root = value.toAbsolutePath().normalize(); generation++; }
    void close() { root = null; generation++; }
}
