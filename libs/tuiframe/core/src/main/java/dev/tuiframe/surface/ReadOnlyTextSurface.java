package dev.tuiframe.surface;

import dev.tuiframe.cell.Canvas;
import dev.tuiframe.memory.RenderMemoryBudget;
import dev.tuiframe.render.PreparedRowCache;
import dev.tuiframe.render.PreparedRowPainter;
import dev.tuiframe.render.PreparedStyledRow;
import dev.tuiframe.style.CellStyle;
import dev.tuiframe.text.TerminalText;
import dev.tuiframe.text.TerminalTextLayoutCache;
import dev.tuiframe.surface.TextSurfaceContent;
import dev.tuiframe.surface.TextSurfaceGeometry;
import dev.tuiframe.surface.TextSurfaceInteraction;
import java.util.List;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;

/** Immutable, unwrapped text projection. Positions address source text, never gutters or decorations. */
public final class ReadOnlyTextSurface implements TextSurfaceGeometry<ReadOnlyTextSurface.Position>,
        TextSurfaceContent<ReadOnlyTextSurface.Position>, AutoCloseable {
    public record Position(int line, int offset) implements Comparable<Position> {
        @Override public int compareTo(Position other) {
            int result = Integer.compare(line, other.line);
            return result == 0 ? Integer.compare(offset, other.offset) : result;
        }
    }
    private static final AtomicLong IDENTITIES = new AtomicLong();
    private final long identity = IDENTITIES.incrementAndGet();
    private final int count;
    private final TerminalTextLayoutCache cache;
    private final PreparedRowCache rows;
    private final RenderMemoryBudget.Tracked budget;
    private IntFunction<String> text;
    private int tabWidth = 4, columns = -1;
    private final Map<CellStyle, Long> styles = new HashMap<>();
    private long styleRevision;

    public ReadOnlyTextSurface(int count, IntFunction<String> text, RenderMemoryBudget budget) {
        if (count < 0) throw new IllegalArgumentException("Negative line count");
        this.count = count; this.text = Objects.requireNonNull(text);
        this.budget = RenderMemoryBudget.tracked(budget);
        cache = new TerminalTextLayoutCache(new TerminalTextLayoutCache.LineSource() {
            @Override public long cacheIdentity() { return identity; }
            @Override public long revision() { return identity; }
            @Override public long contentEpoch() { return identity; }
            @Override public int lineCount() { return count; }
            @Override public String line(int index) { return ReadOnlyTextSurface.this.text(index); }
            @Override public long lineIdentity(int index) { return index + 1L; }
        }, new TerminalTextLayoutCache.MetricsLimits(256, 8L << 20), this.budget);
        rows = new PreparedRowCache(this.budget, 256, 4L << 20);
    }
    public String text(int line) { return text.apply(line); }
    public int tabWidth() { return tabWidth; }
    public void tabWidth(int value) {
        int next = Math.max(1, value);
        if (next == tabWidth) return;
        tabWidth = next; columns = -1; cache.clear(); rows.clear();
    }
    public long retainedBytes() { return budget.usedBytes(); }
    public long metricsBuilds() { return cache.admittedMetricsBuilds(); }
    public long preparedHits() { return rows.hits(); }
    @Override public int totalRows() { return count; }
    @Override public int totalColumns() {
        if (columns < 0) {
            int width = 0;
            // Measure without retaining indexes for offscreen rows.
            for (int line = 0; line < count; line++) width = Math.max(width, TerminalText.streamingGeometry(text(line), tabWidth).visualWidth());
            columns = width;
        }
        return columns;
    }
    @Override public int rowWidth(int row) {
        try (var handle = acquire(row)) { return geometry(row, handle).visualWidth(); }
    }
    @Override public TextSurfaceInteraction.Visual visualPosition(Position position) {
        Position safe = boundary(position, false);
        return new TextSurfaceInteraction.Visual(safe.line(), columnAt(safe.line(), safe.offset()));
    }
    @Override public Position positionAt(TextSurfaceInteraction.Visual visual) {
        int line = Math.clamp(visual.row(), 0, Math.max(0, count - 1));
        if (count == 0) return new Position(0, 0);
        try (var handle = acquire(line)) {
            return new Position(line, geometry(line, handle).offsetForVisualColumn(Math.max(0, visual.column()), TerminalText.Bias.FLOOR));
        }
    }
    @Override public TextSurfaceInteraction.Visual normalize(TextSurfaceInteraction.Visual visual) {
        return visualPosition(positionAt(visual));
    }
    @Override public int previousColumn(int row, int column) {
        try (var handle = acquire(row)) {
            var geometry = geometry(row, handle);
            int offset = geometry.offsetForVisualColumn(column, TerminalText.Bias.CEIL);
            return geometry.visualColumnAt(geometry.previousBoundary(offset));
        }
    }
    @Override public int nextColumn(int row, int column) {
        try (var handle = acquire(row)) {
            var geometry = geometry(row, handle);
            int offset = geometry.offsetForVisualColumn(column, TerminalText.Bias.FLOOR);
            return geometry.visualColumnAt(geometry.nextBoundary(offset));
        }
    }
    @Override public Position boundary(Position position, boolean ceil) {
        if (count == 0) return new Position(0, 0);
        int line = Math.clamp(position.line(), 0, count - 1);
        try (var handle = acquire(line)) {
            var geometry = geometry(line, handle);
            int offset = Math.clamp(position.offset(), 0, text(line).length());
            return new Position(line, ceil ? geometry.ceilBoundary(offset) : geometry.floorBoundary(offset));
        }
    }
    public int columnAt(int row, int offset) {
        try (var handle = acquire(row)) { return geometry(row, handle).visualColumnAt(offset); }
    }
    public Atom<Position> wordAt(Position position) {
        if (count == 0) return new Atom<>(new Position(0, 0), new Position(0, 0));
        int line = Math.clamp(position.line(), 0, count - 1);
        try (var handle = acquire(line)) {
            var word = TerminalText.wordAt(geometry(line, handle), position.offset());
            return new Atom<>(new Position(line, word.start()), new Position(line, word.end()));
        }
    }
    private TerminalTextLayoutCache.MetricsHandle acquire(int row) { return cache.acquireMetrics(row, tabWidth); }
    private TerminalText.Geometry geometry(int row, TerminalTextLayoutCache.MetricsHandle handle) {
        return handle == null ? TerminalText.streamingGeometry(count == 0 ? "" : text(row), tabWidth) : handle.metrics();
    }

    /** Prepared visible slices share the same admitted metrics used by hit testing and navigation. */
    public void paint(Canvas canvas, int line, int y, int x, int width, int hidden, CellStyle base,
                      PreparedRowPainter.Overlay overlay) {
        paint(canvas, line, y, x, width, hidden, base, overlay, -1);
    }
    public void paint(Canvas canvas, int line, int y, int x, int width, int hidden, CellStyle base,
                      PreparedRowPainter.Overlay overlay, int cursorColumn) {
        if (width <= 0) return;
        try (var handle = acquire(line)) {
            var metricsForColumn = cursorColumn < 0 ? null : geometry(line, handle);
            int candidate = metricsForColumn == null || cursorColumn >= metricsForColumn.visualWidth() ? -1
                : metricsForColumn.offsetForVisualColumn(cursorColumn, TerminalText.Bias.FLOOR);
            int columnOffset = candidate >= 0 && !Character.isWhitespace(text(line).charAt(candidate)) ? candidate : -1;
            PreparedRowPainter.Overlay decorated = columnOffset < 0 ? overlay : (a, b, style) -> {
                var emphasized = a <= columnOffset && b > columnOffset ? dev.tuiframe.render.TextColumn.style(style) : style;
                return overlay == null ? emphasized : overlay.resolve(a, b, emphasized);
            };
            if (handle == null) {
                PreparedRowPainter.paintStreaming(canvas, text(line), tabWidth, 0, base, y, x, width, hidden,
                    decorated, false, false, null);
                return;
            }
            var metrics = handle.metrics();
            int from = metrics.offsetForVisualColumn(hidden, TerminalText.Bias.FLOOR);
            int to = metrics.offsetForVisualColumn((int) Math.min(Integer.MAX_VALUE, (long) hidden + width), TerminalText.Bias.CEIL);
            int start = metrics.visualColumnAt(from);
            if (styles.size() >= 64 && !styles.containsKey(base)) { rows.clear(); styles.clear(); }
            long styleKey = styles.computeIfAbsent(base, ignored -> ++styleRevision);
            var key = new PreparedStyledRow.Key(identity, identity, identity, styleKey, line,
                from, to - from, tabWidth, start % tabWidth);
            PreparedRowPainter.Overlay local = decorated == null ? null : (a, b, style) -> decorated.resolve(a + from, b + from, style);
            try (var prepared = rows.acquire(key, handle, from, to, base, List.of())) {
                if (prepared == null) PreparedRowPainter.paintGeometry(canvas, metrics.view(from, to), base,
                    y, x, width, hidden - start, local);
                else PreparedRowPainter.paint(canvas, prepared.row(), y, x, width, hidden - start, local, false, false, null);
            }
        }
    }
    @Override public void close() { rows.close(); cache.close(); styles.clear(); text = null; }
}
