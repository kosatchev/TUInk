package dev.tuink.storage.jvm;

import dev.tuink.editor.document.TextLineCursor;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.ResourceMode;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.LongConsumer;

/** One bounded decoder pass; most logical lines borrow a slice of the current input buffer. */
final class FileLineCursor implements TextLineCursor {
    private static final int MAXIMUM_ARRAY = Integer.MAX_VALUE - 8;
    private final TextReadOperation operation;
    private final LongConsumer decoded;
    private final LineView view = new LineView();
    // Keep the immutable source alive while its backing is being read; close never releases its lease.
    private Object owner;
    private InputStreamReader reader;
    private char[] input;
    private char[] overflow = new char[0];
    private int at, limit, nextLine, remaining, current = -1;
    private boolean skipLf, closed, complete, endOfInput, eofLineEmitted;

    FileLineCursor(Object owner, Path path, Charset charset, long from, long end,
        int firstLine, int lineCount, int skipLines, ResourceMode mode, TextReadOperation operation,
        LongConsumer bytes, LongConsumer decoded) throws IOException {
        this.owner = owner; this.operation = Objects.requireNonNull(operation, "operation");
        this.decoded = decoded; nextLine = firstLine; remaining = lineCount;
        int byteBuffer = switch (mode) { case MEMORY -> 32 * 1024; case AUTO -> 64 * 1024; case TIME -> 256 * 1024; };
        int characterBuffer = switch (mode) { case MEMORY -> 4096; case AUTO -> 16 * 1024; case TIME -> 64 * 1024; };
        input = new char[lineCount == 0 ? 0 : characterBuffer];
        operation.checkCancelled();
        if (lineCount == 0) return;
        RangeInput range = new RangeInput(path, from, end, operation, bytes);
        boolean accepted = false;
        try {
            reader = new InputStreamReader(new BufferedInputStream(range, byteBuffer),
                charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT));
            for (int skipped = 0; skipped < skipLines; skipped++) {
                do {
                    operation.checkCancelled(); readLine(8192);
                } while (!complete);
            }
            view.clear();
            accepted = true;
        } finally {
            if (!accepted) range.close();
        }
    }

    @Override public boolean next() throws IOException { return advance(MAXIMUM_ARRAY); }

    boolean nextPrefix(int maximumUtf16Units) throws IOException {
        if (maximumUtf16Units <= 0) throw new IllegalArgumentException("A prefix must allow text units");
        return advance(Math.min(maximumUtf16Units, MAXIMUM_ARRAY - 1));
    }

    boolean complete() { requireCurrent(); return complete; }

    /** Continue the same logical line until its actual separator or EOF, lending bounded chunks. */
    boolean nextChunk(int maximumUtf16Units) throws IOException {
        if (maximumUtf16Units <= 0 || maximumUtf16Units >= MAXIMUM_ARRAY)
            throw new IllegalArgumentException("A chunk must allow a bounded number of text units");
        if (closed) throw new IllegalStateException("Text cursor is closed");
        current = -1; view.clear();
        operation.checkCancelled();
        if (remaining == 0) return false;
        readLine(maximumUtf16Units);
        if (eofLineEmitted && remaining > 1)
            throw new IOException("Private document cursor ended before its declared line range");
        operation.checkCancelled();
        current = nextLine;
        if (complete) { nextLine++; remaining--; }
        return true;
    }

    private boolean advance(int maximum) throws IOException {
        if (closed) throw new IllegalStateException("Text cursor is closed");
        current = -1; view.clear();
        operation.checkCancelled();
        if (remaining == 0) return false;
        readLine(maximum);
        if (eofLineEmitted && remaining > 1)
            throw new IOException("Private document cursor ended before its declared line range");
        operation.checkCancelled();
        current = nextLine++; remaining--;
        return true;
    }

    private void readLine(int maximum) throws IOException {
        if (eofLineEmitted)
            throw new IOException("Private document cursor ended before its declared line range");
        if (skipLf) {
            if (fill() && input[at] == '\n') at++;
            skipLf = false;
        }
        int retained = 0;
        while (true) {
            if (!fill()) {
                view.set(overflow, 0, retained); complete = true; eofLineEmitted = true; return;
            }
            int start = at;
            int available = Math.min(limit - at, maximum - retained);
            int end = at + available;
            while (at < end && input[at] != '\r' && input[at] != '\n') at++;
            int length = at - start;
            if (at < limit && (input[at] == '\r' || input[at] == '\n')) {
                if (retained == 0) view.set(input, start, length);
                else { append(input, start, length, retained); view.set(overflow, 0, retained + length); }
                skipLf = input[at++] == '\r';
                complete = true;
                return;
            }
            if (retained + length == maximum) {
                if (retained == 0) view.set(input, start, length);
                else { append(input, start, length, retained); view.set(overflow, 0, retained + length); }
                // A prefix boundary cannot publish an unpaired surrogate.
                if (view.length() > 0 && Character.isHighSurrogate(view.charAt(view.length() - 1))) {
                    if (!peek() || !Character.isLowSurrogate(input[at]))
                        throw new IOException("Private document snapshot has inconsistent UTF-16 text");
                    copyView();
                    int old = view.length(); ensureOverflow(old + 1);
                    overflow[old] = input[at++]; view.set(overflow, 0, old + 1);
                }
                if (!peek()) { complete = true; eofLineEmitted = true; }
                else if (input[at] == '\r' || input[at] == '\n') {
                    skipLf = input[at++] == '\r'; complete = true;
                } else complete = false;
                return;
            }
            append(input, start, length, retained);
            retained += length;
        }
    }

    /** Refilling may overwrite a borrowed prefix, so retain it before looking past its end. */
    private boolean peek() throws IOException {
        if (at == limit && view.characters == input) copyView();
        return fill();
    }

    private void copyView() {
        if (view.characters == overflow) return;
        int length = view.length(); ensureOverflow(length);
        System.arraycopy(view.characters, view.start, overflow, 0, length);
        view.set(overflow, 0, length);
    }

    private void append(char[] source, int start, int length, int retained) {
        int required = Math.addExact(retained, length);
        ensureOverflow(required);
        System.arraycopy(source, start, overflow, retained, length);
    }

    private void ensureOverflow(int required) {
        if (required <= overflow.length) return;
        long preferred = Math.max(8192L, overflow.length + (long) overflow.length / 2);
        int capacity = (int) Math.min(MAXIMUM_ARRAY, Math.max(required, preferred));
        overflow = Arrays.copyOf(overflow, capacity);
    }

    private boolean fill() throws IOException {
        if (at < limit) return true;
        if (endOfInput) return false;
        operation.checkCancelled();
        int count;
        do { count = reader.read(input); } while (count == 0);
        operation.checkCancelled();
        at = 0; limit = Math.max(0, count);
        endOfInput = count < 0;
        if (count > 0) decoded.accept(count);
        return count >= 0;
    }

    @Override public int lineNumber() { requireCurrent(); return current; }
    @Override public CharSequence line() { requireCurrent(); return view; }
    private void requireCurrent() {
        if (current < 0) throw new IllegalStateException("Text cursor has no current line");
    }

    @Override public void close() throws IOException {
        if (closed) return;
        closed = true; current = -1; view.clear(); input = overflow = new char[0];
        try { if (reader != null) reader.close(); }
        finally { Reference.reachabilityFence(owner); owner = null; reader = null; }
    }

    private static final class LineView implements CharSequence {
        char[] characters;
        int start, length;
        void set(char[] characters, int start, int length) { this.characters = characters; this.start = start; this.length = length; }
        void clear() { characters = null; start = length = 0; }
        @Override public int length() { return length; }
        @Override public char charAt(int index) { return characters[start + Objects.checkIndex(index, length)]; }
        @Override public CharSequence subSequence(int from, int end) {
            Objects.checkFromToIndex(from, end, length);
            return new String(characters, start + from, end - from);
        }
        @Override public String toString() { return new String(characters, start, length); }
    }

    private static final class RangeInput extends InputStream {
        private final FileChannel channel;
        private final TextReadOperation operation;
        private final LongConsumer bytes;
        private final long end;
        private final byte[] single = new byte[1];
        private byte[] lastTarget;
        private ByteBuffer targetBuffer;
        private long position;
        RangeInput(Path path, long from, long end, TextReadOperation operation, LongConsumer bytes) throws IOException {
            this.operation = operation; this.bytes = bytes; this.position = from; this.end = end;
            channel = FileChannel.open(path, StandardOpenOption.READ);
        }
        @Override public int read(byte[] target, int offset, int length) throws IOException {
            Objects.checkFromIndexSize(offset, length, target.length);
            operation.checkCancelled();
            if (length == 0) return 0;
            if (position == end) return -1;
            int requested = (int) Math.min(length, end - position);
            if (lastTarget != target) { lastTarget = target; targetBuffer = ByteBuffer.wrap(target); }
            targetBuffer.clear().position(offset).limit(offset + requested);
            int count;
            do {
                operation.checkCancelled();
                count = channel.read(targetBuffer, position);
            } while (count == 0);
            if (count < 0) throw new IOException("Private document snapshot is truncated");
            position += count; bytes.accept(count);
            return count;
        }
        @Override public int read() throws IOException { return read(single, 0, 1) < 0 ? -1 : single[0] & 0xff; }
        @Override public void close() throws IOException { channel.close(); }
    }
}
