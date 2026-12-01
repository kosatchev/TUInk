package dev.tuink.storage.jvm;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuink.core.EditorEngine;
import dev.tuink.core.EditorState;
import dev.tuink.core.LogicalEditorTextLayout;
import dev.tuink.core.Position;
import dev.tuink.core.SimpleLineBuffer;
import dev.tuink.core.TextModel;
import dev.tuink.editor.document.DocumentId;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.unicode.GraphemeText;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class PagedDocumentMemoryTest {
    @TempDir Path directory;

    @Test
    void modeThresholdsPageMediumDocumentsButKeepAdmittedUtf16LongLines() throws Exception {
        Path six = directory.resolve("six.txt"), twelve = directory.resolve("twelve.txt");
        byte[] block = ("x".repeat(99) + "\n").repeat(1024).getBytes(StandardCharsets.US_ASCII);
        for (Path target : new Path[] {six, twelve}) {
            try (var output = Files.newOutputStream(target)) {
                for (int count = 0; count < (target.equals(six) ? 60 : 120); count++) output.write(block);
            }
        }
        Path utf16 = directory.resolve("utf16-long.txt");
        byte[] utf16Block = "Ċ".repeat(32 * 1024).getBytes(StandardCharsets.UTF_16LE);
        try (var output = Files.newOutputStream(utf16)) {
            output.write(new byte[] {(byte) 0xff, (byte) 0xfe});
            for (int count = 0; count < 80; count++) output.write(utf16Block);
        }
        ProcessBuilder command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx512m", "-XX:+UseSerialGC", "-cp", classpath(), ModeRoutingProbe.class.getName(),
            six.toString(), twelve.toString(), utf16.toString());
        command.environment().put("XDG_CACHE_HOME", directory.resolve("mode-cache").toString());
        Process process = command.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally { process.destroyForcibly(); }
    }

    @Test
    void aTypedResidentLineBudgetFallsBackWhileMalformedInputAndCancellationDoNot() throws Exception {
        Path manyLines = directory.resolve("many-empty-lines.txt"), malformed = directory.resolve("malformed.txt");
        Files.write(manyLines, "\n".repeat(1024 * 1024).getBytes(StandardCharsets.US_ASCII));
        Files.write(malformed, new byte[] {'a', (byte) 0xff});
        ProcessBuilder command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx128m", "-XX:+UseSerialGC", "-cp", classpath(), LateAdmissionProbe.class.getName(),
            manyLines.toString(), malformed.toString());
        command.environment().put("XDG_CACHE_HOME", directory.resolve("late-cache").toString());
        Process process = command.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(60, TimeUnit.SECONDS));
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally { process.destroyForcibly(); }
    }

    @Test
    void transientBootstrapGarbageDoesNotRejectPreviouslySupportedSmallHeapLongLines() throws Exception {
        for (int[] sample : new int[][] {{3, 64}, {11, 192}}) {
            Path input = directory.resolve("bootstrap-" + sample[0] + ".txt");
            byte[] block = "x".repeat(1024 * 1024).getBytes(StandardCharsets.US_ASCII);
            try (var output = Files.newOutputStream(input)) {
                for (int count = 0; count < sample[0]; count++) output.write(block);
                if (sample[0] == 11) output.write("Ā".getBytes(StandardCharsets.UTF_8));
            }
            Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-Xmx" + sample[1] + "m", "-XX:+UseSerialGC", "-cp", classpath(),
                ResidentAdmissionProbe.class.getName(), input.toString()).redirectErrorStream(true).start();
            try {
                assertTrue(process.waitFor(60, TimeUnit.SECONDS));
                assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            } finally { process.destroyForcibly(); }
        }
    }

    @Test
    void garbageAboveHalfTheHeapDoesNotRejectASupportedResidentLine() throws Exception {
        verifyResidentPressure("garbage");
    }

    @Test
    void liveDataAboveHalfTheHeapStillPreventsResidentAdmission() throws Exception {
        verifyResidentPressure("live");
    }

    private void verifyResidentPressure(String pressure) throws Exception {
        Path input = directory.resolve("resident-pressure.csv");
        byte[] block = "1,".repeat(4096).getBytes(StandardCharsets.US_ASCII);
        try (var output = Files.newOutputStream(input)) {
            for (int count = 0; count < 3 * 128; count++) output.write(block);
        }
        String before = fingerprint(input);
        ProcessBuilder command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xms64m", "-Xmx64m", "-XX:+UseSerialGC", "-cp", classpath(),
            ResidentPressureProbe.class.getName(), input.toString(), pressure);
        command.environment().put("XDG_CACHE_HOME", directory.resolve("pressure-cache").toString());
        Process process = command.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(30, TimeUnit.SECONDS), "Resident admission probe exceeded its deadline");
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
            assertEquals(before, fingerprint(input));
        } finally { process.destroyForcibly(); }
    }

    @Test
    void filesBeyondResidentLimitsPageWhilePreviouslyAdmittedLongLinesKeepTheirStorage() throws Exception {
        Path shortLines = directory.resolve("medium.txt"), longLine = directory.resolve("long-line.txt");
        byte[] shortBlock = ("x".repeat(99) + "\n").repeat(1024).getBytes(StandardCharsets.US_ASCII);
        try (var output = Files.newOutputStream(shortLines)) {
            for (int count = 0; count < 1024; count++) output.write(shortBlock);
        }
        byte[] longBlock = "x".repeat(1024 * 1024).getBytes(StandardCharsets.US_ASCII);
        try (var output = Files.newOutputStream(longLine)) {
            for (int count = 0; count < 33; count++) output.write(longBlock);
        }
        ProcessBuilder command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx1g", "-XX:+UseSerialGC", "-cp", classpath(), RoutingProbe.class.getName(),
            shortLines.toString(), longLine.toString());
        command.environment().put("XDG_CACHE_HOME", directory.resolve("routing-cache").toString());
        Process process = command.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), "Routing probe exceeded its deadline");
            assertEquals(0, process.exitValue(), new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
        } finally { process.destroyForcibly(); }
    }

    @Test
    void aHundredMiBDocumentCanEditSnapshotUndoAndSaveOn128MiBHeap() throws Exception {
        Path original = directory.resolve("original.txt"), output = directory.resolve("saved.txt");
        byte[] block = ("x".repeat(99) + "\n").repeat(1024).getBytes(StandardCharsets.US_ASCII);
        try (var stream = Files.newOutputStream(original)) {
            // Exactly 100 MiB, with a trailing empty logical line.
            for (int count = 0; count < 1024; count++) stream.write(block);
        }
        ProcessBuilder command = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx128m", "-XX:+UseSerialGC", "-cp", classpath(), MemoryProbe.class.getName(),
            original.toString(), output.toString());
        command.environment().put("XDG_CACHE_HOME", directory.resolve("cache").toString());
        Process process = command.redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(90, TimeUnit.SECONDS), "Paged document probe exceeded its deadline");
            String diagnostic = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
            assertEquals(0, process.exitValue(), diagnostic);
            assertEquals(Files.size(original), Files.size(output));
            assertEquals(fingerprint(original), fingerprint(output));
            try (var files = Files.walk(directory.resolve("cache"))) {
                assertTrue(files.noneMatch(path -> path.toString().endsWith(".text")),
                    "Normal process shutdown must release private backing files");
            }
        } finally {
            process.destroyForcibly();
        }
    }

    private static String location(Class<?> type) throws Exception {
        return Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
    }

    private static String classpath() throws Exception {
        return String.join(File.pathSeparator, location(PagedDocumentMemoryTest.class),
            location(JvmDocumentStorage.class), location(EditorEngine.class), location(dev.tuink.language.LanguageModules.class), location(DocumentSnapshot.class),
            location(GraphemeText.class), location(Class.forName("dev.tuink.core.SearchMatcher")));
    }

    public static final class RoutingProbe {
        public static void main(String[] args) throws Exception {
            Path medium = Path.of(args[0]), longLine = Path.of(args[1]);
            var mediumLoad = JvmDocumentStorage.resource(medium).storage().load(
                JvmDocumentStorage.resource(medium), dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false);
            if (!(mediumLoad.source() instanceof PagedFileText)) throw new AssertionError("Large file retained all lines");
            var longLoad = JvmDocumentStorage.resource(longLine).storage().load(
                JvmDocumentStorage.resource(longLine), dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false);
            if (longLoad.source() instanceof PagedFileText || longLoad.source().lineCount() != 1
                || longLoad.source().lineText(0).length() != 33 * 1024 * 1024) {
                throw new AssertionError("A previously admitted resident long line lost its fallback");
            }
        }
    }

    public static final class ResidentAdmissionProbe {
        private static volatile byte[] bootstrap;
        public static void main(String[] args) throws Exception {
            bootstrap = new byte[(int) (Runtime.getRuntime().maxMemory() / 3)];
            bootstrap = null;
            Path input = Path.of(args[0]);
            var resource = JvmDocumentStorage.resource(input);
            var loaded = resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false);
            if (loaded.source() instanceof PagedFileText || loaded.source().lineCount() != 1) {
                throw new AssertionError("Bootstrap garbage changed resident long-line admission");
            }
        }
    }

    public static final class ResidentPressureProbe {
        private static volatile byte[] pressure;

        public static void main(String[] args) throws Exception {
            Path input = Path.of(args[0]), warmup = input.resolveSibling("warmup.txt");
            Files.writeString(warmup, "warmup");
            var warmResource = JvmDocumentStorage.resource(warmup);
            warmResource.storage().load(warmResource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false);
            Runtime runtime = Runtime.getRuntime();
            runtime.gc();
            long used = runtime.totalMemory() - runtime.freeMemory();
            pressure = new byte[(int) (runtime.maxMemory() * 3 / 5 - used)];
            pressure[0] = 42;
            if (runtime.totalMemory() - runtime.freeMemory() <= runtime.maxMemory() / 2) {
                throw new AssertionError("The fixture must occupy more than half of the heap");
            }
            boolean live = args[1].equals("live");
            if (!live) pressure = null;
            var resource = JvmDocumentStorage.resource(input);
            try {
                var loaded = resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false);
                if (live) throw new AssertionError("Resident admission ignored live heap pressure");
                if (loaded.source() instanceof PagedFileText || loaded.source().lineCount() != 1
                    || loaded.source().lineText(0).length() != Files.size(input)) {
                    throw new AssertionError("Reclaimable garbage changed resident long-line admission");
                }
            } catch (java.io.IOException refusal) {
                if (!live || !refusal.getMessage().startsWith("File too large to open with available memory:")) {
                    throw refusal;
                }
            }
            if (live && pressure[0] != 42) throw new AssertionError("Live data was lost");
        }
    }

    public static final class LateAdmissionProbe {
        public static void main(String[] args) throws Exception {
            Path lines = Path.of(args[0]), malformed = Path.of(args[1]);
            var resource = JvmDocumentStorage.resource(lines);
            var loaded = resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false,
                new dev.tuink.editor.storage.DocumentOpenContext(dev.tuink.editor.storage.ResourceMode.AUTO,
                    StorageOperation.untracked()));
            if (!(loaded.source() instanceof PagedFileText) || loaded.source().lineCount() != 1_048_577) {
                throw new AssertionError("Resident line-count admission did not fall back to paging");
            }
            long originalFiles;
            try (var files = Files.list(PagedFileText.cacheDirectory())) { originalFiles = files.count(); }
            var invalid = JvmDocumentStorage.resource(malformed);
            try {
                invalid.storage().load(invalid, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false);
                throw new AssertionError("Explicit malformed UTF-8 was accepted");
            } catch (dev.tuink.editor.storage.DocumentLoadLimitException wrongFailure) {
                throw new AssertionError("A decoder error became a memory admission error", wrongFailure);
            } catch (java.io.IOException expected) { }
            StorageOperation cancelled = StorageOperation.untracked();
            cancelled.requestCancellation();
            try {
                resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.UTF_8, false, cancelled);
                throw new AssertionError("A cancelled load was accepted");
            } catch (java.io.InterruptedIOException expected) { }
            try (var files = Files.list(PagedFileText.cacheDirectory())) {
                if (files.count() != originalFiles) throw new AssertionError("Failed eager loads started a paged retry");
            }
            if (loaded.source().readLine(500_000, StorageOperation.untracked()).length() != 0) {
                throw new AssertionError("Paged fallback lost logical empty lines");
            }
        }
    }

    public static final class ModeRoutingProbe {
        public static void main(String[] args) throws Exception {
            Path six = Path.of(args[0]), twelve = Path.of(args[1]), utf16 = Path.of(args[2]);
            check(six, dev.tuink.editor.storage.ResourceMode.MEMORY, true);
            check(six, dev.tuink.editor.storage.ResourceMode.AUTO, false);
            check(twelve, dev.tuink.editor.storage.ResourceMode.AUTO, true);
            check(twelve, dev.tuink.editor.storage.ResourceMode.TIME, true);
            var longLine = check(utf16, dev.tuink.editor.storage.ResourceMode.MEMORY, false);
            if (longLine.source().lineCount() != 1 || longLine.source().lineText(0).length() != 80 * 32 * 1024
                || longLine.source().lineText(0).charAt(0) != 'Ċ') {
                throw new AssertionError("The UTF-16 prefix probe treated a low byte as a newline");
            }
        }

        private static dev.tuink.editor.storage.DocumentLoad check(Path input,
            dev.tuink.editor.storage.ResourceMode mode, boolean paged) throws Exception {
            var resource = JvmDocumentStorage.resource(input);
            var loaded = resource.storage().load(resource, dev.tuink.editor.storage.DocumentOpenMode.DETECT, false,
                new dev.tuink.editor.storage.DocumentOpenContext(mode, StorageOperation.untracked()));
            if ((loaded.source() instanceof PagedFileText) != paged) {
                throw new AssertionError(mode + " chose the wrong storage for " + input.getFileName());
            }
            return loaded;
        }
    }

    private static String fingerprint(Path path) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        byte[] bytes = new byte[64 * 1024];
        try (var input = Files.newInputStream(path)) {
            int count;
            while ((count = input.read(bytes)) >= 0) digest.update(bytes, 0, count);
        }
        return HexFormat.of().formatHex(digest.digest());
    }

    public static final class MemoryProbe {
        public static void main(String[] args) throws Exception {
            Path original = Path.of(args[0]), output = Path.of(args[1]);
            TextModel model = new TextModel(new SimpleLineBuffer());
            EditorEngine engine = new EditorEngine(model, new EditorState(), new LogicalEditorTextLayout(model));
            engine.setGutterDiffMode(dev.tuink.core.GutterDiffMode.DISABLED);
            engine.setAutoIndentEnabled(false);
            engine.setAutoListEnabled(false);
            engine.setAutoPairsEnabled(false);
            var loaded = model.load(JvmDocumentStorage.resource(original));
            var frozen = model.captureLineSource();
            DocumentSnapshot snapshot = DocumentSnapshot.fromSource(new DocumentId("large-memory"), model.revision(), frozen);
            require(snapshot.lineCount() == 1_048_577, "Lost logical lines");
            require(frozen.utf16Length() == 99L * 1_048_576, "Lost logical UTF-16 length");
            require(model.getLine(0).length() == 99, "Lost first line");
            engine.moveDocumentEnd(false);
            engine.insertInput("tail");
            require(engine.undo(), "Missing undo");
            require(model.getLine(model.lineCount() - 1).isEmpty(), "Undo did not restore EOF");
            require(snapshot.lineText(snapshot.lineCount() - 1).isEmpty(), "An old snapshot changed");
            require(engine.redo(), "Missing redo");
            require(engine.undo(), "Missing repeated undo");
            var save = model.prepareSave(JvmDocumentStorage.resource(output), model.fileMetadata(),
                dev.tuink.editor.storage.SaveDisposition.CREATE_NEW);
            require(save.source().lineCount() == snapshot.lineCount(), "Save captured the wrong revision");
            model.save(JvmDocumentStorage.resource(output), model.fileMetadata(),
                dev.tuink.editor.storage.SaveDisposition.CREATE_NEW);
            require(Files.size(output) == Files.size(original), "Save lost source bytes");
            require(loaded.source().readLine(900_000, StorageOperation.untracked()).length() == 99,
                "Distant source read failed");
            require(model.getLine(0).length() == 99, "Sequential worker reads evicted the viewport");
        }

        private static void require(boolean condition, String message) {
            if (!condition) throw new AssertionError(message);
        }
    }
}
