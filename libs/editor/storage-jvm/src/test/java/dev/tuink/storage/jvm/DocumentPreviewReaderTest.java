package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.*;

import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.StorageOperation;
import java.io.InterruptedIOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DocumentPreviewReaderTest {
    @TempDir Path directory;

    @Test void ordinaryPreviewUsesTwoThousandHeadAndTwoHundredTailLinesWithCrLfAndAnEmptyEofLine() throws Exception {
        Path file = directory.resolve("lines.txt");
        StringBuilder text = new StringBuilder();
        for (int line = 0; line < 1000; line++) text.append("line-").append(line).append("\r\n");
        Files.writeString(file, text);
        var context = context();
        assertNotNull(DocumentPreviewReader.capture(file, DocumentOpenMode.DETECT, context));
        DocumentOpenPreview preview = context.preview();
        assertEquals(1001, preview.headLines().size());
        assertEquals(200, preview.tailLines().size());
        assertEquals("line-0", preview.headLines().getFirst());
        assertEquals("", preview.headLines().getLast());
        assertEquals("line-801", preview.tailLines().getFirst());
        assertEquals("", preview.tailLines().getLast());
        assertFalse(preview.headTruncated());
        assertTrue(preview.tailTruncated());
    }

    @Test void veryLongSingleLineKeepsOnlyBoundedPrefixesAndSuffixes() throws Exception {
        Path file = directory.resolve("long.txt");
        String text = "HEAD" + "🙂Ж漢".repeat(600_000) + "TAIL";
        Files.writeString(file, text);
        var context = context();
        DocumentPreviewReader.capture(file, DocumentOpenMode.UTF_8, context);
        var preview = context.preview();
        assertNotNull(preview);
        assertTrue(preview.headLines().getFirst().startsWith("HEAD"));
        assertTrue(preview.tailLines().getLast().endsWith("TAIL"));
        assertTrue(preview.headTruncated());
        assertTrue(preview.tailTruncated());
        assertTrue(preview.headLines().stream().mapToInt(String::length).sum() <= DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT);
        assertTrue(preview.tailLines().stream().mapToInt(String::length).sum() <= DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT);
        assertFalse(preview.headLines().getFirst().contains("\ufffd"));
        assertFalse(preview.tailLines().getLast().contains("\ufffd"));
    }

    @Test void seekSamplesKeepUtf16CharacterAndCrLfBoundaries() throws Exception {
        for (var charset : List.of(StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE)) {
            Path file = directory.resolve(charset.name() + ".txt");
            String text = "начало\r\n" + "🙂漢é\r\n".repeat(30_000) + "конец";
            byte[] body = text.getBytes(charset);
            byte[] encoded = new byte[body.length + 2];
            encoded[0] = charset == StandardCharsets.UTF_16LE ? (byte) 0xff : (byte) 0xfe;
            encoded[1] = charset == StandardCharsets.UTF_16LE ? (byte) 0xfe : (byte) 0xff;
            System.arraycopy(body, 0, encoded, 2, body.length);
            Files.write(file, encoded);
            var context = context();
            DocumentPreviewReader.capture(file, DocumentOpenMode.DETECT, context);
            assertEquals(charset.name(), context.preview().encodingName());
            assertEquals("начало", context.preview().headLines().getFirst());
            assertEquals("конец", context.preview().tailLines().getLast());
            assertFalse(context.preview().provisionalEncoding());
        }
    }

    @Test void aLateAutoEncodingFallbackReplacesProvisionalTextOnlyAfterValidation() throws Exception {
        Path file = directory.resolve("late.txt");
        byte[] beginning = "Привет\n".getBytes(StandardCharsets.UTF_8);
        byte[] bytes = new byte[DocumentOpenPreview.MAX_BYTES_PER_FRAGMENT * 3];
        java.util.Arrays.fill(bytes, (byte) 'a');
        System.arraycopy(beginning, 0, bytes, 0, beginning.length);
        bytes[bytes.length / 2] = (byte) 0xff;
        bytes[bytes.length - 1] = (byte) '\n';
        Files.write(file, bytes);
        var context = context();
        var captured = DocumentPreviewReader.capture(file, DocumentOpenMode.DETECT, context);
        assertEquals("UTF-8", context.preview().encodingName());
        assertTrue(context.preview().provisionalEncoding());
        var resource = JvmDocumentStorage.resource(file);
        var loaded = resource.storage().load(resource, DocumentOpenMode.DETECT, false);
        DocumentPreviewReader.complete(captured, loaded, context);
        assertEquals(Charset.forName("windows-1251").name(), context.preview().encodingName());
        assertTrue(context.preview().reconciled());
        assertTrue(context.preview().changed());
        assertEquals(new String(beginning, Charset.forName("windows-1251")).stripTrailing(), context.preview().headLines().getFirst());
        assertArrayEquals(bytes, Files.readAllBytes(file));
    }

    @Test void rotationDuringPreparationIsReconciledAgainstTheLoadedSnapshot() throws Exception {
        Path file = directory.resolve("rotated.txt");
        Files.writeString(file, "old\nold-tail\n");
        var context = context();
        var captured = DocumentPreviewReader.capture(file, DocumentOpenMode.DETECT, context);
        Path replacement = directory.resolve("replacement");
        Files.writeString(replacement, "new\nnew-tail\n");
        Files.move(replacement, file, StandardCopyOption.REPLACE_EXISTING);
        var resource = JvmDocumentStorage.resource(file);
        var loaded = resource.storage().load(resource, DocumentOpenMode.DETECT, false);
        DocumentPreviewReader.complete(captured, loaded, context);
        assertEquals(List.of("new", "new-tail", ""), context.preview().headLines());
        assertTrue(context.preview().changed());
        assertTrue(context.preview().reconciled());
    }

    @Test void disabledOrCancelledSamplingDoesNotOpenThePath() throws Exception {
        Path absent = directory.resolve("absent");
        assertNull(DocumentPreviewReader.capture(absent, DocumentOpenMode.DETECT,
            new DocumentOpenContext(ResourceMode.AUTO, StorageOperation.untracked())));
        var context = context();
        context.operation().requestCancellation();
        assertThrows(InterruptedIOException.class, () -> DocumentPreviewReader.capture(absent, DocumentOpenMode.DETECT, context));
        assertNull(context.preview());
    }

    @Test void cancellationAfterSamplingHidesFragmentsAndStopsReconciliation() throws Exception {
        Path file = directory.resolve("cancelled.txt");
        Files.writeString(file, "head\ntail\n");
        var context = context();
        var capture = DocumentPreviewReader.capture(file, DocumentOpenMode.DETECT, context);
        assertNotNull(context.preview());
        var resource = JvmDocumentStorage.resource(file);
        var loaded = resource.storage().load(resource, DocumentOpenMode.DETECT, false);
        context.operation().requestCancellation();
        assertNull(context.preview());
        assertThrows(InterruptedIOException.class, () -> DocumentPreviewReader.complete(capture, loaded, context));
    }

    private static DocumentOpenContext context() {
        return new DocumentOpenContext(ResourceMode.AUTO,
            new StorageOperation(StorageOperation.Phase.STAGING), true);
    }
}
