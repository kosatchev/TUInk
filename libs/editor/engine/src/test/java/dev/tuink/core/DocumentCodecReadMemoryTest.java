package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.editor.storage.DocumentOpenMode;
import java.io.File;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class DocumentCodecReadMemoryTest {
    @TempDir Path directory;

    @Test
    void aLargeUtf8LineLoadsWithoutFileSizedValidationOrDecodedDocumentBuffers() throws Exception {
        Path file = directory.resolve("large-line.txt");
        int length = 16 * 1024 * 1024;
        byte[] block = new byte[8192];
        Arrays.fill(block, (byte) 'x');
        try (OutputStream output = Files.newOutputStream(file)) {
            for (int written = 0; written < length; written += block.length) output.write(block);
        }
        String classpath = String.join(File.pathSeparator, location(DocumentCodecReadMemoryTest.class),
            location(DocumentCodec.class), location(DocumentOpenMode.class));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            // Both required 16 MiB arrays must fit the old generation; the total heap stays bounded.
            "-Xmx48m", "-XX:NewRatio=4", "-XX:+UseSerialGC", "-cp", classpath, MemoryProbe.class.getName(),
            file.toString(), Integer.toString(length)).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "UTF-8 load memory probe exceeded its deadline");
            String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), output);
        } finally {
            process.destroyForcibly();
        }
    }

    private static String location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    public static final class MemoryProbe {
        public static void main(String[] args) throws Exception {
            int length = Integer.parseInt(args[1]);
            DocumentCodec.LoadLimits limits = new DocumentCodec.LoadLimits(DocumentCodec.MAX_LOAD_BYTES,
                Long.MAX_VALUE);
            try (var input = Files.newInputStream(Path.of(args[0]))) {
                DocumentCodec.DecodedContent result = DocumentCodec.read(input, DocumentOpenMode.DETECT,
                    limits, args[0]);
                if (result.lines().size() != 1 || result.lines().get(0).length() != length
                    || result.lines().get(0).charAt(0) != 'x'
                    || result.lines().get(0).charAt(length - 1) != 'x'
                    || result.fingerprint().byteSize() != length
                    || !result.metadata().charset().equals(StandardCharsets.UTF_8)) {
                    throw new AssertionError("Bounded UTF-8 decoding changed document content or format");
                }
            }
        }
    }
}
