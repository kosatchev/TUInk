package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.core.DocumentCodec;
import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.*;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

class ProgressiveDocumentStorageTest {
    @TempDir Path directory;

    @Test void initialPreviewPoliciesCarryExactPhysicalOffsetsAcrossOverlapAndUnicode() throws Exception {
        Path file = directory.resolve("overlap.log");
        StringBuilder text = new StringBuilder();
        for (int row = 0; row < 2100; row++) text.append("ROW").append(row).append("🙂\r\n");
        Files.writeString(file, text);
        for (var policy : List.of(DocumentPreviewPolicy.STANDARD, DocumentPreviewPolicy.LOG)) {
            var context = new DocumentOpenContext(ResourceMode.AUTO, operation(), true, policy);
            DocumentPreviewReader.capture(file, DocumentOpenMode.UTF_8, context);
            var preview = context.preview();
            assertEquals(policy.headLines(), preview.headLines().size());
            assertEquals(policy.tailLines(), preview.tailLines().size());
            assertEquals(preview.tailLines().size(), preview.tailLineByteOffsets().size());
            byte[] bytes = Files.readAllBytes(file);
            for (int row = 0; row < preview.tailLines().size(); row++) {
                int offset = Math.toIntExact(preview.tailLineByteOffsets().get(row));
                byte[] line = preview.tailLines().get(row).getBytes(StandardCharsets.UTF_8);
                assertArrayEquals(line, java.util.Arrays.copyOfRange(bytes, offset, offset + line.length));
            }
            assertTrue(preview.tailLineByteOffsets().getFirst() < preview.headEndByteOffset(),
                "the 2101 logical lines overlap both configured fragment pairs");
            assertEquals(Files.size(file), preview.tailLineByteOffsets().getLast());
        }
    }

    @Test void aHeadSampleAfterRotationCarriesItsNewGenerationBeforeTheNextTailPoll() throws Exception {
        Path file = Files.writeString(directory.resolve("preview-rotation.log"), "old-head\nold-tail");
        try (var reader = reader(file)) {
            var oldFrame = reader.poll(operation());
            var context = context(true);
            reader.preview(context);
            assertEquals(oldFrame.generation(), context.preview().sourceGeneration());
            assertEquals("old-head", context.preview().headLines().getFirst());
            Path replacement = Files.writeString(directory.resolve("preview-replacement"), "new-head\nnew-tail");
            Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
            reader.preview(context);
            assertEquals(oldFrame.generation() + 1, context.preview().sourceGeneration());
            assertEquals("new-head", context.preview().headLines().getFirst());
            assertEquals(List.of("old-head", "old-tail"), oldFrame.lines());
            assertEquals(context.preview().sourceGeneration(), reader.poll(operation()).generation());
        }
    }

    @Test void completeLinePrefixesRemainImmutableAndKeepTheirBackingAfterWriterRelease() throws Exception {
        byte[] bytes = ("complete🙂\r\n".repeat(20_000) + "last unfinished").getBytes(StandardCharsets.UTF_8);
        var backing = PagedFileText.createBacking(directory.resolve("prefix-cache"));
        backing.channel.write(ByteBuffer.wrap(bytes));
        var first = new AtomicReference<PagedFileText>();
        try (var input = Files.newInputStream(backing.path)) {
            var full = PagedTextIndex.scan(input, StandardCharsets.UTF_8, 0, bytes.length, 1_000_000,
                operation(), index -> {
                    assertTrue(index.lineCount > 0);
                    assertTrue(index.byteSize < bytes.length);
                    assertEquals((index.lineCount - 1L) * "complete🙂\r\n".getBytes(StandardCharsets.UTF_8).length,
                        index.lastLineStartByteOffset);
                    var prefix = new PagedFileText(index, StandardCharsets.UTF_8, backing,
                        LoadResourcePolicy.forMode(ResourceMode.MEMORY), 1024 * 1024, true, null);
                    assertNull(prefix.positionAtByteOffset(index.byteSize, operation()),
                        "the end of a partial prefix is the next unprepared row, not an EOF position");
                    assertEquals(index.lastLineStartByteOffset,
                        prefix.lineStartByteOffset(prefix.lineCount() - 1, operation()));
                    if (!first.compareAndSet(null, prefix)) prefix.discardUnpublished();
                });
            assertEquals(20_001, full.lineCount);
        }
        var prefix = first.get();
        assertNotNull(prefix);
        int count = prefix.lineCount();
        assertTrue(count < 20_001);
        assertEquals("complete🙂", prefix.readLine(count - 1, operation()).toString());
        backing.run();
        assertTrue(Files.exists(backing.path), "a pinned prefix owns an independent backing lease");
        assertEquals(count, prefix.lineCount());
        assertEquals("complete🙂", prefix.readLine(0, operation()).toString());
        prefix.discardUnpublished();
        assertFalse(Files.exists(backing.path));
    }

    @Test void ordinaryPagedLoadPublishesACompleteRangeWithItsExactSource() throws Exception {
        Path file = directory.resolve("paged.txt");
        Files.writeString(file, "value🙂\n".repeat(10_000));
        var context = new DocumentOpenContext(ResourceMode.MEMORY, operation(), true);
        var loaded = PagedFileText.load(JvmDocumentStorage.resource(file), file, DocumentOpenMode.UTF_8,
            Files.size(file), directory.resolve("cache"), context);
        var ready = context.readyRange();
        assertTrue(ready.complete());
        assertSame(loaded.source(), ready.source());
        assertEquals(Files.size(file), ready.readyBytes());
        assertEquals(ready.readyBytes(), ready.lastLineStartByteOffset(), "a trailing separator contributes an EOF empty row");
        assertEquals("UTF-8", ready.encodingName());
        assertEquals("", ready.source().readLine(10_000, operation()).toString());
        ((PagedFileText) loaded.source()).discardUnpublished();
    }

    @Test void ordinaryPreparationUsesItsCapturedBoundaryWhenThePhysicalFileHasAlreadyGrown() throws Exception {
        Path file = Files.writeString(directory.resolve("growing.txt"), "original\n");
        long boundary = Files.size(file);
        Files.writeString(file, "later\n", StandardOpenOption.APPEND);
        var loaded = PagedFileText.load(JvmDocumentStorage.resource(file), file, DocumentOpenMode.UTF_8,
            boundary, directory.resolve("cache"), context(false));
        assertEquals(2, loaded.source().lineCount());
        assertEquals("original", loaded.source().readLine(0, operation()).toString());
        assertEquals("", loaded.source().readLine(1, operation()).toString());
        assertEquals(boundary, JvmDocumentStorage.baselineOf(loaded.baseline()).byteSize());
        ((PagedFileText) loaded.source()).discardUnpublished();
    }

    @Test void residentProviderPublishesTheSameFinalSourceForPartialSearchHandoff() throws Exception {
        Path file = Files.writeString(directory.resolve("resident.txt"), "head\nmiddle🙂\ntail");
        var resource = JvmDocumentStorage.resource(file);
        var context = new DocumentOpenContext(ResourceMode.MEMORY, operation(), true);
        var loaded = resource.storage().load(resource, DocumentOpenMode.DETECT, false, context);
        var ready = context.readyRange();
        assertNotNull(ready);
        assertTrue(ready.complete());
        assertSame(loaded.source(), ready.source());
        assertSame(dev.tuink.editor.document.ImmutableLineSources.sourceOfStrings(loaded.lines()), ready.source());
        assertEquals(Files.size(file), ready.readyBytes());
        assertEquals(ready.readyBytes(), ready.observedBytes());
        assertEquals(1, ready.decoderRevision());
        assertEquals("middle🙂", ready.source().readLine(1, operation()).toString());
        assertTrue(JvmDocumentStorage.cacheMetrics(ready.source()).isEmpty(), "this fixture must take the resident path");
    }

    @Test void residentLateEncodingFallbackPublishesANewDecoderEpoch() throws Exception {
        byte[] bytes = new byte[6 * 1024 * 1024];
        java.util.Arrays.fill(bytes, (byte) 'a');
        bytes[bytes.length / 2] = (byte) 0xff;
        Path file = Files.write(directory.resolve("resident-fallback.txt"), bytes);
        var resource = JvmDocumentStorage.resource(file);
        var context = new DocumentOpenContext(ResourceMode.AUTO, operation(), true);
        var loaded = resource.storage().load(resource, DocumentOpenMode.DETECT, false, context);
        var ready = context.readyRange();
        assertNotNull(ready);
        assertSame(loaded.source(), ready.source());
        assertEquals("windows-1251", ready.encodingName());
        assertEquals(2, ready.decoderRevision(), "the initial UTF-8 preview and final fallback are distinct search epochs");
        assertTrue(context.preview().changed());
        assertTrue(JvmDocumentStorage.cacheMetrics(ready.source()).isEmpty());
    }

    @Test void anInitiallyEmptyHistoryCanAcquireABomWhenTheWriterStarts() throws Exception {
        Path file = Files.createFile(directory.resolve("empty.log"));
        try (var reader = reader(file)) {
            var empty = reader.poll(operation());
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) { old = frozen.prepare(DocumentOpenMode.UTF_8, context(false)); }
            Files.writeString(file, "\ufeffstarted\n", StandardOpenOption.APPEND);
            var next = reader.extend(old, DocumentOpenMode.UTF_8, context(false));
            assertEquals(empty.generation(), reader.poll(operation()).generation());
            assertEquals(BomKind.UTF_8, next.metadata().bomKind());
            assertEquals("started", next.source().readLine(0, operation()).toString());
            assertEquals("", old.source().readLine(0, operation()).toString());
            ((PagedFileText) old.source()).discardUnpublished();
            ((PagedFileText) next.source()).discardUnpublished();
        }
    }

    @Test void appendedHistoryReusesBackingPreservesOldPartialLineAndProducesAValidBaseline() throws Exception {
        Path file = Files.writeString(directory.resolve("history.log"), "old🙂\r\n".repeat(10_000) + "part");
        try (var reader = reader(file)) {
            var initial = reader.poll(operation());
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) { old = frozen.prepare(DocumentOpenMode.UTF_8, context(false)); }
            assertEquals(1, privateFiles());
            assertEquals("part", old.source().readLine(10_000, operation()).toString());
            Files.writeString(file, "ial\r\nnew🙂\n", StandardOpenOption.APPEND);
            reader.poll(operation());
            var context = context(true);
            var next = reader.extend(old, DocumentOpenMode.UTF_8, context);
            assertEquals(1, privateFiles(), "an append must share the independent backing rather than copy the prefix");
            assertEquals(initial.generation(), context.readyRange().generation());
            assertEquals(Files.size(file), context.readyRange().lastLineStartByteOffset());
            assertEquals("part", old.source().readLine(10_000, operation()).toString());
            assertEquals("partial", next.source().readLine(10_000, operation()).toString());
            assertEquals("new🙂", next.source().readLine(10_001, operation()).toString());
            assertEquals("", next.source().readLine(10_002, operation()).toString());
            assertEquals(List.of("\r\n", "\n"), List.of(next.metadata().lineSeparators().get(10_000),
                next.metadata().lineSeparators().get(10_001)));
            var authoritative = JvmDocumentStorage.resource(file).storage().load(JvmDocumentStorage.resource(file),
                DocumentOpenMode.UTF_8, false);
            assertEquals(JvmDocumentStorage.baselineOf(authoritative.baseline()).sha256(),
                JvmDocumentStorage.baselineOf(next.baseline()).sha256());
            ((PagedFileText) old.source()).discardUnpublished();
            assertEquals("old🙂", next.source().readLine(0, operation()).toString());
            ((PagedFileText) next.source()).discardUnpublished();
            assertEquals(0, privateFiles());
        }
    }

    @Test void extendingCrEofWithLfAndUtf16SurrogatesReindexesOnlyTheLastLogicalBoundary() throws Exception {
        for (var charset : List.of(StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            Path file = directory.resolve(charset.name() + ".log");
            Files.write(file, "\ufeffbase\r".getBytes(charset));
            var mode = charset == StandardCharsets.UTF_16LE ? DocumentOpenMode.UTF_16LE : DocumentOpenMode.UTF_16BE;
            try (var reader = new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
                LogReadOptions.DEFAULT.withOpenMode(mode), operation(), directory.resolve("cache"))) {
                DocumentLoad old;
                try (var frozen = reader.freeze(operation())) { old = frozen.prepare(mode, context(false)); }
                Files.write(file, "\n🙂tail".getBytes(charset), StandardOpenOption.APPEND);
                var next = reader.extend(old, mode, context(true));
                assertEquals(2, next.source().lineCount());
                assertEquals("base", next.source().readLine(0, operation()).toString());
                assertEquals("🙂tail", next.source().readLine(1, operation()).toString());
                assertEquals("\r\n", next.metadata().lineSeparators().getFirst());
                assertEquals("", old.source().readLine(1, operation()).toString());
                ((PagedFileText) old.source()).discardUnpublished();
                ((PagedFileText) next.source()).discardUnpublished();
            }
        }
    }

    @ParameterizedTest
    @EnumSource(value = DocumentOpenMode.class, names = {"UTF_8", "UTF_16LE", "UTF_16BE"})
    void aTrailingCrAtAPageBoundaryCanStillBecomeCrlfOnAppend(DocumentOpenMode mode) throws Exception {
        var charset = mode == DocumentOpenMode.UTF_8 ? StandardCharsets.UTF_8
            : mode == DocumentOpenMode.UTF_16LE ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
        int width = mode == DocumentOpenMode.UTF_8 ? 1 : 2;
        String bom = width == 1 ? "" : "\ufeff";
        for (String page : List.of("x\r\n".repeat(PagedTextIndex.PAGE_LINES - 1) + "last\r",
                "x".repeat(PagedTextIndex.PAGE_BYTES / width - 1) + "\r")) {
            for (String suffix : List.of("\ntail", "tail")) {
                String prefix = bom + page;
                Path file = Files.writeString(directory.resolve("split.log"), prefix, charset);
                try (var reader = new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
                        LogReadOptions.DEFAULT.withOpenMode(mode), operation(), directory.resolve("cache"))) {
                    var old = reader.extend(null, mode, context(false));
                    Files.writeString(file, suffix, charset, StandardOpenOption.APPEND);
                    var progress = context(true);
                    var next = reader.extend(old, mode, progress);
                    try {
                        assertEquals(old.source().lineCount(), next.source().lineCount());
                        assertEquals("tail", next.source().readLine(next.source().lineCount() - 1, operation()).toString());
                        assertEquals(suffix.startsWith("\n") ? "\r\n" : "\r", next.metadata().lineSeparators().getLast());
                        assertEquals(Files.size(file) - 4L * width, progress.readyRange().lastLineStartByteOffset());
                        assertArrayEquals(Files.readAllBytes(file), encoded(reader.prepareForEditing(next, mode, context(false))));
                        assertArrayEquals(prefix.getBytes(charset), encoded(old));
                    } finally {
                        ((PagedFileText) old.source()).discardUnpublished();
                        ((PagedFileText) next.source()).discardUnpublished();
                    }
                }
            }
        }
    }

    private static byte[] encoded(DocumentLoad load) throws IOException {
        var output = new ByteArrayOutputStream();
        DocumentCodec.write(output, load.lines(), load.metadata());
        return output.toByteArray();
    }

    @Test void malformedSuffixRollsBackPrivateExtentAndRotationUsesANewBacking() throws Exception {
        Path file = Files.writeString(directory.resolve("changes.log"), "valid\n");
        try (var reader = reader(file)) {
            var initial = reader.poll(operation());
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) { old = frozen.prepare(DocumentOpenMode.UTF_8, context(false)); }
            Files.write(file, new byte[] {(byte) 0xff}, StandardOpenOption.APPEND);
            assertThrows(IOException.class, () -> reader.extend(old, DocumentOpenMode.UTF_8, context(true)));
            assertEquals(1, privateFiles());
            assertEquals("valid", old.source().readLine(0, operation()).toString());
            Path replacement = Files.writeString(directory.resolve("replacement"), "rotated\n");
            Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
            var next = reader.extend(old, DocumentOpenMode.UTF_8, context(true));
            assertEquals(initial.generation() + 1, reader.poll(operation()).generation());
            assertEquals(2, privateFiles());
            assertEquals("rotated", next.source().readLine(0, operation()).toString());
            assertEquals("valid", old.source().readLine(0, operation()).toString());
            ((PagedFileText) old.source()).discardUnpublished();
            ((PagedFileText) next.source()).discardUnpublished();
            assertEquals(0, privateFiles());
        }
    }

    @Test void editingRequiresACompleteCharacterAtCaptureEvenAfterASuccessfulPoll() throws Exception {
        for (var charset : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            var mode = charset == StandardCharsets.UTF_8 ? DocumentOpenMode.UTF_8
                : charset == StandardCharsets.UTF_16LE ? DocumentOpenMode.UTF_16LE : DocumentOpenMode.UTF_16BE;
            Path file = Files.writeString(directory.resolve("partial.log"), "\ufeffhead\n", charset);
            try (var reader = new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
                LogReadOptions.DEFAULT.withOpenMode(mode), operation(), directory.resolve("cache"))) {
                var previous = reader.prepareForEditing(null, mode, context(false));
                var before = reader.poll(operation());
                byte[] suffix = "last🙂".getBytes(charset);
                Files.write(file, java.util.Arrays.copyOf(suffix, suffix.length - 1), StandardOpenOption.APPEND);
                for (var base : new DocumentLoad[] {null, previous}) {
                    var error = assertThrows(IncompleteLogCharacterException.class,
                        () -> reader.prepareForEditing(base, mode, context(true)));
                    assertTrue(error.getMessage().contains("incomplete character"));
                }
                assertEquals(1, privateFiles(), "Refusal must precede copying or extending the backing");
                try (var frozen = reader.freeze(operation())) {
                    assertEquals(before.observedBytes() + "last".getBytes(charset).length, frozen.byteCount());
                }
                Files.write(file, new byte[] {suffix[suffix.length - 1]}, StandardOpenOption.APPEND);
                var next = reader.prepareForEditing(previous, mode, context(false));
                assertEquals("last🙂", next.source().readLine(1, operation()).toString());
                assertEquals(Files.size(file), ((FileBaseline) next.baseline()).byteSize());
                ((PagedFileText) previous.source()).discardUnpublished();
                ((PagedFileText) next.source()).discardUnpublished();
            }
        }
    }

    @Test void editingAdmissionHashesTheWholePrefixAndRecapturesAnUnobservedMiddleRewrite() throws Exception {
        Path file = Files.writeString(directory.resolve("rewritten-middle.log"), "old-line\n".repeat(2000));
        try (var reader = reader(file)) {
            reader.poll(operation());
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) { old = frozen.prepare(DocumentOpenMode.UTF_8, context(false)); }
            try (var writer = FileChannel.open(file, StandardOpenOption.WRITE)) {
                writer.write(ByteBuffer.wrap("NEW-line".getBytes(StandardCharsets.UTF_8)), 1000L * 9);
            }
            Files.writeString(file, "appended\n", StandardOpenOption.APPEND);
            var ready = reader.prepareForEditing(old, DocumentOpenMode.UTF_8, context(false));
            assertEquals("NEW-line", ready.source().readLine(1000, operation()).toString());
            assertEquals("old-line", old.source().readLine(1000, operation()).toString());
            assertEquals("appended", ready.source().readLine(2000, operation()).toString());
            var refreshed = reader.poll(operation());
            assertTrue(refreshed.lines().contains("NEW-line"));
            assertSame(refreshed, reader.poll(operation()), "only the first poll needs to refresh the tail");
            ((PagedFileText) old.source()).discardUnpublished();
            ((PagedFileText) ready.source()).discardUnpublished();
        }
    }

    @Test void aHistoryRecaptureRetiresTheOldTailAndNavigationBeforePublishingNewLines() throws Exception {
        String header = "OLDER-LOG\n";
        String text = header + "x".repeat(JvmLogByteAccess.BLOCK - header.length());
        Path file = Files.writeString(directory.resolve("history-rewrite.log"), text);
        try (var reader = reader(file)) {
            var before = reader.poll(operation());
            var access = reader.byteAccess().orElseThrow();
            var oldPage = access.locate(before, 0, "", operation()).orElseThrow();
            var initial = context(true);
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) { old = frozen.prepare(DocumentOpenMode.UTF_8, initial); }
            try (var writer = FileChannel.open(file, StandardOpenOption.WRITE)) {
                writer.write(ByteBuffer.wrap("NEWER-LOG".getBytes(StandardCharsets.UTF_8)), 0);
            }
            Files.writeString(file, "\nADDED", StandardOpenOption.APPEND);
            var observed = reader.poll(operation());
            var progress = context(true);
            progress.generation(observed.generation());
            progress.resumeDecoding(initial.readyRange());
            var fresh = reader.extend(old, DocumentOpenMode.UTF_8, progress);
            try {
                assertFalse(reader.retainsPrefix(before));
                assertThrows(IOException.class, () -> access.locate(before, 0, "", operation()));
                var current = reader.poll(operation());
                assertEquals(before.generation() + 1, current.generation());
                assertEquals(current.generation(), progress.preview().sourceGeneration());
                assertEquals(current.generation(), progress.readyRange().generation());
                assertEquals("NEWER-LOG", current.lines().getFirst());
                assertEquals("ADDED", current.lines().getLast());
                assertEquals("OLDER-LOG", oldPage.lines().getFirst());
                assertTrue(access.locate(current, 0, "OLDER-LOG", operation()).isEmpty());
                assertEquals(0, access.locate(current, 0, "NEWER-LOG", operation()).orElseThrow().target());
                assertSame(current, reader.poll(operation()));
                Files.writeString(file, "-MORE", StandardOpenOption.APPEND);
                var continued = reader.extend(fresh, DocumentOpenMode.UTF_8, context(true));
                try {
                    var appended = reader.poll(operation());
                    assertEquals(current.generation(), appended.generation());
                    assertTrue(reader.retainsPrefix(current));
                    assertEquals("ADDED-MORE", appended.lines().getLast());
                    assertEquals(appended.lines(), continued.lines());
                } finally {
                    ((PagedFileText) continued.source()).discardUnpublished();
                }
            } finally {
                ((PagedFileText) old.source()).discardUnpublished();
                ((PagedFileText) fresh.source()).discardUnpublished();
            }
        }
    }

    @Test void aFreshCaptureRetiresCachedBlocksAndLineNumbersEvenAtTheSameSize() throws Exception {
        int block = JvmLogByteAccess.BLOCK;
        String header = "x".repeat(90) + "\n";
        String text = header + "ORIGINAL" + "y".repeat(2 * block) + "\nTARGET\n";
        Path file = Files.writeString(directory.resolve("navigation.log"), text);
        try (var reader = reader(file)) {
            var before = reader.poll(operation());
            var access = reader.byteAccess().orElseThrow();
            var old = access.locate(before, 0, "TARGET", operation()).orElseThrow();
            assertEquals(3, old.firstLine() + old.row());
            try (var writer = FileChannel.open(file, StandardOpenOption.WRITE)) {
                writer.write(ByteBuffer.wrap("NEW\nLINE".getBytes(StandardCharsets.UTF_8)), header.length());
            }
            var fresh = reader.prepareForEditing(null, DocumentOpenMode.UTF_8, context(false));
            try {
                assertFalse(reader.retainsPrefix(before));
                var after = reader.poll(operation());
                assertTrue(reader.retainsPrefix(after));
                assertTrue(access.locate(after, 0, "ORIGINAL", operation()).isEmpty());
                var page = access.locate(after, 0, "TARGET", operation()).orElseThrow();
                assertEquals(4, page.firstLine() + page.row());
                assertThrows(IOException.class, () -> access.locate(before, 0, "", operation()));
                assertEquals(3, old.firstLine() + old.row());
            } finally {
                ((PagedFileText) fresh.source()).discardUnpublished();
            }
        }
    }

    @Test void completeRangesExposeExactLastLineStartsForEofRowsAndUnterminatedUtf8AndUtf16Lines() throws Exception {
        for (var charset : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            var mode = charset == StandardCharsets.UTF_8 ? DocumentOpenMode.UTF_8
                : charset == StandardCharsets.UTF_16LE ? DocumentOpenMode.UTF_16LE : DocumentOpenMode.UTF_16BE;
            for (String text : List.of("first\n", "first\r", "first\r\nlast", "Ж🙂\nend", "unterminated")) {
                Path file = directory.resolve(charset.name() + "-" + Math.abs(text.hashCode()) + ".log");
                int bom = charset == StandardCharsets.UTF_8 ? 0 : 2;
                Files.write(file, (bom == 0 ? text : "\ufeff" + text).getBytes(charset));
                try (var reader = new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
                    LogReadOptions.DEFAULT.withOpenMode(mode), operation(), directory.resolve("cache"))) {
                    var firstContext = context(true);
                    DocumentLoad old;
                    try (var frozen = reader.freeze(operation())) { old = frozen.prepare(mode, firstContext); }
                    var originalRange = firstContext.readyRange();
                    int afterLastSeparator = Math.max(text.lastIndexOf('\r'), text.lastIndexOf('\n')) + 1;
                    long expected = bom + text.substring(0, afterLastSeparator).getBytes(charset).length;
                    assertEquals(expected, originalRange.lastLineStartByteOffset(), charset + " " + text);
                    Files.write(file, "more\n".getBytes(charset), StandardOpenOption.APPEND);
                    var nextContext = context(true);
                    var next = reader.extend(old, mode, nextContext);
                    assertEquals(Files.size(file), nextContext.readyRange().lastLineStartByteOffset());
                    assertEquals(expected, originalRange.lastLineStartByteOffset(), "a pinned snapshot keeps its original boundary");
                    ((PagedFileText) old.source()).discardUnpublished();
                    ((PagedFileText) next.source()).discardUnpublished();
                }
            }
        }
    }

    private JvmLogTailReader reader(Path file) throws IOException {
        return new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
            LogReadOptions.DEFAULT.withOpenMode(DocumentOpenMode.UTF_8), operation(), directory.resolve("cache"));
    }
    private DocumentOpenContext context(boolean preview) {
        return new DocumentOpenContext(ResourceMode.MEMORY, operation(), preview, DocumentPreviewPolicy.LOG);
    }
    private StorageOperation operation() { return StorageOperation.untracked(); }
    private long privateFiles() throws IOException {
        try (var files = Files.list(directory.resolve("cache"))) {
            return files.filter(path -> path.toString().endsWith(".text")).count();
        }
    }
}
