package dev.tuink.render;

import dev.tuink.core.EditorTextLayout;
import dev.tuink.core.TextModel;
import dev.tuink.core.LineText;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuiframe.text.TerminalText;
import dev.tuiframe.text.TerminalTextLayoutCache;
import java.io.IOException;
import java.util.IdentityHashMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Terminal-cell layout bound to one editor model. Paged documents measure visible
 * lines exactly and estimate global scrollbar extents from bounded observations.
 */
public final class TerminalEditorTextLayout implements EditorTextLayout {
    private static final int OWNER_METRIC_UNITS = 8192;
    private static final int MAX_BATCH_LINES = 128;
    private static final long MAX_BATCH_UNITS = 8L * 1024 * 1024;
    private final TextModel model;
    private final TerminalTextLayoutCache cache;
    private final SparseLineGeometry sparse;
    private GeometryRead geometryRead;
    private ViewportBatch viewportBatch;
    private BatchKey batchAttempt;

    public TerminalEditorTextLayout(TextModel model) {
        this.model = Objects.requireNonNull(model, "model");
        this.cache = new TerminalTextLayoutCache(new ModelLineSource(model), true, this::prepareMetrics);
        this.sparse = new SparseLineGeometry(model);
    }

    @Override
    public TextModel model() {
        return model;
    }

    @Override
    public int visualWidth(int line, int tabWidth) {
        return metrics(line, tabWidth).visualWidth();
    }

    @Override
    public int visualColumnAt(int line, int textOffset, int tabWidth) {
        return metrics(line, tabWidth).visualColumnAt(textOffset);
    }

    @Override
    public int textOffsetAtVisualColumn(int line, int visualColumn, int tabWidth, Bias bias) {
        return metrics(line, tabWidth).offsetForVisualColumn(
            visualColumn,
            terminalBias(bias)
        );
    }

    @Override
    public VisualRange visualRange(
        int line,
        int leftVisualColumn,
        int maxVisualWidth,
        int tabWidth
    ) {
        TerminalText.Metrics metrics = metrics(line, tabWidth);
        int left = Math.max(0, leftVisualColumn);
        int start = metrics.offsetForVisualColumn(left, TerminalText.Bias.FLOOR);
        int sourceVisual = metrics.visualColumnAt(start);
        int right = (int) Math.min(Integer.MAX_VALUE, (long) left + Math.max(0, maxVisualWidth));
        int end = metrics.offsetForVisualColumn(right, TerminalText.Bias.CEIL);
        return new VisualRange(start, end, sourceVisual);
    }

    @Override
    public List<Integer> wrapStarts(int line, int width, boolean wrapByWords, int tabWidth) {
        List<Integer> starts = cache.wrapStarts(line, width, wrapByWords, tabWidth);
        if (model.hasPersistentStorage()) sparse.observeWrap(Math.clamp(line, 0, model.lineCount() - 1),
            width, wrapByWords, tabWidth, starts.size());
        return starts;
    }

    @Override
    public int wrappedRowsBefore(
        int lineIndexExclusive,
        int width,
        boolean wrapByWords,
        int tabWidth
    ) {
        return model.hasPersistentStorage() ? sparse.rowsBefore(lineIndexExclusive, width, wrapByWords, tabWidth)
            : cache.wrappedRowsBefore(lineIndexExclusive, width, wrapByWords, tabWidth);
    }

    @Override
    public int totalWrappedRows(int width, boolean wrapByWords, int tabWidth) {
        return model.hasPersistentStorage() ? sparse.totalRows(width, wrapByWords, tabWidth)
            : cache.totalWrappedRows(width, wrapByWords, tabWidth);
    }

    @Override
    public int lineIndexFromWrappedOffset(
        int wrappedOffset,
        int width,
        boolean wrapByWords,
        int tabWidth
    ) {
        return model.hasPersistentStorage() ? sparse.lineAt(wrappedOffset, width, wrapByWords, tabWidth)
            : cache.lineIndexFromWrappedOffset(wrappedOffset, width, wrapByWords, tabWidth);
    }

    @Override
    public int maxVisualLineWidth(int tabWidth) {
        return model.hasPersistentStorage() ? sparse.maxWidth(tabWidth) : cache.maxVisualLineWidth(tabWidth);
    }

    private TerminalText.Metrics metrics(int line, int tabWidth) {
        TerminalText.Metrics metrics = cache.metrics(line, tabWidth);
        if (model.hasPersistentStorage()) sparse.observeWidth(Math.clamp(line, 0, model.lineCount() - 1),
            tabWidth, metrics.visualWidth());
        return metrics;
    }

    private TerminalText.Metrics prepareMetrics(CharSequence text, int tabWidth,
        Supplier<TerminalText.Metrics> calculation) {
        if (!model.hasPersistentStorage() || text.length() <= OWNER_METRIC_UNITS) return calculation.get();
        long epoch = model.contentEpoch(), revision = model.revision();
        if (viewportBatch != null) {
            if (!viewportBatch.key.current(epoch, revision, tabWidth)) viewportBatch = null;
            else {
                Map<CharSequence, TerminalText.Metrics> completed = viewportBatch.completed;
                if (completed != null) {
                    TerminalText.Metrics prepared = completed.get(text);
                    if (prepared != null) {
                        if (geometryRead != null && geometryRead.matches(text, tabWidth, epoch, revision)) geometryRead = null;
                        return prepared;
                    }
                }
            }
        }
        if (geometryRead != null && geometryRead.matches(text, tabWidth, epoch, revision)
            && geometryRead.completed != null) {
            TerminalText.Metrics result = geometryRead.completed;
            geometryRead = null;
            return result;
        }
        geometryRead = new GeometryRead(text, tabWidth, epoch, revision, calculation);
        throw new TextReadPendingException(geometryRead);
    }

    /** Measures only the logical lines needed by this viewport before negotiating its scrollbars. */
    void observeViewport(int topLine, int topWrapSegment, int visibleRows, int width,
        boolean wrapLines, boolean wrapByWords, int tabWidth) {
        if (!model.hasPersistentStorage()) return;
        int line = Math.clamp(topLine, 0, model.lineCount() - 1);
        int firstLine = line;
        BatchKey key = new BatchKey(model.contentEpoch(), model.revision(), firstLine,
            Math.min(MAX_BATCH_LINES, Math.max(0, visibleRows)), Math.max(1, tabWidth));
        if (!key.equals(batchAttempt)) batchAttempt = null;
        if (viewportBatch != null && !viewportBatch.key.current(model.contentEpoch(), model.revision(), Math.max(1, tabWidth)))
            viewportBatch = null;
        if (geometryRead != null && (geometryRead.epoch != model.contentEpoch() || geometryRead.revision != model.revision()))
            geometryRead = null;
        long remaining = Math.max(0, visibleRows);
        try {
            while (line < model.lineCount() && remaining > 0) {
                if (wrapLines) {
                    int count = wrapStarts(line, width, wrapByWords, tabWidth).size();
                    remaining -= Math.max(1, count - (line == topLine ? Math.clamp(topWrapSegment, 0, count - 1) : 0));
                } else {
                    visualWidth(line, tabWidth);
                    remaining--;
                }
                line++;
            }
            // Every visible metric is now owned by the normal bounded cache.
            viewportBatch = null;
        } catch (TextReadPendingException missing) {
            if (wrapLines || key.equals(batchAttempt)) throw missing;
            Map<Integer, TerminalText.Metrics> known = new HashMap<>();
            int end = (int) Math.min(model.lineCount(), (long) firstLine + key.lines);
            GeometryRead suspendedGeometry = geometryRead;
            try {
                for (int candidate = firstLine; candidate < end; candidate++) {
                    if (candidate == line) continue; // Preserve the original pending metric calculation.
                    try { known.put(candidate, cache.metrics(candidate, tabWidth)); }
                    catch (TextReadPendingException otherColdRow) {
                        // Cache-only observation: the one detached batch prepares every
                        // missing row. Its other signals must never start owner work.
                    }
                }
            } finally { geometryRead = suspendedGeometry; }
            // A long unwrapped viewport otherwise requires one owner/worker round trip
            // per cold page and line metric. Prepare this immutable range only once;
            // subsequent misses still pass through the normal admission/retry guard.
            batchAttempt = key;
            viewportBatch = new ViewportBatch(key, model.captureLineSource(), line, missing.work(), Map.copyOf(known));
            throw new TextReadPendingException(viewportBatch);
        }
    }

    private record BatchKey(long epoch, long revision, int firstLine, int lines, int tabWidth) {
        boolean current(long epoch, long revision, int tabWidth) {
            return this.epoch == epoch && this.revision == revision && this.tabWidth == tabWidth;
        }
    }

    private static final class GeometryRead implements PreparedTextRead {
        private final CharSequence text;
        private final int tabWidth;
        private final long epoch, revision;
        private Supplier<TerminalText.Metrics> calculation;
        private volatile TerminalText.Metrics completed;

        GeometryRead(CharSequence text, int tabWidth, long epoch, long revision,
            Supplier<TerminalText.Metrics> calculation) {
            this.text = text; this.tabWidth = tabWidth; this.epoch = epoch; this.revision = revision;
            this.calculation = calculation;
        }

        boolean matches(CharSequence text, int tabWidth, long epoch, long revision) {
            return this.text == text && this.tabWidth == tabWidth && this.epoch == epoch && this.revision == revision;
        }

        @Override public void read(TextReadOperation operation) throws IOException {
            operation.checkCancelled();
            TerminalText.Metrics value = calculation.get();
            operation.checkCancelled();
            calculation = null;
            completed = value;
        }
    }

    private static final class ViewportBatch implements PreparedTextRead {
        private final BatchKey key;
        private final ImmutableLineSource source;
        private final int probeLine;
        private final PreparedTextRead initial;
        private final Map<Integer, TerminalText.Metrics> known;
        // Publication transfers this map to the owner; the worker never mutates it again.
        private volatile Map<CharSequence, TerminalText.Metrics> completed;

        ViewportBatch(BatchKey key, ImmutableLineSource source, int probeLine, PreparedTextRead initial,
            Map<Integer, TerminalText.Metrics> known) {
            this.key = key; this.source = source; this.probeLine = probeLine; this.initial = initial;
            this.known = known;
        }

        @Override public void read(TextReadOperation operation) throws IOException {
            initial.read(operation);
            operation.checkCancelled();
            int[] reads = {0};
            // Short-line pages already prepare neighboring rows efficiently. Do not
            // widen their working set or alter the existing impossible-view guard.
            if (residentLine(probeLine, operation, reads).length() <= OWNER_METRIC_UNITS) {
                completed = new IdentityHashMap<>();
                return;
            }
            Map<CharSequence, TerminalText.Metrics> prepared = new IdentityHashMap<>();
            long units = 0;
            int end = (int) Math.min(source.lineCount(), (long) key.firstLine + key.lines);
            for (int line = key.firstLine; line < end; line++) {
                operation.checkCancelled();
                ImmutableText value = residentLine(line, operation, reads);
                operation.checkCancelled();
                if (units > 0 && units + value.length() > MAX_BATCH_UNITS) break;
                units += value.length();
                if (value.length() <= OWNER_METRIC_UNITS) continue;
                CharSequence text = sequence(value);
                TerminalText.Metrics metrics = known.get(line);
                if (metrics == null) metrics = initial instanceof GeometryRead first
                    && first.matches(text, key.tabWidth, key.epoch, key.revision) ? first.completed
                    : TerminalText.metrics(text, key.tabWidth);
                prepared.put(text, metrics);
            }
            operation.checkCancelled();
            completed = prepared;
        }

        private ImmutableText residentLine(int line, TextReadOperation operation, int[] reads) throws IOException {
            while (true) {
                operation.checkCancelled();
                try { return source.lineText(line); }
                catch (TextReadPendingException missing) {
                    if (++reads[0] > MAX_BATCH_LINES) throw new IOException("Viewport page preparation did not converge");
                    // Use interactive preparation, not streaming readLine: admitting all
                    // visible pages remains mandatory before an editable frame succeeds.
                    missing.work().read(operation);
                }
            }
        }
    }

    private static CharSequence sequence(ImmutableText text) {
        String resident = text.cachedString();
        return resident == null ? text : resident;
    }

    private static TerminalText.Bias terminalBias(Bias bias) {
        return switch (bias == null ? Bias.NEAREST : bias) {
            case FLOOR -> TerminalText.Bias.FLOOR;
            case NEAREST -> TerminalText.Bias.NEAREST;
            case CEIL -> TerminalText.Bias.CEIL;
        };
    }

    private record ModelLineSource(TextModel model) implements TerminalTextLayoutCache.LineSource {
        private ModelLineSource {
            Objects.requireNonNull(model, "model");
        }

        @Override
        public long cacheIdentity() {
            return model.cacheIdentity();
        }

        @Override
        public long revision() {
            return model.revision();
        }

        @Override
        public long contentEpoch() {
            return model.contentEpoch();
        }

        @Override
        public List<TerminalTextLayoutCache.LineChange> changesSince(long revision) {
            List<TextModel.LineChange> changes = model.lineChangesSince(revision);
            return changes == null ? null : changes.stream()
                .map(change -> new TerminalTextLayoutCache.LineChange(
                    change.firstLine(), change.removedLineCount(), change.addedLineCount()
                ))
                .toList();
        }

        @Override
        public int lineCount() {
            return model.lineCount();
        }

        @Override
        public String line(int index) {
            return model.getLine(index);
        }

        @Override public CharSequence lineSequence(int index) {
            LineText text = model.lineText(index);
            if (!model.hasPersistentStorage()) return text;
            var immutable = text.immutableText();
            // Provider imports already own their flat String. Measuring it does
            // not create another copy or traverse persistent blocks per character.
            return sequence(immutable);
        }
        @Override public long lineIdentity(int index) { return model.lineText(index).identity(); }
        @Override public TerminalTextLayoutCache.TextEdit textEdit(int index) {
            LineText.Edit edit = model.lineText(index).edit();
            return edit == null ? null : new TerminalTextLayoutCache.TextEdit(
                edit.sourceIdentity(), edit.start(), edit.removedLength(), edit.insertedLength());
        }
    }
}
