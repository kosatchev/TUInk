package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogReadOptions;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmLogByteAccessTest {
    @TempDir Path directory;

    private JvmLogTailReader open(Path path) throws IOException {
        return new JvmLogTailReader(JvmDocumentStorage.resource(path), path, LogReadOptions.DEFAULT,
            StorageOperation.untracked(), directory.resolve("cache"));
    }

    @Test void sparseHalfTerabyteUsesLongOffsetsAndKeepsTheSearchBoundedToItsFrame() throws Exception {
        Path path = directory.resolve("large.log");
        long position = 250L << 30;
        try (var file = new RandomAccessFile(path.toFile(), "rw")) {
            file.seek(position - 1);
            file.write("\nцентр 😀\n".getBytes(StandardCharsets.UTF_8));
            file.seek(500L << 30);
            file.writeBytes("\nlast\n");
        }
        try (var reader = open(path)) {
            var frame = reader.poll(StorageOperation.untracked());
            var access = reader.byteAccess().orElseThrow();
            for (var literal : new String[] {"", "центр"}) {
                var page = access.locate(frame, literal.isEmpty() ? position : position - 128, literal,
                    StorageOperation.untracked()).orElseThrow();
                assertEquals(position, page.target());
                assertEquals("центр 😀", page.lines().get(page.row()));
                assertEquals(position, page.offsets().get(page.row()));
                assertEquals(0, page.firstLine());
                assertTrue(page.end() - page.start() <= JvmLogByteAccess.BLOCK + 4);
            }
            Files.writeString(path, "NEW", StandardOpenOption.APPEND);
            assertTrue(access.locate(frame, frame.endByteOffset() - 3, "NEW", StorageOperation.untracked()).isEmpty());
            var grown = reader.poll(StorageOperation.untracked());
            assertEquals(frame.endByteOffset(), access.locate(grown, frame.endByteOffset(), "NEW",
                StorageOperation.untracked()).orElseThrow().target());
            Files.writeString(path, "truncated");
            assertThrows(IOException.class, () -> access.locate(grown, position, "", StorageOperation.untracked()));
            var next = reader.poll(StorageOperation.untracked());
            assertEquals("truncated", access.locate(next, 0, "", StorageOperation.untracked()).orElseThrow().lines().getFirst());
            assertFalse(Files.exists(directory.resolve("cache")));
        }
    }

    @Test void searchRetainsPartialPrefixesAndOverlappingHitsAtBlockBoundaries() throws Exception {
        int block = JvmLogByteAccess.BLOCK;
        String text = "x".repeat(block - 5) + "abababaca" + "x".repeat(block) + "ababa!";
        Path path = Files.writeString(directory.resolve("overlap.log"), text);
        try (var reader = open(path)) {
            var op = StorageOperation.untracked();
            var frame = reader.poll(op);
            var access = reader.byteAccess().orElseThrow();
            for (String query : new String[] {"!", "ab", "aba", "ababaca", "ababa!", "ababacb", "x".repeat(4095) + "a"}) {
                for (int from : new int[] {0, 3, block - 4, block - 1, block, text.length() - 5, text.length()}) {
                    long expected = text.indexOf(query, from);
                    var result = access.locate(frame, from, query, op);
                    assertEquals(expected, result.isPresent() ? result.get().target() : -1,
                        () -> "query length " + query.length() + " from " + from);
                }
            }
        }
    }

    @Test void unalignedUtf16BytesCannotHideTheNextAlignedMatch() throws Exception {
        for (var charset : new java.nio.charset.Charset[] {StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE}) {
            // Both byte orders contain an unaligned encoding of AB before the real text.
            String prefix = "\ufeff\u0100\u4100\u4200\u0100";
            Path file = Files.writeString(directory.resolve("wide.log"), prefix + "ABABA", charset);
            try (var reader = open(file)) {
                var op = StorageOperation.untracked();
                var frame = reader.poll(op);
                var access = reader.byteAccess().orElseThrow();
                long first = prefix.getBytes(charset).length;
                assertEquals(first, access.locate(frame, 3, "AB", op).orElseThrow().target());
                assertEquals(first + 4, access.locate(frame, first + 1, "ABA", op).orElseThrow().target());
            }
        }
    }

    @Test void streamingSearchCrossesBlocksAndIndexesCrLfWithoutSplittingUnicode() throws Exception {
        for (var encoding : new java.nio.charset.Charset[] {StandardCharsets.UTF_8, StandardCharsets.UTF_16LE,
                StandardCharsets.UTF_16BE}) {
            int scale = encoding == StandardCharsets.UTF_8 ? 1 : 2;
            String prefix = (scale == 2 ? "\ufeff" : "") + "a".repeat(JvmLogByteAccess.BLOCK / scale - (scale == 2 ? 2 : 1))
                + "\r\n" + "b".repeat(JvmLogByteAccess.BLOCK / scale - 3);
            String content = prefix + "😀Ж" + "я😀\n".repeat(20000);
            Path file = Files.writeString(directory.resolve("log"), content, encoding);
            try (var reader = open(file)) {
                var op = StorageOperation.untracked();
                var frame = reader.poll(op);
                var access = reader.byteAccess().orElseThrow();
                var page = access.locate(frame, 0, "😀Ж", op).orElseThrow();
                assertEquals(prefix.getBytes(encoding).length, page.target());
                assertEquals(2, page.firstLine() + page.row());
                assertTrue(page.lines().get(page.row()).startsWith("😀Ж", page.column()));
                assertTrue(page.leadingPartial());
                assertTrue(access.locate(frame, page.target() + 1, "😀Ж", op).isEmpty());
                assertTrue(access.locate(frame, 0, "", op).orElseThrow().lines().getFirst().startsWith("aaa"));
                var cancelled = new StorageOperation(StorageOperation.Phase.STAGING);
                cancelled.requestCancellation();
                assertThrows(java.io.InterruptedIOException.class, () -> access.locate(frame, 0, "missing", cancelled));
            }
        }
    }
}
