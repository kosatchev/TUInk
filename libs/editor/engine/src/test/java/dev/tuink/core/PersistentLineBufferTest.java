package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.StorageOperation;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class PersistentLineBufferTest {
    @Test
    void releasingProviderCachesVisitsSplitSourcesOnlyOnceAndPreservesEditedText() {
        AtomicInteger releases = new AtomicInteger();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 100_000_000; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Cache release must not read text"); }
            @Override public void releaseRebuildableCaches() { releases.incrementAndGet(); }
        };
        var buffer = new PersistentLineBuffer(source);
        for (int line = 1; line <= 100; line++) buffer.insertLine(line * 1000, "edited " + line);
        var captured = buffer.snapshot();
        captured.releaseRebuildableCaches();
        assertEquals(1, releases.get());
        assertEquals(100_000_100, captured.lineCount());
        assertEquals("edited 1", captured.lineText(1000).toString());
    }

    @Test
    void persistentHistoryWeightExcludesProviderCachesWithoutChangingActualHeapEstimate() {
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 100_000_000; }
            @Override public ImmutableText lineText(int line) { throw new AssertionError("Budgeting must not read text"); }
            @Override public long retainedBytes() { return 128L * 1024 * 1024; }
            @Override public long retainedContentBytes() { return 64 * 1024; }
        };
        var buffer = new PersistentLineBuffer(source);
        buffer.insertLine(500, "edit");
        var captured = buffer.snapshot();
        assertTrue(captured.retainedBytes() > 128L * 1024 * 1024);
        assertTrue(captured.retainedContentBytes() < 128L * 1024);
        assertEquals(source.retainedContentBytes(),
            dev.tuink.editor.document.ImmutableLineSources.slice(source, 5, 10).retainedContentBytes());
    }

    @Test
    void retainedEstimateDeduplicatesSplitOriginalSourcesWithoutReadingAnyLines() {
        AtomicInteger reads = new AtomicInteger(), estimates = new AtomicInteger();
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 100_000_000; }
            @Override public ImmutableText lineText(int line) { reads.incrementAndGet(); throw new AssertionError("No text reads"); }
            @Override public long retainedBytes() { estimates.incrementAndGet(); return 1_000_000L; }
        };
        PersistentLineBuffer buffer = new PersistentLineBuffer(source);
        for (int edit = 1; edit <= 100; edit++) buffer.insertLine(edit * 1000, "edit " + edit);
        long bytes = buffer.snapshot().retainedBytes();
        assertTrue(bytes > 1_000_000L && bytes < 1_200_000L, "Split ranges duplicated the original cache weight: " + bytes);
        assertEquals(1, estimates.get());
        assertEquals(0, reads.get());
        assertTrue(new PersistentLineBuffer().snapshot().retainedBytes() > 0L);
        assertEquals(-1L, new PersistentLineBuffer(source(100_000_000, reads)).snapshot().retainedBytes());
        assertEquals(0, reads.get());

        PersistentLineBuffer repeated = new PersistentLineBuffer();
        for (int duplicate = 0; duplicate < 30; duplicate++) {
            ImmutableLineSource version = repeated.snapshot();
            repeated.appendSourceRange(version, 0, version.lineCount());
        }
        assertEquals(1 << 30, repeated.lineCount());
        assertTrue(repeated.snapshot().retainedBytes() < 10_000L,
            "A shared piece subtree must be charged and visited only once");
    }

    @Test
    void hundredMillionOriginalLinesNeedNoPerLineReadsOrObjectsAtCaptureAndSplice() {
        AtomicInteger reads = new AtomicInteger();
        ImmutableLineSource source = source(100_000_000, reads);
        PersistentLineBuffer buffer = new PersistentLineBuffer(source);
        ImmutableLineSource original = buffer.snapshot();
        PersistentLineBuffer fork = buffer.fork();
        fork.insertLine(50_000_000, "inserted");
        ImmutableLineSource inserted = fork.snapshot();
        fork.removeLines(50_000_000, 50_000_001);

        assertEquals(0, reads.get());
        assertEquals(3, inserted.spans().size());
        assertEquals(100_000_001L, inserted.spans().stream().mapToLong(ImmutableLineSource.Span::lineCount).sum());
        assertSame(source, inserted.spans().get(0).source());
        assertSame(source, inserted.spans().get(2).source());
        assertTrue(PersistentLineBuffer.sameContent(original, fork.snapshot()));
        assertEquals(0, reads.get(), "Restored original ranges should compare by shared lineage");
        assertEquals(100_000_001, inserted.lineCount());
        assertEquals("inserted", inserted.lineText(50_000_000).toString());
        assertEquals("L50000000😀", inserted.lineText(50_000_001).toString());
        assertEquals("L50000000😀", original.lineText(50_000_000).toString());
        assertEquals(2, reads.get());
    }

    @Test
    void randomSplicesPreserveEveryRetainedVersion() {
        PersistentLineBuffer buffer = new PersistentLineBuffer();
        List<String> expected = new ArrayList<>(List.of(""));
        List<ImmutableLineSource> retained = new ArrayList<>();
        List<List<String>> values = new ArrayList<>();
        Random random = new Random(77196);
        for (int step = 0; step < 3_000; step++) {
            int index = random.nextInt(expected.size());
            if (step % 4 == 0 || expected.size() == 1) {
                List<LineText> lines = List.of(LineText.of("insert " + step), LineText.of("😀" + step));
                buffer.insertLineTexts(index, lines);
                expected.addAll(index, lines.stream().map(LineText::toString).toList());
            } else if (step % 4 == 1) {
                buffer.setLine(index, "replace " + step);
                expected.set(index, "replace " + step);
            } else {
                int end = Math.min(expected.size(), index + 3);
                if (end - index == expected.size()) end--;
                buffer.removeLines(index, end);
                expected.subList(index, end).clear();
            }
            assertEquals(expected, strings(buffer.snapshot()));
            if (step % 100 == 0) {
                retained.add(buffer.snapshot());
                values.add(List.copyOf(expected));
            }
        }
        for (int index = 0; index < retained.size(); index++)
            assertEquals(values.get(index), strings(retained.get(index)));
    }

    @Test
    void cacheMissesPropagateUntilExplicitWorkerReadAndSnapshotsRemainExact() throws Exception {
        AtomicInteger preparations = new AtomicInteger();
        boolean[] resident = {false};
        ImmutableLineSource source = new ImmutableLineSource() {
            @Override public int lineCount() { return 2; }
            @Override public ImmutableText lineText(int line) {
                Objects.checkIndex(line, 2);
                if (!resident[0]) throw new TextReadPendingException(operation -> {
                    operation.checkCancelled(); preparations.incrementAndGet(); resident[0] = true;
                });
                return ImmutableText.of("original " + line);
            }
        };
        PersistentLineBuffer buffer = new PersistentLineBuffer(source);
        ImmutableLineSource original = buffer.snapshot();
        assertThrows(TextReadPendingException.class, () -> buffer.getLine(1));
        assertEquals(0, preparations.get(), "Owner access must not run storage preparation");
        assertEquals("original 1", original.readLine(1, StorageOperation.untracked()).toString());
        assertEquals(1, preparations.get());
        buffer.setLine(1, "changed");
        assertEquals("original 1", original.lineText(1).toString());
        assertEquals("changed", buffer.getLine(1));
    }

    static ImmutableLineSource source(int count, AtomicInteger reads) {
        return new ImmutableLineSource() {
            @Override public int lineCount() { return count; }
            @Override public ImmutableText lineText(int line) {
                Objects.checkIndex(line, count);
                reads.incrementAndGet();
                return ImmutableText.of("L" + line + "😀");
            }
        };
    }

    private static List<String> strings(ImmutableLineSource source) {
        List<String> values = new ArrayList<>(source.lineCount());
        for (int line = 0; line < source.lineCount(); line++) values.add(source.lineText(line).toString());
        return values;
    }
}
