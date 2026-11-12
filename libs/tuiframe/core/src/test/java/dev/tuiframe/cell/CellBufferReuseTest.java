package dev.tuiframe.cell;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.tuiframe.style.CellColor;
import dev.tuiframe.style.CellStyle;
import java.util.IdentityHashMap;
import org.junit.jupiter.api.Test;

class CellBufferReuseTest {
    private static final CellStyle ACCENT = new CellStyle(CellColor.CYAN, CellColor.BLUE, true, false);

    @Test
    void asciiScreenRetainsOneCellPerStyledGlyphInsteadOfOnePerPosition() {
        CellBuffer buffer = new CellBuffer(42, 140);
        Canvas canvas = new Canvas(buffer);
        IdentityHashMap<Cell, Boolean> retained = new IdentityHashMap<>();

        for (int row = 0; row < buffer.rows(); row++) {
            for (int col = 0; col < buffer.cols(); col++) {
                String glyph = Character.toString(' ' + (row * buffer.cols() + col) % 95);
                assertTrue(canvas.put(col, row, glyph, ACCENT));
                retained.put(buffer.get(row, col), Boolean.TRUE);
            }
        }

        assertEquals(95, retained.size());
    }

    @Test
    void canvasAndDirectWritesShareImmutableDisplayCellsButPreserveSuppliedCells() {
        CellBuffer buffer = new CellBuffer(2, 16);
        Canvas canvas = new Canvas(buffer);
        assertTrue(canvas.put(0, 0, "x", ACCENT));
        Cell shared = buffer.get(0, 0);

        buffer.set(1, 0, new String("x"), new CellStyle(CellColor.CYAN, CellColor.BLUE, true, false));
        assertSame(shared, buffer.get(1, 0));

        Cell supplied = new Cell("x", ACCENT);
        assertTrue(canvas.put(0, 1, supplied));
        assertSame(supplied, buffer.get(1, 0));
        assertSame(shared, buffer.get(0, 0));
    }

    @Test
    void cacheCollisionsNeverChangePreviouslyPlacedCellsOrTheirSignatures() {
        CellBuffer buffer = new CellBuffer(2, 256);
        buffer.set(0, 0, "A", ACCENT);
        Cell original = buffer.get(0, 0);
        long signature1 = buffer.rowSignature1(0);
        long signature2 = buffer.rowSignature2(0);

        // Single-code-unit graphemes whose hashes differ by 256 collide in a bounded cache.
        buffer.set(1, 0, "Ł", ACCENT);
        buffer.set(1, 1, "A", ACCENT);
        buffer.set(1, 2, "A", CellStyle.DEFAULT);

        assertSame(original, buffer.get(0, 0));
        assertEquals("Ł", buffer.get(1, 0).grapheme());
        assertEquals(original, buffer.get(1, 1));
        assertEquals(CellStyle.DEFAULT, buffer.get(1, 2).style());
        assertEquals(signature1, buffer.rowSignature1(0));
        assertEquals(signature2, buffer.rowSignature2(0));
    }

    @Test
    void repeatedWideCellsShareContinuationsAndKeepAtomicOverwriteRules() {
        CellBuffer buffer = new CellBuffer(2, 16);
        Canvas canvas = new Canvas(buffer);
        assertTrue(canvas.put(1, 0, "😀", ACCENT));
        assertTrue(canvas.put(1, 1, "😀", ACCENT));
        assertSame(buffer.get(0, 1), buffer.get(1, 1));
        assertSame(buffer.get(0, 2), buffer.get(1, 2));
        Cell preserved = buffer.get(0, 1);
        long signature1 = buffer.rowSignature1(0);
        long signature2 = buffer.rowSignature2(0);

        assertTrue(canvas.clip(2, 0, 1, 1));
        assertFalse(canvas.put(2, 0, "x", ACCENT));

        assertSame(preserved, buffer.get(0, 1));
        assertEquals(signature1, buffer.rowSignature1(0));
        assertEquals(signature2, buffer.rowSignature2(0));
        buffer.set(1, 2, "x", ACCENT);
        assertEquals(" ", buffer.get(1, 1).grapheme());
        assertSame(preserved, buffer.get(0, 1));
    }

    @Test
    void filledRowsShareOnlyImmutableCellsAndKeepIndependentSignatures() {
        CellBuffer buffer = new CellBuffer(3, 5);
        Cell lead = new Cell("界", ACCENT);
        buffer.fill(lead);
        long signature1 = buffer.rowSignature1(1);
        long signature2 = buffer.rowSignature2(1);
        for (int row = 0; row < buffer.rows(); row++) {
            assertSame(lead, buffer.get(row, 0));
            assertSame(buffer.get(0, 1), buffer.get(row, 3));
            assertEquals("�", buffer.get(row, 4).grapheme());
            assertEquals(signature1, buffer.rowSignature1(row));
            assertEquals(signature2, buffer.rowSignature2(row));
        }

        buffer.set(0, 1, "x", ACCENT);

        for (int row = 1; row < buffer.rows(); row++) {
            assertSame(lead, buffer.get(row, 0));
            assertTrue(buffer.get(row, 1).continuation());
            assertEquals(signature1, buffer.rowSignature1(row));
            assertEquals(signature2, buffer.rowSignature2(row));
        }
    }

    @Test
    void repeatedInputsKeepValidationAndSanitization() {
        CellBuffer buffer = new CellBuffer(1, 32);
        buffer.set(0, 0, "x", ACCENT);
        for (int col = 1; col <= 2; col++) {
            buffer.set(0, col, "\u001B", ACCENT);
            assertEquals("␛", buffer.get(0, col).grapheme());
        }
        buffer.set(0, 3, "\u0301", ACCENT);
        assertEquals("◌\u0301", buffer.get(0, 3).grapheme());
        assertThrows(IllegalArgumentException.class, () -> buffer.set(0, 4, "ab", ACCENT));
        assertThrows(IllegalArgumentException.class, () -> buffer.set(0, 4, "x", null));
        assertSame(Cell.EMPTY, buffer.get(0, 4));
    }
}
