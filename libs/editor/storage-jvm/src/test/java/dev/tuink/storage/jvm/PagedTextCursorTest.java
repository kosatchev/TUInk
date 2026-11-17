package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.PrefixLineSource;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogReadOptions;
import java.io.InterruptedIOException;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagedTextCursorTest {
    @TempDir Path directory;

    @Test void cachedLengthHintsAreExactAndNeverDecodeOrRefillPages() throws Exception {
        String huge = "x".repeat(1 << 20);
        PagedFileText source = load("resident-length", "small\n" + huge + "\nlast",
            DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            var before = source.metrics();
            var textWork = dev.tuink.editor.document.ImmutableText.work();
            // The final page is resident even when loading it evicted the oversized first page.
            assertEquals(4, source.residentLineLength(2));
            assertEquals(before, source.metrics());
            assertEquals(textWork, dev.tuink.editor.document.ImmutableText.work());

            source.releaseRebuildableCaches();
            before = source.metrics();
            assertEquals(-1, source.residentLineLength(0));
            assertEquals(-1, source.residentLineLength(1));
            assertEquals(before, source.metrics());
            assertThrows(TextReadPendingException.class, () -> source.lineText(0));

            var missing = assertThrows(TextReadPendingException.class, () -> source.lineText(1));
            missing.work().read(operation());
            before = source.metrics();
            assertEquals(5, source.residentLineLength(0));
            assertEquals(huge.length(), source.residentLineLength(1));
            assertEquals(before, source.metrics());
            assertThrows(IndexOutOfBoundsException.class, () -> source.residentLineLength(-1));
            assertThrows(IndexOutOfBoundsException.class, () -> source.residentLineLength(3));
        } finally { source.discardUnpublished(); }
    }

    @Test void sequentialReaderPreservesEveryDecoderBomSeparatorAndRequestedRange() throws Exception {
        for (DocumentOpenMode mode : List.of(DocumentOpenMode.UTF_8, DocumentOpenMode.UTF_16LE,
            DocumentOpenMode.UTF_16BE, DocumentOpenMode.WINDOWS_1251, DocumentOpenMode.CP866, DocumentOpenMode.KOI8_R)) {
            Charset charset = charset(mode);
            String value = "head\r\nЖук\rbody\nend\n";
            boolean unicode = mode == DocumentOpenMode.UTF_8 || mode == DocumentOpenMode.UTF_16LE || mode == DocumentOpenMode.UTF_16BE;
            PagedFileText source = load(mode.name(), (unicode ? "\ufeff" : "") + value, mode, charset);
            try {
                source.releaseRebuildableCaches();
                assertEquals(List.of("head", "Жук", "body", "end", ""), lines(source, 0, 5));
                assertEquals(List.of("Жук", "body"), lines(source, 1, 2));
                assertEquals(List.of(""), lines(source, 4, 1));
                assertEquals(List.of(), lines(source, 5, 0));
                assertThrows(IndexOutOfBoundsException.class, () -> source.openLineCursor(0, 6, operation()));
                assertThrows(TextReadPendingException.class, () -> source.lineText(0),
                    "a sequential reader must not refill the UI cache");
                assertEquals(0, source.metrics().streamingCacheBytes());
            } finally { source.discardUnpublished(); }
        }
    }

    @Test void buffersCanSplitCrLfAndAstralScalarsWithoutCreatingFalseLines() throws Exception {
        String first = "x".repeat(4095), second = "y".repeat(4095) + "🙂";
        String value = first + "\r\n" + second + "\rz\n";
        PagedFileText source = load("boundaries", value, DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            assertEquals(List.of(first, second, "z", ""), lines(source, 0, 4));
            assertEquals(List.of(second), lines(source, 1, 1));
        } finally { source.discardUnpublished(); }
    }

    @Test void chunksStreamLongLinesAndRealEmptyEofWithoutFillingPageCaches() throws Exception {
        String longLine = "a🙂界\t".repeat(40000);
        for (DocumentOpenMode mode : List.of(DocumentOpenMode.UTF_8, DocumentOpenMode.UTF_16LE,
            DocumentOpenMode.UTF_16BE)) {
            PagedFileText source = load("chunks-" + mode, "\ufeffhead\r\n" + longLine + "\r\n",
                mode, charset(mode));
            try {
                source.releaseRebuildableCaches();
                var before = source.metrics();
                StringBuilder restored = new StringBuilder();
                try (var chunks = source.openLineChunks(1, 4095, operation())) {
                    CharSequence borrowed = null;
                    while (chunks.next()) {
                        assertEquals(restored.length(), chunks.startUtf16());
                        assertTrue(chunks.text().length() <= 4096);
                        assertFalse(Character.isLowSurrogate(chunks.text().charAt(0)));
                        assertFalse(Character.isHighSurrogate(chunks.text().charAt(chunks.text().length() - 1)));
                        if (borrowed == null) borrowed = chunks.text(); else assertSame(borrowed, chunks.text());
                        restored.append(chunks.text());
                        assertEquals(restored.length() == longLine.length(), chunks.complete());
                    }
                    assertThrows(IllegalStateException.class, chunks::text);
                }
                assertEquals(longLine, restored.toString());
                try (var chunks = source.openLineChunks(2, 32, operation())) {
                    assertTrue(chunks.next()); assertTrue(chunks.complete());
                    assertEquals(0, chunks.text().length()); assertFalse(chunks.next());
                }
                assertEquals(before.decodedPages(), source.metrics().decodedPages());
                assertEquals(0, source.metrics().interactiveCacheBytes());
                assertEquals(0, source.metrics().streamingCacheBytes());
                assertThrows(TextReadPendingException.class, () -> source.lineText(1));
            } finally { source.discardUnpublished(); }
        }
    }

    @Test void chunkCancellationAndBoundedSkippingPreserveTheTargetLine() throws Exception {
        Path raw = directory.resolve("skip-chunks.txt");
        Files.writeString(raw, "x".repeat(2 << 20) + "\r\ntarget🙂end\n", StandardCharsets.UTF_8);
        try (var cursor = new FileLineCursor(new Object(), raw, StandardCharsets.UTF_8, 0, Files.size(raw),
            1, 1, 1, ResourceMode.MEMORY, operation(), ignored -> {}, ignored -> {})) {
            StringBuilder restored = new StringBuilder();
            while (cursor.nextChunk(3)) {
                assertTrue(cursor.line().length() <= 4);
                restored.append(cursor.line());
            }
            assertEquals("target🙂end", restored.toString());
        }
        PagedFileText source = load("cancel-chunks", "x".repeat(32768) + "\nlast",
            DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            var work = operation();
            try (var chunks = source.openLineChunks(0, 512, work)) {
                assertTrue(chunks.next()); work.requestCancellation();
                assertThrows(InterruptedIOException.class, chunks::next);
            }
            assertEquals("last", source.readLine(1, operation()).toString());
        } finally { source.discardUnpublished(); }
    }

    @Test void manyShortLinesUseOneBorrowedViewAndNoDecodedPageCache() throws Exception {
        String value = "small line α🙂\n".repeat(12000) + "last";
        PagedFileText source = load("many", value, DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            source.releaseRebuildableCaches();
            var before = source.metrics();
            long total = 0;
            try (var cursor = source.openLineCursor(0, source.lineCount(), operation())) {
                CharSequence borrowed = null;
                int line = 0;
                while (cursor.next()) {
                    assertEquals(line++, cursor.lineNumber());
                    if (borrowed == null) borrowed = cursor.line(); else assertSame(borrowed, cursor.line());
                    total += cursor.line().length();
                }
                assertEquals(source.lineCount(), line);
                assertThrows(IllegalStateException.class, cursor::line);
            }
            var after = source.metrics();
            assertEquals(value.length() - 12000, total);
            assertEquals(before.decodedPages(), after.decodedPages());
            assertEquals(value.getBytes(StandardCharsets.UTF_8).length, after.pageReadBytes() - before.pageReadBytes());
            assertEquals(value.length(), after.decodedUtf16Units() - before.decodedUtf16Units());
            assertEquals(0, after.interactiveCacheBytes()); assertEquals(0, after.streamingCacheBytes());
            assertEquals("last", source.readLine(12000, operation()).toString(), "cursor close cannot close its source");
        } finally { source.discardUnpublished(); }
    }

    @Test void prefixReadIsBoundedForANonresidentMegabyteLineAndKeepsScalarBoundaries() throws Exception {
        String header = "head\n".repeat(14000);
        String huge = "abcdef🙂" + "a".repeat(1024 * 1024);
        PagedFileText source = load("prefix", header + huge + "\ntail", DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            source.releaseRebuildableCaches();
            var before = source.metrics();
            PrefixLineSource.LinePrefix prefix = source.readLinePrefix(14000, 7, operation());
            assertEquals("abcdef🙂", prefix.text().toString());
            assertEquals(8, prefix.text().length()); assertFalse(prefix.complete());
            var after = source.metrics();
            assertTrue(after.pageReadBytes() - before.pageReadBytes() < 128 * 1024,
                "a short prefix must not decode the complete megabyte line");
            assertEquals(before.decodedPages(), after.decodedPages());
            assertEquals(0, after.interactiveCacheBytes()); assertEquals(0, after.streamingCacheBytes());
            assertEquals("tail", source.readLinePrefix(14001, 4, operation()).text().toString());
            assertTrue(source.readLinePrefix(14001, 4, operation()).complete());
            assertFalse(source.readLinePrefix(14001, 3, operation()).complete());
            assertThrows(IllegalArgumentException.class, () -> source.readLinePrefix(0, 0, operation()));
        } finally { source.discardUnpublished(); }
    }

    @Test void exactPrefixBufferBoundaryAndEmptyLinesStillReportRealCompleteness() throws Exception {
        String first = "x".repeat(4096);
        PagedFileText source = load("prefix-boundary", first + "\r\n\n🙂end", DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            var a = source.readLinePrefix(0, 4096, operation());
            assertTrue(a.complete()); assertEquals(first, a.text().toString());
            var b = source.readLinePrefix(1, 1, operation());
            assertTrue(b.complete()); assertEquals("", b.text().toString());
            var c = source.readLinePrefix(2, 1, operation());
            assertFalse(c.complete()); assertEquals("🙂", c.text().toString());
            var d = source.readLinePrefix(2, 99, operation());
            assertTrue(d.complete()); assertEquals("🙂end", d.text().toString());
        } finally { source.discardUnpublished(); }
    }

    @Test void neighboringShortPrefixesShareOneBoundedPageInsteadOfReopeningEachRow() throws Exception {
        PagedFileText source = load("short-prefixes", ("a".repeat(90) + "\n").repeat(1000),
            DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            source.releaseRebuildableCaches();
            var before = source.metrics();
            var prefix = source.readLinePrefix(10, 8, operation());
            assertEquals("aaaaaaaa", prefix.text().toString()); assertFalse(prefix.complete());
            var loaded = source.metrics();
            assertEquals(before.decodedPages() + 1, loaded.decodedPages());
            for (int line = 11; line < 30; line++) {
                assertTrue(source.readLinePrefix(line, 128, operation()).complete());
            }
            var reused = source.metrics();
            assertEquals(loaded.pageReadBytes(), reused.pageReadBytes());
            assertEquals(loaded.decodedPages(), reused.decodedPages());
            assertEquals(0, reused.interactiveCacheBytes());
            assertTrue(reused.streamingCacheBytes() > 0);
        } finally { source.discardUnpublished(); }
    }

    @Test void oldCursorAndPrefixRemainBoundedWhenTheSamePrivateBackingGrows() throws Exception {
        Path file = Files.writeString(directory.resolve("growing.log"), "first\npart");
        try (var reader = new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
            LogReadOptions.DEFAULT.withOpenMode(DocumentOpenMode.UTF_8), operation(), directory.resolve("cache"))) {
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) {
                old = frozen.prepare(DocumentOpenMode.UTF_8, new DocumentOpenContext(ResourceMode.MEMORY, operation()));
            }
            var prior = (PagedFileText) old.source();
            PagedFileText next = null;
            try (var cursor = prior.openLineCursor(0, 2, operation())) {
                Files.writeString(file, "ial\nnew\n", StandardOpenOption.APPEND);
                next = (PagedFileText) reader.extend(old, DocumentOpenMode.UTF_8,
                    new DocumentOpenContext(ResourceMode.MEMORY, operation())).source();
                assertTrue(cursor.next()); assertEquals("first", cursor.line().toString());
                assertTrue(cursor.next()); assertEquals("part", cursor.line().toString());
                assertFalse(cursor.next());
                assertEquals("part", prior.readLinePrefix(1, 99, operation()).text().toString());
                assertEquals(List.of("first", "partial", "new", ""), lines(next, 0, 4));
            } finally {
                prior.discardUnpublished(); if (next != null) next.discardUnpublished();
            }
        }
    }

    @Test void cancellationPreventsReadsAndCloseIsIndependentOfTheSource() throws Exception {
        PagedFileText source = load("cancel", "first\nsecond", DocumentOpenMode.UTF_8, StandardCharsets.UTF_8);
        try {
            var operation = operation();
            var cursor = source.openLineCursor(0, 2, operation);
            assertTrue(cursor.next()); operation.requestCancellation();
            assertThrows(InterruptedIOException.class, cursor::next);
            cursor.close(); cursor.close(); assertThrows(IllegalStateException.class, cursor::next);
            var before = source.metrics();
            assertThrows(InterruptedIOException.class, () -> source.readLinePrefix(0, 4, operation));
            assertEquals(before.pageReadBytes(), source.metrics().pageReadBytes());
            assertEquals("second", source.readLine(1, operation()).toString());
        } finally { source.discardUnpublished(); }
    }

    @Test void inconsistentDeclaredLineCountsCannotFabricateEmptyLinesAfterEof() throws Exception {
        int number = 0;
        for (String content : List.of("", "one", "one\n", "\r\n", "first\rsecond\nthird")) {
            Path file = Files.writeString(directory.resolve("declared-" + number++), content);
            List<String> expected = List.of(content.split("\\r\\n|\\r|\\n", -1));
            try (var valid = rawCursor(file, expected.size())) {
                var actual = new ArrayList<String>();
                while (valid.next()) actual.add(valid.line().toString());
                assertEquals(expected, actual, "valid EOF permits exactly the real final logical line");
            }
            try (var corrupt = rawCursor(file, expected.size() + 1)) {
                var observed = new ArrayList<String>();
                assertThrows(IOException.class, () -> {
                    while (corrupt.next()) observed.add(corrupt.line().toString());
                }, "an indexed surplus must fail, not become additional empty complete lines");
                assertTrue(observed.size() < expected.size());
                assertThrows(IllegalStateException.class, corrupt::line);
            }
        }
    }

    private FileLineCursor rawCursor(Path file, int declaredLines) throws IOException {
        return new FileLineCursor(this, file, StandardCharsets.UTF_8, 0, Files.size(file), 0,
            declaredLines, 0, ResourceMode.MEMORY, operation(), ignored -> {}, ignored -> {});
    }

    private PagedFileText load(String name, String text, DocumentOpenMode mode, Charset charset) throws Exception {
        Path file = Files.writeString(directory.resolve(name + ".txt"), text, charset);
        return (PagedFileText) PagedFileText.load(JvmDocumentStorage.resource(file), file, mode,
            Files.size(file), operation(), directory.resolve("cache"), ResourceMode.MEMORY).source();
    }

    private static List<String> lines(PagedFileText source, int first, int count) throws Exception {
        var result = new ArrayList<String>();
        try (var cursor = source.openLineCursor(first, count, operation())) {
            while (cursor.next()) { assertEquals(first + result.size(), cursor.lineNumber()); result.add(cursor.line().toString()); }
        }
        return result;
    }

    private static Charset charset(DocumentOpenMode mode) {
        return switch (mode) {
            case UTF_8 -> StandardCharsets.UTF_8;
            case UTF_16LE -> StandardCharsets.UTF_16LE;
            case UTF_16BE -> StandardCharsets.UTF_16BE;
            case WINDOWS_1251 -> Charset.forName("windows-1251");
            case CP866 -> Charset.forName("IBM866");
            case KOI8_R -> Charset.forName("KOI8-R");
            default -> throw new AssertionError(mode);
        };
    }
    private static StorageOperation operation() { return StorageOperation.untracked(); }
}
