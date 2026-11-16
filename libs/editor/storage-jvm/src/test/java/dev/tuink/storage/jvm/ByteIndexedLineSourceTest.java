package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.LogReadOptions;
import java.io.InterruptedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ByteIndexedLineSourceTest {
    @TempDir Path directory;

    @Test void physicalAnchorsMapUtf8AndBothUtf16OrdersAcrossBomScalarsCrLfAndEof() throws Exception {
        for (Charset charset : List.of(StandardCharsets.UTF_8, StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            String text = "α🙂\r\nЖtail\nend";
            int bom = charset == StandardCharsets.UTF_8 ? 3 : 2;
            Path file = directory.resolve(charset.name() + ".txt");
            Files.write(file, ("\ufeff" + text).getBytes(charset));
            DocumentOpenMode mode = charset == StandardCharsets.UTF_8 ? DocumentOpenMode.UTF_8
                : charset == StandardCharsets.UTF_16LE ? DocumentOpenMode.UTF_16LE : DocumentOpenMode.UTF_16BE;
            DocumentLoad loaded = PagedFileText.load(JvmDocumentStorage.resource(file), file, mode,
                Files.size(file), operation(), directory.resolve("cache"));
            try {
                var indexed = assertInstanceOf(ByteIndexedLineSource.class, loaded.source());
                assertNull(indexed.positionAtByteOffset(-1, operation()));
                for (int offset = 0; offset < bom; offset++) assertNull(indexed.positionAtByteOffset(offset, operation()));
                long rowStart = bom;
                List<String> lines = List.of("α🙂", "Жtail", "end");
                List<String> separators = List.of("\r\n", "\n", "");
                for (int line = 0; line < lines.size(); line++) {
                    String value = lines.get(line);
                    assertEquals(rowStart, indexed.lineStartByteOffset(line, operation()));
                    long position = rowStart;
                    for (int offset = 0; offset < value.length();) {
                        int units = Character.charCount(value.codePointAt(offset));
                        int bytes = value.substring(offset, offset + units).getBytes(charset).length;
                        for (int byteIndex = 0; byteIndex < bytes; byteIndex++)
                            assertEquals(new TextPosition(line, offset), indexed.positionAtByteOffset(position + byteIndex, operation()));
                        position += bytes;
                        offset += units;
                    }
                    assertEquals(new TextPosition(line, value.length()), indexed.positionAtByteOffset(position, operation()));
                    int separatorBytes = separators.get(line).getBytes(charset).length;
                    for (int byteIndex = 0; byteIndex < separatorBytes; byteIndex++)
                        assertEquals(new TextPosition(line, value.length()), indexed.positionAtByteOffset(position + byteIndex, operation()));
                    rowStart = position + separatorBytes;
                }
                assertEquals(new TextPosition(2, 3), indexed.positionAtByteOffset(Files.size(file), operation()));
                assertNull(indexed.positionAtByteOffset(Files.size(file) + 1, operation()));
                assertThrows(IndexOutOfBoundsException.class, () -> indexed.lineStartByteOffset(3, operation()));
                var cancelled = operation(); cancelled.requestCancellation();
                assertThrows(InterruptedIOException.class, () -> indexed.positionAtByteOffset(bom, cancelled));
                assertThrows(InterruptedIOException.class, () -> indexed.lineStartByteOffset(0, cancelled));
            } finally { ((PagedFileText) loaded.source()).discardUnpublished(); }
        }
    }

    @Test void byteMappingsStayBoundedToAnOldHistoryVersionAfterItsBackingGrows() throws Exception {
        Path file = Files.writeString(directory.resolve("history.log"), "first\npart");
        try (var reader = new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
            LogReadOptions.DEFAULT.withOpenMode(DocumentOpenMode.UTF_8), operation(), directory.resolve("cache"))) {
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) {
                old = frozen.prepare(DocumentOpenMode.UTF_8, new DocumentOpenContext(ResourceMode.MEMORY, operation()));
            }
            long oldBytes = Files.size(file);
            var oldIndexed = assertInstanceOf(ByteIndexedLineSource.class, old.source());
            assertEquals(new TextPosition(1, 4), oldIndexed.positionAtByteOffset(oldBytes, operation()));
            Files.writeString(file, "ial\nnew\n", StandardOpenOption.APPEND);
            var next = reader.extend(old, DocumentOpenMode.UTF_8, new DocumentOpenContext(ResourceMode.MEMORY, operation()));
            try {
                var indexed = assertInstanceOf(ByteIndexedLineSource.class, next.source());
                assertEquals(new TextPosition(1, 4), indexed.positionAtByteOffset(oldBytes, operation()));
                assertEquals(new TextPosition(2, 0), indexed.positionAtByteOffset(14, operation()));
                assertEquals(14, indexed.lineStartByteOffset(2, operation()));
                old.source().releaseRebuildableCaches();
                assertEquals(new TextPosition(1, 4), oldIndexed.positionAtByteOffset(oldBytes, operation()));
                assertNull(oldIndexed.positionAtByteOffset(oldBytes + 1, operation()));
                assertEquals("part", old.source().readLine(1, operation()).toString());
                assertEquals(new TextPosition(3, 0), indexed.positionAtByteOffset(Files.size(file), operation()));
            } finally {
                ((PagedFileText) old.source()).discardUnpublished();
                ((PagedFileText) next.source()).discardUnpublished();
            }
        }
    }
    private static StorageOperation operation() { return StorageOperation.untracked(); }
}
