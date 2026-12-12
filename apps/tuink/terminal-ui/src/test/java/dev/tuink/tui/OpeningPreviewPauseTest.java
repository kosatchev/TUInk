package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuiframe.geometry.Rect;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.ByteIndexedLineSource;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogDocumentStorage;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import dev.tuink.editor.storage.log.LogTailReader;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import dev.tuink.tui.command.TuinkCommand;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class OpeningPreviewPauseTest {
    @TempDir Path directory;
    private static final Rect BODY = new Rect(0, 0, 60, 2);

    @ParameterizedTest
    @ValueSource(ints = {0, 1, 2})
    void aCompletePausedSnapshotKeepsItsRowsAndCopyWhenTheTailStartsInsideALine(int headerLines) throws Exception {
        String initial = rows(0, headerLines) + "original-" + "x".repeat(75) + (headerLines == 0 ? "" : "\nlast");
        Path file = Files.writeString(directory.resolve("complete.log"), initial);
        var resource = JvmDocumentStorage.resource(file);
        try (var reader = ((LogDocumentStorage) resource.storage()).openLog(resource,
                 new LogReadOptions(DocumentOpenMode.UTF_8, 6, 64, 64), operation());
             var view = new OpeningPreviewView()) {
            var tail = reader.poll(operation());
            assertTrue(tail.leadingPartial());
            view.logMode();
            view.adoptLive(tail);
            view.adoptReady(prepared(reader));
            frame(view);
            view.navigate(TuinkCommand.CURSOR_UP);
            var frozen = view.available();
            assertTrue(frozen.complete);
            String shown = visible(frame(view));
            Files.writeString(file, "-more\nnew", StandardOpenOption.APPEND);
            var mappings = new AtomicInteger();
            view.adoptReady(guarded(prepared(reader), mappings));
            view.adoptLive(reader.poll(operation()));
            awaitIdle(view);
            assertEquals(shown, visible(frame(view)));
            assertSame(frozen, view.available());
            assertEquals(0, mappings.get(), "a complete snapshot needs no new byte lookup");
            view.selectAll();
            assertEquals(initial, view.selection().selectedText(operation(), 1024));
            assertEquals(Files.size(file), view.searchAvailable().observedBytes);
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            assertTrue(view.following());
            assertTrue(visible(frame(view)).contains("new"));
        }
    }

    @Test void pausedHistoryCanFillAGapWithoutLosingRowsOrShowingNewBytes() throws Exception {
        var tail = new LogFrame(1, 1, 8, 12, 12, List.of("tail"), false, true, false,
            LogFrame.Change.INITIAL, List.of(8L), "UTF-8");
        try (var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptLive(tail);
            view.adopt(AvailableTextTest.preview(List.of("a", "b"), List.of("tail"), 4, 12, List.of(8L)));
            view.pause();
            var pinned = view.available();
            assertTrue(pinned.gap);
            view.adopt(AvailableTextTest.preview(List.of("a", "b", "ccc", "tail", "new"),
                List.of("new"), 16, 16, List.of(13L)));
            assertSame(pinned, view.available());
            view.adoptReady(AvailableTextTest.ready(List.of("a"), 2, 12, false, 1));
            assertSame(pinned, view.available());
            view.adoptReady(memory(List.of("a", "b", "ccc", "tail"), 12));
            assertTrue(view.available().complete);
            view.selectAll();
            assertEquals("a\nb\nccc\ntail", view.selection().selectedText(operation(), 128));
        }
    }

    @Test void documentStartAdoptsTheLatestSnapshotOnceAndThenStaysPaused() throws Exception {
        Path file = Files.writeString(directory.resolve("home.log"), "first\nsecond");
        var resource = JvmDocumentStorage.resource(file);
        try (var reader = ((LogDocumentStorage) resource.storage()).openLog(resource, LogReadOptions.DEFAULT, operation());
             var view = new OpeningPreviewView()) {
            view.logMode();
            view.adoptLive(reader.poll(operation()));
            view.adoptReady(prepared(reader));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            for (String line : List.of("third", "fourth")) {
                var previous = view.available();
                String original = Files.readString(file);
                Files.writeString(file, "\n" + line, StandardOpenOption.APPEND);
                view.adoptLive(reader.poll(operation()));
                view.adoptReady(prepared(reader));
                awaitIdle(view);
                assertFalse(view.following());
                assertSame(previous, view.available());
                view.selectAll();
                assertEquals(original, view.selection().selectedText(operation(), 1024));
                view.clearSelection();
                assertEquals(Files.size(file), view.searchAvailable().observedBytes);
                view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
                assertEquals(0, view.first());
                assertEquals(Files.size(file), view.available().observedBytes);
                assertTrue(view.available().complete);
            }
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            assertTrue(view.following());
            assertTrue(visible(frame(view)).contains("fourth"));
        }
    }

    private static void awaitIdle(OpeningPreviewView view) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (view.busy()) {
            view.collect();
            assertTrue(System.nanoTime() < deadline, "preview work must finish");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }

    @Test void pausedTailRemainsAtItsOriginalBytesWhenHistoryCatchesUpBeyondIt() throws Exception {
        String initial = rows(0, 30);
        Path file = Files.writeString(directory.resolve("growing.log"), initial);
        var resource = JvmDocumentStorage.resource(file);
        try (var reader = ((LogDocumentStorage) resource.storage()).openLog(resource,
                 new LogReadOptions(DocumentOpenMode.UTF_8, 6, 4096, 4096), operation());
             var view = new OpeningPreviewView()) {
            var oldTail = reader.poll(operation());
            var oldReady = prepared(reader);
            var prefix = new DocumentReadyRange(ImmutableLineSources.slice(oldReady.source(), 0, 2),
                rows(0, 2).length(), initial.length(), "UTF-8", oldReady.generation(), oldReady.decoderRevision(), false);
            view.logMode(); view.adoptReady(prefix); view.adoptLive(oldTail);
            frame(view);
            view.navigate(TuinkCommand.CURSOR_UP);
            String frozenVisible = visible(frame(view));
            assertTrue(view.available().isTail(view.first()), "the viewport is inside the frozen tail");
            assertTrue(frozenVisible.contains("old-"));

            Files.writeString(file, rows(30, 130), StandardOpenOption.APPEND);
            var newestTail = reader.poll(operation());
            assertTrue(newestTail.endByteOffset() > oldTail.endByteOffset());
            view.adoptLive(newestTail);
            AtomicInteger mappings = new AtomicInteger();
            var newerReady = guarded(prepared(reader), mappings);
            var frozenAvailable = view.available();
            view.adoptReady(newerReady);
            assertSame(frozenAvailable, view.available(), "pending byte lookup cannot replace the paused viewport");
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            do {
                view.collect(); view.prepare(BODY);
                assertTrue(System.nanoTime() < deadline, "paused history lookup must finish");
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            } while (view.busy());
            assertEquals(frozenVisible, visible(frame(view)));
            assertEquals(oldTail.observedBytes(), view.available().observedBytes);
            assertEquals(newestTail.observedBytes(), view.searchAvailable().observedBytes,
                "search continues to receive the actual latest history independently");
            assertTrue(view.searchAvailable().count() > view.available().count());
            assertTrue(mappings.get() >= 2, "byte mapping and line start are resolved on the worker");
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            assertTrue(view.following());
            assertEquals(newestTail.observedBytes(), view.available().observedBytes);
            assertTrue(visible(frame(view)).contains("old-0129"));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertFalse(view.following());
            assertEquals(0, view.first());
            assertTrue(visible(frame(view)).contains("old-0000"));
        }
    }

    @Test void clippedFrozenTailLeavesItsUnavailablePhysicalLineFragmentAsAGap() throws Exception {
        Path file = Files.writeString(directory.resolve("clipped.log"), "header\n" + "x".repeat(160) + "\nlast");
        var resource = JvmDocumentStorage.resource(file);
        try (var reader = ((LogDocumentStorage) resource.storage()).openLog(resource,
                 new LogReadOptions(DocumentOpenMode.UTF_8, 5, 64, 64), operation());
             var paused = new PausedLogPrefix()) {
            var frozen = reader.poll(operation());
            assertTrue(frozen.leadingPartial());
            Files.writeString(file, "\n" + rows(0, 30), StandardOpenOption.APPEND);
            var ready = guarded(prepared(reader), new AtomicInteger());
            assertNull(paused.resolve(ready, frozen));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (paused.busy()) {
                paused.collect();
                assertTrue(System.nanoTime() < deadline);
                LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
            }
            var capped = paused.resolve(ready, frozen);
            assertNotNull(capped);
            assertEquals(7, capped.readyBytes());
            assertEquals(1, capped.source().lineCount());
            var text = AvailableText.capture(null, capped, frozen);
            assertTrue(text.gap);
            assertEquals(frozen.observedBytes(), text.observedBytes);
            assertSame(capped, paused.resolve(ready, frozen), "a frozen tail reuses its resolved cap");
        }
    }

    @Test void closingSearchRetainsItsDisplayedProjectionUntilExplicitHistoryNavigation() throws Exception {
        try (var view = new OpeningPreviewView()) {
            view.logMode(); view.pause();
            view.adoptReady(memory(List.of("original"), 8));
            var captured = AvailableText.capture(null, memory(List.of("captured-result"), 16), null);
            view.displaySearchProjection(captured);
            assertEquals("captured-result", visible(frame(view)));
            view.finishSearch();
            view.displaySearchProjection(null);
            view.adoptReady(memory(List.of("newest-history"), 15));
            assertSame(captured, view.available());
            assertEquals("captured-result", visible(frame(view)));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertEquals("newest-history", visible(frame(view)));
            view.displaySearchProjection(captured);
            view.finishSearch();
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            assertTrue(view.following());
            assertEquals("newest-history", visible(frame(view)));
        }
    }

    @Test void aPausedPrefixKeepsItsOldSnapshotAcrossRotationWhileSearchReceivesTheNewGeneration() throws Exception {
        pausedPrefixSurvivesReplacement(2, "UTF-8");
    }

    @Test void aPausedPrefixKeepsItsOldSnapshotAcrossAKnownCodecChangeWhileSearchReceivesTheNewDecode() throws Exception {
        pausedPrefixSurvivesReplacement(1, "windows-1251");
    }

    private static void pausedPrefixSurvivesReplacement(long generation, String encoding) throws Exception {
        try (var view = new OpeningPreviewView(); var cap = new PausedLogPrefix()) {
            var oldTail = new LogFrame(1, 1, 80, 100, 100, List.of("old-tail"), false, false,
                false, LogFrame.Change.INITIAL, List.of(80L), "UTF-8");
            view.logMode();
            view.adoptReady(memory(List.of("old-head", "old-prefix", "old-tail"), 100));
            view.adoptLive(oldTail);
            frame(view);
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            var frozen = view.available();
            String shown = visible(frame(view));
            assertFalse(view.following());
            assertFalse(frozen.isTail(view.first()), "the paused viewport must be in the prefix, not the tail");
            assertTrue(shown.contains("old-head"));
            assertTrue(shown.contains("old-prefix"));

            var mappings = new AtomicInteger();
            var newer = noMappingMemory(List.of("new-head", "new-prefix", "new-extra", "new-tail"),
                200, generation, encoding, mappings);
            var newestTail = new LogFrame(generation, 2, 180, 200, 200, List.of("new-tail"), false, false,
                false, generation == 1 ? LogFrame.Change.APPEND : LogFrame.Change.ROTATED, List.of(180L), encoding);
            assertNull(cap.resolve(newer, oldTail));
            assertFalse(cap.busy(), "incompatible history must not schedule byte mapping into a frozen frame");

            view.adoptLive(newestTail);
            view.adoptReady(newer);
            assertSame(frozen, view.available(), "a paused prefix must not be replaced or dropped on decoder/generation change");
            assertEquals(shown, visible(frame(view)));
            assertEquals(0, view.first());
            assertEquals(generation, view.searchAvailable().generation);
            assertEquals(encoding, view.searchAvailable().encoding);
            assertEquals(200, view.searchAvailable().observedBytes);
            assertTrue(view.searchAvailable().count() > frozen.count(), "the searchable latest history keeps growing");
            assertEquals("new-head", view.searchAvailable().prefix.readLine(0, operation()).toString());
            assertEquals(0, mappings.get());

            view.navigate(TuinkCommand.CURSOR_DOCUMENT_START);
            assertNotSame(frozen, view.available(), "explicit Home releases the old snapshot");
            assertEquals(generation, view.available().generation);
            assertEquals(encoding, view.available().encoding);
            assertTrue(visible(frame(view)).contains("new-head"));
            view.navigate(TuinkCommand.CURSOR_DOCUMENT_END);
            assertTrue(view.following());
            assertTrue(visible(frame(view)).contains("new-tail"));
            assertEquals(0, mappings.get());
        }
    }

    private static DocumentReadyRange noMappingMemory(List<String> rows, long bytes, long generation,
        String encoding, AtomicInteger mappings) {
        var memory = ImmutableLineSources.fromStringBacked(rows);
        ByteIndexedLineSource source = new ByteIndexedLineSource() {
            @Override public int lineCount() { return memory.lineCount(); }
            @Override public ImmutableText lineText(int line) { return memory.lineText(line); }
            @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
                return memory.readLine(line, operation);
            }
            @Override public long utf16Length() { return memory.utf16Length(); }
            @Override public TextPosition positionAtByteOffset(long at, TextReadOperation operation) {
                mappings.incrementAndGet();
                throw new AssertionError("Incompatible paused history attempted byte mapping");
            }
            @Override public long lineStartByteOffset(int line, TextReadOperation operation) {
                mappings.incrementAndGet();
                throw new AssertionError("Incompatible paused history attempted byte mapping");
            }
        };
        return new DocumentReadyRange(source, bytes, bytes, encoding, generation, 1, true);
    }

    private static DocumentReadyRange memory(List<String> rows, long bytes) {
        return new DocumentReadyRange(ImmutableLineSources.fromStringBacked(rows), bytes, bytes, "UTF-8", 1, 1, true);
    }
    private static StorageOperation operation() { return StorageOperation.untracked(); }
    private static DocumentReadyRange prepared(LogTailReader reader) throws IOException {
        var context = new DocumentOpenContext(ResourceMode.MEMORY, operation(), true);
        try (var frozen = reader.freeze(context.operation())) {
            frozen.prepare(DocumentOpenMode.UTF_8, context);
            return assertInstanceOf(DocumentReadyRange.class, context.readyRange());
        }
    }
    private static DocumentReadyRange guarded(DocumentReadyRange range, AtomicInteger mappings) {
        var source = assertInstanceOf(ByteIndexedLineSource.class, range.source());
        Thread owner = Thread.currentThread();
        ByteIndexedLineSource guarded = new ByteIndexedLineSource() {
            private void workerOnly() { assertNotSame(owner, Thread.currentThread()); mappings.incrementAndGet(); }
            @Override public TextPosition positionAtByteOffset(long at, TextReadOperation op) throws IOException {
                workerOnly(); return source.positionAtByteOffset(at, op);
            }
            @Override public long lineStartByteOffset(int line, TextReadOperation op) throws IOException {
                workerOnly(); return source.lineStartByteOffset(line, op);
            }
            @Override public int lineCount() { return source.lineCount(); }
            @Override public ImmutableText lineText(int line) { return source.lineText(line); }
            @Override public ImmutableText readLine(int line, TextReadOperation op) throws IOException {
                return source.readLine(line, op);
            }
            @Override public Object contentIdentity() { return source.contentIdentity(); }
            @Override public long utf16Length() { return source.utf16Length(); }
            @Override public List<ImmutableLineSource.Span> spans() { return source.spans(); }
        };
        return new DocumentReadyRange(guarded, range.readyBytes(), range.observedBytes(), range.encodingName(),
            range.generation(), range.decoderRevision(), range.complete(), range.lastLineStartByteOffset());
    }
    private static String rows(int start, int end) {
        var result = new StringBuilder();
        for (int row = start; row < end; row++) result.append(String.format("old-%04d\n", row));
        return result.toString();
    }
    private static OpeningPreviewView.Frame frame(OpeningPreviewView view) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (true) {
            view.collect(); var frame = view.prepare(BODY);
            if (frame.rows().stream().allMatch(row -> frame.available().isGap(row.index()) || row.text() != null)) return frame;
            assertTrue(System.nanoTime() < deadline, "visible pages must become available");
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
    }
    private static String visible(OpeningPreviewView.Frame frame) {
        var result = new StringBuilder();
        for (var row : frame.rows()) for (var glyph : row.visible().glyphs()) result.append(glyph.display());
        return result.toString();
    }
}
