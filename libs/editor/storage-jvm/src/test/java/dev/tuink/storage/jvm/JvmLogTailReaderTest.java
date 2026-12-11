package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.format.DocumentEncoding;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentSave;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.SaveAuthorization;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogDocumentStorage;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogReadOptions;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;

class JvmLogTailReaderTest {
    @TempDir Path directory;

    @ParameterizedTest
    @EnumSource(value = DocumentEncoding.class, names = {"UTF8_BOM", "UTF16LE_BOM", "UTF16BE_BOM"})
    void aCompleteFrameKeepsAbsoluteOffsetsPastTheBom(DocumentEncoding format) throws Exception {
        Path file = Files.writeString(directory.resolve("marked.log"), "\ufeffЖ\r\nend", format.charset());
        try (var reader = reader(file, small(DocumentOpenMode.DETECT))) {
            var frame = reader.poll(operation());
            assertEquals(format.bomKind(), frame.bomKind());
            assertTrue(frame.coversAllText());
            assertEquals(List.of("Ж", "end"), frame.lines());
            assertEquals(format.bomKind().bytes().length, frame.startByteOffset());
            assertEquals(List.of(frame.startByteOffset(), (long) "\ufeffЖ\r\n".getBytes(format.charset()).length),
                frame.lineByteOffsets());
            var plain = file("plain.log", "A\nend");
            Files.move(plain, file, StandardCopyOption.REPLACE_EXISTING);
            var rotated = reader.poll(operation());
            assertEquals(BomKind.NONE, rotated.bomKind());
            assertEquals(0, rotated.startByteOffset());
            assertTrue(rotated.coversAllText());
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"a\n", "ab\n"})
    void aWindowStartingOnALineBoundaryCanStillOmitText(String prefix) throws Exception {
        Path file = file("partial.log", prefix + "x".repeat(16));
        try (var reader = reader(file, new LogReadOptions(DocumentOpenMode.DETECT, 5, 16, 32))) {
            var frame = reader.poll(operation());
            assertEquals(prefix.length(), frame.startByteOffset());
            assertFalse(frame.leadingPartial());
            assertFalse(frame.coversAllText());
        }
    }

    @Test
    void opensAtEofAndKeepsBoundedImmutableFramesWhenAppending() throws Exception {
        Path file = file("many.log", "old\n".repeat(1000) + "tail\n");
        var options = new LogReadOptions(DocumentOpenMode.UTF_8, 5, 128, 32);
        try (var reader = reader(file, options)) {
            var first = reader.poll(operation());
            assertEquals(LogFrame.Change.INITIAL, first.change());
            assertEquals("UTF-8", first.encodingName());
            assertEquals(1, first.generation());
            assertEquals(List.of("old", "old", "old", "tail", ""), first.lines());
            assertTrue(first.leadingPartial());
            assertFalse(first.trailingPartial());
            assertEquals(Files.size(file), first.endByteOffset());
            assertSame(first, reader.poll(operation()));
            append(file, "partial");
            var next = reader.poll(operation());
            assertEquals(LogFrame.Change.APPEND, next.change());
            assertEquals(first.generation(), next.generation());
            assertTrue(next.sequence() > first.sequence());
            assertEquals("partial", next.lines().getLast());
            assertTrue(next.trailingPartial());
            assertEquals("", first.lines().getLast());
            assertThrows(UnsupportedOperationException.class, () -> next.lines().add("outside"));
            assertTrue(next.lines().size() <= options.maximumLines());
            assertTrue(next.lines().stream().mapToInt(String::length).sum() <= options.maximumCodeUnits());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {31, 32, 86})
    void aRepairedTailIsReadAgainEvenWhenItsLastBytesNeverChanged(int trailingBytes) throws Exception {
        Path file = file("repaired.log", "base\n");
        try (var reader = reader(file, small(DocumentOpenMode.UTF_8))) {
            var before = reader.poll(operation());
            Files.write(file, new byte[] {(byte) 0xff}, StandardOpenOption.APPEND);
            String suffix = "x".repeat(trailingBytes);
            append(file, suffix);
            assertThrows(IOException.class, () -> reader.poll(operation()));
            assertThrows(IOException.class, () -> reader.poll(operation()));
            try (var channel = java.nio.channels.FileChannel.open(file, StandardOpenOption.WRITE)) {
                channel.write(java.nio.ByteBuffer.wrap(new byte[] {'Z'}), before.observedBytes());
            }
            var repaired = reader.poll(operation());
            assertEquals(List.of("base", "Z" + suffix), repaired.lines());
            assertEquals(before.generation(), repaired.generation());
            assertEquals(List.of("base", ""), before.lines());
            assertSame(repaired, reader.poll(operation()));
            append(file, "\nfooter");
            assertEquals(List.of("base", "Z" + suffix, "footer"), reader.poll(operation()).lines());
        }
    }

    @ParameterizedTest
    @ValueSource(booleans = {false, true})
    void aFailedSlidingWindowCanRecoverAfterRepairOrRollbackOfTheAppend(boolean rollback) throws Exception {
        Path file = file("sliding.log", "boundary\n" + "Ж🙂\n".repeat(20));
        var options = new LogReadOptions(DocumentOpenMode.UTF_8, 24, 64, 128);
        try (var reader = reader(file, options)) {
            var before = reader.poll(operation());
            Files.write(file, new byte[] {(byte) 0xff}, StandardOpenOption.APPEND);
            append(file, "x".repeat(33));
            assertThrows(IOException.class, () -> reader.poll(operation()));
            append(file, "\nnext");
            assertThrows(IOException.class, () -> reader.poll(operation()));
            try (var channel = java.nio.channels.FileChannel.open(file, StandardOpenOption.WRITE)) {
                if (rollback) channel.truncate(before.observedBytes());
                else channel.write(java.nio.ByteBuffer.wrap(new byte[] {'Z'}), before.observedBytes());
            }
            var recovered = reader.poll(operation());
            try (var fresh = reader(file, options)) {
                var reference = fresh.poll(operation());
                assertEquals(reference.lines(), recovered.lines());
                assertEquals(reference.lineByteOffsets(), recovered.lineByteOffsets());
                assertEquals(reference.leadingPartial(), recovered.leadingPartial());
            }
            assertEquals(before.generation(), recovered.generation());
            assertSame(recovered, reader.poll(operation()));
        }
    }

    @Test
    void fragmentedUtf8AndCrLfNeverPublishBrokenSurrogatesOrDuplicateLines() throws Exception {
        Path file = file("fragmented.log", "first\r");
        byte[] smile = "😀".getBytes(StandardCharsets.UTF_8);
        try (var reader = reader(file, small(DocumentOpenMode.UTF_8))) {
            assertEquals(List.of("first", ""), reader.poll(operation()).lines());
            append(file, "\n");
            Files.write(file, new byte[] {smile[0], smile[1]}, StandardOpenOption.APPEND);
            var partial = reader.poll(operation());
            assertEquals(List.of("first", ""), partial.lines());
            assertTrue(partial.trailingPartial());
            assertFalse(partial.coversAllText());
            assertEquals(Files.size(file) - 2, partial.endByteOffset());
            Files.write(file, new byte[] {smile[2], smile[3], '\r'}, StandardOpenOption.APPEND);
            assertEquals(List.of("first", "😀", ""), reader.poll(operation()).lines());
            append(file, "\nnext");
            var completed = reader.poll(operation());
            assertEquals(List.of("first", "😀", "next"), completed.lines());
            assertTrue(completed.coversAllText());
            assertEquals(Files.size(file), completed.endByteOffset());
        }
    }

    @Test
    void aLongUnicodeLineUsesOnlyTheBoundedSuffixAcrossByteAndCharacterCuts() throws Exception {
        Path file = file("long.log", "HEAD" + "😀Ж漢".repeat(1000) + "TAIL");
        try (var reader = reader(file, new LogReadOptions(DocumentOpenMode.UTF_8, 3, 64, 11))) {
            var first = reader.poll(operation());
            assertEquals(1, first.lines().size());
            assertTrue(first.lines().getFirst().endsWith("TAIL"));
            assertTrue(first.lines().getFirst().length() <= 11);
            assertTrue(first.leadingPartial());
            assertTrue(first.trailingPartial());
            append(file, "😀END");
            var next = reader.poll(operation());
            assertTrue(next.lines().getFirst().endsWith("😀END"));
            assertTrue(next.lines().getFirst().length() <= 11);
            assertFalse(next.lines().getFirst().contains("\ufffd"));
        }
    }

    @Test
    void truncationRotationAndSameLengthRewriteStartNewGenerations() throws Exception {
        Path file = file("changes.log", "original\nold-tail");
        try (var reader = reader(file, small(DocumentOpenMode.DETECT))) {
            var original = reader.poll(operation());
            Files.writeString(file, "new");
            var truncated = reader.poll(operation());
            assertEquals(original.generation() + 1, truncated.generation());
            assertEquals(LogFrame.Change.TRUNCATED, truncated.change());
            assertEquals(List.of("new"), truncated.lines());
            Files.writeString(file, "NEW");
            var rewritten = reader.poll(operation());
            assertEquals(truncated.generation() + 1, rewritten.generation());
            assertEquals(LogFrame.Change.TRUNCATED, rewritten.change());
            Path replacement = file("replacement", "rotated\n");
            Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
            var rotated = reader.poll(operation());
            assertEquals(rewritten.generation() + 1, rotated.generation());
            assertEquals(LogFrame.Change.ROTATED, rotated.change());
            assertEquals(List.of("rotated", ""), rotated.lines());
            assertEquals(List.of("original", "old-tail"), original.lines());
        }
    }

    @Test
    void utf16BoundariesAndLegacyAutoFallbackMatchTheirSupportedDecoders() throws Exception {
        for (DocumentOpenMode mode : List.of(DocumentOpenMode.UTF_16LE, DocumentOpenMode.UTF_16BE)) {
            Charset charset = mode == DocumentOpenMode.UTF_16LE ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE;
            Path file = directory.resolve(mode + ".log");
            Files.write(file, ("\ufefffirst\r\n" + "Ж漢\r\n".repeat(50) + "last").getBytes(charset));
            try (var reader = reader(file, new LogReadOptions(mode, 5, 65, 32))) {
                var first = reader.poll(operation());
                assertEquals(charset.name(), first.encodingName());
                assertEquals("last", first.lines().getLast());
                byte[] smile = "😀".getBytes(charset);
                Files.write(file, java.util.Arrays.copyOf(smile, 3), StandardOpenOption.APPEND);
                var partial = reader.poll(operation());
                assertEquals("last", partial.lines().getLast());
                assertEquals(Files.size(file) - 3, partial.endByteOffset());
                try (var capture = reader.freeze(operation())) {
                    assertEquals(partial.endByteOffset(), capture.byteCount());
                    var loaded = capture.prepare(mode, new DocumentOpenContext(ResourceMode.MEMORY, operation()));
                    assertEquals(charset, loaded.metadata().charset());
                    assertEquals("last", loaded.source().readLine(loaded.source().lineCount() - 1, operation()).toString());
                    ((PagedFileText) loaded.source()).discardUnpublished();
                }
                Files.write(file, new byte[] {smile[3]}, StandardOpenOption.APPEND);
                assertEquals("last😀", reader.poll(operation()).lines().getLast());
            }
        }
        Path legacy = directory.resolve("legacy.log");
        Files.write(legacy, "Привет\r\nконец".getBytes(Charset.forName("windows-1251")));
        try (var reader = reader(legacy, small(DocumentOpenMode.DETECT))) {
            var first = reader.poll(operation());
            assertEquals("windows-1251", first.encodingName());
            assertEquals(List.of("Привет", "конец"), first.lines());
        }
        for (DocumentOpenMode mode : List.of(DocumentOpenMode.CP866, DocumentOpenMode.KOI8_R)) {
            Files.write(legacy, "Привет\nконец".getBytes(Charset.forName(mode == DocumentOpenMode.CP866 ? "IBM866" : "KOI8-R")));
            try (var reader = reader(legacy, small(mode))) {
                assertEquals(List.of("Привет", "конец"), reader.poll(operation()).lines());
            }
        }
    }

    @Test
    void malformedExplicitInputIsRecoverableAndCancellationDoesNotPublishAnotherFrame() throws Exception {
        Path file = file("invalid.log", "valid\n");
        try (var reader = reader(file, small(DocumentOpenMode.UTF_8))) {
            var valid = reader.poll(operation());
            Files.write(file, new byte[] {(byte) 0xff}, StandardOpenOption.APPEND);
            assertThrows(IOException.class, () -> reader.poll(operation()));
            assertEquals(List.of("valid", ""), valid.lines());
            try (var capture = reader.freeze(operation())) {
                assertThrows(IOException.class, () -> capture.prepare(DocumentOpenMode.UTF_8,
                    new DocumentOpenContext(ResourceMode.MEMORY, operation())));
                assertEquals(0, privateFiles(), "Strict frozen preparation must fail and remove malformed backing");
            }
            StorageOperation cancelled = operation();
            cancelled.requestCancellation();
            assertThrows(InterruptedIOException.class, () -> reader.poll(cancelled));
            Files.writeString(file, "recovered\n");
            assertEquals(List.of("recovered", ""), reader.poll(operation()).lines());
        }
    }

    @Test
    void finiteFreezeAdoptsOnePrivateFileKeepsOriginalIdentityAndRefusesSavingOverAppends() throws Exception {
        Path file = file("freeze.log", "before\n");
        Files.write(file, new byte[] {(byte) 0xe2, (byte) 0x82}, StandardOpenOption.APPEND);
        try (var reader = reader(file, small(DocumentOpenMode.UTF_8))) {
            var before = reader.poll(operation());
            try (var capture = reader.freeze(operation())) {
                assertEquals(before.generation(), capture.generation());
                assertEquals(before.endByteOffset(), capture.byteCount());
                assertEquals(1, privateFiles());
                Files.write(file, new byte[] {(byte) 0xac, '\n'}, StandardOpenOption.APPEND);
                assertEquals(List.of("before", "€", ""), reader.poll(operation()).lines());
                var loaded = capture.prepare(DocumentOpenMode.UTF_8,
                    new DocumentOpenContext(ResourceMode.MEMORY, operation()));
                assertEquals(1, privateFiles(), "Preparation must adopt rather than copy its frozen backing again");
                assertEquals(file, JvmDocumentStorage.pathOf(loaded.resource()));
                assertEquals(capture.byteCount(), JvmDocumentStorage.baselineOf(loaded.baseline()).byteSize());
                assertEquals("before", loaded.source().readLine(0, operation()).toString());
                assertEquals("", loaded.source().readLine(1, operation()).toString());
                var save = DocumentSave.fromSource(loaded.resource(), loaded.source(), loaded.metadata(),
                    loaded.baseline(), SaveDisposition.REPLACE_EXISTING);
                assertThrows(IOException.class,
                    () -> loaded.resource().storage().write(save, new SaveAuthorization.Current(), operation()));
                capture.close();
                assertEquals("before", loaded.source().readLine(0, operation()).toString(),
                    "Closing the capture must not invalidate its prepared immutable document");
                ((PagedFileText) loaded.source()).discardUnpublished();
            }
            append(file, "still-following");
            assertEquals("still-following", reader.poll(operation()).lines().getLast());
        }
        assertEquals(0, privateFiles());
    }

    @Test
    void closingOrCancellingUnpreparedCapturesReleasesTheirPrivateBacking() throws Exception {
        Path file = file("release.log", "original\n");
        try (var reader = reader(file, small(DocumentOpenMode.UTF_8))) {
            reader.poll(operation());
            var capture = reader.freeze(operation());
            assertEquals(1, privateFiles());
            capture.close();
            assertEquals(0, privateFiles());
            assertThrows(IOException.class, () -> capture.prepare(DocumentOpenMode.UTF_8,
                new DocumentOpenContext(ResourceMode.AUTO, operation())));
            StorageOperation cancelled = operation();
            cancelled.requestCancellation();
            assertThrows(InterruptedIOException.class, () -> reader.freeze(cancelled));
            assertEquals(0, privateFiles());
        }
        var resource = JvmDocumentStorage.resource(file);
        assertEquals(Files.size(file), ((LogDocumentStorage) resource.storage()).size(resource, operation()));
    }

    private JvmLogTailReader reader(Path file, LogReadOptions options) throws IOException {
        return new JvmLogTailReader(JvmDocumentStorage.resource(file), file, options, operation(), directory.resolve("cache"));
    }
    private static LogReadOptions small(DocumentOpenMode mode) { return new LogReadOptions(mode, 20, 256, 128); }
    private Path file(String name, String text) throws IOException { return Files.writeString(directory.resolve(name), text); }
    private static void append(Path file, String text) throws IOException { Files.writeString(file, text, StandardOpenOption.APPEND); }
    private static StorageOperation operation() { return StorageOperation.untracked(); }
    private long privateFiles() throws IOException {
        if (!Files.isDirectory(directory.resolve("cache"))) return 0;
        try (var files = Files.list(directory.resolve("cache"))) { return files.filter(path -> path.toString().endsWith(".text")).count(); }
    }
}
