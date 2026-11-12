package dev.tuiframe.jline.presentation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuiframe.capability.ColorDepth;
import dev.tuiframe.capability.TerminalCapabilities;
import dev.tuiframe.cell.Cell;
import dev.tuiframe.cell.CellBuffer;
import dev.tuiframe.screen.ScrollHint;
import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import org.junit.jupiter.api.Test;

class AnsiDiffMemoryTest {
    @Test
    void arbitrarySourceColorsRetainOnlyEightEffectiveMonochromeStyles() {
        AnsiDiff diff = new AnsiDiff();
        paintEveryStyle(diff, ColorDepth.MONOCHROME);
        assertEquals(8, diff.retainedStyleEntries());
    }

    @Test
    void colorCacheRetentionIsBoundedAcrossDepthsAndStillEncodesEvictedStyles() {
        AnsiDiff diff = new AnsiDiff();
        CellBuffer original = new CellBuffer(1, 1);
        original.set(0, 0, "x", new CellStyle(CellColor.GRAY_128, CellColor.BLUE, true, false));
        for (ColorDepth depth : ColorDepth.values()) {
            TerminalCapabilities capabilities = capabilities(depth);
            String expected = diff.diff(null, original, capabilities, ScrollHint.none());
            paintEveryStyle(diff, depth);
            assertEquals(expected, diff.diff(null, original, capabilities, ScrollHint.none()));
            assertTrue(diff.retainedStyleEntries() <= 3 * 512 + 8,
                "Source style diversity must not grow the session's cache indefinitely");
        }
    }

    @Test
    void oversizedPatchScratchIsReleasedAndReturnedOutputRemainsIndependent() {
        AnsiDiff diff = new AnsiDiff();
        CellBuffer large = new CellBuffer(200, 100);
        large.fill(new Cell("x", CellStyle.DEFAULT));
        String output = diff.diff(null, large, TerminalCapabilities.DEFAULT, ScrollHint.none());
        assertTrue(output.length() > 20_000);
        String retainedTail = output.substring(output.length() - 150);
        assertTrue(diff.retainedPatchCapacity() <= 16 * 1024);

        CellBuffer small = new CellBuffer(1, 3);
        small.set(0, 0, "中", CellStyle.DEFAULT);
        String expected = new AnsiDiff().diff(null, small, TerminalCapabilities.DEFAULT, ScrollHint.none());
        for (int index = 0; index < 20; index++) {
            assertEquals(expected, diff.diff(null, small, TerminalCapabilities.DEFAULT, ScrollHint.none()));
            assertEquals("", diff.diff(small, small, TerminalCapabilities.DEFAULT, ScrollHint.none()));
        }
        assertEquals(retainedTail, output.substring(output.length() - 150));
        assertThrows(NullPointerException.class,
            () -> diff.diff(null, small, null, ScrollHint.none()));
        assertEquals(expected, diff.diff(null, small, TerminalCapabilities.DEFAULT, ScrollHint.none()));
    }

    private static void paintEveryStyle(AnsiDiff diff, ColorDepth depth) {
        CellBuffer cells = new CellBuffer(1, 1);
        for (CellColor foreground : CellColor.values()) {
            for (CellColor background : CellColor.values()) {
                for (int attributes = 0; attributes < 8; attributes++) {
                    cells.set(0, 0, "x", new CellStyle(foreground, background,
                        (attributes & 1) != 0, (attributes & 2) != 0, (attributes & 4) != 0));
                    diff.diff(null, cells, capabilities(depth), ScrollHint.none());
                }
            }
        }
    }

    @Test
    void aFailedPartialPatchDoesNotLeakItsPrefixIntoTheNextFrame() {
        AnsiDiff diff = new AnsiDiff();
        CellBuffer failing = new CellBuffer(1, 3) {
            @Override public Cell get(int row, int col) {
                if (col == 1) throw new IllegalStateException("failed after the first painted cell");
                return super.get(row, col);
            }
        };
        failing.set(0, 0, "x", CellStyle.DEFAULT);
        assertThrows(IllegalStateException.class,
            () -> diff.diff(null, failing, TerminalCapabilities.DEFAULT, ScrollHint.none()));

        CellBuffer next = new CellBuffer(1, 2);
        next.set(0, 0, "y", CellStyle.DEFAULT);
        assertEquals(new AnsiDiff().diff(null, next, TerminalCapabilities.DEFAULT, ScrollHint.none()),
            diff.diff(null, next, TerminalCapabilities.DEFAULT, ScrollHint.none()));
    }

    private static TerminalCapabilities capabilities(ColorDepth depth) {
        return new TerminalCapabilities(depth, false, false, false);
    }
}
