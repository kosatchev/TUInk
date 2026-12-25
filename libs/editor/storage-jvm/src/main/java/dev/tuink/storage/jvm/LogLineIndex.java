package dev.tuink.storage.jvm;

import java.util.LinkedHashMap;

/** Sparse byte-to-line checkpoints. Only a connected scan from a known line can assign absolute numbers. */
final class LogLineIndex {
    private record Marker(long line, boolean afterCr) {}
    private static final Marker FIRST = new Marker(1, false);
    private final LinkedHashMap<Long, Marker> starts = new LinkedHashMap<>(128, .75f, true);

    void clear() { starts.clear(); }

    void visit(long offset, byte[] block, boolean wide, boolean littleEndian) {
        long next = offset + block.length;
        if (block.length != JvmLogByteAccess.BLOCK || starts.containsKey(next)) return;
        Marker start = offset == 0 ? FIRST : starts.get(offset);
        if (start == null) return;
        starts.put(next, count(start, block, block.length, wide, littleEndian));
        if (starts.size() > 4096) starts.pollFirstEntry();
    }

    long lineAt(long offset, byte[] block, int length, boolean wide, boolean littleEndian) {
        Marker start = offset == 0 ? FIRST : starts.get(offset);
        return start == null ? 0 : count(start, block, length, wide, littleEndian).line();
    }

    private static Marker count(Marker start, byte[] bytes, int length, boolean wide, boolean littleEndian) {
        long line = start.line();
        boolean cr = start.afterCr();
        // Select the code unit width once per block. A CR can end the preceding block.
        if (wide) {
            for (int i = 0; i < length; i += 2) {
                int value = unit(bytes, i, littleEndian);
                if (lineBreak(value, cr)) line++;
                cr = value == '\r';
            }
        } else {
            for (int i = 0; i < length; i++) {
                byte value = bytes[i];
                if (lineBreak(value, cr)) line++;
                cr = value == '\r';
            }
        }
        return new Marker(line, cr);
    }

    private static boolean lineBreak(int value, boolean afterCr) {
        return value == '\r' || value == '\n' && !afterCr;
    }

    static int unit(byte[] bytes, int at, boolean littleEndian) {
        return (bytes[at + (littleEndian ? 1 : 0)] & 255) << 8 | (bytes[at + (littleEndian ? 0 : 1)] & 255);
    }
}
