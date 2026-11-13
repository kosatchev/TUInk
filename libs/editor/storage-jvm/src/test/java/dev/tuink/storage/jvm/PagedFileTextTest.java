package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.core.DocumentCodec;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.CanonicalTextWriter;
import dev.tuink.editor.storage.StorageOperation;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagedFileTextTest {
    @TempDir Path directory;

    @Test
    void equallyFrequentSeparatorsKeepTheFirstEncounteredDefaultLikeTheResidentCodec() throws Exception {
        List<String> inputs = List.of("", "a\nb\rc\r\nd", "a\nb\r\nc\rd", "a\rb\nc\r\nd",
            "a\rb\r\nc\nd", "a\r\nb\nc\rd", "a\r\nb\rc\nd",
            "a\nb\rc\r\nd\re\r\nf", "a\nb\r\nc\rd\r\ne\rf");
        for (int index = 0; index < inputs.size(); index++) {
            byte[] bytes = inputs.get(index).getBytes(StandardCharsets.UTF_8);
            Path original = directory.resolve("mixed-tie-" + index + ".txt");
            Files.write(original, bytes);
            var expected = DocumentCodec.read(new ByteArrayInputStream(bytes), DocumentOpenMode.UTF_8,
                new DocumentCodec.LoadLimits(DocumentCodec.MAX_LOAD_BYTES, Long.MAX_VALUE), original.toString());
            assertEquals(expected.metadata().defaultLineSeparator(),
                load(original, DocumentOpenMode.UTF_8).metadata().defaultLineSeparator(), "case " + index);
        }
    }

    @Test
    void indexedFormatsMatchTheExistingStrictCodecAcrossPageAndCrLfBoundaries() throws Exception {
        for (DocumentOpenMode mode : List.of(DocumentOpenMode.UTF_8, DocumentOpenMode.UTF_16LE,
            DocumentOpenMode.UTF_16BE, DocumentOpenMode.WINDOWS_1251, DocumentOpenMode.CP866,
            DocumentOpenMode.KOI8_R)) {
            Charset charset = switch (mode) {
                case UTF_8 -> StandardCharsets.UTF_8;
                case UTF_16LE -> StandardCharsets.UTF_16LE;
                case UTF_16BE -> StandardCharsets.UTF_16BE;
                case WINDOWS_1251 -> Charset.forName("windows-1251");
                case CP866 -> Charset.forName("IBM866");
                case KOI8_R -> Charset.forName("KOI8-R");
                default -> throw new AssertionError(mode);
            };
            String bom = mode == DocumentOpenMode.UTF_16LE || mode == DocumentOpenMode.UTF_16BE ? "\ufeff" : "";
            String text = "first\r\n" + ("Русский text " + "x".repeat(73) + "\r\n\r\nline\rnext\n").repeat(4000) + "last\r";
            byte[] bytes = (bom + text).getBytes(charset);
            Path original = directory.resolve(mode + ".txt");
            Files.write(original, bytes);
            var expected = DocumentCodec.read(new ByteArrayInputStream(bytes), mode,
                new DocumentCodec.LoadLimits(DocumentCodec.MAX_LOAD_BYTES, Long.MAX_VALUE), original.toString());
            DocumentLoad loaded = load(original, mode);
            assertEquals(expected.lines().size(), loaded.source().lineCount(), mode.toString());
            assertEquals(expected.metadata().charset(), loaded.metadata().charset());
            assertEquals(expected.metadata().bomKind(), loaded.metadata().bomKind());
            assertEquals(expected.metadata().defaultLineSeparator(), loaded.metadata().defaultLineSeparator());
            long units = 0;
            for (int line = 0; line < expected.lines().size(); line++) {
                var operation = StorageOperation.untracked();
                String actual = loaded.source().readLine(line, operation).toString();
                assertEquals(expected.lines().get(line), actual, mode + " line " + line);
                units += actual.length();
                if (line + 1 < expected.lines().size()) {
                    assertEquals(expected.metadata().lineSeparators().get(line),
                        dev.tuink.editor.storage.LineSeparatorSequence.read(loaded.metadata().lineSeparators(), line, operation));
                }
            }
            assertEquals(units, loaded.source().utf16Length());
        }
    }

    @Test
    void anUnpreparedPageIsExplicitAndOriginalChangesNeverAlterTheSnapshot() throws Exception {
        Path original = directory.resolve("immutable.txt");
        Files.writeString(original, "begin\n" + "stable line with enough bytes to cross pages\n".repeat(40_000) + "end");
        byte[] bytes = Files.readAllBytes(original);
        DocumentLoad loaded = load(original, DocumentOpenMode.DETECT);
        int middle = loaded.source().lineCount() / 2;
        TextReadPendingException missing = assertThrows(TextReadPendingException.class,
            () -> loaded.source().lineText(middle));
        missing.work().read(StorageOperation.untracked());
        assertEquals("stable line with enough bytes to cross pages", loaded.source().lineText(middle).toString());
        assertEquals(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)),
            JvmDocumentStorage.baselineOf(loaded.baseline()).sha256());

        Files.writeString(original, "external replacement");
        assertEquals("begin", loaded.source().readLine(0, StorageOperation.untracked()).toString());
        assertEquals("end", loaded.source().readLine(loaded.source().lineCount() - 1, StorageOperation.untracked()).toString());
    }

    @Test
    void detectionFallbackPreservesBytesAlreadyReadByTheUtf8Decoder() throws Exception {
        Path original = directory.resolve("fallback.txt");
        byte[] bytes = ("ascii\n".repeat(20_000) + "Русский\r\nконец").getBytes(Charset.forName("windows-1251"));
        Files.write(original, bytes);
        DocumentLoad loaded = load(original, DocumentOpenMode.DETECT);
        assertEquals("windows-1251", loaded.metadata().charset().name());
        assertEquals("Русский", loaded.source().readLine(20_000, StorageOperation.untracked()).toString());
        assertEquals("конец", loaded.source().readLine(20_001, StorageOperation.untracked()).toString());
        assertEquals(bytes.length, JvmDocumentStorage.baselineOf(loaded.baseline()).byteSize());
    }

    @Test
    void canonicalUtf8CopiesOriginalRangesWithoutDecodingTheirInteriorPages() throws Exception {
        Path original = directory.resolve("canonical.txt");
        String body = "begin\r\n" + "Русский 😀 e\u0301 mixed\r\n\rempty\n".repeat(30_000) + "end\r";
        Files.writeString(original, "\ufeff" + body);
        DocumentLoad loaded = load(original, DocumentOpenMode.DETECT);
        int middle = loaded.source().lineCount() / 2;
        assertThrows(TextReadPendingException.class, () -> loaded.source().lineText(middle));
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CanonicalTextWriter.write(loaded.source(), output, StorageOperation.untracked());
        assertEquals(body.replace("\r\n", "\n").replace('\r', '\n'), output.toString(StandardCharsets.UTF_8));
        assertThrows(TextReadPendingException.class, () -> loaded.source().lineText(middle),
            "Streaming unchanged original bytes must not decode the whole document");

        var expected = DocumentCodec.read(new ByteArrayInputStream(Files.readAllBytes(original)), DocumentOpenMode.DETECT,
            new DocumentCodec.LoadLimits(DocumentCodec.MAX_LOAD_BYTES, Long.MAX_VALUE), original.toString()).lines();
        for (int[] range : new int[][] {{0, 1}, {1, 3}, {5000, 9000}, {expected.size() - 2, 2}}) {
            for (boolean trailing : new boolean[] {false, true}) {
                output.reset();
                CanonicalTextWriter.writeRange(loaded.source(), output, range[0], range[1], trailing, StorageOperation.untracked());
                String selected = String.join("\n", expected.subList(range[0], range[0] + range[1]));
                assertEquals(selected + (trailing ? "\n" : ""), output.toString(StandardCharsets.UTF_8));
            }
        }
    }

    @Test
    void cancelledAndMalformedLoadsRemoveTheirPrivateFiles() throws Exception {
        Path original = directory.resolve("cancelled.txt"), cache = directory.resolve("cancel-cache");
        Files.writeString(original, "text\n".repeat(2000));
        StorageOperation cancelled = StorageOperation.untracked();
        cancelled.requestCancellation();
        assertThrows(IOException.class, () -> PagedFileText.load(JvmDocumentStorage.resource(original), original,
            DocumentOpenMode.UTF_8, Files.size(original), cancelled, cache));
        try (var files = Files.list(cache)) { assertFalse(files.findAny().isPresent()); }

        Files.write(original, new byte[] {(byte) 0xef, (byte) 0xbb, (byte) 0xbf, (byte) 0xff});
        assertThrows(IOException.class, () -> PagedFileText.load(JvmDocumentStorage.resource(original), original,
            DocumentOpenMode.DETECT, Files.size(original), StorageOperation.untracked(), cache));
        try (var files = Files.list(cache)) { assertFalse(files.findAny().isPresent()); }
    }

    @Test
    void utf32DetectionRetainsTheExistingAmbiguityPolicy() throws Exception {
        Path original = directory.resolve("ambiguous.txt");
        Files.write(original, new byte[] {(byte) 0xff, (byte) 0xfe, 0, 0, 'a', 0, 0, 0});
        assertThrows(dev.tuink.editor.storage.AmbiguousDocumentEncodingException.class,
            () -> load(original, DocumentOpenMode.DETECT));
        DocumentLoad explicit = load(original, DocumentOpenMode.UTF_16LE);
        assertEquals("\0a\0", explicit.source().readLine(0, StorageOperation.untracked()).toString());
    }

    @Test
    void canonicalRecoveryTextPreservesALeadingLiteralBomCharacter() throws Exception {
        Path original = directory.resolve("logical-bom.txt");
        Files.writeString(original, "\ufeffliteral\nlast");
        DocumentLoad loaded = PagedFileText.loadCanonical(JvmDocumentStorage.resource(original), original,
            Files.size(original), StorageOperation.untracked(), directory.resolve("canonical-cache"));
        assertEquals(dev.tuink.editor.storage.BomKind.NONE, loaded.metadata().bomKind());
        assertEquals("\ufeffliteral", loaded.source().readLine(0, StorageOperation.untracked()).toString());
        Files.writeString(original, "not\rcanonical");
        assertThrows(IOException.class, () -> PagedFileText.loadCanonical(JvmDocumentStorage.resource(original), original,
            Files.size(original), StorageOperation.untracked(), directory.resolve("canonical-cache")));
    }

    @Test
    void indexingUsesLongOffsetsAndRefusesTheUnvalidatedRangeBeforeOpening() throws Exception {
        Path missing = directory.resolve("missing.txt");
        assertThrows(IOException.class, () -> PagedFileText.load(JvmDocumentStorage.resource(missing), missing,
            DocumentOpenMode.UTF_8, PagedFileText.MAXIMUM_BYTES + 1, StorageOperation.untracked(), directory.resolve("cache")));
        assertTrue(PagedFileText.MAXIMUM_BYTES > Integer.MAX_VALUE);
    }

    private DocumentLoad load(Path original, DocumentOpenMode mode) throws IOException {
        return PagedFileText.load(JvmDocumentStorage.resource(original), original, mode, Files.size(original),
            StorageOperation.untracked(), directory.resolve("cache"));
    }
}
