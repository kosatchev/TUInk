package dev.tuink.render;

import dev.tuink.core.TextModel;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Bounded observations for paged text. Visible line geometry remains exact;
 * unseen lines contribute one row until visited. No source text is read here.
 */
final class SparseLineGeometry {
    private static final int MAX_SHAPES = 4;
    private static final int MAX_LINES = 4096;
    private final TextModel model;
    private final Map<Integer, Samples> widths = new LinkedHashMap<>(8, .75f, true);
    private final Map<WrapKey, Samples> wraps = new LinkedHashMap<>(8, .75f, true);
    private long epoch = Long.MIN_VALUE, revision = Long.MIN_VALUE;
    private int lineCount;

    SparseLineGeometry(TextModel model) { this.model = model; }

    void observeWidth(int line, int tabWidth, int width) {
        synchronize();
        samples(widths, Math.max(1, tabWidth)).observe(line, Math.max(0, width));
    }

    int maxWidth(int tabWidth) {
        synchronize();
        Samples samples = widths.get(Math.max(1, tabWidth));
        int result = 0;
        if (samples != null) for (int width : samples.values.values()) result = Math.max(result, width);
        return result;
    }

    void observeWrap(int line, int width, boolean words, int tabWidth, int rows) {
        synchronize();
        samples(wraps, key(width, words, tabWidth)).observe(line, Math.max(1, rows));
    }

    int rowsBefore(int exclusive, int width, boolean words, int tabWidth) {
        synchronize();
        int limit = Math.clamp(exclusive, 0, lineCount);
        long rows = limit;
        Samples samples = wraps.get(key(width, words, tabWidth));
        if (samples != null) for (int count : samples.sorted.headMap(limit, false).values()) rows += count - 1L;
        return saturated(rows);
    }

    int totalRows(int width, boolean words, int tabWidth) {
        return rowsBefore(model.lineCount(), width, words, tabWidth);
    }

    int lineAt(int offset, int width, boolean words, int tabWidth) {
        synchronize();
        long remaining = Math.max(0, offset);
        int previous = 0;
        Samples samples = wraps.get(key(width, words, tabWidth));
        if (samples != null) {
            for (var entry : samples.sorted.entrySet()) {
                int gap = entry.getKey() - previous;
                if (remaining < gap) return previous + (int) remaining;
                remaining -= gap;
                if (remaining < entry.getValue()) return entry.getKey();
                remaining -= entry.getValue();
                previous = entry.getKey() + 1;
            }
        }
        return (int) Math.min(Math.max(0, lineCount - 1), previous + remaining);
    }

    private static int saturated(long value) { return (int) Math.min(Integer.MAX_VALUE, value); }
    private static WrapKey key(int width, boolean words, int tabWidth) {
        return new WrapKey(Math.max(0, width), words, Math.max(1, tabWidth));
    }

    private static <K> Samples samples(Map<K, Samples> shapes, K key) {
        Samples result = shapes.get(key);
        if (result == null) {
            if (shapes.size() == MAX_SHAPES) shapes.remove(shapes.keySet().iterator().next());
            result = new Samples();
            shapes.put(key, result);
        }
        return result;
    }

    private void synchronize() {
        long currentEpoch = model.contentEpoch(), currentRevision = model.revision();
        int currentCount = model.lineCount();
        if (currentEpoch != epoch) {
            widths.clear(); wraps.clear();
        } else if (currentRevision != revision) {
            List<TextModel.LineChange> changes = model.lineChangesSince(revision);
            long count = lineCount;
            if (changes != null) for (var change : changes) {
                if (change.firstLine() + (long) change.removedLineCount() > count) { changes = null; break; }
                count += (long) change.addedLineCount() - change.removedLineCount();
            }
            if (changes == null || count != currentCount) { widths.clear(); wraps.clear(); }
            else {
                for (Samples samples : widths.values()) samples.remap(changes, currentCount);
                for (Samples samples : wraps.values()) samples.remap(changes, currentCount);
            }
        }
        epoch = currentEpoch; revision = currentRevision; lineCount = currentCount;
    }

    private static final class Samples {
        private LinkedHashMap<Integer, Integer> values = new LinkedHashMap<>(16, .75f, true);
        private final TreeMap<Integer, Integer> sorted = new TreeMap<>();

        void observe(int line, int value) {
            values.put(line, value);
            sorted.put(line, value);
            if (values.size() > MAX_LINES) {
                int first = values.keySet().iterator().next();
                values.remove(first); sorted.remove(first);
            }
        }

        void remap(List<TextModel.LineChange> changes, int lineCount) {
            boolean shifts = false;
            for (var change : changes) shifts |= change.addedLineCount() != change.removedLineCount();
            if (!shifts) {
                for (var change : changes) {
                    var affected = sorted.subMap(change.firstLine(), true,
                        change.firstLine() + change.removedLineCount(), false).keySet().iterator();
                    while (affected.hasNext()) {
                        values.remove(affected.next());
                        affected.remove();
                    }
                }
                return;
            }
            LinkedHashMap<Integer, Integer> mapped = new LinkedHashMap<>(16, .75f, true);
            entries: for (var entry : values.entrySet()) {
                int line = entry.getKey();
                for (var change : changes) {
                    if (line < change.firstLine()) continue;
                    if (line < change.firstLine() + (long) change.removedLineCount()) continue entries;
                    line += change.addedLineCount() - change.removedLineCount();
                }
                if (line >= 0 && line < lineCount) mapped.put(line, entry.getValue());
            }
            values = mapped;
            sorted.clear(); sorted.putAll(mapped);
        }
    }

    private record WrapKey(int width, boolean words, int tabWidth) {}
}
