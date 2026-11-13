package dev.tuink.editor.storage;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * File-level document properties that are not representable by a list of text lines.
 *
 * <p>{@code lineSeparators} contains the exact separators between logical lines.
 * A final file separator is represented canonically by a trailing empty logical line,
 * so the list size is always {@code lineCount - 1}.</p>
 */
public record DocumentFileMetadata(
    Charset charset,
    BomKind bomKind,
    String defaultLineSeparator,
    List<String> lineSeparators
) {
    public DocumentFileMetadata {
        charset = charset == null ? StandardCharsets.UTF_8 : charset;
        bomKind = bomKind == null ? BomKind.NONE : bomKind;
        if (encoderEmitsImplicitBom(charset)) {
            throw new IllegalArgumentException(
                "Charset " + charset.name()
                    + " emits an implicit BOM; use an explicit byte-order charset instead"
            );
        }
        if (!bomKind.isCompatibleWith(charset)) {
            throw new IllegalArgumentException("BOM " + bomKind + " is incompatible with " + charset.name());
        }
        defaultLineSeparator = defaultLineSeparator == null
            ? "\n"
            : requireLineSeparator(defaultLineSeparator);
        lineSeparators = LineSeparatorSequence.copyOf(lineSeparators);
    }

    public static DocumentFileMetadata newDocument(int lineCount) {
        return canonical(
            StandardCharsets.UTF_8,
            BomKind.NONE,
            "\n",
            lineCount
        );
    }

    public static DocumentFileMetadata canonical(
        Charset charset,
        BomKind bomKind,
        String lineSeparator,
        int lineCount
    ) {
        int normalizedLineCount = Math.max(1, lineCount);
        int separatorCount = normalizedLineCount - 1;
        String normalizedSeparator = normalizeLineSeparator(lineSeparator);
        return new DocumentFileMetadata(
            charset,
            bomKind,
            normalizedSeparator,
            LineSeparatorSequence.repeated(normalizedSeparator, separatorCount)
        );
    }

    public boolean isCompatibleWithLineCount(int lineCount) {
        int normalizedLineCount = Math.max(1, lineCount);
        return lineSeparators.size() == normalizedLineCount - 1;
    }

    public DocumentFileMetadata withLineSeparators(List<String> separators) {
        return new DocumentFileMetadata(charset, bomKind, defaultLineSeparator, separators);
    }

    public DocumentFileMetadata insertLineSeparators(int index, int count) {
        return replaceLineSeparators(index, 0, LineSeparatorSequence.repeated(defaultLineSeparator, count));
    }

    public DocumentFileMetadata removeLineSeparators(int index, int count) {
        return replaceLineSeparators(index, count, List.of());
    }

    public DocumentFileMetadata replaceLineSeparators(int index, int removedCount, List<String> inserted) {
        LineSeparatorSequence current = (LineSeparatorSequence) lineSeparators;
        LineSeparatorSequence next = current.replace(index, removedCount, LineSeparatorSequence.copyOf(inserted));
        return next == current ? this : withLineSeparators(next);
    }

    public DocumentFileMetadata withLineSeparator(int index, String separator) {
        String checked = requireLineSeparator(separator);
        return checked.equals(lineSeparators.get(index)) ? this
            : replaceLineSeparators(index, 1, LineSeparatorSequence.repeated(checked, 1));
    }

    public DocumentFileMetadata canonicalized(Charset nextCharset, String lineSeparator, int lineCount) {
        Charset normalizedCharset = nextCharset == null ? StandardCharsets.UTF_8 : nextCharset;
        BomKind nextBom;
        if (StandardCharsets.UTF_16LE.equals(normalizedCharset)) {
            nextBom = BomKind.UTF_16_LE;
        } else if (StandardCharsets.UTF_16BE.equals(normalizedCharset)) {
            nextBom = BomKind.UTF_16_BE;
        } else {
            nextBom = bomKind.isCompatibleWith(normalizedCharset) ? bomKind : BomKind.NONE;
        }
        return canonical(normalizedCharset, nextBom, lineSeparator, lineCount);
    }

    public static String normalizeLineSeparator(String separator) {
        if ("\r\n".equals(separator)) {
            return "\r\n";
        }
        if ("\r".equals(separator)) {
            return "\r";
        }
        return "\n";
    }

    public static String requireLineSeparator(String separator) {
        if ("\n".equals(separator)
            || "\r\n".equals(separator)
            || "\r".equals(separator)) {
            return separator;
        }
        throw new IllegalArgumentException("Unknown line separator");
    }

    /** Provider-backed formats compare exact retained ranges without reading immutable pages. */
    @Override public boolean equals(Object other) {
        if (!(other instanceof DocumentFileMetadata metadata) || !charset.equals(metadata.charset)
            || bomKind != metadata.bomKind || !defaultLineSeparator.equals(metadata.defaultLineSeparator)) return false;
        return LineSeparatorSequence.providerBacked(lineSeparators) || LineSeparatorSequence.providerBacked(metadata.lineSeparators)
            ? LineSeparatorSequence.sameSourceRanges(lineSeparators, metadata.lineSeparators)
            : lineSeparators.equals(metadata.lineSeparators);
    }

    @Override public int hashCode() {
        int hash = 31 * charset.hashCode() + bomKind.hashCode();
        hash = 31 * hash + defaultLineSeparator.hashCode();
        return 31 * hash + lineSeparators.size();
    }

    private static boolean encoderEmitsImplicitBom(Charset charset) {
        byte[] encoded = "A".getBytes(charset);
        return startsWith(encoded, 0xEF, 0xBB, 0xBF)
            || startsWith(encoded, 0xFE, 0xFF)
            || startsWith(encoded, 0xFF, 0xFE)
            || startsWith(encoded, 0x00, 0x00, 0xFE, 0xFF)
            || startsWith(encoded, 0xFF, 0xFE, 0x00, 0x00);
    }

    private static boolean startsWith(byte[] bytes, int... prefix) {
        if (bytes.length < prefix.length) {
            return false;
        }
        for (int index = 0; index < prefix.length; index++) {
            if ((bytes[index] & 0xFF) != prefix[index]) {
                return false;
            }
        }
        return true;
    }
}
