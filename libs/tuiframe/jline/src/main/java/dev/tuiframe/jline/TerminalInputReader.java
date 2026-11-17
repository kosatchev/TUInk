package dev.tuiframe.jline;

import java.io.IOError;
import java.io.IOException;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Objects;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;
import org.jline.terminal.Attributes;
import org.jline.terminal.Attributes.ControlChar;
import org.jline.terminal.Terminal;
import org.jline.terminal.impl.PosixSysTerminal;
import org.jline.utils.NonBlockingPumpReader;
import org.jline.utils.NonBlockingReader;

/** One bounded byte decoder for a Linux exec terminal; the original JLine reader stays untouched. */
final class TerminalInputReader extends NonBlockingReader {
    static final int BUFFER_UNITS = 4096;
    static final int BYTE_BUFFER_BYTES = 8192;
    private static final long TIMEOUT_FLOOR_NANOS = TimeUnit.MILLISECONDS.toNanos(50);
    private static final long CLOSE_TIMEOUT_NANOS = TimeUnit.SECONDS.toNanos(1);
    private final ReadableByteChannel source;
    private final CharsetDecoder decoder;
    private final LongSupplier clock;
    private final ByteBuffer bytes = ByteBuffer.allocateDirect(BYTE_BUFFER_BYTES);
    private final CharBuffer chars = CharBuffer.allocate(BUFFER_UNITS);
    private final NonBlockingPumpReader queue = new NonBlockingPumpReader(BUFFER_UNITS);
    private final Writer writer = queue.getWriter();
    private final Object drained = new Object();
    private volatile Thread producer;
    private volatile boolean finishing, completed;
    private volatile IOException failure;

    TerminalInputReader(ReadableByteChannel source, Charset charset) { this(source, charset, System::nanoTime); }

    TerminalInputReader(ReadableByteChannel source, Charset charset, LongSupplier clock) {
        this.source = Objects.requireNonNull(source);
        this.decoder = Objects.requireNonNull(charset).newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE).onUnmappableCharacter(CodingErrorAction.REPLACE);
        this.clock = Objects.requireNonNull(clock);
        bytes.limit(0);
    }

    @FunctionalInterface interface ChannelOpener { ReadableByteChannel open() throws IOException; }

    static NonBlockingReader forTerminal(Terminal terminal) {
        NonBlockingReader original = terminal.reader();
        if (!(terminal instanceof PosixSysTerminal system) || system.getSystemStream() == null
            || system.getProvider() == null || !System.getProperty("os.name", "").startsWith("Linux")
            || !"exec".equals(system.getProvider().name())) return original;
        try {
            Path target = Files.readSymbolicLink(Path.of("/proc/self/fd/0"));
            String name = target.toString();
            boolean tty = name.startsWith("/dev/pts/") || name.startsWith("/dev/tty") || name.equals("/dev/console");
            return openIfSupported(supports(System.getProperty("os.name", ""), system.getProvider().name(),
                    tty, terminal.getAttributes()), terminal.inputEncoding(), original,
                () -> FileChannel.open(Path.of("/proc/self/fd/0"), StandardOpenOption.READ));
        } catch (IOException | RuntimeException | IOError unavailable) {
            return original;
        }
    }

    static boolean supports(String platform, String provider, boolean ttyInput, Attributes attributes) {
        return platform != null && platform.startsWith("Linux") && "exec".equals(provider) && ttyInput
            && attributes != null && attributes.getControlChar(ControlChar.VMIN) == 0
            && attributes.getControlChar(ControlChar.VTIME) == 1;
    }

    static NonBlockingReader openIfSupported(boolean supported, Charset charset, NonBlockingReader original,
        ChannelOpener opener) {
        if (!supported) return original;
        ReadableByteChannel opened = null;
        try {
            opened = opener.open();
            var input = new TerminalInputReader(opened, charset);
            opened = null;
            return input;
        } catch (IOException | RuntimeException unavailable) {
            return original;
        } finally {
            if (opened != null) try { opened.close(); } catch (IOException ignored) {}
        }
    }

    private void start() throws IOException {
        if (closed) throw new IOException("Terminal input is closed");
        if (producer != null) return;
        synchronized (this) {
            if (closed) throw new IOException("Terminal input is closed");
            if (producer == null) {
                producer = new Thread(this::produce, "tuiframe-input");
                producer.setDaemon(true);
                try { producer.start(); }
                catch (RuntimeException | Error error) {
                    producer = null;
                    throw new IOException("Cannot start terminal input reader", error);
                }
            }
        }
    }

    @Override protected int read(long timeout, boolean peek) throws IOException {
        start();
        if (completed && queue.available() == 0) return end();
        int value;
        do { value = peek ? queue.peek(timeout) : queue.read(timeout); }
        while (timeout <= 0 && value == READ_EXPIRED);
        if (!peek && value >= 0) signalDrained();
        return value == EOF ? end() : value;
    }

    @Override public boolean ready() { return !closed && (completed || queue.ready()); }
    @Override public int available() { return closed ? 0 : queue.available(); }

    @Override public int readBuffered(char[] buffer, int offset, int length, long timeout) throws IOException {
        Objects.checkFromIndexSize(offset, length, buffer.length);
        if (length == 0) return 0;
        int value = read(timeout, false);
        if (value < 0) return value;
        buffer[offset] = (char) value;
        int count = 1;
        while (count < length && queue.available() > 0) {
            int next = queue.read(1);
            if (next < 0) break;
            buffer[offset + count++] = (char) next;
        }
        signalDrained();
        return count;
    }

    private int end() throws IOException {
        if (closed) throw new IOException("Terminal input is closed");
        if (failure != null) throw failure;
        return EOF;
    }

    private void signalDrained() {
        if (finishing && queue.available() == 0) synchronized (drained) { drained.notifyAll(); }
    }

    private void produce() {
        try {
            while (!closed) {
                chars.clear();
                CoderResult decoded = decoder.decode(bytes, chars, false);
                emit();
                if (decoded.isError()) decoded.throwException();
                if (decoded.isOverflow()) continue;
                bytes.compact();
                if (!bytes.hasRemaining()) throw new IOException("Terminal input decoder exceeded its byte buffer");
                long started = clock.getAsLong();
                int count = source.read(bytes);
                long elapsed = clock.getAsLong() - started;
                bytes.flip();
                if (count > 0) continue;
                // Linux VMIN=0/VTIME=1 reads return zero; FileChannel maps that
                // timeout to -1. Like JLine's PTY stream, distinguish the roughly
                // 100 ms timeout from immediate EOF/HUP. Fast zero also ends the
                // stream, rather than spinning on a disconnected terminal.
                if (elapsed >= TIMEOUT_FLOOR_NANOS) continue;
                finishDecoding();
                break;
            }
        } catch (IOException error) {
            if (!closed) failure = error;
        } catch (RuntimeException | Error error) {
            if (!closed) failure = new IOException("Terminal input failed", error);
        } finally {
            finishing = true;
            try {
                // PumpReader.close discards buffered text. Signal EOF/error only
                // after the consumer drains the final decoded batch.
                synchronized (drained) {
                    while (!closed && queue.available() > 0) drained.wait();
                }
            } catch (InterruptedException interrupted) {
                if (!closed) failure = new IOException("Terminal input reader was interrupted", interrupted);
                Thread.currentThread().interrupt();
            } finally {
                completed = true;
                try { queue.close(); }
                catch (IOException error) { if (!closed && failure == null) failure = error; }
            }
        }
    }

    private void emit() throws IOException {
        if (chars.position() > 0) writer.write(chars.array(), 0, chars.position());
    }

    private void finishDecoding() throws IOException {
        CoderResult result;
        do {
            chars.clear();
            result = decoder.decode(bytes, chars, true);
            emit();
            if (result.isError()) result.throwException();
        } while (result.isOverflow());
        do {
            chars.clear();
            result = decoder.flush(chars);
            emit();
            if (result.isError()) result.throwException();
        } while (result.isOverflow());
    }

    /** Close only the owned duplicate descriptor, then join before restoring terminal attributes. */
    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        IOException closeFailure = null;
        try { source.close(); }
        catch (IOException error) { closeFailure = error; }
        catch (RuntimeException | Error error) { closeFailure = new IOException("Cannot close terminal input channel", error); }
        try { queue.close(); }
        catch (IOException error) { if (closeFailure == null) closeFailure = error; else closeFailure.addSuppressed(error); }
        synchronized (drained) { drained.notifyAll(); }
        long deadline = System.nanoTime() + CLOSE_TIMEOUT_NANOS;
        boolean interrupted = Thread.interrupted();
        try {
            Thread worker = producer;
            while (worker != null && worker.isAlive()) {
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    var timeout = new IOException("Terminal input reader did not stop within 1000 ms");
                    if (closeFailure == null) closeFailure = timeout; else closeFailure.addSuppressed(timeout);
                    break;
                }
                try { worker.join(Math.max(1L, Math.min(10L, TimeUnit.NANOSECONDS.toMillis(remaining)))); }
                catch (InterruptedException stop) { interrupted = true; }
            }
        } finally {
            if (interrupted) Thread.currentThread().interrupt();
        }
        if (closeFailure != null) throw closeFailure;
    }
}
