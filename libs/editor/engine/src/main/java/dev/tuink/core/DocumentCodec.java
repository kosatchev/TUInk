package dev.tuink.core;

import dev.tuink.editor.storage.AmbiguousDocumentEncodingException;

import dev.tuink.editor.storage.DocumentEncodingException;

import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.CanonicalTextWriter;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CharsetEncoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.CoderResult;
import java.nio.charset.StandardCharsets;
import java.nio.charset.UnmappableCharacterException;
import java.nio.charset.UnsupportedCharsetException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.IntPredicate;

/** Strict document serialization over caller-owned streams, without filesystem access. */
public final class DocumentCodec {
    public static final int MAX_LOAD_BYTES = 64 * 1024 * 1024;

    private DocumentCodec() {}

    /** One load's captured heap admission, shared by the storage preflight and decoder. */
    public record LoadLimits(int maximumBytes, long memoryBudget) {
        public LoadLimits {
            if (maximumBytes < 0 || maximumBytes > MAX_LOAD_BYTES || memoryBudget < 0) {
                throw new IllegalArgumentException("Invalid document read limit");
            }
        }
    }

    /** Exact bytes read or emitted, including the byte-order marker. */
    public record Fingerprint(String sha256, long byteSize) {
        public Fingerprint {
            if (sha256 == null || !sha256.matches("[0-9a-f]{64}") || byteSize < 0) {
                throw new IllegalArgumentException("Invalid document byte fingerprint");
            }
        }
    }

    public record DecodedContent(List<String> lines, DocumentFileMetadata metadata, Fingerprint fingerprint) {
        public DecodedContent {
            lines = List.copyOf(lines);
            requireCompatibleMetadata(metadata, lines.size());
            Objects.requireNonNull(fingerprint, "fingerprint");
        }
    }

    public record EncodedContent(DocumentFileMetadata metadata, Fingerprint fingerprint) {
        public EncodedContent {
            Objects.requireNonNull(metadata, "metadata");
            Objects.requireNonNull(fingerprint, "fingerprint");
        }
    }

    public static LoadLimits currentLoadLimits() {
        Runtime runtime = Runtime.getRuntime();
        long availableHeap = runtime.maxMemory() - (runtime.totalMemory() - runtime.freeMemory());
        long memoryBudget = Math.max(0L, availableHeap / 2);
        return new LoadLimits((int) Math.min(MAX_LOAD_BYTES, memoryBudget / 8), memoryBudget);
    }

    /** A backend can reject an advertised size before opening the resource's stream. */
    public static void requireLoadSize(long observedSize, LoadLimits limits, String displayName) throws IOException {
        Objects.requireNonNull(limits, "limits");
        if (observedSize > limits.maximumBytes()) {
            throw new dev.tuink.editor.storage.DocumentLoadLimitException("File too large to open: " + displayName
                + ". Current limit: " + limits.maximumBytes()
                + " bytes (at most 64 MiB, reduced by available memory).");
        }
    }

    /** Reads at most maximumBytes + one sentinel byte. The caller owns and closes the stream. */
    public static DecodedContent read(InputStream input, DocumentOpenMode openMode,
                                      LoadLimits limits, String displayName) throws IOException {
        Objects.requireNonNull(input, "input");
        Objects.requireNonNull(openMode, "openMode");
        Objects.requireNonNull(limits, "limits");
        byte[] data = input.readNBytes(limits.maximumBytes() + 1);
        requireLoadSize(data.length, limits, displayName);
        DocumentOpenMode resolvedMode = resolveOpenMode(data, openMode);
        ParsedContent parsed;
        Charset charset;
        BomKind bom;
        if (resolvedMode == DocumentOpenMode.UTF_8) {
            boolean hasBom = hasUtf8Bom(data);
            int offset = hasBom ? 3 : 0;
            // Automatic BOM-less detection already validated the complete byte sequence.
            if (openMode != DocumentOpenMode.DETECT || hasBom) {
                try {
                    validateStrict(data, offset, StandardCharsets.UTF_8);
                } catch (CharacterCodingException invalid) {
                    throw new IOException("Invalid UTF-8 input", invalid);
                }
            }
            int lineCount = countUtf8Lines(data, offset);
            requireLoadFitsMemory(lineCount, data.length, limits.memoryBudget(), displayName);
            parsed = parseUtf8(data, offset, lineCount);
            charset = StandardCharsets.UTF_8;
            bom = hasBom ? BomKind.UTF_8 : BomKind.NONE;
        } else {
            DetectedContent decoded = decodeWithDetectedCharset(data, resolvedMode);
            int lineCount = countLines(decoded.text());
            requireLoadFitsMemory(lineCount, data.length, limits.memoryBudget(), displayName);
            parsed = parseContent(decoded.text(), lineCount);
            charset = decoded.charset();
            bom = decoded.bomKind();
        }
        DocumentFileMetadata metadata = new DocumentFileMetadata(charset, bom,
            detectDefaultLineSeparator(parsed.lineSeparators()), parsed.lineSeparators());
        return new DecodedContent(parsed.lines(), metadata,
            new Fingerprint(HexFormat.of().formatHex(newDigest().digest(data)), data.length));
    }

    /** One encoder spans all logical lines. The caller owns and closes the output stream. */
    public static EncodedContent write(OutputStream output, List<? extends CharSequence> lines,
                                       DocumentFileMetadata metadata) throws IOException {
        return write(output, lines, metadata, StorageOperation.untracked());
    }

    /** Streaming save preparation; cancellation leaves publication to the storage provider. */
    public static EncodedContent write(OutputStream output, List<? extends CharSequence> lines,
                                       DocumentFileMetadata metadata, StorageOperation operation) throws IOException {
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(lines, "lines");
        Objects.requireNonNull(operation, "operation");
        operation.progress(StorageOperation.Phase.STAGING, 0L, -1L);
        DocumentFileMetadata checked = requireCompatibleMetadata(metadata, lines.size());
        StagedEncoder encoded = new StagedEncoder(output, checked.charset(), operation);
        byte[] bom = checked.bomKind().bytes();
        encoded.writeBytes(bom, bom.length);
        var source = ImmutableLineSources.sourceOf(lines);
        if (source != null && checked.charset() == StandardCharsets.UTF_8
            && (lines.size() == 1 || "\n".equals(LineSeparatorSequence.uniformValue(checked.lineSeparators())))) {
            CanonicalTextWriter.write(source, new OutputStream() {
                private final byte[] single = new byte[1];
                @Override public void write(int value) throws IOException {
                    single[0] = (byte) value;
                    encoded.writeBytes(single, 1);
                }
                @Override public void write(byte[] data, int offset, int length) throws IOException {
                    encoded.writeBytes(data, offset, length);
                }
            }, operation);
            encoded.finish();
            return new EncodedContent(checked,
                new Fingerprint(HexFormat.of().formatHex(encoded.digest.digest()), encoded.byteSize));
        }
        String previousSeparator = null;
        for (int index = 0; index < lines.size(); index++) {
            operation.checkCancelled();
            CharSequence line = source == null ? lines.get(index) : ImmutableLineSources.readLine(source, index, operation);
            encoded.append(line);
            if (index + 1 < lines.size()) {
                String separator = LineSeparatorSequence.read(checked.lineSeparators(), index, operation);
                if (index > 0 && line.length() == 0 && "\r".equals(previousSeparator) && "\n".equals(separator)) {
                    // Normalize in the same streaming pass: a second whole-file pass can
                    // evict every decoded page before encoding even starts.
                    separator = "\r\n";
                    checked = checked.replaceLineSeparators(index, 1, LineSeparatorSequence.repeated(separator, 1));
                }
                encoded.append(separator);
                previousSeparator = separator;
            }
        }
        encoded.finish();
        return new EncodedContent(checked,
            new Fingerprint(HexFormat.of().formatHex(encoded.digest.digest()), encoded.byteSize));
    }

    private static DocumentFileMetadata requireCompatibleMetadata(DocumentFileMetadata metadata, int lineCount) {
        Objects.requireNonNull(metadata, "metadata");
        if (lineCount < 1 || !metadata.isCompatibleWithLineCount(lineCount)) {
            throw new IllegalArgumentException("File metadata does not match document lines");
        }
        return metadata;
    }

    /** Shared by bounded edit normalization and complete serialization. */
    static DocumentFileMetadata normalizeLineSeparators(DocumentFileMetadata metadata, int lineCount,
                                                         IntPredicate emptyLine, int firstLine, int lastLine) {
        int first = Math.max(1, firstLine);
        int last = Math.min(lineCount - 2, lastLine);
        if (first > last) return metadata;
        var separators = metadata.lineSeparators().listIterator(first - 1);
        String previous = separators.next();
        DocumentFileMetadata normalized = metadata;
        for (int line = first; line <= last; line++) {
            String current = separators.next();
            if (emptyLine.test(line) && "\r".equals(previous) && "\n".equals(current)) {
                // CR + an empty line + LF would otherwise serialize as one CRLF.
                // Retain the preceding EOL and disambiguate the empty line's own EOL.
                normalized = normalized.withLineSeparator(line, "\r\n");
            }
            previous = current;
        }
        return normalized;
    }

    private static MessageDigest newDigest() {
        try {
            return MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException impossible) {
            throw new AssertionError("The Java runtime must provide SHA-256", impossible);
        }
    }

    private static void requireLoadFitsMemory(int lineCount, int encodedBytes, long budget, String target)
        throws IOException {
        // A file made of short lines needs much more space than its byte count suggests.
        // Check before allocating the per-line strings, separator lists and view state.
        if (8L * encodedBytes + 128L * lineCount > budget) {
            throw new dev.tuink.editor.storage.DocumentLoadLimitException("File too large to open with available memory: " + target
                + ". Too much text or too many lines.");
        }
    }

    private static int countLines(String content) {
        int lineCount = 1;
        for (int index = 0; index < content.length(); index++) {
            char character = content.charAt(index);
            if (character == '\r' || character == '\n') {
                lineCount++;
                if (character == '\r' && index + 1 < content.length() && content.charAt(index + 1) == '\n') {
                    index++;
                }
            }
        }
        return lineCount;
    }

    private static int countUtf8Lines(byte[] data, int offset) {
        int lineCount = 1;
        for (int index = offset; index < data.length; index++) {
            byte character = data[index];
            if (character == '\r' || character == '\n') {
                lineCount++;
                if (character == '\r' && index + 1 < data.length && data[index + 1] == '\n') index++;
            }
        }
        return lineCount;
    }

    private static DocumentOpenMode resolveOpenMode(byte[] data, DocumentOpenMode openMode) throws IOException {
        if (openMode != DocumentOpenMode.DETECT) return openMode;
        return detectOpenMode(data, new EncodingProbe() {
            public boolean validUtf8() { return isValidUtf8(data); }
            public boolean validUtf32(boolean littleEndian) { return isValidUtf32(data, littleEndian); }
            public boolean validUtf16Le() {
                try { validateStrict(data, 2, StandardCharsets.UTF_16LE); return true; }
                catch (CharacterCodingException invalid) { return false; }
            }
        });
    }

    private static DetectedContent decodeWithDetectedCharset(byte[] data, DocumentOpenMode openMode) throws IOException {
        switch (openMode) {
            case UTF_8 -> {
                boolean bom = hasUtf8Bom(data);
                return new DetectedContent(StandardCharsets.UTF_8, bom ? BomKind.UTF_8 : BomKind.NONE,
                    decodeExplicitCharset(data, bom ? 3 : 0, StandardCharsets.UTF_8));
            }
            case UTF_16LE -> {
                if (!hasUtf16LeBom(data)) {
                    throw new IOException("Explicit UTF-16LE opening requires a UTF-16LE BOM");
                }
                return new DetectedContent(StandardCharsets.UTF_16LE, BomKind.UTF_16_LE,
                    decodeExplicitCharset(data, 2, StandardCharsets.UTF_16LE));
            }
            case UTF_16BE -> {
                if (!hasUtf16BeBom(data)) {
                    throw new IOException("Explicit UTF-16BE opening requires a UTF-16BE BOM");
                }
                return new DetectedContent(StandardCharsets.UTF_16BE, BomKind.UTF_16_BE,
                    decodeExplicitCharset(data, 2, StandardCharsets.UTF_16BE));
            }
            case WINDOWS_1251, CP866, KOI8_R -> {
                String name = switch (openMode) {
                    case WINDOWS_1251 -> "windows-1251";
                    case CP866 -> "IBM866";
                    case KOI8_R -> "KOI8-R";
                    default -> throw new IllegalStateException("Not a single-byte open mode");
                };
                Charset charset;
                try {
                    charset = Charset.forName(name);
                } catch (UnsupportedCharsetException unavailable) {
                    throw new IOException("Requested document encoding is unavailable: " + name, unavailable);
                }
                // An explicit single-byte request interprets even BOM-like prefixes as text.
                return new DetectedContent(charset, BomKind.NONE, decodeExplicitCharset(data, 0, charset));
            }
            case DETECT -> throw new IllegalArgumentException("Automatic opening must be resolved before decoding");
        }
        throw new IllegalArgumentException("Unsupported document opening mode: " + openMode);
    }

    /** Shared automatic-decoding policy for full document loads and bounded streaming readers. */
    public interface EncodingProbe {
        boolean validUtf8();
        boolean validUtf32(boolean littleEndian);
        boolean validUtf16Le();
    }

    public static DocumentOpenMode detectOpenMode(byte[] prefix, EncodingProbe probe) throws IOException {
        if (hasUtf32Bom(prefix, true) && probe.validUtf32(true)) {
            if (!probe.validUtf16Le()) throw unsupportedUtf32("UTF-32LE");
            throw new AmbiguousDocumentEncodingException();
        }
        if (hasUtf32Bom(prefix, false) && probe.validUtf32(false)) throw unsupportedUtf32("UTF-32BE");
        if (hasUtf8Bom(prefix)) return DocumentOpenMode.UTF_8;
        if (hasUtf16LeBom(prefix)) return DocumentOpenMode.UTF_16LE;
        if (hasUtf16BeBom(prefix)) return DocumentOpenMode.UTF_16BE;
        return probe.validUtf8() ? DocumentOpenMode.UTF_8 : DocumentOpenMode.WINDOWS_1251;
    }

    private static String decodeExplicitCharset(byte[] data, int offset, Charset charset) throws IOException {
        try {
            return decodeStrict(data, offset, charset);
        } catch (CharacterCodingException invalid) {
            throw new IOException("Invalid " + charset.name() + " input", invalid);
        }
    }

    private static IOException unsupportedUtf32(String encoding) {
        return new IOException("Unsupported document encoding: " + encoding
            + ". Convert the file to UTF-8 before opening.");
    }

    private static boolean hasUtf32Bom(byte[] data, boolean littleEndian) {
        return data.length >= 4 && (littleEndian
            ? data[0] == (byte) 0xFF && data[1] == (byte) 0xFE && data[2] == 0 && data[3] == 0
            : data[0] == 0 && data[1] == 0 && data[2] == (byte) 0xFE && data[3] == (byte) 0xFF);
    }

    private static boolean isValidUtf32(byte[] data, boolean littleEndian) {
        if ((data.length & 3) != 0) {
            return false;
        }
        for (int offset = 4; offset < data.length; offset += 4) {
            long scalar = 0;
            for (int index = 0; index < 4; index++) {
                scalar = (scalar << 8) | (data[offset + (littleEndian ? 3 - index : index)] & 0xFF);
            }
            if (scalar > Character.MAX_CODE_POINT || scalar >= 0xD800 && scalar <= 0xDFFF) {
                return false;
            }
        }
        return true;
    }

    private static String decodeStrict(byte[] data, int offset, Charset charset)
        throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        return decoder.decode(ByteBuffer.wrap(data, offset, data.length - offset)).toString();
    }

    private static ParsedContent parseContent(String content, int lineCount) {
        List<String> lines = new ArrayList<>(lineCount);
        List<String> separators = new ArrayList<>(lineCount - 1);
        int lineStart = 0;
        for (int i = 0; i < content.length(); i++) {
            char ch = content.charAt(i);
            if (ch != '\r' && ch != '\n') {
                continue;
            }
            lines.add(content.substring(lineStart, i));
            if (ch == '\r' && i + 1 < content.length() && content.charAt(i + 1) == '\n') {
                separators.add("\r\n");
                i++;
            } else if (ch == '\r') {
                separators.add("\r");
            } else {
                separators.add("\n");
            }
            lineStart = i + 1;
        }
        lines.add(content.substring(lineStart));
        return new ParsedContent(List.copyOf(lines), List.copyOf(separators));
    }

    /** Strict UTF-8 was checked before line allocation; CR/LF cannot occur inside a UTF-8 multibyte sequence. */
    private static ParsedContent parseUtf8(byte[] data, int offset, int lineCount) {
        List<String> lines = new ArrayList<>(lineCount);
        List<String> separators = new ArrayList<>(lineCount - 1);
        int lineStart = offset;
        for (int index = offset; index < data.length; index++) {
            byte character = data[index];
            if (character != '\r' && character != '\n') continue;
            lines.add(new String(data, lineStart, index - lineStart, StandardCharsets.UTF_8));
            if (character == '\r' && index + 1 < data.length && data[index + 1] == '\n') {
                separators.add("\r\n");
                index++;
            } else separators.add(character == '\r' ? "\r" : "\n");
            lineStart = index + 1;
        }
        lines.add(new String(data, lineStart, data.length - lineStart, StandardCharsets.UTF_8));
        return new ParsedContent(List.copyOf(lines), List.copyOf(separators));
    }

    private static String detectDefaultLineSeparator(List<String> separators) {
        if (separators.isEmpty()) {
            return "\n";
        }
        Map<String, int[]> counts = new LinkedHashMap<>();
        for (String separator : separators) {
            counts.computeIfAbsent(separator, ignored -> new int[1])[0]++;
        }
        String mostFrequent = separators.get(0);
        int highestCount = 0;
        for (Map.Entry<String, int[]> entry : counts.entrySet()) {
            if (entry.getValue()[0] > highestCount) {
                mostFrequent = entry.getKey();
                highestCount = entry.getValue()[0];
            }
        }
        return mostFrequent;
    }

    /** One encoder retains shift state and split surrogate pairs across every document chunk. */
    private static final class StagedEncoder {
        private final OutputStream output;
        private final Charset charset;
        private final CharsetEncoder encoder;
        private final CharBuffer input = CharBuffer.allocate(8192);
        private final ByteBuffer bytes = ByteBuffer.allocate(8192);
        private final MessageDigest digest = newDigest();
        private final StorageOperation operation;
        private long byteSize;

        StagedEncoder(OutputStream output, Charset charset, StorageOperation operation) {
            this.output = output;
            this.charset = charset;
            this.operation = operation;
            encoder = charset.newEncoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        }

        void append(CharSequence text) throws IOException {
            int offset = 0;
            while (offset < text.length()) {
                operation.checkCancelled();
                int end = offset + Math.min(input.remaining(), text.length() - offset);
                int position = input.position();
                if (text instanceof ImmutableText immutable) {
                    immutable.getChars(offset, end, input.array(), position);
                } else if (text instanceof LineText immutable) {
                    immutable.getChars(offset, end, input.array(), position);
                } else if (text instanceof String string) {
                    string.getChars(offset, end, input.array(), position);
                } else {
                    for (int index = offset; index < end; index++) input.array()[position++] = text.charAt(index);
                }
                input.position(input.position() + end - offset);
                offset = end;
                if (!input.hasRemaining()) encode(false);
            }
        }

        private void encode(boolean endOfInput) throws IOException {
            operation.checkCancelled();
            input.flip();
            CoderResult result;
            do {
                result = encoder.encode(input, bytes, endOfInput);
                if (result.isError()) {
                    try {
                        result.throwException();
                    } catch (UnmappableCharacterException failure) {
                        throw new DocumentEncodingException(charset,
                            Character.codePointAt(input, 0), failure);
                    }
                }
                drain();
            } while (result.isOverflow());
            // A trailing high surrogate remains for the next input chunk.
            input.compact();
        }

        void finish() throws IOException {
            encode(true);
            CoderResult result;
            do {
                result = encoder.flush(bytes);
                if (result.isError()) result.throwException();
                drain();
            } while (result.isOverflow());
        }

        private void drain() throws IOException {
            writeBytes(bytes.array(), bytes.position());
            bytes.clear();
        }

        private void writeBytes(byte[] data, int length) throws IOException {
            writeBytes(data, 0, length);
        }

        private void writeBytes(byte[] data, int offset, int length) throws IOException {
            operation.checkCancelled();
            output.write(data, offset, length);
            digest.update(data, offset, length);
            byteSize += length;
            operation.progress(StorageOperation.Phase.STAGING, byteSize, -1L);
        }
    }

    private static boolean isValidUtf8(byte[] data) {
        try {
            validateStrict(data, 0, StandardCharsets.UTF_8);
            return true;
        } catch (CharacterCodingException e) {
            return false;
        }
    }

    /** Validation discards decoded characters immediately instead of retaining a file-sized char array. */
    private static void validateStrict(byte[] data, int offset, Charset charset)
        throws CharacterCodingException {
        CharsetDecoder decoder = charset.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        ByteBuffer input = ByteBuffer.wrap(data, offset, data.length - offset);
        CharBuffer scratch = CharBuffer.allocate(8192);
        CoderResult result;
        do {
            scratch.clear();
            result = decoder.decode(input, scratch, true);
            if (result.isError()) result.throwException();
        } while (result.isOverflow());
        do {
            scratch.clear();
            result = decoder.flush(scratch);
            if (result.isError()) result.throwException();
        } while (result.isOverflow());
    }

    private static boolean hasUtf8Bom(byte[] data) {
        return data.length >= 3
            && (data[0] & 0xFF) == 0xEF
            && (data[1] & 0xFF) == 0xBB
            && (data[2] & 0xFF) == 0xBF;
    }

    private static boolean hasUtf16LeBom(byte[] data) {
        return data.length >= 2
            && (data[0] & 0xFF) == 0xFF
            && (data[1] & 0xFF) == 0xFE;
    }

    private static boolean hasUtf16BeBom(byte[] data) {
        return data.length >= 2
            && (data[0] & 0xFF) == 0xFE
            && (data[1] & 0xFF) == 0xFF;
    }

    private record DetectedContent(Charset charset, BomKind bomKind, String text) {
    }

    private record ParsedContent(List<String> lines, List<String> lineSeparators) {
    }

}
