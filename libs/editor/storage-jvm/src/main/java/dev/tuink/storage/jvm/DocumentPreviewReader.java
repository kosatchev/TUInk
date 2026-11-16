package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenContext;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentOpenPreview;
import dev.tuink.editor.storage.DocumentOpenPreview.HeadBoundary;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CoderResult;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** Bounded seek-based sampling only; neither fragments nor a growing file are editor sources. */
final class DocumentPreviewReader {
    private DocumentPreviewReader() {}

    record Capture(Path path, BasicFileAttributes attributes) {}
    private record Encoding(Charset charset, int bom, boolean provisional) {}
    private record Fragment(List<String> lines, boolean truncated, List<Integer> starts, int end, HeadBoundary boundary) {}
    private record Decoded(String text, long startByteOffset) {}

    static Capture capture(Path path, DocumentOpenMode requested, DocumentOpenContext context) throws IOException {
        if (!context.previewEnabled()) return null;
        context.operation().checkCancelled();
        try {
            BasicFileAttributes before = Files.readAttributes(path, BasicFileAttributes.class);
            if (!before.isRegularFile()) return null;
            byte[] head, tail;
            long size, tailOffset;
            try (FileChannel input = FileChannel.open(path, StandardOpenOption.READ)) {
                size = input.size();
                int count = (int) Math.min(size, DocumentOpenPreview.MAX_BYTES_PER_FRAGMENT);
                head = read(input, 0, count, context);
                tailOffset = Math.max(0, size - count);
                tail = tailOffset == 0 ? head : read(input, tailOffset, count, context);
            }
            BasicFileAttributes after = Files.readAttributes(path, BasicFileAttributes.class);
            if (size != before.size() || !same(before, after)) return null;
            Encoding encoding = encoding(head, requested);
            if (encoding == null) return null;
            Decoded firstDecoded, lastDecoded;
            try {
                firstDecoded = decode(head, 0, size, encoding);
                lastDecoded = tailOffset == 0 ? firstDecoded : decode(tail, tailOffset, size, encoding);
            } catch (CharacterCodingException malformed) {
                if (requested != DocumentOpenMode.DETECT || !encoding.provisional()) return null;
                encoding = new Encoding(Charset.forName("windows-1251"), 0, true);
                firstDecoded = decode(head, 0, size, encoding);
                lastDecoded = tailOffset == 0 ? firstDecoded : decode(tail, tailOffset, size, encoding);
            }
            String first = firstDecoded.text(), last = lastDecoded.text();
            boolean headCut = head.length < size;
            if (headCut && first.endsWith("\r")) first = first.substring(0, first.length() - 1);
            Fragment beginning = head(first, headCut, context.previewPolicy().headLines());
            Fragment ending = tail(last, tailOffset > encoding.bom(), context.previewPolicy().tailLines());
            context.publishPreview(new DocumentOpenPreview(beginning.lines(), ending.lines(),
                beginning.truncated(), ending.truncated(), encoding.charset().name(), encoding.provisional(),
                size, false, false, firstDecoded.startByteOffset() + byteOffset(first, beginning.end(), encoding.charset()),
                byteOffsets(last, ending.starts(), lastDecoded.startByteOffset(), encoding.charset()),
                context.generation(), beginning.boundary()));
            return new Capture(path, before);
        } catch (InterruptedIOException cancelled) {
            throw cancelled;
        } catch (IOException inaccessible) {
            // Sampling is optional. The authoritative load still reports the precise read/decode error.
            context.operation().checkCancelled();
            return null;
        }
    }

    static void complete(Capture capture, DocumentLoad loaded, DocumentOpenContext context) throws IOException {
        context.operation().checkCancelled();
        if (capture == null || context.preview() == null) return;
        DocumentOpenPreview verified = DocumentOpenPreview.fromLoaded(loaded, context.preview(), context.operation(), context.previewPolicy());
        boolean changed = verified.changed();
        try { changed |= !same(capture.attributes(), Files.readAttributes(capture.path(), BasicFileAttributes.class)); }
        catch (IOException changedResource) { changed = true; }
        long bytes = loaded.baseline() instanceof FileBaseline baseline ? baseline.byteSize() : verified.observedBytes();
        context.publishPreview(new DocumentOpenPreview(verified.headLines(), verified.tailLines(),
            verified.headTruncated(), verified.tailTruncated(), verified.encodingName(), false, bytes, true, changed,
            changed ? -1 : verified.headEndByteOffset(), changed ? List.of() : verified.tailLineByteOffsets(),
            context.generation(), changed ? HeadBoundary.UNKNOWN : verified.headBoundary()));
    }

    private static boolean same(BasicFileAttributes first, BasicFileAttributes last) {
        return first.size() == last.size() && first.lastModifiedTime().equals(last.lastModifiedTime())
            && Objects.equals(first.fileKey(), last.fileKey());
    }

    private static byte[] read(FileChannel input, long position, int count, DocumentOpenContext context)
        throws IOException {
        ByteBuffer bytes = ByteBuffer.allocate(count);
        while (bytes.hasRemaining()) {
            context.operation().checkCancelled();
            int read = input.read(bytes, position + bytes.position());
            if (read < 0) throw new IOException("Opening preview changed while reading");
        }
        return bytes.array();
    }

    private static Encoding encoding(byte[] prefix, DocumentOpenMode requested) {
        if (requested == DocumentOpenMode.DETECT) {
            if (starts(prefix, 0xff, 0xfe, 0, 0) || starts(prefix, 0, 0, 0xfe, 0xff)) return null;
            if (starts(prefix, 0xef, 0xbb, 0xbf)) return new Encoding(StandardCharsets.UTF_8, 3, false);
            if (starts(prefix, 0xff, 0xfe)) return new Encoding(StandardCharsets.UTF_16LE, 2, false);
            if (starts(prefix, 0xfe, 0xff)) return new Encoding(StandardCharsets.UTF_16BE, 2, false);
            return new Encoding(StandardCharsets.UTF_8, 0, true);
        }
        return switch (requested) {
            case UTF_8 -> new Encoding(StandardCharsets.UTF_8, starts(prefix, 0xef, 0xbb, 0xbf) ? 3 : 0, false);
            case UTF_16LE -> new Encoding(StandardCharsets.UTF_16LE, starts(prefix, 0xff, 0xfe) ? 2 : 0, false);
            case UTF_16BE -> new Encoding(StandardCharsets.UTF_16BE, starts(prefix, 0xfe, 0xff) ? 2 : 0, false);
            case WINDOWS_1251 -> new Encoding(Charset.forName("windows-1251"), 0, false);
            case CP866 -> new Encoding(Charset.forName("IBM866"), 0, false);
            case KOI8_R -> new Encoding(Charset.forName("KOI8-R"), 0, false);
            case DETECT -> throw new AssertionError();
        };
    }

    private static boolean starts(byte[] prefix, int... bytes) {
        if (prefix.length < bytes.length) return false;
        for (int index = 0; index < bytes.length; index++)
            if ((prefix[index] & 255) != bytes[index]) return false;
        return true;
    }

    private static Decoded decode(byte[] bytes, long offset, long total, Encoding encoding)
        throws CharacterCodingException {
        int start = offset == 0 ? Math.min(bytes.length, encoding.bom()) : 0;
        Charset charset = encoding.charset();
        if (offset != 0 && charset == StandardCharsets.UTF_8) {
            while (start < Math.min(3, bytes.length) && (bytes[start] & 0xc0) == 0x80) start++;
        } else if (offset != 0 && (charset == StandardCharsets.UTF_16LE || charset == StandardCharsets.UTF_16BE)) {
            if (((offset + start - encoding.bom()) & 1) != 0) start++;
            if (start + 1 < bytes.length) {
                int a = bytes[start] & 255, b = bytes[start + 1] & 255;
                char first = (char) (charset == StandardCharsets.UTF_16LE ? a | b << 8 : a << 8 | b);
                if (Character.isLowSurrogate(first)) start += 2;
            }
        }
        var decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer input = ByteBuffer.wrap(bytes, Math.min(start, bytes.length), bytes.length - Math.min(start, bytes.length));
        CharBuffer output = CharBuffer.allocate(Math.max(1, bytes.length + 2));
        boolean atEnd = offset + bytes.length == total;
        CoderResult result = decoder.decode(input, output, atEnd);
        if (result.isError()) result.throwException();
        if (atEnd) {
            result = decoder.flush(output);
            if (result.isError()) result.throwException();
        }
        output.flip();
        return new Decoded(output.toString(), offset + start);
    }

    private static long byteOffset(String text, int end, Charset charset) {
        long bytes = 0;
        for (int index = 0; index < end; index++) bytes += encodedBytes(text.charAt(index), charset);
        return bytes;
    }

    private static List<Long> byteOffsets(String text, List<Integer> positions, long base, Charset charset) {
        ArrayList<Long> result = new ArrayList<>(positions.size());
        int index = 0;
        long bytes = base;
        for (int position : positions) {
            while (index < position) bytes += encodedBytes(text.charAt(index++), charset);
            result.add(bytes);
        }
        return List.copyOf(result);
    }

    private static int encodedBytes(char value, Charset charset) {
        if (charset == StandardCharsets.UTF_16LE || charset == StandardCharsets.UTF_16BE) return 2;
        if (charset != StandardCharsets.UTF_8) return 1;
        return value < 0x80 ? 1 : value < 0x800 ? 2 : Character.isHighSurrogate(value) ? 4
            : Character.isLowSurrogate(value) ? 0 : 3;
    }

    private static Fragment head(String text, boolean cut, int maximumLines) {
        ArrayList<String> lines = new ArrayList<>();
        ArrayList<Integer> starts = new ArrayList<>();
        int position = 0, remaining = DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT;
        while (lines.size() < maximumLines) {
            int end = position;
            while (end < text.length() && text.charAt(end) != '\r' && text.charAt(end) != '\n') end++;
            int clipped = Math.min(end, position + remaining);
            if (clipped < end && clipped > position && Character.isHighSurrogate(text.charAt(clipped - 1))) clipped--;
            String line = text.substring(position, clipped);
            starts.add(position); lines.add(line); remaining -= line.length();
            if (clipped < end) return new Fragment(List.copyOf(lines), true, List.copyOf(starts), clipped, HeadBoundary.WITHIN_LINE);
            if (end == text.length()) return new Fragment(List.copyOf(lines), cut, List.copyOf(starts), end, HeadBoundary.WITHIN_LINE);
            position = end + 1;
            if (text.charAt(end) == '\r' && position < text.length() && text.charAt(position) == '\n') position++;
            // A completed row owns its separator even when the text budget is exhausted.
            // This keeps adjacent complete rows separate without inventing an unavailable gap.
            if (remaining == 0) return new Fragment(List.copyOf(lines), true, List.copyOf(starts), position, HeadBoundary.NEXT_LINE);
        }
        return new Fragment(List.copyOf(lines), true, List.copyOf(starts), position, HeadBoundary.NEXT_LINE);
    }

    private static Fragment tail(String text, boolean cut, int maximumLines) {
        ArrayList<String> lines = new ArrayList<>();
        ArrayList<Integer> starts = new ArrayList<>();
        int end = text.length(), remaining = DocumentOpenPreview.MAX_CODE_UNITS_PER_FRAGMENT;
        boolean truncated = cut;
        while (lines.size() < maximumLines) {
            int separator = end - 1;
            while (separator >= 0 && text.charAt(separator) != '\r' && text.charAt(separator) != '\n') separator--;
            int start = separator + 1;
            int clipped = Math.max(start, end - remaining);
            if (clipped > start && clipped < end && Character.isLowSurrogate(text.charAt(clipped))) clipped++;
            String line = text.substring(clipped, end);
            starts.add(clipped); lines.add(line); remaining -= line.length();
            if (clipped != start || remaining == 0) { truncated |= clipped != start || separator >= 0; break; }
            if (separator < 0) break;
            end = separator;
            if (text.charAt(separator) == '\n' && separator > 0 && text.charAt(separator - 1) == '\r') end--;
            if (lines.size() == maximumLines) truncated = true;
        }
        Collections.reverse(lines);
        Collections.reverse(starts);
        return new Fragment(List.copyOf(lines), truncated, List.copyOf(starts), text.length(), HeadBoundary.UNKNOWN);
    }
}
