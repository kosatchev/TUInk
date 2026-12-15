package dev.tuink.tui;

import dev.tuiframe.text.TerminalText;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.Objects;

/** Captured immutable range; read it only on a detached clipboard worker. */
record PreviewRange(AvailableText text, int firstRow, int firstOffset, int lastRow, int lastOffset) {
    PreviewRange {
        Objects.requireNonNull(text, "text");
        if (firstRow < 0 || lastRow < firstRow || lastRow >= text.count()
            || firstOffset < 0 || lastOffset < 0 || firstRow == lastRow && firstOffset > lastOffset)
            throw new IllegalArgumentException("Invalid preview selection");
    }

    String selectedText(StorageOperation operation, int maximumCodeUnits) throws IOException {
        Objects.requireNonNull(operation, "operation").checkCancelled();
        if (maximumCodeUnits < 0) throw new IOException("Invalid clipboard size limit");
        if (text.gap && firstRow <= text.headCount() && lastRow >= text.headCount())
            throw new IOException("Selection crosses a file range which is still being prepared");
        StringBuilder result = new StringBuilder(Math.min(maximumCodeUnits, 4096));
        for (int row = firstRow; row <= lastRow; row++) {
            operation.checkCancelled();
            if (text.isGap(row)) throw new IOException("Selection includes an unavailable file range");
            var line = text.source(row).readLine(text.sourceLine(row), operation);
            int from = row == firstRow ? Math.min(firstOffset, line.length()) : 0;
            int to = row == lastRow ? Math.min(lastOffset, line.length()) : line.length();
            if (to < from) throw new IOException("Selection no longer matches its captured range");
            long addition = (long) to - from + (row == firstRow ? 0 : 1);
            if (addition > maximumCodeUnits - result.length())
                throw new IOException("Selection exceeds the clipboard size limit");
            if (from != to && (from > 0 || to < line.length())) {
                var cursor = TerminalText.graphemeCursor(line);
                int checked = 0, floor = 0, ceil = line.length();
                while (cursor.advance()) {
                    if ((checked++ & 1023) == 0) operation.checkCancelled();
                    if (cursor.end() <= from) floor = cursor.end();
                    else if (cursor.start() <= from) floor = cursor.start();
                    if (cursor.end() >= to) { ceil = cursor.end(); break; }
                }
                from = floor; to = ceil;
                if ((long) to - from + (row == firstRow ? 0 : 1) > maximumCodeUnits - result.length())
                    throw new IOException("Selection exceeds the clipboard size limit");
            }
            if (row > firstRow) result.append('\n');
            result.append(line, from, to);
        }
        operation.checkCancelled();
        return result.toString();
    }
}
