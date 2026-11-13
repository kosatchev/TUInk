package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class GutterDiffLayerTest {
    @Test
    void replacingFlagsRetainsDeletionAnchorsAndResetDropsAllPreviousMarkers() {
        GutterDiffLayer layer = new GutterDiffLayer();
        layer.reset(8);
        layer.markRange(1, 5, GutterDiffFlag.MODIFIED);
        layer.markDeleted(3);
        layer.markRange(2, 7, GutterDiffFlag.ADDED);

        assertEquals(GutterDiffFlag.MODIFIED, layer.flag(1));
        assertEquals(GutterDiffFlag.ADDED, layer.flag(3));
        assertTrue(layer.deleted(3));
        assertFalse(layer.deleted(2));
        assertEquals(GutterDiffFlag.NONE, layer.flag(7));

        layer.markRange(0, 8, GutterDiffFlag.NONE);
        assertEquals(GutterDiffFlag.NONE, layer.flag(3));
        assertTrue(layer.deleted(3), "clearing a direct flag must retain its separate deletion anchor");
        layer.reset(3);
        assertEquals(3, layer.size());
        for (int line = -1; line <= 8; line++) {
            assertEquals(GutterDiffFlag.NONE, layer.flag(line));
            assertFalse(layer.deleted(line));
        }
    }

    @Test
    void overlappingClippedRangesAndDeletionAnchorsMatchIndependentReferenceBuffers() {
        int size = 127;
        GutterDiffLayer layer = new GutterDiffLayer();
        layer.reset(size);
        GutterDiffFlag[] flags = new GutterDiffFlag[size];
        Arrays.fill(flags, GutterDiffFlag.NONE);
        boolean[] deleted = new boolean[size];
        GutterDiffFlag[] variants = GutterDiffFlag.values();
        Random random = new Random(20261112);
        for (int operation = 0; operation < 2_000; operation++) {
            if (random.nextInt(4) == 0) {
                int line = random.nextInt(size);
                layer.markDeleted(line);
                deleted[line] = true;
            } else {
                int from = random.nextInt(size + 20) - 10;
                int to = from + random.nextInt(size + 20);
                GutterDiffFlag flag = variants[random.nextInt(variants.length)];
                layer.markRange(from, to, flag);
                for (int line = Math.max(0, from); line < Math.min(size, to); line++) flags[line] = flag;
            }
            for (int line = 0; line < size; line++) {
                assertEquals(flags[line], layer.flag(line));
                assertEquals(deleted[line], layer.deleted(line));
            }
        }
        layer.markRange(Long.MIN_VALUE, Long.MAX_VALUE, GutterDiffFlag.MODIFIED);
        for (int line = 0; line < size; line++) {
            assertEquals(GutterDiffFlag.MODIFIED, layer.flag(line));
            assertEquals(deleted[line], layer.deleted(line));
        }
    }

    @Test
    void sparseIntervalsOnAHundredMillionLinesMatchReferenceOverlappingWrites() {
        GutterDiffLayer layer = new GutterDiffLayer();
        layer.reset(100_000_000);
        int first = 40_000_000, size = 127;
        GutterDiffFlag[] expected = new GutterDiffFlag[size];
        Arrays.fill(expected, GutterDiffFlag.NONE);
        Random random = new Random(20261113);
        for (int step = 0; step < 1000; step++) {
            int from = random.nextInt(size), to = from + random.nextInt(size - from + 1);
            GutterDiffFlag value = GutterDiffFlag.values()[random.nextInt(GutterDiffFlag.values().length)];
            layer.markRange(first + from, first + to, value);
            Arrays.fill(expected, from, to, value);
            layer.markDeleted(first + 20);
            for (int line = 0; line < size; line++) assertEquals(expected[line], layer.flag(first + line));
            assertEquals(GutterDiffFlag.NONE, layer.flag(first - 1));
            assertEquals(GutterDiffFlag.NONE, layer.flag(first + size));
            assertTrue(layer.deleted(first + 20));
        }
        layer.markRange(Long.MIN_VALUE, Long.MAX_VALUE, GutterDiffFlag.MODIFIED);
        assertEquals(GutterDiffFlag.MODIFIED, layer.flag(0));
        assertEquals(GutterDiffFlag.MODIFIED, layer.flag(99_999_999));
        assertTrue(layer.deleted(first + 20));
    }

    @Test
    void cleanAndChangedMultimillionLineLayersFitASmallHeap() throws Exception {
        String classpath = String.join(File.pathSeparator, location(GutterDiffLayerTest.class),
            location(GutterDiffLayer.class));
        Process process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
            "-Xmx16m", "-XX:+UseSerialGC", "-cp", classpath, MemoryProbe.class.getName())
            .redirectErrorStream(true).start();
        try {
            assertTrue(process.waitFor(15, TimeUnit.SECONDS), "gutter memory probe did not terminate");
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
        public static void main(String[] args) {
            GutterDiffLayer saved = new GutterDiffLayer();
            GutterDiffLayer opened = new GutterDiffLayer();
            // A clean document can have arbitrarily many logical lines without eager marker arrays.
            saved.reset(40_000_000);
            opened.reset(40_000_000);
            if (saved.flag(39_999_999) != GutterDiffFlag.NONE || opened.deleted(39_999_999)) {
                throw new AssertionError("Clean layers expose markers");
            }
            // Both fully changed layers fit the heap that cannot hold four reference arrays.
            int lines = 4_000_000;
            saved.reset(lines);
            opened.reset(lines);
            saved.markRange(0, lines, GutterDiffFlag.MODIFIED);
            opened.markRange(0, lines, GutterDiffFlag.ADDED);
            saved.markDeleted(lines - 1);
            opened.markDeleted(0);
            for (int line : new int[] {0, lines / 2, lines - 1}) {
                if (saved.flag(line) != GutterDiffFlag.MODIFIED || opened.flag(line) != GutterDiffFlag.ADDED) {
                    throw new AssertionError("Changed layers lost a flag");
                }
            }
            if (!saved.deleted(lines - 1) || !opened.deleted(0)) {
                throw new AssertionError("Changed layers lost a deletion anchor");
            }
            saved.reset(40_000_000);
            opened.reset(40_000_000);
            if (saved.deleted(lines - 1) || opened.flag(0) != GutterDiffFlag.NONE) {
                throw new AssertionError("Reset retained markers");
            }
        }
    }
}
