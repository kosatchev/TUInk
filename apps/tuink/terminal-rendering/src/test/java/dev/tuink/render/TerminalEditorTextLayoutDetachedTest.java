package dev.tuink.render;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.EditorState;
import dev.tuink.core.PersistentLineBuffer;
import dev.tuink.core.Position;
import dev.tuink.core.TextModel;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuiframe.text.TerminalText;
import dev.tuiframe.text.TerminalTextLayoutCache;
import java.io.InterruptedIOException;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.ArrayList;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class TerminalEditorTextLayoutDetachedTest {
    private static final TextReadOperation ACTIVE = new TextReadOperation() {
        @Override public void checkCancelled() {}
        @Override public boolean cancelled() { return false; }
    };

    @Test void oneDetachedBatchPreparesTheColdViewportGeometry() throws Exception {
        assertColdViewport(false);
    }

    @Test void coldCursorAdmissionIsFollowedByOneDetachedViewportBatch() throws Exception {
        assertColdViewport(true);
    }

    private void assertColdViewport(boolean includeCursorAdmission) throws Exception {
        Thread owner = Thread.currentThread();
        ImmutableText text = ImmutableText.of("a".repeat(32_768) + "\t中👩‍💻");
        Set<Integer> resident = new HashSet<>();
        Set<Integer> prepared = new HashSet<>();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 100; }
            @Override public ImmutableText lineText(int line) {
                if (!resident.contains(line)) throw new TextReadPendingException(operation -> {
                    assertNotSame(owner, Thread.currentThread(), "Page preparation ran on the owner");
                    operation.checkCancelled(); resident.add(line); prepared.add(line);
                });
                return text;
            }
        };
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);
        EditorState state = new EditorState();
        state.setTopLine(30); state.setCursor(new Position(30, 0));

        if (includeCursorAdmission) {
            var cursorRead = assertThrows(TextReadPendingException.class,
                () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
            assertTrue(prepared.isEmpty());
            runWorker(cursorRead.work(), ACTIVE);
            assertEquals(Set.of(30), prepared, "Cursor clamping admits its endpoint before viewport preparation");
        }
        var viewportRead = assertThrows(TextReadPendingException.class, () -> {
            if (includeCursorAdmission)
                EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4);
            else layout.observeViewport(30, 0, 21, 80, false, false, 4);
        });
        runWorker(viewportRead.work(), ACTIVE);
        var viewport = assertDoesNotThrow(
            () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));

        assertEquals(1, viewport.horizontalScrollbarHeight());
        assertEquals(TerminalText.metrics(text.cachedString(), 4).visualWidth(), layout.maxVisualLineWidth(4));
        assertEquals(text.length(), layout.textOffsetAtVisualColumn(30, Integer.MAX_VALUE, 4,
            dev.tuink.core.EditorTextLayout.Bias.CEIL));
        assertEquals(21, prepared.size(), "The remaining viewport pages should share one worker after cursor admission");
        assertTrue(prepared.stream().allMatch(line -> line >= 30 && line < 51));
        assertEquals(new Position(30, 0), state.getCursor());
        assertEquals(text.toString(), model.getLine(30));
    }

    @Test void aCancelledBatchDoesNotPublishItsCompletedMetricPrefix() throws Exception {
        ImmutableText text = ImmutableText.of("中".repeat(12_000));
        AtomicBoolean cancelled = new AtomicBoolean();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 32; }
            @Override public ImmutableText lineText(int line) {
                if (Thread.currentThread().getName().equals("layout-worker") && line == 1) cancelled.set(true);
                return text;
            }
        };
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);
        EditorState state = new EditorState();
        var pending = assertThrows(TextReadPendingException.class,
            () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        TextReadOperation operation = new TextReadOperation() {
            @Override public void checkCancelled() throws InterruptedIOException {
                if (cancelled.get()) throw new InterruptedIOException("cancelled");
            }
            @Override public boolean cancelled() { return cancelled.get(); }
        };
        assertThrows(InterruptedIOException.class, () -> runWorker(pending.work(), operation));
        // The first standalone geometry receipt may be usable, but an unfinished
        // batch must not make every row appear prepared.
        var retry = assertThrows(TextReadPendingException.class,
            () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        runWorker(retry.work(), ACTIVE);
        assertEquals(24_000, layout.visualWidth(1, 4));
    }

    @Test void aLateGeometryReceiptCannotDescribeANewerEditedRevision() throws Exception {
        ImmutableText text = ImmutableText.of("x".repeat(16_384));
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 1; }
            @Override public ImmutableText lineText(int line) { return text; }
        };
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);
        var old = assertThrows(TextReadPendingException.class, () -> layout.visualWidth(0, 4));
        model.insertText(new Position(0, 0), "中");
        runWorker(old.work(), ACTIVE);

        var current = assertThrows(TextReadPendingException.class, () -> layout.visualWidth(0, 4));
        runWorker(current.work(), ACTIVE);
        assertEquals(16_386, layout.visualWidth(0, 4));
        assertEquals("中" + text, model.getLine(0));
    }

    @Test void editingOneWarmRowKeepsTwentyViewportMetricsAndPreparesOnlyOneReplacement() throws Exception {
        List<ImmutableText> rows = new ArrayList<>();
        for (int row = 0; row < 32; row++) rows.add(ImmutableText.of("R" + row + "a".repeat(16_384)));
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return rows.size(); }
            @Override public ImmutableText lineText(int line) { return rows.get(line); }
        };
        TextModel model = new TextModel(new PersistentLineBuffer(source));
        TerminalEditorTextLayout layout = new TerminalEditorTextLayout(model);
        EditorState state = new EditorState();
        var cold = assertThrows(TextReadPendingException.class,
            () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        runWorker(cold.work(), ACTIVE);
        assertDoesNotThrow(() -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        TerminalTextLayoutCache cache = metricCache(layout);
        List<TerminalText.Metrics> previous = new ArrayList<>();
        IdentityHashMap<TerminalText.Metrics, Boolean> retained = new IdentityHashMap<>();
        for (int row = 0; row < 21; row++) {
            TerminalText.Metrics metrics = cache.metrics(row, 4);
            previous.add(metrics); retained.put(metrics, Boolean.TRUE);
        }

        model.insertText(new Position(10, 0), "X");
        var edited = assertThrows(TextReadPendingException.class,
            () -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        runWorker(edited.work(), ACTIVE);
        Map<?, ?> prepared = completedBatch(edited.work());
        assertEquals(21, prepared.size());
        assertEquals(20, prepared.values().stream().filter(retained::containsKey).count(),
            "The worker must reuse unchanged metrics rather than rebuild the whole viewport");
        assertEquals(1, prepared.values().stream().filter(value -> !retained.containsKey(value)).count(),
            "The initial edited-row calculation is the batch's only new metric value");
        assertDoesNotThrow(() -> EditorLayout.resolve(model, layout, state, 24, 80, 2, 0, false, false, 4));
        for (int row = 0; row < 21; row++) {
            if (row == 10) assertNotSame(previous.get(row), cache.metrics(row, 4));
            else assertSame(previous.get(row), cache.metrics(row, 4));
        }
        assertEquals(rows.get(10).length() + 1, layout.visualWidth(10, 4));
        assertEquals("X" + rows.get(10), model.getLine(10));
    }

    private static TerminalTextLayoutCache metricCache(TerminalEditorTextLayout layout) throws Exception {
        var field = TerminalEditorTextLayout.class.getDeclaredField("cache");
        field.setAccessible(true);
        return (TerminalTextLayoutCache) field.get(layout);
    }

    private static Map<?, ?> completedBatch(PreparedTextRead work) throws Exception {
        var field = work.getClass().getDeclaredField("completed");
        field.setAccessible(true);
        return (Map<?, ?>) field.get(work);
    }

    private static void runWorker(PreparedTextRead work, TextReadOperation operation) throws Exception {
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread worker = new Thread(() -> {
            try { work.read(operation); }
            catch (Throwable error) { failure.set(error); }
        }, "layout-worker");
        worker.start(); worker.join(5_000);
        assertFalse(worker.isAlive(), "Detached geometry did not finish");
        if (failure.get() instanceof Exception exception) throw exception;
        if (failure.get() instanceof Error error) throw error;
    }
}
