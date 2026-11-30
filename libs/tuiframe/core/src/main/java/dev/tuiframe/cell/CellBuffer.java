package dev.tuiframe.cell;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.style.CellStyle;
import java.util.Arrays;

/**
 * 2D frame buffer used by UI adapters (terminal, GUI, web).
 */
public class CellBuffer {
    private static final long HASH_SEED_1 = 0x9E3779B97F4A7C15L;
    private static final long HASH_SEED_2 = 0xD1B54A32D192ED03L;
    private static final int EMPTY_CELL_HASH = Cell.EMPTY.hashCode();
    private static final int MAX_REUSABLE_CELLS = 256;
    private static final int MAX_REUSABLE_GRAPHEME_LENGTH = 8;
    private final int rows;
    private final int cols;
    private final Cell[][] cells;
    private final long[] rowSignature1;
    private final long[] rowSignature2;
    // Immutable display values only: no document text, global interning or mutable frame aliases.
    // Small buffers do not allocate a cache; larger ones retain at most 256 short cells.
    private Cell[] reusableCells;
    private Cell reusableContinuation;

    public CellBuffer(int rows, int cols) {
        this.rows = rows;
        this.cols = cols;
        this.cells = new Cell[rows][cols];
        this.rowSignature1 = new long[rows];
        this.rowSignature2 = new long[rows];
        fill(Cell.EMPTY);
    }

    public int rows() {
        return rows;
    }

    public int cols() {
        return cols;
    }

    public void fill(Cell cell) {
        if (cell == null) {
            throw new IllegalArgumentException("cell must not be null");
        }
        if (rows == 0) {
            return;
        }
        Cell placedCell = cell.continuation() ? resolveCell(" ", cell.style()) : cell;
        Cell continuation = placedCell.width() == 2 ? continuation(placedCell.style()) : null;
        Cell narrowFallback = placedCell.width() == 2 && (cols & 1) != 0
            ? resolveCell(UiSymbols.cell('�'), placedCell.style()) : placedCell;
        long sig1 = 0L;
        long sig2 = 0L;
        for (int col = 0; col < cols; col++) {
            Cell placed = placedCell.width() == 2 && col + 1 >= cols ? narrowFallback : placedCell;
            cells[0][col] = placed;
            int placedHash = signatureHash(placed);
            sig1 ^= mix(placedHash, col, HASH_SEED_1);
            sig2 ^= mix(placedHash, col, HASH_SEED_2);
            if (placed.width() == 2) {
                col++;
                cells[0][col] = continuation;
                int continuationHash = signatureHash(continuation);
                sig1 ^= mix(continuationHash, col, HASH_SEED_1);
                sig2 ^= mix(continuationHash, col, HASH_SEED_2);
            }
        }
        for (int row = 1; row < rows; row++) {
            System.arraycopy(cells[0], 0, cells[row], 0, cols);
        }
        Arrays.fill(rowSignature1, sig1);
        Arrays.fill(rowSignature2, sig2);
    }

    public void set(int row, int col, String grapheme, CellStyle style) {
        if (row < 0 || row >= rows || col < 0 || col >= cols) {
            return;
        }
        Cell next = resolveCell(grapheme, style);
        if (next.width() == 2 && col + 1 >= cols) {
            next = resolveCell(UiSymbols.cell('�'), style);
        }
        place(row, col, next);
    }

    /**
     * Atomically places a cell without touching a wide-cell footprint outside
     * the supplied half-open clip. Used by {@link Canvas}.
     */
    boolean trySetClipped(
        int row,
        int col,
        Cell next,
        int clipLeft,
        int clipTop,
        int clipRight,
        int clipBottom
    ) {
        if (next == null) {
            throw new IllegalArgumentException("cell must not be null");
        }
        int left = Math.max(0, clipLeft);
        int top = Math.max(0, clipTop);
        int right = Math.min(cols, clipRight);
        int bottom = Math.min(rows, clipBottom);
        if (row < top || row >= bottom || col < left || col >= right) {
            return false;
        }

        Cell placed = next.continuation() ? resolveCell(" ", next.style()) : next;
        int footprintWidth = placed.width() == 2 ? 2 : 1;
        if ((long) col + footprintWidth > right) {
            return false;
        }
        for (int targetCol = col; targetCol < col + footprintWidth; targetCol++) {
            if (!existingFootprintInsideClip(row, targetCol, left, right)) {
                return false;
            }
        }

        place(row, col, placed);
        return true;
    }

    private boolean existingFootprintInsideClip(int row, int col, int clipLeft, int clipRight) {
        Cell current = cells[row][col];
        if (current.continuation()) {
            return col - 1 >= clipLeft;
        }
        return current.width() != 2 || col + 1 < clipRight;
    }

    private void place(int row, int col, Cell next) {
        if (cells[row][col] == next) {
            return;
        }
        clearFootprint(row, col);
        if (next.width() == 2) {
            clearFootprint(row, col + 1);
        }
        replace(row, col, next);
        if (next.width() == 2) {
            replace(row, col + 1, continuation(next.style()));
        }
    }

    /** Resolves short immutable display values without allocating a cell for every repeated glyph. */
    Cell resolveCell(String grapheme, CellStyle style) {
        if (style == CellStyle.DEFAULT && " ".equals(grapheme)) {
            return Cell.EMPTY;
        }
        long area = (long) rows * cols;
        if (style == null || grapheme == null || grapheme.isEmpty()
            || grapheme.length() > MAX_REUSABLE_GRAPHEME_LENGTH || area < 16) {
            return new Cell(grapheme, style);
        }
        Cell[] cache = reusableCells;
        if (cache == null) {
            cache = new Cell[Integer.highestOneBit((int) Math.min(MAX_REUSABLE_CELLS, area))];
            reusableCells = cache;
        }
        int slot = (31 * grapheme.hashCode() + style.hashCode()) & (cache.length - 1);
        Cell cached = cache[slot];
        if (cached != null && cached.grapheme().equals(grapheme) && cached.style().equals(style)) {
            return cached;
        }
        Cell resolved = new Cell(grapheme, style);
        // The constructor may expand an orphan combining mark or replace a control. Such inputs
        // still take the validating path; cache hits require exactly the stored display payload.
        cache[slot] = resolved;
        return resolved;
    }

    private Cell continuation(CellStyle style) {
        Cell cached = reusableContinuation;
        if (cached == null || !cached.style().equals(style)) {
            cached = Cell.continuation(style);
            reusableContinuation = cached;
        }
        return cached;
    }

    public boolean rowHasWideCells(int row) {
        for (int col = 0; col < cols; col++) {
            Cell cell = cells[row][col];
            if (cell.width() == 2 || cell.continuation()) {
                return true;
            }
        }
        return false;
    }

    public boolean regionHasWideCells(int top, int bottom, int fromCol, int toCol) {
        int safeTop = Math.max(0, top);
        int safeBottom = Math.min(rows - 1, bottom);
        int safeFrom = Math.max(0, fromCol);
        int safeTo = Math.min(cols - 1, toCol);
        for (int row = safeTop; row <= safeBottom; row++) {
            for (int col = safeFrom; col <= safeTo; col++) {
                Cell cell = cells[row][col];
                if (cell.width() == 2 || cell.continuation()) {
                    return true;
                }
            }
        }
        return false;
    }

    private void clearFootprint(int row, int col) {
        if (col < 0 || col >= cols) {
            return;
        }
        Cell current = cells[row][col];
        if (current.continuation() && col > 0) {
            Cell lead = cells[row][col - 1];
            if (lead.width() == 2) {
                replace(row, col - 1, Cell.EMPTY);
            }
        } else if (current.width() == 2 && col + 1 < cols) {
            replace(row, col + 1, Cell.EMPTY);
        }
        replace(row, col, Cell.EMPTY);
    }

    private void replace(int row, int col, Cell next) {
        Cell previous = cells[row][col];
        if (previous == next) {
            return;
        }
        if (previous != null) {
            int previousHash = signatureHash(previous);
            rowSignature1[row] ^= mix(previousHash, col, HASH_SEED_1);
            rowSignature2[row] ^= mix(previousHash, col, HASH_SEED_2);
        }
        cells[row][col] = next;
        int nextHash = signatureHash(next);
        rowSignature1[row] ^= mix(nextHash, col, HASH_SEED_1);
        rowSignature2[row] ^= mix(nextHash, col, HASH_SEED_2);
    }

    public Cell get(int row, int col) {
        return cells[row][col];
    }

    public long rowSignature1(int row) {
        return rowSignature1[row];
    }

    public long rowSignature2(int row) {
        return rowSignature2[row];
    }

    private static long mix(int cellHash, int col, long seed) {
        long x = seed ^ ((long) cellHash * 0x9E3779B185EBCA87L) ^ (long) col * 0xC2B2AE3D27D4EB4FL;
        x ^= (x >>> 33);
        x *= 0xFF51AFD7ED558CCDL;
        x ^= (x >>> 33);
        x *= 0xC4CEB9FE1A85EC53L;
        x ^= (x >>> 33);
        return x;
    }

    private static int signatureHash(Cell cell) {
        return cell == Cell.EMPTY ? EMPTY_CELL_HASH : cell.hashCode();
    }
}
