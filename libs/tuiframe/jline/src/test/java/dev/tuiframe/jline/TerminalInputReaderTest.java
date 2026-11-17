package dev.tuiframe.jline;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.channels.ReadableByteChannel;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.jline.terminal.Attributes;
import org.jline.terminal.Attributes.ControlChar;
import org.jline.utils.NonBlockingReader;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

@Timeout(5)
class TerminalInputReaderTest {
    @Test void shortOwnerDeadlinesShareOneBlockedPhysicalReadWithoutIdleSpin() throws Exception {
        var source = new GatedChannel("later".getBytes(StandardCharsets.UTF_8));
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8)) {
            assertEquals(NonBlockingReader.READ_EXPIRED, input.read(5));
            assertTrue(source.entered.await(1, TimeUnit.SECONDS));
            for (int poll = 0; poll < 20; poll++)
                assertEquals(NonBlockingReader.READ_EXPIRED, input.read(1));
            assertEquals(1, source.reads.get(), "Logical polls must share one blocked channel read");
            assertNotSame(Thread.currentThread(), source.physicalThread);
        }
        assertFalse(source.physicalThread.isAlive());
        assertEquals(1, source.closes.get());
    }

    @Test void laterUnicodeAndEofSurviveAnEarlierIdleDeadline() throws Exception {
        String text = "A🙂中";
        var source = new GatedChannel(text.getBytes(StandardCharsets.UTF_8));
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8)) {
            assertEquals(NonBlockingReader.READ_EXPIRED, input.read(1));
            source.release.countDown();
            for (int at = 0; at < text.length(); at++) assertEquals(text.charAt(at), input.read(2000));
            assertEquals(-1, input.read(2000));
            assertEquals(text.getBytes(StandardCharsets.UTF_8).length, source.bytesRead.get());
        }
        assertEquals(1, source.closes.get());
        assertFalse(source.physicalThread.isAlive());
    }

    @Test void slowZeroAndNegativeReadsAreTimeoutsButFastZeroIsEof() throws Exception {
        var clock = new AtomicLong();
        var source = new ScriptedChannel(clock,
            Step.end(0, 100), Step.end(-1, 100), Step.data("x"), Step.end(0, 0));
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8, clock::get)) {
            assertEquals('x', input.read(2000), "Coarse PTY timeouts must not become false EOF");
            assertEquals(-1, input.read(2000));
            assertEquals(4, source.reads.get());
        }
        assertEquals(1, source.closes.get());
    }

    @Test void splitUtf8SurvivesTimeoutsAndTrailingMalformedEofIsFlushedWithReplacement() throws Exception {
        var clock = new AtomicLong();
        var source = new ScriptedChannel(clock,
            Step.bytes((byte) 0xF0), Step.end(0, 100), Step.bytes((byte) 0x9F),
            Step.end(-1, 100), Step.bytes((byte) 0x99), Step.bytes((byte) 0x82),
            Step.bytes((byte) 0xE4, (byte) 0xB8), Step.bytes((byte) 0xAD),
            Step.bytes((byte) 0xE2, (byte) 0x82), Step.end(-1, 0));
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8, clock::get)) {
            assertEquals("🙂中\uFFFD", readToEof(input));
        }
        assertEquals(1, source.closes.get());
        assertFalse(source.physicalThread.isAlive());
    }

    @Test void bufferedReadsKeepBoundsTimeoutZeroUnicodeAndEofSemantics() throws Exception {
        var source = new GatedChannel("🙂".getBytes(StandardCharsets.UTF_8));
        char[] buffer = {'_', '_', '_', '_', '_', '_'};
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8)) {
            assertThrows(NullPointerException.class, () -> input.readBuffered(null, 0, 1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> input.readBuffered(buffer, -1, 1, 1));
            assertThrows(IndexOutOfBoundsException.class, () -> input.readBuffered(buffer, 2, 5, 1));
            assertEquals(0, input.readBuffered(buffer, buffer.length, 0, 0));
            assertEquals(0, source.reads.get());
            assertEquals(NonBlockingReader.READ_EXPIRED, input.readBuffered(buffer, 1, 2, 1));
            source.release.countDown();
            int position = 1;
            while (position < 3) {
                int count = input.readBuffered(buffer, position, 3 - position, position == 1 ? 0 : 2000);
                assertTrue(count > 0 && count <= 3 - position);
                position += count;
            }
            assertEquals(-1, input.readBuffered(buffer, 3, 2, 2000));
            assertArrayEquals(new char[] {'_', '\uD83D', '\uDE42', '_', '_', '_'}, buffer);
            assertNotSame(Thread.currentThread(), source.physicalThread);
        }
        assertEquals(1, source.closes.get());
        assertFalse(source.physicalThread.isAlive());
    }

    @Test void anInfiniteReadStillUsesTheBackgroundChannel() throws Exception {
        var source = new ScriptedChannel(new AtomicLong(), Step.data("x"), Step.end(-1, 0));
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8)) {
            assertEquals('x', input.read());
            assertEquals(-1, input.read());
            assertNotSame(Thread.currentThread(), source.physicalThread);
        }
        assertEquals(1, source.closes.get());
    }

    @Test void aHundredKiUtf16UnitsAndUnicodeAcrossTheRingBoundaryArriveExactlyOnce() throws Exception {
        int boundary = TerminalInputReader.BUFFER_UNITS;
        String text = "a".repeat(boundary - 1) + "🙂中" + "b".repeat(100 * 1024 - boundary - 2);
        assertEquals(100 * 1024, text.length());
        assertTrue(Character.isHighSurrogate(text.charAt(boundary - 1)));
        assertTrue(Character.isLowSurrogate(text.charAt(boundary)));
        var source = new BulkChannel(text.getBytes(StandardCharsets.UTF_8), null, 0);
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8)) {
            assertEquals(text, readToEof(input));
            assertEquals(0, input.available());
            assertEquals(source.bytes.length, source.bytesRead.get());
            assertNotSame(Thread.currentThread(), source.physicalThread);
        }
        assertEquals(1, source.closes.get());
        assertFalse(source.physicalThread.isAlive());
    }

    @Test void anIoFailureIsReportedOnlyAfterAlreadyDecodedCharactersAreDrained() throws Exception {
        String text = "prefix🙂" + "x".repeat(TerminalInputReader.BUFFER_UNITS + 7);
        IOException physicalFailure = new IOException("private channel failed after data");
        var source = new BulkChannel(text.getBytes(StandardCharsets.UTF_8), physicalFailure, 0);
        try (var input = new TerminalInputReader(source, StandardCharsets.UTF_8)) {
            var actual = new StringBuilder(text.length());
            char[] buffer = new char[137];
            while (actual.length() < text.length()) {
                int count = input.readBuffered(buffer, 0, buffer.length, 2000);
                assertTrue(count > 0, "The failure must not discard preceding decoded text");
                actual.append(buffer, 0, count);
            }
            assertEquals(text, actual.toString());
            IOException reported = assertThrows(IOException.class, () -> input.read(2000));
            assertTrue(reported == physicalFailure || reported.getCause() == physicalFailure);
        }
        assertEquals(1, source.closes.get());
        assertFalse(source.physicalThread.isAlive());
    }

    @Test void boundedReadAheadAndCloseReleaseAFullRingWriter() throws Exception {
        int capacity = TerminalInputReader.BUFFER_UNITS;
        var source = new BulkChannel("z".repeat(100 * 1024).getBytes(StandardCharsets.UTF_8), null,
            TerminalInputReader.BYTE_BUFFER_BYTES);
        var input = new TerminalInputReader(source, StandardCharsets.UTF_8);
        try {
            assertEquals('z', input.peek(2000));
            assertTrue(source.readReached.await(1, TimeUnit.SECONDS));
            assertEquals(capacity, input.available());
            assertTrue(source.physicalThread.isAlive());
            input.close();
            assertFalse(source.physicalThread.isAlive());
            assertTrue(source.bytesRead.get() <= TerminalInputReader.BYTE_BUFFER_BYTES + 2 * capacity,
                "Unread ASCII bytes must fit in the byte buffer, decoded scratch and ring");
            assertEquals(1, source.closes.get());
            int afterClose = source.bytesRead.get();
            assertThrows(IOException.class, () -> input.read(1));
            input.close();
            assertEquals(afterClose, source.bytesRead.get());
            assertEquals(1, source.closes.get());
        } finally { input.close(); }
    }

    @Test void closingTheOwnedChannelReleasesPendingReadAndJoinsBeforeReturning() throws Exception {
        var source = new GatedChannel(new byte[0]);
        var input = new TerminalInputReader(source, StandardCharsets.UTF_8);
        assertEquals(NonBlockingReader.READ_EXPIRED, input.read(1));
        assertTrue(source.entered.await(1, TimeUnit.SECONDS));
        input.close();
        assertEquals(1, source.closes.get());
        assertFalse(source.physicalThread.isAlive());
        int reads = source.reads.get();
        assertThrows(IOException.class, () -> input.read(1));
        input.close();
        assertEquals(reads, source.reads.get());
        assertEquals(1, source.closes.get());
    }

    @Test void closingBeforeTheFirstPollClosesItsChannelWithoutStartingAProducer() throws Exception {
        var source = new GatedChannel(new byte[0]);
        var input = new TerminalInputReader(source, StandardCharsets.UTF_8);
        input.close(); input.close();
        assertEquals(0, source.reads.get());
        assertEquals(1, source.closes.get());
        assertNull(source.physicalThread);
    }

    @Test void factoryRequiresLinuxExecATtyInputAndTheKnownCoarseRawMode() {
        Attributes raw = coarseRawMode();
        assertTrue(TerminalInputReader.supports("Linux", "exec", true, raw));
        assertFalse(TerminalInputReader.supports("Windows 11", "exec", true, raw));
        assertFalse(TerminalInputReader.supports("Mac OS X", "exec", true, raw));
        assertFalse(TerminalInputReader.supports("Linux", "jni", true, raw));
        assertFalse(TerminalInputReader.supports("Linux", "exec", false, raw));
        raw.setControlChar(ControlChar.VMIN, 1);
        assertFalse(TerminalInputReader.supports("Linux", "exec", true, raw));
        raw.setControlChar(ControlChar.VMIN, 0);
        raw.setControlChar(ControlChar.VTIME, 0);
        assertFalse(TerminalInputReader.supports("Linux", "exec", true, raw));
    }

    @Test void unsupportedOrUnavailableFactoriesReturnTheUntouchedOriginalReader() throws Exception {
        var original = new UntouchedReader();
        var opens = new AtomicInteger();
        assertSame(original, TerminalInputReader.openIfSupported(false, StandardCharsets.UTF_8, original, () -> {
            opens.incrementAndGet();
            throw new AssertionError("Unsupported transports must not open a channel");
        }));
        assertEquals(0, opens.get());
        assertSame(original, TerminalInputReader.openIfSupported(true, StandardCharsets.UTF_8, original,
            () -> { throw new IOException("private channel unavailable"); }));
        assertSame(original, TerminalInputReader.openIfSupported(true, StandardCharsets.UTF_8, original,
            () -> { throw new SecurityException("private channel denied"); }));
        assertEquals(0, original.reads.get());
        assertEquals(0, original.closes.get());
    }

    @Test void supportedFactoryOwnsOnlyItsChannelAndReleasesItIfDecoderConstructionFails() throws Exception {
        var original = new UntouchedReader();
        var source = new GatedChannel(new byte[0]);
        NonBlockingReader adapted = TerminalInputReader.openIfSupported(true, StandardCharsets.UTF_8, original, () -> source);
        assertInstanceOf(TerminalInputReader.class, adapted);
        assertNotSame(original, adapted);
        adapted.close();
        assertEquals(1, source.closes.get());
        assertEquals(0, original.reads.get());
        assertEquals(0, original.closes.get());
        var failed = new GatedChannel(new byte[0]);
        Charset unsupported = new Charset("test-unavailable-decoder", new String[0]) {
            @Override public boolean contains(Charset other) { return false; }
            @Override public CharsetDecoder newDecoder() { throw new UnsupportedOperationException("decoder unavailable"); }
            @Override public CharsetEncoder newEncoder() { throw new UnsupportedOperationException("encoder unavailable"); }
        };
        assertSame(original, TerminalInputReader.openIfSupported(true, unsupported, original, () -> failed));
        assertEquals(1, failed.closes.get());
        assertEquals(0, original.reads.get());
        assertEquals(0, original.closes.get());
    }

    private static Attributes coarseRawMode() {
        var raw = new Attributes();
        raw.setControlChar(ControlChar.VMIN, 0);
        raw.setControlChar(ControlChar.VTIME, 1);
        return raw;
    }

    private static String readToEof(TerminalInputReader input) throws IOException {
        var text = new StringBuilder();
        char[] buffer = new char[997];
        while (true) {
            int count = input.readBuffered(buffer, 0, buffer.length, 2000);
            if (count < 0) { assertEquals(-1, count); return text.toString(); }
            assertTrue(count > 0);
            text.append(buffer, 0, count);
        }
    }

    private static class BulkChannel implements ReadableByteChannel {
        final byte[] bytes;
        private final IOException failure;
        private final int signalAfter;
        final CountDownLatch readReached = new CountDownLatch(1);
        final AtomicInteger bytesRead = new AtomicInteger(), reads = new AtomicInteger(), closes = new AtomicInteger();
        volatile Thread physicalThread;
        private volatile boolean open = true;
        private int position;
        private BulkChannel(byte[] bytes, IOException failure, int signalAfter) {
            this.bytes = bytes; this.failure = failure; this.signalAfter = signalAfter;
        }
        @Override public int read(ByteBuffer destination) throws IOException {
            physicalThread = Thread.currentThread(); reads.incrementAndGet();
            if (!open) return -1;
            if (position == bytes.length) {
                if (failure != null) throw failure;
                return -1;
            }
            int count = Math.min(destination.remaining(), bytes.length - position);
            destination.put(bytes, position, count); position += count;
            int total = bytesRead.addAndGet(count);
            if (signalAfter > 0 && total >= signalAfter) readReached.countDown();
            return count;
        }
        @Override public boolean isOpen() { return open; }
        @Override public void close() { closes.incrementAndGet(); open = false; }
    }

    private static final class GatedChannel implements ReadableByteChannel {
        private final byte[] bytes;
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger bytesRead = new AtomicInteger(), reads = new AtomicInteger(), closes = new AtomicInteger();
        volatile Thread physicalThread;
        private volatile boolean open = true;
        private int position;
        private GatedChannel(byte[] bytes) { this.bytes = bytes; }
        @Override public int read(ByteBuffer destination) throws IOException {
            physicalThread = Thread.currentThread(); reads.incrementAndGet(); entered.countDown();
            try { release.await(); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new InterruptedIOException("Private channel read interrupted");
            }
            if (!open || position == bytes.length) return -1;
            int count = Math.min(destination.remaining(), bytes.length - position);
            destination.put(bytes, position, count); position += count; bytesRead.addAndGet(count);
            return count;
        }
        @Override public boolean isOpen() { return open; }
        @Override public void close() { closes.incrementAndGet(); open = false; release.countDown(); }
    }

    private record Step(byte[] bytes, int ending, long elapsedNanos) {
        static Step data(String text) { return bytes(text.getBytes(StandardCharsets.UTF_8)); }
        static Step bytes(byte... bytes) { return new Step(bytes, 0, 0); }
        static Step end(int value, long elapsedMillis) {
            return new Step(null, value, TimeUnit.MILLISECONDS.toNanos(elapsedMillis));
        }
    }

    private static final class ScriptedChannel implements ReadableByteChannel {
        private final AtomicLong clock;
        private final ArrayDeque<Step> steps = new ArrayDeque<>();
        final AtomicInteger reads = new AtomicInteger(), closes = new AtomicInteger();
        volatile Thread physicalThread;
        private volatile boolean open = true;
        private int offset;
        private ScriptedChannel(AtomicLong clock, Step... steps) {
            this.clock = clock;
            this.steps.addAll(List.of(steps));
        }
        @Override public int read(ByteBuffer destination) {
            physicalThread = Thread.currentThread(); reads.incrementAndGet();
            if (!open || steps.isEmpty()) return -1;
            Step step = steps.getFirst();
            if (offset == 0) clock.addAndGet(step.elapsedNanos());
            if (step.bytes() == null) { steps.removeFirst(); return step.ending(); }
            int count = Math.min(destination.remaining(), step.bytes().length - offset);
            destination.put(step.bytes(), offset, count); offset += count;
            if (offset == step.bytes().length) { steps.removeFirst(); offset = 0; }
            return count;
        }
        @Override public boolean isOpen() { return open; }
        @Override public void close() { closes.incrementAndGet(); open = false; }
    }

    private static final class UntouchedReader extends NonBlockingReader {
        final AtomicInteger reads = new AtomicInteger(), closes = new AtomicInteger();
        @Override protected int read(long timeout, boolean peek) {
            reads.incrementAndGet();
            throw new AssertionError("Fallback must not read the original JLine stream");
        }
        @Override public int readBuffered(char[] buffer, int offset, int length, long timeout) {
            reads.incrementAndGet();
            throw new AssertionError("Fallback must not read the original JLine stream");
        }
        @Override public void close() { closes.incrementAndGet(); }
    }
}
