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
    final long lastLineStartByteOffset;
    final boolean complete;
    final long largestPageWeight;
    final long[] separatorCounts;
    final int[] separatorFirstLines;

    private PagedTextIndex(Builder builder, long byteSize) {
        this(builder, byteSize, true);
    }

    private PagedTextIndex(Builder builder, long byteSize, boolean complete) {
        offsets = Arrays.copyOf(builder.offsets, builder.pages);
        firstLines = Arrays.copyOf(builder.firstLines, builder.pages);
        lineCount = builder.endedLines + (complete ? 1 : 0);
        this.byteSize = byteSize;
        utf16Length = builder.units;
        lastLineStartByteOffset = complete ? builder.currentLineStart : builder.lastEndedLineStart;
        this.complete = complete;
        largestPageWeight = builder.largestPageWeight;
        separatorCounts = builder.separatorCounts.clone();
        separatorFirstLines = builder.separatorFirstLines.clone();
    }

    @FunctionalInterface interface Progress { void ready(PagedTextIndex prefix) throws IOException; }

    static PagedTextIndex scan(InputStream input, Charset charset, int bomBytes, long totalBytes,
                              long maximumLineUnits, StorageOperation operation) throws IOException {
        return scan(input, charset, bomBytes, totalBytes, maximumLineUnits, operation, null);
    }

    static PagedTextIndex scan(InputStream input, Charset charset, int bomBytes, long totalBytes,
        long maximumLineUnits, StorageOperation operation, Progress progress) throws IOException {
        input.skipNBytes(bomBytes);
        return scan(input, charset, new Builder(bomBytes, maximumLineUnits, progress), bomBytes, totalBytes, operation);
    }

    static PagedTextIndex extend(InputStream input, Charset charset, PagedTextIndex previous,
        long[] removedSeparatorCounts, long removedUnits, long totalBytes, long maximumLineUnits,
        StorageOperation operation) throws IOException {
        int last = previous.offsets.length - 1;
        Builder builder = new Builder(previous.offsets[last], maximumLineUnits, null);
        int capacity = Math.max(128, last + 1);
        builder.offsets = Arrays.copyOf(previous.offsets, capacity);
        builder.firstLines = Arrays.copyOf(previous.firstLines, capacity);
        builder.pages = last;
        builder.endedLines = previous.firstLines[last];
        builder.pageFirstLine = builder.endedLines;
        builder.units = builder.pageUnits = previous.utf16Length - removedUnits;
        builder.largestPageWeight = previous.largestPageWeight;
        for (int i = 0; i < 3; i++) {
            builder.separatorCounts[i] = previous.separatorCounts[i] - removedSeparatorCounts[i];
            builder.separatorFirstLines[i] = previous.separatorFirstLines[i] < builder.endedLines
                ? previous.separatorFirstLines[i] : Integer.MAX_VALUE;
        }
        return scan(input, charset, builder, previous.offsets[last], totalBytes, operation);
    }

    private static PagedTextIndex scan(InputStream input, Charset charset, Builder builder, long start,
        long totalBytes, StorageOperation operation) throws IOException {
        var decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        var reader = new InputStreamReader(input, decoder);
        boolean utf8 = charset.equals(StandardCharsets.UTF_8);
        boolean utf16 = charset.equals(StandardCharsets.UTF_16LE) || charset.equals(StandardCharsets.UTF_16BE);
        char[] characters = new char[8192];
        long offset = start;
        boolean carriageReturn = false;
        int count;
        while ((count = reader.read(characters)) >= 0) {
            operation.checkCancelled();
            for (int index = 0; index < count;) {
                char character = characters[index];
                if (carriageReturn) {
                    carriageReturn = false;
                    if (character == '\n') {
                        offset += utf16 ? 2 : 1;
                        builder.endLine(2, offset);
                        index++;
                        continue;
                    }
                    builder.endLine(1, offset);
                }
                if (character == '\r' || character == '\n') {
                    offset += utf16 ? 2 : 1;
                    if (character == '\r') carriageReturn = true;
                    else builder.endLine(0, offset);
                    index++;
                    continue;
                }
                // Keep exact UTF-8 byte positions, but update line limits and retained
                // unit counts once per decoded run rather than once per character.
                int from = index;
                long encoded = 0;
                if (utf8) {
                    while (index < count) {
                        character = characters[index];
                        if (character == '\r' || character == '\n') break;
                        encoded += character < 0x80 ? 1 : character < 0x800 ? 2
                            : Character.isHighSurrogate(character) ? 4 : Character.isLowSurrogate(character) ? 0 : 3;
                        index++;
                    }
                } else {
                    while (index < count && characters[index] != '\r' && characters[index] != '\n') index++;
                    encoded = (long) (index - from) * (utf16 ? 2 : 1);
                }
                offset += encoded;
                builder.characters(index - from);
            }
            operation.progress(StorageOperation.Phase.VERIFYING, offset, totalBytes);
        }
        builder.finish(offset, carriageReturn);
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
        long currentLineStart;
        long lastEndedLineStart;
        long largestPageWeight;
        final Progress progress;
        long publishedAt;

        Builder(long bomBytes, long maximumLineUnits, Progress progress) {
            pageStart = bomBytes;
            currentLineStart = lastEndedLineStart = bomBytes;
            this.maximumLineUnits = maximumLineUnits;
            this.progress = progress;
        }

        void characters(int count) throws IOException {
            units += count;
            lineUnits += count;
            if (lineUnits > maximumLineUnits) {
                throw new IOException("File too large to open with available memory: a single line needs more working memory. "
                    + "Use a larger heap or split the line before opening this document.");
            }
        }

        void endLine(int separator, long offset) throws IOException {
            recordLineEnd(separator, offset);
            int lines = endedLines - pageFirstLine;
            if (offset - pageStart >= PAGE_BYTES || lines >= PAGE_LINES) page(offset, lines, true);
        }

        void finish(long offset, boolean pendingCr) throws IOException {
            // Count a trailing CR now, but keep it with the EOF row even at a page boundary.
            // An append rescans only this last page and may complete the separator with LF.
            if (pendingCr) recordLineEnd(1, offset);
            page(offset, endedLines - pageFirstLine + 1, false);
        }

        private void recordLineEnd(int separator, long offset) throws IOException {
            if (endedLines >= Integer.MAX_VALUE - 9) throw new IOException("Too many logical lines in the document");
            if (separatorCounts[separator]++ == 0) separatorFirstLines[separator] = endedLines;
            endedLines++;
            lineUnits = 0;
            lastEndedLineStart = currentLineStart;
            currentLineStart = offset;
        }

        private void page(long end, int lines, boolean ready) throws IOException {
            if (pages == offsets.length) {
                int capacity = Math.addExact(pages, Math.max(128, pages / 2));
                offsets = Arrays.copyOf(offsets, capacity);
                firstLines = Arrays.copyOf(firstLines, capacity);
            }
            offsets[pages] = pageStart;
            firstLines[pages++] = pageFirstLine;
            largestPageWeight = Math.max(largestPageWeight, 4096L + 8 * (units - pageUnits) + 256L * lines);
            long now = System.nanoTime();
            if (ready && progress != null && (publishedAt == 0 || now - publishedAt >= 250_000_000L)) {
                progress.ready(new PagedTextIndex(this, end, false));
                publishedAt = now;
            }
            pageStart = end;
            pageFirstLine += lines;
            pageUnits = units;
        }
    }
}
