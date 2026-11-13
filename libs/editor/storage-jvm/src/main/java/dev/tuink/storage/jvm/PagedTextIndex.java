package dev.tuink.storage.jvm;

import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** A sparse, line-aligned byte index. No line strings are retained while indexing. */
final class PagedTextIndex {
    static final int PAGE_BYTES = 64 * 1024;
    static final int PAGE_LINES = 4096;
    final long[] offsets;
    final int[] firstLines;
    final int lineCount;
    final long byteSize;
    final long utf16Length;
    final long largestPageWeight;
    final long[] separatorCounts;
    final int[] separatorFirstLines;

    private PagedTextIndex(Builder builder, long byteSize) {
        offsets = Arrays.copyOf(builder.offsets, builder.pages);
        firstLines = Arrays.copyOf(builder.firstLines, builder.pages);
        lineCount = builder.endedLines + 1;
        this.byteSize = byteSize;
        utf16Length = builder.units;
        largestPageWeight = builder.largestPageWeight;
        separatorCounts = builder.separatorCounts;
        separatorFirstLines = builder.separatorFirstLines;
    }

    static PagedTextIndex scan(InputStream input, Charset charset, int bomBytes, long totalBytes,
                              long maximumLineUnits, StorageOperation operation) throws IOException {
        input.skipNBytes(bomBytes);
        var decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        var reader = new InputStreamReader(input, decoder);
        Builder builder = new Builder(bomBytes, maximumLineUnits);
        boolean utf8 = charset.equals(StandardCharsets.UTF_8);
        boolean utf16 = charset.equals(StandardCharsets.UTF_16LE) || charset.equals(StandardCharsets.UTF_16BE);
        char[] characters = new char[8192];
        long offset = bomBytes;
        boolean carriageReturn = false;
        int count;
        while ((count = reader.read(characters)) >= 0) {
            operation.checkCancelled();
            for (int index = 0; index < count; index++) {
                char character = characters[index];
                int bytes = utf16 ? 2 : !utf8 ? 1 : character < 0x80 ? 1 : character < 0x800 ? 2
                    : Character.isHighSurrogate(character) ? 4 : Character.isLowSurrogate(character) ? 0 : 3;
                offset += bytes;
                if (carriageReturn) {
                    carriageReturn = false;
                    if (character == '\n') {
                        builder.endLine(2, offset);
                        continue;
                    }
                    builder.endLine(1, offset - bytes);
                }
                if (character == '\r') carriageReturn = true;
                else if (character == '\n') builder.endLine(0, offset);
                else builder.character();
            }
            operation.progress(StorageOperation.Phase.VERIFYING, offset, totalBytes);
        }
        if (carriageReturn) builder.endLine(1, offset);
        builder.page(offset, builder.endedLines - builder.pageFirstLine + 1);
        operation.progress(StorageOperation.Phase.VERIFYING, offset, offset);
        return new PagedTextIndex(builder, offset);
    }

    int page(int line) {
        java.util.Objects.checkIndex(line, lineCount);
        int found = Arrays.binarySearch(firstLines, line);
        return found >= 0 ? found : -found - 2;
    }

    int pageLines(int page) {
        return (page + 1 == offsets.length ? lineCount : firstLines[page + 1]) - firstLines[page];
    }

    long pageEnd(int page) { return page + 1 == offsets.length ? byteSize : offsets[page + 1]; }
    long retainedBytes() { return 128L + offsets.length * 12L; }

    private static final class Builder {
        long[] offsets = new long[128];
        int[] firstLines = new int[128];
        final long[] separatorCounts = new long[3];
        final int[] separatorFirstLines = {Integer.MAX_VALUE, Integer.MAX_VALUE, Integer.MAX_VALUE};
        final long maximumLineUnits;
        int pages;
        int endedLines;
        int pageFirstLine;
        long pageStart;
        long pageUnits;
        long units;
        long lineUnits;
        long largestPageWeight;

        Builder(int bomBytes, long maximumLineUnits) {
            pageStart = bomBytes;
            this.maximumLineUnits = maximumLineUnits;
        }

        void character() throws IOException {
            units++;
            if (++lineUnits > maximumLineUnits) {
                throw new IOException("File too large to open with available memory: a single line needs more working memory. "
                    + "Use a larger heap or split the line before opening this document.");
            }
        }

        void endLine(int separator, long offset) throws IOException {
            if (endedLines >= Integer.MAX_VALUE - 9) throw new IOException("Too many logical lines in the document");
            if (separatorCounts[separator]++ == 0) separatorFirstLines[separator] = endedLines;
            endedLines++;
            lineUnits = 0;
            int lines = endedLines - pageFirstLine;
            if (offset - pageStart >= PAGE_BYTES || lines >= PAGE_LINES) page(offset, lines);
        }

        void page(long end, int lines) {
            if (pages == offsets.length) {
                int capacity = Math.addExact(pages, Math.max(128, pages / 2));
                offsets = Arrays.copyOf(offsets, capacity);
                firstLines = Arrays.copyOf(firstLines, capacity);
            }
            offsets[pages] = pageStart;
            firstLines[pages++] = pageFirstLine;
            largestPageWeight = Math.max(largestPageWeight, 4096L + 8 * (units - pageUnits) + 256L * lines);
            pageStart = end;
            pageFirstLine += lines;
            pageUnits = units;
        }
    }
}
