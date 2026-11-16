package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.*;
import dev.tuink.editor.storage.log.*;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class JvmLogDecodingCoordinationTest {
    private static final Charset LEGACY = Charset.forName("windows-1251");
    @TempDir Path directory;

    @Test void fullFallbackReDecodesTheUnchangedTailAndSubsequentAppendReusesItsHistory() throws Exception {
        Path file = lateMalformedFile();
        try (var reader = reader(file, DocumentOpenMode.DETECT)) {
            var before = reader.poll(operation());
            assertEquals("UTF-8", before.encodingName());
            assertEquals("Ж-TAIL", before.lines().getLast());
            var context = context();
            DocumentLoad old;
            try (var frozen = reader.freeze(operation())) { old = frozen.prepare(DocumentOpenMode.DETECT, context); }
            assertEquals(LEGACY, old.metadata().charset());
            assertEquals(2, context.readyRange().decoderRevision());
            var recoded = reader.poll(operation());
            assertEquals(before.generation(), recoded.generation());
            assertTrue(recoded.sequence() > before.sequence(), "the cached UTF-8 tail must be invalidated without an append");
            assertEquals(LEGACY.name(), recoded.encodingName());
            assertEquals(legacy("Ж-TAIL"), recoded.lines().getLast());
            assertEquals("Ж-TAIL", before.lines().getLast(), "a captured frame keeps its former decoding");
            assertSame(recoded, reader.poll(operation()));
            int lines = old.source().lineCount();
            Files.writeString(file, "\nЖ-APPEND\n", StandardOpenOption.APPEND);
            assertEquals(LEGACY.name(), reader.poll(operation()).encodingName());
            var continued = context();
            continued.generation(before.generation()); continued.resumeDecoding(context.readyRange());
            var next = reader.extend(old, DocumentOpenMode.DETECT, continued);
            assertEquals(1, privateFiles(), "a compatible decoder must retain the same backing, not recapture history");
            assertEquals(context.readyRange().decoderRevision(), continued.readyRange().decoderRevision());
            assertEquals(legacy("Ж-APPEND"), next.source().readLine(lines, operation()).toString());
            assertEquals(legacy("Ж-TAIL"), old.source().readLine(lines - 1, operation()).toString());
            assertEquals(lines + 2, next.source().lineCount());
            assertTrue(((PagedFileText) next.source()).metrics().decodedUtf16Units() < 256 * 1024,
                "the prepared successor warms bounded pages instead of materializing the old history");
            ((PagedFileText) old.source()).discardUnpublished();
            ((PagedFileText) next.source()).discardUnpublished();
        }
    }

    @Test void decoderCallbackPrecedesTheFirstFallbackRangeAndWorksWithoutPreviewPublication() throws Exception {
        Path file = lateMalformedFile();
        for (boolean preview : List.of(true, false)) {
            try (var reader = reader(file, DocumentOpenMode.DETECT)) {
                long generation = reader.poll(operation()).generation();
                var context = new DocumentOpenContext(ResourceMode.MEMORY, operation(), preview, DocumentPreviewPolicy.LOG);
                var fallback = new AtomicBoolean();
                try (var input = FileChannel.open(file, StandardOpenOption.READ);
                     var frozen = JvmFrozenLogSnapshot.capture(JvmDocumentStorage.resource(file), file, generation,
                         Files.size(file), input, Files.readAttributes(file, BasicFileAttributes.class), operation(),
                         directory.resolve("cache"), selected -> {
                             reader.preparedDecoding(generation, selected);
                             try {
                                 var live = reader.poll(operation());
                                 assertEquals(selected == DocumentOpenMode.UTF_8 ? "UTF-8" : LEGACY.name(), live.encodingName());
                                 if (selected == DocumentOpenMode.WINDOWS_1251) {
                                     fallback.set(true);
                                     if (preview) {
                                         assertNotNull(context.readyRange());
                                         assertEquals("UTF-8", context.readyRange().encodingName(),
                                             "the live decoder changes before fallback can publish its first prefix");
                                     }
                                 }
                             } catch (IOException failure) { throw new UncheckedIOException(failure); }
                         })) {
                    var loaded = frozen.prepare(DocumentOpenMode.DETECT, context);
                    assertTrue(fallback.get());
                    assertEquals(LEGACY, loaded.metadata().charset());
                    assertEquals(LEGACY.name(), reader.poll(operation()).encodingName());
                    ((PagedFileText) loaded.source()).discardUnpublished();
                }
            }
        }
    }

    @Test void aLateOldSnapshotCannotChangeTheDecoderOfARotatedGeneration() throws Exception {
        Path file = lateMalformedFile();
        try (var reader = reader(file, DocumentOpenMode.DETECT);
             var frozen = reader.freeze(operation())) {
            long oldGeneration = frozen.generation();
            Path replacement = Files.writeString(directory.resolve("replacement.log"), "Ж-NEW\n");
            Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
            var current = reader.poll(operation());
            assertEquals(oldGeneration + 1, current.generation());
            assertEquals("UTF-8", current.encodingName());
            var loaded = frozen.prepare(DocumentOpenMode.DETECT, context());
            assertEquals(LEGACY, loaded.metadata().charset());
            assertSame(current, reader.poll(operation()), "old-generation callbacks must leave the new cached decoder intact");
            ((PagedFileText) loaded.source()).discardUnpublished();
        }
    }

    @Test void preparingWithAnotherModeCannotOverrideAnExplicitTailDecoder() throws Exception {
        Charset selected = Charset.forName("IBM866");
        Path file = Files.write(directory.resolve("explicit.log"), "Ж-tail".getBytes(selected));
        try (var reader = reader(file, DocumentOpenMode.CP866)) {
            var before = reader.poll(operation());
            assertEquals(selected.name(), before.encodingName());
            try (var frozen = reader.freeze(operation())) {
                var loaded = frozen.prepare(DocumentOpenMode.WINDOWS_1251, context());
                assertEquals(LEGACY, loaded.metadata().charset());
                assertSame(before, reader.poll(operation()));
                assertEquals("Ж-tail", before.lines().getLast());
                ((PagedFileText) loaded.source()).discardUnpublished();
            }
        }
    }

    private Path lateMalformedFile() throws IOException {
        Path file = directory.resolve("late-fallback.log");
        byte[] block = ("a".repeat(127) + "\n").repeat(64).getBytes(StandardCharsets.UTF_8);
        try (var output = Files.newOutputStream(file)) {
            output.write("Ж-HEAD\n".getBytes(StandardCharsets.UTF_8));
            for (int i = 0; i < 768; i++) output.write(block);
            output.write("Ж-TAIL".getBytes(StandardCharsets.UTF_8));
        }
        try (var output = FileChannel.open(file, StandardOpenOption.WRITE)) {
            output.write(ByteBuffer.wrap(new byte[] {(byte) 0xff}), 3L * 1024 * 1024 + 16);
        }
        return file;
    }

    private JvmLogTailReader reader(Path file, DocumentOpenMode mode) throws IOException {
        return new JvmLogTailReader(JvmDocumentStorage.resource(file), file,
            LogReadOptions.DEFAULT.withOpenMode(mode), operation(), directory.resolve("cache"));
    }
    private DocumentOpenContext context() {
        return new DocumentOpenContext(ResourceMode.MEMORY, operation(), true, DocumentPreviewPolicy.LOG);
    }
    private static String legacy(String utf8) { return new String(utf8.getBytes(StandardCharsets.UTF_8), LEGACY); }
    private static StorageOperation operation() { return StorageOperation.untracked(); }
    private long privateFiles() throws IOException {
        try (var files = Files.list(directory.resolve("cache"))) {
            return files.filter(path -> path.toString().endsWith(".text")).count();
        }
    }
}
