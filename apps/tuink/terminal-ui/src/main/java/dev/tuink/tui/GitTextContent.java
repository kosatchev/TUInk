package dev.tuink.tui;

import dev.tuiframe.memory.RenderMemoryBudget;
import dev.tuiframe.surface.ReadOnlyTextSurface;
import java.util.Arrays;
import java.util.List;

/** One immutable file/side text projection. Chrome and paired-column gaps have no text position. */
final class GitTextContent implements AutoCloseable {
    final int file;
    final boolean parallel, before;
    final DiffContent diff;
    final int[] sources, fromSource;
    final ReadOnlyTextSurface surface;
    private final List<String> separators;
    private boolean closed;

    GitTextContent(DiffContent diff, int file, boolean parallel, boolean before, RenderMemoryBudget budget) {
        this.diff = diff; this.file = file; this.parallel = parallel; this.before = before;
        separators = null;
        int count = 0;
        for (var row : diff.rows()) if (included(row.marker())) count++;
        sources = new int[count]; fromSource = new int[diff.rows().size()]; Arrays.fill(fromSource, -1);
        for (int source = 0, line = 0; source < fromSource.length; source++) if (included(diff.rows().get(source).marker())) {
            sources[line] = source; fromSource[source] = line++;
        }
        surface = new ReadOnlyTextSurface(count, line -> diff.rows().get(sources[line]).text(), budget);
    }
    GitTextContent(List<String> lines, List<String> separators, RenderMemoryBudget budget) {
        diff = null; file = -1; parallel = before = false; sources = fromSource = null;
        this.separators = List.copyOf(separators);
        surface = new ReadOnlyTextSurface(lines.size(), lines::get, budget);
    }
    private boolean included(char marker) {
        return marker == ' ' || marker == '+' && (!parallel || !before) || marker == '-' && (!parallel || before);
    }
    boolean open() { return !closed; }
    int size() { return surface.totalRows(); }
    String text(int line) { return surface.text(line); }
    String separator(int line) { return separators == null ? "\n" : separators.get(line); }
    @Override public void close() { if (!closed) { surface.close(); closed = true; } }
}
