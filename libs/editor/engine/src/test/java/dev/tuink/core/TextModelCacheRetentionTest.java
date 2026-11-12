package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.unicode.GraphemeText;
import java.io.File;
import java.lang.ref.Reference;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class TextModelCacheRetentionTest {
    @ParameterizedTest
    @ValueSource(strings = {"imported", "immutable"})
    void replacingDocumentReleasesThePreviousLongLineAndItsGraphemeCache(String replacement) throws Exception {
        String classpath = String.join(File.pathSeparator, location(TextModelCacheRetentionTest.class),
            location(TextModel.class), location(ImmutableText.class), location(GraphemeText.class));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx64m", "-XX:NewRatio=4", "-XX:+UseSerialGC", "-cp", classpath,
            MemoryProbe.class.getName(), replacement).redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Cache retention probe exceeded its deadline");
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
        private static volatile byte[] pressure;

        public static void main(String[] args) {
            TextModel model = new TextModel(new SimpleLineBuffer());
            model.replaceLines(List.of("x".repeat(8 * 1024 * 1024)));
            model.deleteForward(new Position(0, 0));
            if (args[0].equals("immutable")) {
                model.replaceTextLines(List.of(LineText.of("small")), DocumentFileMetadata.newDocument(1));
            } else {
                model.replaceLines(List.of("small"));
            }

            // Fit a new workload after replacing the document. An obsolete cached
            // line retains both its original String and persistent string blocks.
            System.gc();
            pressure = new byte[48 * 1024 * 1024];
            if (!model.getLine(0).equals("small")) throw new AssertionError("Replacement changed text");
            Reference.reachabilityFence(model);
        }
    }
}
