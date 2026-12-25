package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.LogByteAccess;
import dev.tuink.editor.storage.log.LogFrame;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Optional;

/** Per-reader, worker-owned block cache. Never holds the polling lock while reading or searching. */
final class JvmLogByteAccess implements LogByteAccess {
    static final int BLOCK = 64 * 1024;
    private static final int CACHE_BLOCKS = 6;
    private final JvmLogTailReader reader;
    private final LinkedHashMap<Long, byte[]> blocks = new LinkedHashMap<>(8, .75f, true);
    private final LogLineIndex index = new LogLineIndex();
    private long cachedSequence, boundary;
    private Charset charset;
    private boolean utf8, wide, littleEndian;
    private int bom;

    JvmLogByteAccess(JvmLogTailReader reader) { this.reader = reader; }

    @Override public synchronized Optional<Page> locate(LogFrame frame, long offset, String literal,
            StorageOperation operation) throws IOException {
        if (offset < 0 || offset > frame.endByteOffset()) throw new IOException("Offset outside the log");
        if (literal.length() > 4096) throw new IOException("Search text exceeds 4096 characters");
        try (FileChannel source = reader.openRange(frame, operation)) {
            var encoding = Charset.forName(frame.encodingName());
            if (!reader.currentPrefix(cachedSequence) || !encoding.equals(charset) || boundary > frame.endByteOffset()) {
                blocks.clear();
                index.clear();
                charset = encoding;
                utf8 = charset.equals(StandardCharsets.UTF_8);
                littleEndian = charset.equals(StandardCharsets.UTF_16LE);
                wide = littleEndian || charset.equals(StandardCharsets.UTF_16BE);
            }
            cachedSequence = frame.sequence();
            boundary = frame.endByteOffset();
            byte[] head = block(source, 0, operation);
            bom = wide ? Math.min(head.length, 2) : utf8 && head.length >= 3 && head[0] == (byte) 0xef
                && head[1] == (byte) 0xbb && head[2] == (byte) 0xbf ? 3 : 0;
            long target = literal.isEmpty() ? Math.max(bom, offset)
                : find(source, Math.max(bom, offset), literal, operation);
            Optional<Page> result = target < 0 ? Optional.empty() : Optional.of(page(source, target, operation));
            reader.validateRange(frame, source, operation);
            return result;
        }
    }

    private byte[] block(FileChannel source, long at, StorageOperation operation) throws IOException {
        operation.checkCancelled();
        int length = (int) Math.min(BLOCK, boundary - at);
        byte[] bytes = blocks.get(at);
        if (bytes == null || bytes.length != length) {
            if (bytes != null) blocks.remove(at);
            byte[] reuse = blocks.size() == CACHE_BLOCKS ? blocks.pollFirstEntry().getValue() : null;
            bytes = reuse != null && reuse.length == length ? reuse : new byte[length];
            JvmLogTailReader.readInto(source, bytes, 0, length, at, operation);
            blocks.put(at, bytes);
        }
        index.visit(at, bytes, wide, littleEndian);
        return bytes;
    }

    /** Streaming KMP over encoded bytes. A match can span blocks but cannot start halfway through a UTF-16 unit. */
    private long find(FileChannel source, long offset, String literal, StorageOperation operation) throws IOException {
        ByteBuffer encoded = charset.newEncoder().encode(CharBuffer.wrap(literal));
        byte[] needle = new byte[encoded.remaining()];
        encoded.get(needle);
        boolean[] present = new boolean[256];
        for (byte value : needle) present[value & 0xff] = true;
        int[] prefix = new int[needle.length];
        for (int i = 1, n = 0; i < needle.length; i++) {
            while (n > 0 && needle[n] != needle[i]) n = prefix[n - 1];
            if (needle[n] == needle[i]) n++;
            prefix[i] = n;
        }
        int n = 0;
        long at = offset - offset % BLOCK;
        while (at < boundary) {
            byte[] bytes = block(source, at, operation);
            for (int i = (int) Math.max(0, offset - at); i < bytes.length; i++) {
                if (n == 0) {
                    i = nextCandidate(bytes, i, needle, present);
                    if (i == bytes.length) break;
                }
                while (n > 0 && bytes[i] != needle[n]) n = prefix[n - 1];
                if (bytes[i] == needle[n]) n++;
                if (n == needle.length) {
                    long hit = at + i + 1 - n;
                    if (!wide || (hit & 1) == 0) return hit;
                    n = prefix[n - 1];
                }
            }
            at += bytes.length;
            operation.progress(at - offset, boundary - offset);
        }
        return -1;
    }

    /** Called only when no partial match is pending, including from the preceding block. */
    private static int nextCandidate(byte[] bytes, int from, byte[] needle, boolean[] present) {
        // Every match starting in this window must include its last byte.
        // Leave the short tail to KMP so a match can continue across blocks.
        if (needle.length > 1) {
            int lastStart = bytes.length - needle.length;
            while (from <= lastStart && !present[bytes[from + needle.length - 1] & 0xff]) {
                from += needle.length;
            }
        }
        while (from < bytes.length && bytes[from] != needle[0]) from++;
        return from;
    }

    private Page page(FileChannel source, long target, StorageOperation operation) throws IOException {
        // Keep context on both sides, even for one multi-gigabyte line. Decode only complete characters.
        long begin = Math.max(0, target - BLOCK / 2);
        long limit = target + Math.min(boundary - target, BLOCK / 2);
        long readStart = Math.max(0, begin - 4);
        long readEnd = limit + Math.min(boundary - limit, 4);
        byte[] bytes = new byte[(int) (readEnd - readStart)];
        for (long at = readStart; at < readEnd;) {
            int inside = (int) (at % BLOCK);
            byte[] data = block(source, at - inside, operation);
            int length = (int) Math.min(readEnd - at, data.length - inside);
            System.arraycopy(data, inside, bytes, (int) (at - readStart), length);
            at += length;
        }
        int first = boundaryAfter(bytes, (int) (Math.max(bom, begin) - readStart), readStart);
        int last = boundaryAfter(bytes, (int) (limit - readStart), readStart);
        int unit = wide ? 2 : 1;
        boolean leading = first + readStart > bom && !newline(value(bytes, first - unit));
        boolean trailing = last + readStart < boundary && last > first && !newline(value(bytes, last - unit));
        String text = charset.newDecoder().decode(ByteBuffer.wrap(bytes, first, last - first)).toString();
        long from = first + readStart;
        long aligned = from - from % BLOCK;
        long firstLine = index.lineAt(aligned, block(source, aligned, operation), (int) (from - aligned), wide, littleEndian);
        var lines = new ArrayList<String>();
        var offsets = new ArrayList<Long>();
        long pos = from;
        int lineStart = 0, row = 0, column = 0;
        offsets.add(from);
        for (int i = 0; i < text.length();) {
            int cp = text.codePointAt(i);
            int width = Character.charCount(cp);
            if (pos <= target) {
                row = lines.size();
                column = i - lineStart;
            }
            if (newline(cp)) {
                lines.add(text.substring(lineStart, i));
                if (cp == '\r' && i + 1 < text.length() && text.charAt(i + 1) == '\n') {
                    i++;
                    pos += unit;
                }
                lineStart = i + 1;
                offsets.add(pos + unit);
            }
            pos += wide ? width * 2 : !utf8 || cp < 128 ? 1 : cp < 2048 ? 2 : cp < 65536 ? 3 : 4;
            i += width;
        }
        if (lineStart != text.length() || pos == boundary || lines.isEmpty()) {
            if (pos == target) { row = lines.size(); column = text.length() - lineStart; }
            lines.add(text.substring(lineStart));
        } else offsets.removeLast();
        return new Page(from, last + readStart, target, row, column, firstLine, leading, trailing, lines, offsets);
    }

    private int boundaryAfter(byte[] bytes, int i, long start) {
        if (utf8) {
            while (i < bytes.length && (bytes[i] & 0xc0) == 0x80) i++;
        } else if (wide) {
            if (((start + i) & 1) != 0) i++;
            if (i + 1 < bytes.length && Character.isLowSurrogate((char) value(bytes, i))) i += 2;
        }
        int unit = wide ? 2 : 1;
        if (i >= unit && i + unit <= bytes.length && value(bytes, i - unit) == '\r' && value(bytes, i) == '\n') i += unit;
        return i;
    }

    private int value(byte[] bytes, int at) {
        if (!wide) return bytes[at] & 255;
        return LogLineIndex.unit(bytes, at, littleEndian);
    }
    private static boolean newline(int cp) { return cp == '\n' || cp == '\r'; }
}
