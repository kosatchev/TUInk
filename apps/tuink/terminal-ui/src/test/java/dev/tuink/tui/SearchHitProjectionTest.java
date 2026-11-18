package dev.tuink.tui;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.ByteIndexedLineSource;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentReadyRange;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogDocumentStorage;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import dev.tuink.editor.storage.log.LogTailReader;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SearchHitProjectionTest {
    @TempDir Path directory;

    @Test void clippedPreviewPrefixHitsAreRevalidatedAgainstTheCompleteLogicalLine() throws Exception {
        try (var snapshots = new Snapshots(directory.resolve("clipped-prefix.log"), "needlessly\nlast")) {
            var preview = new DocumentOpenPreview(List.of("needle"), List.of("last"), true, true, "UTF-8", false,
                Files.size(snapshots.file), false, false, 6, List.of(11L));
            var captured = AvailableText.capture(preview, null, null);
            var current = AvailableText.capture(preview, snapshots.range(), null);
            assertFalse(captured.complete);
            var hit = new PartialSearchController.Hit(false, 0, 0, 6);
            for (var options : List.of(new SearchOptions(false, SearchOptions.MatchMode.REGEX),
                    new SearchOptions(false, SearchOptions.MatchMode.SUBSTRING, true), SearchOptions.DEFAULT)) {
                String query = options.matchMode() == SearchOptions.MatchMode.REGEX ? "needle$" : "needle";
                try (var projection = new SearchHitProjection()) {
                    assertSame(captured, projection.resolve(current, captured, hit, query, options).text());
                    assertTrue(projection.busy(), "A clipped prefix must be checked on the detached worker");
                    var mapped = completed(projection, current, captured, hit, query, options);
                    assertSame(options == SearchOptions.DEFAULT ? current : captured, mapped.text());
                    assertEquals("needle", selectedText(mapped));
                }
            }
        }
    }

    @Test void aJoinedPreviewHitKeepsItsCoordinatesWhenTheIndexedPrefixArrives() throws Exception {
        try (var snapshots = new Snapshots(directory.resolve("overlap.log"), "0123🙂needle");
             var projection = new SearchHitProjection()) {
            var preview = new DocumentOpenPreview(List.of("0123🙂"), List.of("🙂needle"), true, true,
                "UTF-8", false, Files.size(snapshots.file), false, false, 8, List.of(4L));
            var captured = AvailableText.capture(preview, null, null);
            assertEquals(0, captured.tailCount());
            var current = AvailableText.capture(preview, snapshots.range(), null);
            var mapped = completed(projection, current, captured,
                new PartialSearchController.Hit(false, 0, 6, 12), "needle", SearchOptions.DEFAULT);
            assertSame(current, mapped.text());
            assertEquals(0, mapped.row()); assertEquals(6, mapped.start()); assertEquals(12, mapped.end());
            assertEquals("needle", selectedText(mapped));
        }
    }

    @Test void joinedSuffixHitsAreRevalidatedWhenOnlyTheLiveTailChanges() throws Exception {
        var preview = new DocumentOpenPreview(List.of("need"), List.of("needle"), true, true,
            "UTF-8", false, 6, false, false, 4, List.of(0L));
        var captured = AvailableText.capture(preview, null, null);
        var changed = new DocumentOpenPreview(preview.headLines(), List.of("needed"), true, true,
            "UTF-8", false, 6, false, false, 4, List.of(0L));
        var current = AvailableText.capture(changed, null, null);
        try (var projection = new SearchHitProjection()) {
            var mapped = completed(projection, current, captured,
                new PartialSearchController.Hit(false, 0, 0, 6), "needle", SearchOptions.DEFAULT);
            assertSame(captured, mapped.text(), "Equal head byte boundaries cannot authorize a changed joined suffix");
        }
    }


    @Test void aCapturedTailHitMovesToItsActualPrefixRowAndStaysThereAfterNewLinesPassItsOldEof() throws Exception {
        String text = "head\nskip-one\nskip-two\nneedle row\nlast";
        try (var snapshots = new Snapshots(directory.resolve("absorbed.log"), text);
             var projection = new SearchHitProjection()) {
            long needleStart = "head\nskip-one\nskip-two\n".getBytes(StandardCharsets.UTF_8).length;
            long lastStart = needleStart + "needle row\n".getBytes(StandardCharsets.UTF_8).length;
            var preview = new DocumentOpenPreview(List.of("head"), List.of("needle row", "last"),
                true, true, "UTF-8", false, Files.size(snapshots.file), false, false,
                "head\n".getBytes(StandardCharsets.UTF_8).length, List.of(needleStart, lastStart));
            var captured = AvailableText.capture(preview, null, null);
            var hit = new PartialSearchController.Hit(true, 0, 0, 6);
            assertEquals(2, captured.tailFirst(), "a gap row separates the first head and tail fragments");

            var current = AvailableText.capture(preview, snapshots.range(), null);
            assertEquals(0, current.tailCount(), "the prepared source has absorbed both old tail rows");
            var mapped = completed(projection, current, captured, hit, "needle", SearchOptions.DEFAULT);
            assertSame(current, mapped.text());
            assertEquals(3, mapped.row());
            assertEquals(0, mapped.start());
            assertEquals(6, mapped.end());
            assertEquals("needle", selectedText(mapped));

            snapshots.append("\nnew-one\nnew-two");
            var grown = AvailableText.capture(preview, snapshots.range(), null);
            assertEquals(7, grown.headCount());
            var remapped = completed(projection, grown, captured, hit, "needle", SearchOptions.DEFAULT);
            assertSame(grown, remapped.text());
            assertEquals(3, remapped.row(), "an old tail hit is anchored to bytes, not the new distance from EOF");
            assertEquals("needle", selectedText(remapped));
            assertTrue(snapshots.mappingCalls.get() >= 2);
        }
    }

    @Test void aClippedUtf8TailStartIsTranslatedBeforeAddingItsUtf16MatchOffset() throws Exception {
        try (var snapshots = new Snapshots(directory.resolve("clipped.log"), "XXXX😀needle");
             var projection = new SearchHitProjection()) {
            var preview = new DocumentOpenPreview(List.of(), List.of("😀needle"), true, true,
                "UTF-8", false, Files.size(snapshots.file), false, false, 0, List.of(4L));
            var captured = AvailableText.capture(preview, null, null);
            var current = AvailableText.capture(preview, snapshots.range(), null);
            var mapped = completed(projection, current, captured,
                new PartialSearchController.Hit(true, 0, 2, 8), "needle", SearchOptions.DEFAULT);
            assertSame(current, mapped.text());
            assertEquals(0, mapped.row());
            assertEquals(6, mapped.start(), "four clipped ASCII units precede the captured emoji's two UTF-16 units");
            assertEquals(12, mapped.end());
            assertEquals("needle", selectedText(mapped));
            assertTrue(snapshots.mappingCalls.get() > 0);
        }
    }

    @Test void anEofEmptyRegexMatchKeepsItsCapturedSnapshotWhenAppendMakesThatLineNonempty() throws Exception {
        try (var snapshots = new Snapshots(directory.resolve("eof.log"), "before\n");
             var projection = new SearchHitProjection()) {
            var captured = AvailableText.capture(null, snapshots.range(), null);
            assertEquals(2, captured.headCount());
            assertTrue(captured.complete);
            snapshots.append("grown");
            var current = AvailableText.capture(null, snapshots.range(), null);
            var regex = new SearchOptions(false, SearchOptions.MatchMode.REGEX);
            var mapped = completed(projection, current, captured,
                new PartialSearchController.Hit(false, 1, 0, 0), "^$", regex);
            assertSame(captured, mapped.text(), "the old EOF hit must not highlight the now nonempty current line");
            assertEquals(1, mapped.row());
            assertEquals("", mapped.text().source(mapped.row()).readLine(
                mapped.text().sourceLine(mapped.row()), operation()).toString());
            assertEquals("grown", current.prefix.readLine(1, operation()).toString());
            assertTrue(snapshots.mappingCalls.get() >= 2, "both byte lookups execute on the detached worker");
        }
    }

    @Test void aPrefixHitCannotUseTheCurrentShortcutWhenOnlyItsKnownEncodingChanged() throws Exception {
        try (var snapshots = new Snapshots(directory.resolve("prefix-codec.log"), "needle\nother");
             var projection = new SearchHitProjection()) {
            var range = snapshots.range();
            var captured = AvailableText.capture(null, range, null);
            var current = AvailableText.capture(null, withEncoding(range, "windows-1251"), null);
            assertEquals(captured.generation, current.generation);
            assertEquals(captured.decoderRevision, current.decoderRevision);
            assertNotEquals(captured.encoding, current.encoding);

            var mapped = projection.resolve(current, captured,
                new PartialSearchController.Hit(false, 0, 0, 6), "needle", SearchOptions.DEFAULT);
            assertNotNull(mapped);
            assertSame(captured, mapped.text(), "an encoding mismatch must not highlight the current prefix");
            assertEquals(0, mapped.row());
            assertEquals("needle", selectedText(mapped));
            assertFalse(projection.busy(), "incompatible decoding must not schedule byte-anchor transfer");
            assertEquals(0, snapshots.mappingCalls.get());
        }
    }

    @Test void aSharedTailIdentityCannotTransferAHitAcrossDifferentKnownEncodings() throws Exception {
        try (var snapshots = new Snapshots(directory.resolve("tail-codec.log"), "head\nneedle\nlast");
             var projection = new SearchHitProjection()) {
            var full = snapshots.range();
            long headEnd = "head\n".getBytes(StandardCharsets.UTF_8).length;
            var preview = new DocumentOpenPreview(List.of("head"), List.of("needle", "last"),
                true, true, "UTF-8", false, full.observedBytes(), false, false,
                headEnd, List.of(headEnd, headEnd + "needle\n".getBytes(StandardCharsets.UTF_8).length));
            var prefix = new DocumentReadyRange(ImmutableLineSources.slice(full.source(), 0, 1),
                headEnd, full.observedBytes(), full.encodingName(), full.generation(), full.decoderRevision(), false, 0);
            // Legacy providers have unknown tail codecs; the shared frame alone
            // must not bypass the differing known prefix decoder identities.
            var live = new LogFrame(full.generation(), 1, headEnd, full.observedBytes(), full.observedBytes(),
                preview.tailLines(), false, false, false, LogFrame.Change.INITIAL, preview.tailLineByteOffsets());
            var captured = AvailableText.capture(null, prefix, live);
            var current = AvailableText.capture(null, withEncoding(prefix, "windows-1251"), live);
            assertEquals(captured.generation, current.generation);
            assertEquals(captured.decoderRevision, current.decoderRevision);
            assertSame(captured.tailIdentity, current.tailIdentity, "the former shortcut must otherwise be eligible");
            assertEquals(2, current.tailCount());

            var mapped = projection.resolve(current, captured,
                new PartialSearchController.Hit(true, 0, 0, 6), "needle", SearchOptions.DEFAULT);
            assertNotNull(mapped);
            assertSame(captured, mapped.text(), "shared tail text does not make different decoders interchangeable");
            assertEquals(captured.tailFirst(), mapped.row());
            assertEquals("needle", selectedText(mapped));
            assertFalse(projection.busy());
            assertEquals(0, snapshots.mappingCalls.get());
        }
    }

    private static DocumentReadyRange withEncoding(DocumentReadyRange range, String encoding) {
        return new DocumentReadyRange(range.source(), range.readyBytes(), range.observedBytes(), encoding,
            range.generation(), range.decoderRevision(), range.complete(), range.lastLineStartByteOffset());
    }

    private static SearchHitProjection.Projection completed(SearchHitProjection projection, AvailableText current,
        AvailableText captured, PartialSearchController.Hit hit, String query, SearchOptions options) {
        projection.resolve(current, captured, hit, query, options);
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (projection.busy() && System.nanoTime() < deadline) {
            projection.collect();
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        projection.collect();
        assertFalse(projection.busy(), "finite byte-anchor resolution must finish");
        return projection.resolve(current, captured, hit, query, options);
    }
    private static String selectedText(SearchHitProjection.Projection projection) throws IOException {
        return projection.text().source(projection.row()).readLine(projection.text().sourceLine(projection.row()), operation())
            .subSequence(projection.start(), projection.end()).toString();
    }
    private static StorageOperation operation() { return StorageOperation.untracked(); }

    /** Real immutable JVM sources; only byte mappings have a guard against owner-thread access. */
    private static final class Snapshots implements AutoCloseable {
        final Path file;
        final LogTailReader reader;
        final AtomicInteger mappingCalls = new AtomicInteger();
        final Thread owner = Thread.currentThread();
        DocumentLoad loaded;
        DocumentReadyRange ready;

        Snapshots(Path file, String text) throws IOException {
            this.file = Files.writeString(file, text);
            var resource = JvmDocumentStorage.resource(file);
            reader = ((LogDocumentStorage) resource.storage()).openLog(resource,
                LogReadOptions.DEFAULT.withOpenMode(DocumentOpenMode.UTF_8), operation());
            var context = new DocumentOpenContext(ResourceMode.MEMORY, operation(), true);
            try (var frozen = reader.freeze(context.operation())) {
                loaded = frozen.prepare(DocumentOpenMode.UTF_8, context);
                ready = context.readyRange();
            }
            assertNotNull(ready);
        }
        void append(String text) throws IOException {
            Files.writeString(file, text, StandardOpenOption.APPEND);
            var context = new DocumentOpenContext(ResourceMode.MEMORY, operation(), true);
            context.generation(ready.generation());
            context.resumeDecoding(ready);
            loaded = reader.extend(loaded, DocumentOpenMode.UTF_8, context);
            ready = context.readyRange();
            assertNotNull(ready);
        }
        DocumentReadyRange range() {
            var indexed = assertInstanceOf(ByteIndexedLineSource.class, ready.source());
            ByteIndexedLineSource guarded = new ByteIndexedLineSource() {
                private void workerOnly() {
                    assertNotSame(owner, Thread.currentThread(), "byte-anchor lookup must not run on its UI owner");
                    mappingCalls.incrementAndGet();
                }
                @Override public TextPosition positionAtByteOffset(long byteOffset, TextReadOperation operation) throws IOException {
                    workerOnly(); return indexed.positionAtByteOffset(byteOffset, operation);
                }
                @Override public long lineStartByteOffset(int line, TextReadOperation operation) throws IOException {
                    workerOnly(); return indexed.lineStartByteOffset(line, operation);
                }
                @Override public int lineCount() { return indexed.lineCount(); }
                @Override public ImmutableText lineText(int line) { return indexed.lineText(line); }
                @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
                    return indexed.readLine(line, operation);
                }
                @Override public Object contentIdentity() { return indexed.contentIdentity(); }
                @Override public long utf16Length() { return indexed.utf16Length(); }
                @Override public long retainedBytes() { return indexed.retainedBytes(); }
                @Override public long retainedContentBytes() { return indexed.retainedContentBytes(); }
                @Override public void releaseRebuildableCaches() { indexed.releaseRebuildableCaches(); }
                @Override public List<ImmutableLineSource.Span> spans() { return indexed.spans(); }
            };
            return new DocumentReadyRange(guarded, ready.readyBytes(), ready.observedBytes(), ready.encodingName(),
                ready.generation(), ready.decoderRevision(), ready.complete(), ready.lastLineStartByteOffset());
        }
        @Override public void close() throws IOException { reader.close(); }
    }
}
