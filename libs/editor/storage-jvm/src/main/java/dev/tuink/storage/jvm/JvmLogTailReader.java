package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.storage.log.FrozenLogSnapshot;
import dev.tuink.editor.storage.log.LogFrame;
import dev.tuink.editor.storage.log.LogByteAccess;
import dev.tuink.editor.storage.log.LogReadOptions;
import dev.tuink.editor.storage.log.LogTailReader;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Objects;

/** Bounded named-file tail; only poll state is serialized, finite capture copies use separate channels. */
final class JvmLogTailReader implements LogTailReader {
    private final DocumentResource resource;
    private final Path path;
    private final LogReadOptions options;
    private final Path cacheDirectory;
    private final byte[] window;
    private FileChannel input;
    private BasicFileAttributes identity;
    private long generation, sequence, offset, windowOffset;
    private int length;
    private byte[] preceding = new byte[0], anchor = new byte[0];
    private DocumentOpenMode decoderMode;
    private boolean dirty = true, closed;
    private LogFrame.Change change = LogFrame.Change.INITIAL;
    private LogFrame latest;
    private final JvmLogByteAccess navigation = new JvmLogByteAccess(this);

    JvmLogTailReader(DocumentResource resource, Path path, LogReadOptions options, StorageOperation operation)
        throws IOException {
        this(resource, path, options, operation, PagedFileText.cacheDirectory());
    }

    JvmLogTailReader(DocumentResource resource, Path path, LogReadOptions options, StorageOperation operation,
        Path cacheDirectory) throws IOException {
        this.resource = resource;
        this.path = path;
        this.options = options;
        this.cacheDirectory = cacheDirectory;
        window = new byte[options.maximumBytes()];
        refresh(operation);
    }

    @Override public DocumentResource resource() { return resource; }
    @Override public LogReadOptions options() { return options; }

    @Override public java.util.Optional<LogByteAccess> byteAccess() { return java.util.Optional.of(navigation); }

    synchronized FileChannel openRange(LogFrame frame, StorageOperation operation) throws IOException {
        operation.checkCancelled();
        requireOpen();
        if (!sameFile(identity, Files.readAttributes(path, BasicFileAttributes.class)))
            throw new IOException("Log rotated before navigation");
        FileChannel source = FileChannel.open(path, StandardOpenOption.READ);
        try {
            validateRange(frame, source, operation);
            return source;
        } catch (IOException | RuntimeException | Error failure) {
            source.close();
            throw failure;
        }
    }

    synchronized void validateRange(LogFrame frame, FileChannel source, StorageOperation operation) throws IOException {
        requireOpen();
        operation.checkCancelled();
        // An interrupted search may close its channel. Never perform interruptible reads on the polling channel here.
        var current = Files.readAttributes(path, BasicFileAttributes.class);
        if (generation != frame.generation() || decoderMode == null || !sameFile(identity, current)
            || current.size() < offset || source.size() < frame.endByteOffset()
            || !charset(decoderMode).name().equals(frame.encodingName())
            || anchor.length > 0 && !Arrays.equals(anchor, read(source, offset - anchor.length, anchor.length, operation)))
            throw new IOException("Log changed during navigation");
    }

    @Override public synchronized LogFrame poll(StorageOperation operation) throws IOException {
        Objects.requireNonNull(operation, "operation").checkCancelled();
        requireOpen();
        refresh(operation);
        long boundary = input.size();
        if (!dirty && offset == boundary) {
            if (latest.moreAvailable()) {
                latest = new LogFrame(latest.generation(), ++sequence, latest.startByteOffset(),
                    latest.endByteOffset(), boundary, latest.lines(), latest.leadingPartial(),
                    latest.trailingPartial(), false, LogFrame.Change.UNCHANGED, latest.lineByteOffsets(),
                    latest.encodingName(), latest.bomKind());
            }
            return latest;
        }
        dirty = true;
        BomKind bomKind = selectEncoding(boundary, operation);
        if (latest == null || length == 0 || boundary - offset > window.length) {
            long from = Math.max(0, boundary - window.length);
            windowOffset = from;
            length = (int) (boundary - from);
            preceding = read(input, Math.max(0, from - 4), (int) Math.min(4, from), operation);
            readInto(input, window, 0, length, from, operation);
        } else {
            int added = (int) (boundary - offset);
            int removed = Math.max(0, length + added - window.length);
            if (removed > 0) {
                int kept = Math.min(4, removed);
                byte[] context = new byte[Math.min(4, preceding.length + removed)];
                int prior = context.length - kept;
                if (prior > 0) System.arraycopy(preceding, preceding.length - prior, context, 0, prior);
                System.arraycopy(window, removed - kept, context, prior, kept);
                preceding = context;
                System.arraycopy(window, removed, window, 0, length - removed);
                length -= removed;
                windowOffset += removed;
            }
            readInto(input, window, length, added, offset, operation);
            length += added;
        }
        offset = boundary;
        anchor = Arrays.copyOfRange(window, Math.max(0, length - 32), length);
        Decoded decoded;
        try { decoded = decode(bomKind); }
        catch (java.nio.charset.CharacterCodingException malformed) {
            if (options.openMode() != DocumentOpenMode.DETECT || decoderMode != DocumentOpenMode.UTF_8 || bomKind != BomKind.NONE)
                throw new IOException("Invalid " + charset(decoderMode).name() + " log input", malformed);
            decoderMode = DocumentOpenMode.WINDOWS_1251;
            try { decoded = decode(bomKind); }
            catch (java.nio.charset.CharacterCodingException invalidLegacy) {
                throw new IOException("Invalid log input", invalidLegacy);
            }
        }
        Fragment fragment = fragment(decoded.text());
        long complete = windowOffset + decoded.consumed();
        boolean partial = complete < offset || !decoded.text().isEmpty()
            && decoded.text().charAt(decoded.text().length() - 1) != '\r'
            && decoded.text().charAt(decoded.text().length() - 1) != '\n';
        operation.checkCancelled();
        java.util.List<Long> offsets = byteOffsets(decoded.text(), fragment.starts(), windowOffset + decoded.skipped());
        latest = new LogFrame(generation, ++sequence, offsets.get(0), complete,
            boundary, fragment.lines(), fragment.clipped() || decoded.leadingPartial(), partial,
            input.size() > boundary, change, offsets, charset(decoderMode).name(), bomKind);
        dirty = false;
        change = LogFrame.Change.APPEND;
        return latest;
    }

    @Override public synchronized void preview(DocumentOpenContext context) throws IOException {
        StorageOperation operation = context.operation();
        operation.checkCancelled(); requireOpen();
        if (!context.previewEnabled()) return;
        try {
            refresh(operation);
            context.generation(generation);
            var sampled = new DocumentOpenContext(context.resourceMode(), operation, true, context.previewPolicy());
            sampled.generation(generation);
            var captured = DocumentPreviewReader.capture(path, options.openMode(), sampled);
            if (captured != null && sampled.preview() != null && sameFile(identity, captured.attributes())
                && sameFile(identity, Files.readAttributes(path, BasicFileAttributes.class)))
                context.publishPreview(sampled.preview());
        } catch (java.io.InterruptedIOException cancelled) { throw cancelled; }
        catch (IOException unavailable) { operation.checkCancelled(); }
    }

    @Override public DocumentLoad prepareForEditing(DocumentLoad previous, DocumentOpenMode mode,
        DocumentOpenContext context) throws IOException {
        DocumentLoad candidate = previous == null ? LogTailReader.super.prepareForEditing(null, mode, context)
            : extend(previous, mode, context);
        if (verifiedPhysicalPrefix(candidate, context.operation())) return candidate;
        // Append-only anchors deliberately avoid re-reading old history during tailing. Before
        // editing, a full prefix hash catches an arbitrary old-middle rewrite followed by append.
        try {
            DocumentLoad fresh = LogTailReader.super.prepareForEditing(candidate, mode, context);
            if (!verifiedPhysicalPrefix(fresh, context.operation()))
                throw new IOException("Log changed while preparing its editable snapshot; retry after its writer settles");
            return fresh;
        } finally {
            if (candidate != previous && !context.previewEnabled() && candidate.source() instanceof PagedFileText paged)
                paged.discardUnpublished();
        }
    }

    private boolean verifiedPhysicalPrefix(DocumentLoad loaded, StorageOperation operation) throws IOException {
        if (!(loaded.baseline() instanceof FileBaseline baseline)) return false;
        Path target = path.toRealPath();
        BasicFileAttributes before = Files.readAttributes(target, BasicFileAttributes.class);
        long bytes = baseline.byteSize();
        if (!target.equals(baseline.target()) || before.size() < bytes) return false;
        java.security.MessageDigest digest;
        try { digest = java.security.MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException unavailable) { throw new AssertionError(unavailable); }
        try (FileChannel source = FileChannel.open(target, StandardOpenOption.READ)) {
            byte[] buffer = new byte[64 * 1024];
            long position = 0;
            while (position < bytes) {
                operation.checkCancelled();
                int read = source.read(ByteBuffer.wrap(buffer, 0, (int) Math.min(buffer.length, bytes - position)), position);
                if (read < 0) return false;
                if (read == 0) continue;
                digest.update(buffer, 0, read);
                position += read;
                operation.progress(StorageOperation.Phase.VERIFYING, position, bytes);
            }
        }
        BasicFileAttributes after = Files.readAttributes(target, BasicFileAttributes.class);
        return sameFile(before, after) && after.size() >= bytes
            && (after.size() != before.size() || after.lastModifiedTime().equals(before.lastModifiedTime()))
            && java.util.HexFormat.of().formatHex(digest.digest()).equals(baseline.sha256());
    }

    @Override public DocumentLoad extend(DocumentLoad previous, DocumentOpenMode mode, DocumentOpenContext context)
        throws IOException {
        Capture captured;
        DocumentOpenMode encoding;
        synchronized (this) {
            requireOpen();
            refresh(context.operation());
            selectEncoding(input.size(), context.operation());
            encoding = decoderMode;
            Path target = path.toRealPath();
            FileChannel source = FileChannel.open(target, StandardOpenOption.READ);
            try {
                BasicFileAttributes attributes = Files.readAttributes(target, BasicFileAttributes.class);
                if (!sameFile(identity, attributes)) throw new IOException("Log rotated while capturing its extension");
                captured = new Capture(source, target, generation,
                    completeBoundary(source, source.size(), encoding, context.operation()), attributes);
            } catch (IOException | RuntimeException | Error failure) { source.close(); throw failure; }
        }
        try (FileChannel source = captured.input()) {
            DocumentLoad extended = PagedFileText.extendLog(previous, resource, captured.target(),
                captured.generation(), captured.attributes(), source, captured.bytes(), charset(encoding), context);
            if (extended != null) return extended;
        }
        return LogTailReader.super.extend(previous, mode, context);
    }

    @Override public FrozenLogSnapshot freeze(StorageOperation operation) throws IOException {
        Capture captured;
        synchronized (this) {
            Objects.requireNonNull(operation, "operation").checkCancelled();
            requireOpen();
            refresh(operation);
            selectEncoding(input.size(), operation);
            Path target = path.toRealPath();
            FileChannel source = FileChannel.open(target, StandardOpenOption.READ);
            try {
                BasicFileAttributes attributes = Files.readAttributes(target, BasicFileAttributes.class);
                if (!sameFile(identity, attributes)) throw new IOException("Log rotated while capturing its prefix");
                long bytes = completeBoundary(source, source.size(), decoderMode, operation);
                captured = new Capture(source, target, generation, bytes, attributes);
            } catch (IOException | RuntimeException | Error failure) {
                source.close();
                throw failure;
            }
        }
        try (FileChannel source = captured.input()) {
            return JvmFrozenLogSnapshot.capture(resource, captured.target(), captured.generation(), captured.bytes(),
                source, captured.attributes(), operation, cacheDirectory,
                selected -> preparedDecoding(captured.generation(), selected));
        }
    }

    /** A snapshot may finish after rotation; its decoder must never alter the new file's tail. */
    synchronized void preparedDecoding(long capturedGeneration, DocumentOpenMode selected) {
        if (closed || generation != capturedGeneration || options.openMode() != DocumentOpenMode.DETECT
            || decoderMode == selected) return;
        decoderMode = selected;
        // Keep the bounded raw bytes, but never return their cached old decoding unchanged.
        dirty = true;
    }

    private void refresh(StorageOperation operation) throws IOException {
        operation.checkCancelled();
        BasicFileAttributes current = Files.readAttributes(path, BasicFileAttributes.class);
        if (!current.isRegularFile()) throw new IOException("Not a regular log file: " + path);
        if (input == null || !sameFile(identity, current)) {
            FileChannel next = FileChannel.open(path, StandardOpenOption.READ);
            try {
                BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class);
                if (!sameFile(current, after)) throw new IOException("Log rotated while opening");
            } catch (IOException | RuntimeException | Error failure) { next.close(); throw failure; }
            if (input != null) input.close();
            input = next;
            identity = current;
            reset(generation == 0 ? LogFrame.Change.INITIAL : LogFrame.Change.ROTATED);
        } else if (current.size() < offset || anchor.length > 0
            && !Arrays.equals(anchor, read(input, offset - anchor.length, anchor.length, operation))) {
            reset(LogFrame.Change.TRUNCATED);
        }
    }

    private void reset(LogFrame.Change reason) {
        generation = Math.addExact(generation, 1);
        offset = windowOffset = 0;
        length = 0;
        preceding = anchor = new byte[0];
        decoderMode = null;
        latest = null;
        dirty = true;
        change = reason;
    }

    private BomKind selectEncoding(long boundary, StorageOperation operation) throws IOException {
        byte[] prefix = read(input, 0, (int) Math.min(4, boundary), operation);
        boolean utf8Bom = starts(prefix, 0xef, 0xbb, 0xbf);
        DocumentOpenMode requested = options.openMode();
        if (requested == DocumentOpenMode.DETECT) {
            if (starts(prefix, 0xff, 0xfe, 0, 0) || starts(prefix, 0, 0, 0xfe, 0xff))
                throw new IOException("UTF-32 log encoding is ambiguous or unsupported; choose an explicit supported encoding");
            if (starts(prefix, 0xff, 0xfe)) decoderMode = DocumentOpenMode.UTF_16LE;
            else if (starts(prefix, 0xfe, 0xff)) decoderMode = DocumentOpenMode.UTF_16BE;
            else if (decoderMode == null || utf8Bom) decoderMode = DocumentOpenMode.UTF_8;
        } else {
            decoderMode = requested;
            if (requested == DocumentOpenMode.UTF_16LE && !starts(prefix, 0xff, 0xfe)
                || requested == DocumentOpenMode.UTF_16BE && !starts(prefix, 0xfe, 0xff))
                throw new IOException("Explicit " + charset(requested).name() + " log opening requires its BOM");
        }
        return switch (decoderMode) {
            case UTF_8 -> utf8Bom ? BomKind.UTF_8 : BomKind.NONE;
            case UTF_16LE -> BomKind.UTF_16_LE;
            case UTF_16BE -> BomKind.UTF_16_BE;
            default -> BomKind.NONE;
        };
    }

    private Decoded decode(BomKind bomKind) throws java.nio.charset.CharacterCodingException {
        Charset charset = charset(decoderMode);
        int skip = 0;
        int bom = bomKind.byteLength();
        if (windowOffset == 0) skip = Math.min(bom, length);
        else if (decoderMode == DocumentOpenMode.UTF_8) {
            while (skip < Math.min(3, length) && (window[skip] & 0xc0) == 0x80) skip++;
        } else if (decoderMode == DocumentOpenMode.UTF_16LE || decoderMode == DocumentOpenMode.UTF_16BE) {
            if (((windowOffset - bom) & 1) != 0) skip++;
            if (skip + 1 < length && Character.isLowSurrogate(unit(window, skip, decoderMode))) skip += 2;
        }
        ByteBuffer bytes = ByteBuffer.wrap(window, skip, length - skip);
        CharBuffer text = CharBuffer.allocate(Math.max(1, length));
        var decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        var result = decoder.decode(bytes, text, false);
        if (result.isError()) result.throwException();
        text.flip();
        String value = text.toString();
        boolean partial = windowOffset + skip > bom;
        char previous = 0;
        if (partial) {
            byte[] context = new byte[preceding.length + skip];
            System.arraycopy(preceding, 0, context, 0, preceding.length);
            System.arraycopy(window, 0, context, preceding.length, skip);
            if (decoderMode == DocumentOpenMode.UTF_16LE || decoderMode == DocumentOpenMode.UTF_16BE) {
                if (context.length >= 2) previous = unit(context, context.length - 2, decoderMode);
            } else if (context.length > 0) previous = (char) (context[context.length - 1] & 0xff);
            partial = previous != '\r' && previous != '\n';
        }
        if (previous == '\r' && value.startsWith("\n")) {
            value = value.substring(1);
            skip += decoderMode == DocumentOpenMode.UTF_16LE || decoderMode == DocumentOpenMode.UTF_16BE ? 2 : 1;
        }
        return new Decoded(value, bytes.position(), skip, partial);
    }

    private Fragment fragment(String text) {
        ArrayList<String> lines = new ArrayList<>();
        ArrayList<Integer> starts = new ArrayList<>();
        int end = text.length(), remaining = options.maximumCodeUnits();
        boolean clipped = false;
        while (lines.size() < options.maximumLines()) {
            int separator = end - 1;
            while (separator >= 0 && text.charAt(separator) != '\r' && text.charAt(separator) != '\n') separator--;
            int first = separator + 1, from = Math.max(first, end - remaining);
            if (from > first && from < end && Character.isLowSurrogate(text.charAt(from))) from++;
            String line = text.substring(from, end);
            lines.add(line);
            starts.add(from);
            remaining -= line.length();
            if (from != first || remaining == 0 || separator < 0) {
                clipped = from != first || separator >= 0;
                break;
            }
            end = separator;
            if (text.charAt(separator) == '\n' && separator > 0 && text.charAt(separator - 1) == '\r') end--;
            if (lines.size() == options.maximumLines()) clipped = true;
        }
        Collections.reverse(lines);
        Collections.reverse(starts);
        return new Fragment(lines, clipped, starts);
    }

    private java.util.List<Long> byteOffsets(String text, java.util.List<Integer> starts, long base) {
        ArrayList<Long> result = new ArrayList<>(starts.size());
        boolean utf8 = decoderMode == DocumentOpenMode.UTF_8;
        boolean utf16 = decoderMode == DocumentOpenMode.UTF_16LE || decoderMode == DocumentOpenMode.UTF_16BE;
        int index = 0;
        long position = base;
        for (int start : starts) {
            while (index < start) {
                char value = text.charAt(index++);
                position += utf16 ? 2 : !utf8 ? 1 : value < 0x80 ? 1 : value < 0x800 ? 2
                    : Character.isHighSurrogate(value) ? 4 : Character.isLowSurrogate(value) ? 0 : 3;
            }
            result.add(position);
        }
        return java.util.List.copyOf(result);
    }

    static long completeBoundary(FileChannel source, long size, DocumentOpenMode mode, StorageOperation operation)
        throws IOException {
        if (size == 0) return 0;
        byte[] tail = read(source, Math.max(0, size - 8), (int) Math.min(8, size), operation);
        if (mode == DocumentOpenMode.UTF_16LE || mode == DocumentOpenMode.UTF_16BE) {
            long complete = size - (size & 1);
            int end = tail.length - (int) (size - complete);
            if (end >= 2 && Character.isHighSurrogate(unit(tail, end - 2, mode))) complete -= 2;
            return Math.max(0, complete);
        }
        if (mode != DocumentOpenMode.UTF_8) return size;
        int start = tail.length - 1;
        while (start > 0 && (tail[start] & 0xc0) == 0x80) start--;
        int first = tail[start] & 0xff;
        int expected = first >= 0xc2 && first <= 0xdf ? 2 : first >= 0xe0 && first <= 0xef ? 3
            : first >= 0xf0 && first <= 0xf4 ? 4 : 1;
        int available = tail.length - start;
        if (available >= expected) return size;
        for (int index = start + 1; index < tail.length; index++)
            if ((tail[index] & 0xc0) != 0x80) return size;
        if (available >= 2) {
            int second = tail[start + 1] & 0xff;
            if (first == 0xe0 && second < 0xa0 || first == 0xed && second >= 0xa0
                || first == 0xf0 && second < 0x90 || first == 0xf4 && second >= 0x90) return size;
        }
        return size - available;
    }

    private static char unit(byte[] bytes, int index, DocumentOpenMode mode) {
        return (char) (mode == DocumentOpenMode.UTF_16LE
            ? (bytes[index] & 255) | (bytes[index + 1] & 255) << 8
            : (bytes[index] & 255) << 8 | (bytes[index + 1] & 255));
    }
    private static boolean starts(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) return false;
        for (int index = 0; index < prefix.length; index++) if ((bytes[index] & 255) != prefix[index]) return false;
        return true;
    }
    private static Charset charset(DocumentOpenMode mode) {
        return switch (mode) {
            case UTF_8 -> StandardCharsets.UTF_8;
            case UTF_16LE -> StandardCharsets.UTF_16LE;
            case UTF_16BE -> StandardCharsets.UTF_16BE;
            case WINDOWS_1251 -> Charset.forName("windows-1251");
            case CP866 -> Charset.forName("IBM866");
            case KOI8_R -> Charset.forName("KOI8-R");
            case DETECT -> throw new IllegalStateException("Log decoder was not selected");
        };
    }
    private static boolean sameFile(BasicFileAttributes first, BasicFileAttributes second) {
        if (first == null) return false;
        return first.fileKey() != null && second.fileKey() != null ? first.fileKey().equals(second.fileKey())
            : first.creationTime().equals(second.creationTime());
    }
    static byte[] read(FileChannel source, long position, int count, StorageOperation operation) throws IOException {
        byte[] bytes = new byte[count];
        readInto(source, bytes, 0, count, position, operation);
        return bytes;
    }
    static void readInto(FileChannel source, byte[] target, int from, int count, long position,
        StorageOperation operation) throws IOException {
        ByteBuffer bytes = ByteBuffer.wrap(target, from, count);
        while (bytes.hasRemaining()) {
            operation.checkCancelled();
            int read = source.read(bytes, position);
            if (read < 0) throw new IOException("Log was truncated while reading");
            position += read;
        }
    }
    private void requireOpen() throws IOException { if (closed) throw new IOException("Log reader is closed"); }
    @Override public synchronized void close() throws IOException {
        if (closed) return;
        closed = true;
        if (input != null) input.close();
    }
    private record Decoded(String text, int consumed, int skipped, boolean leadingPartial) {}
    private record Fragment(java.util.List<String> lines, boolean clipped, java.util.List<Integer> starts) {}
    private record Capture(FileChannel input, Path target, long generation, long bytes, BasicFileAttributes attributes) {}
}
