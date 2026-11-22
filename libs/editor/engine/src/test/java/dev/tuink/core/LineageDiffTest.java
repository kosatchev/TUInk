package dev.tuink.core;

import dev.tuink.editor.diff.LineageDiff;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.editor.diff.LineDiff;
import dev.tuink.editor.diff.LineEdit;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.StorageOperation;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LineageDiffTest {
    private static final LineDiff SMALL_DIFF = (before, after, algorithm, work) -> before.equals(after) ? List.of()
        : List.of(new LineEdit(0, before.size(), 0, after.size()));

    @Test
    void sharedHundredMillionLineRangesCompareOnlyTheChangedLine() throws Exception {
        VirtualText original = new VirtualText();
        PersistentLineBuffer edited = new PersistentLineBuffer(original);
        edited.setLine(2, "edited");
        edited.insertLine(5, "inserted");
        edited.removeLines(10, 11);

        List<LineEdit> changes = LineageDiff.compute(original, edited.snapshot(), SMALL_DIFF,
            LineDiff.Algorithm.MYERS, 1000, StorageOperation.untracked());

        assertEquals(List.of(new LineEdit(2, 3, 2, 3), new LineEdit(5, 5, 5, 6), new LineEdit(9, 10, 10, 10)), changes);
        assertEquals(1, original.workerReads.get());
    }

    @Test
    void aRestoredEqualLineDoesNotKeepAChangeMarker() throws Exception {
        VirtualText original = new VirtualText();
        PersistentLineBuffer restored = new PersistentLineBuffer(original);
        restored.setLine(40_000_000, "row-40000000");
        assertEquals(List.of(), LineageDiff.compute(original, restored.snapshot(), SMALL_DIFF,
            LineDiff.Algorithm.MYERS, 1000, StorageOperation.untracked()));
        assertEquals(1, original.workerReads.get());
    }

    @Test
    void unrelatedHugeVersionsRespectTheComparisonBudgetWithoutReadingThem() throws Exception {
        VirtualText before = new VirtualText(), after = new VirtualText();
        assertEquals(List.of(new LineEdit(0, before.lineCount(), 0, after.lineCount())),
            LineageDiff.compute(before, after, SMALL_DIFF, LineDiff.Algorithm.MYERS, 100, StorageOperation.untracked()));
        assertEquals(0, before.workerReads.get() + after.workerReads.get());
    }

    @Test
    void hugeDocumentMarkersArePreparedOffOwnerAndPublishedOnlyForTheCurrentRoot() throws Exception {
        VirtualText original = new VirtualText();
        TextModel model = new TextModel(new PersistentLineBuffer(original));
        EditorState state = new EditorState();
        AtomicLong now = new AtomicLong(1_000_000_000);
        EditorEngine engine = new EditorEngine(model, state, new LogicalEditorTextLayout(model),
            new EditorClipboard(), SMALL_DIFF, now::get);
        original.resident = 40_000_000;
        state.setCursor(new Position(original.resident, 0));
        engine.insertInput("Z");
        original.resident = -1;
        assertFalse(engine.refreshGutterDiffIfDue());
        assertNotNull(engine.pendingGutterDiffWork());
        assertEquals(0, original.workerReads.get());
        engine.pendingGutterDiffWork().read(StorageOperation.untracked());
        assertTrue(engine.refreshGutterDiffIfDue());
        assertNull(engine.pendingGutterDiffWork());
        assertEquals(new GutterDiffMarker(GutterDiffFlag.MODIFIED, false), engine.gutterDiffMarkerForLine(40_000_000));
        assertEquals(GutterDiffMarker.NONE, engine.gutterDiffMarkerForLine(80_000_000));

        assertTrue(engine.undo());
        now.addAndGet(2_000_000_000);
        engine.refreshGutterDiffIfDue();
        assertNotNull(engine.pendingGutterDiffWork());
        engine.pendingGutterDiffWork().read(StorageOperation.untracked());
        assertTrue(engine.refreshGutterDiffIfDue());
        assertEquals(GutterDiffMarker.NONE, engine.gutterDiffMarkerForLine(40_000_000));
        assertTrue(original.workerReads.get() < 10);
    }

    private static final class VirtualText implements ImmutableLineSource {
        final AtomicInteger workerReads = new AtomicInteger();
        int resident = -1;
        @Override public int lineCount() { return 100_000_000; }
        @Override public ImmutableText lineText(int line) {
            if (line != 0 && line != resident) throw new AssertionError("Owner requested nonresident text: " + line);
            return ImmutableText.of("row-" + line);
        }
        @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws java.io.IOException {
            operation.checkCancelled(); workerReads.incrementAndGet();
            return ImmutableText.of("row-" + line);
        }
    }
}
