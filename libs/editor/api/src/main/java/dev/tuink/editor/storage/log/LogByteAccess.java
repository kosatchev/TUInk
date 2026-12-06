package dev.tuink.editor.storage.log;

import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.util.List;
import java.util.Optional;

/** Optional worker-only byte navigation within one observed, complete-character log prefix. */
public interface LogByteAccess {
    /** Jump at a byte offset, or find the next literal at or after it. An empty result means no match. */
    Optional<Page> locate(LogFrame frame, long offset, String literal, StorageOperation operation) throws IOException;

    /** Half-open byte range. The first absolute line is zero when the preceding text has not been indexed. */
    record Page(long start, long end, long target, int row, int column, long firstLine,
                boolean leadingPartial, boolean trailingPartial, List<String> lines, List<Long> offsets) {
        public Page {
            lines = List.copyOf(lines);
            offsets = List.copyOf(offsets);
            if (start < 0 || end < start || target < start || target > end
                || lines.size() != offsets.size() || row < 0 || row >= lines.size()
                || column < 0 || column > lines.get(row).length() || firstLine < 0)
                throw new IllegalArgumentException("Invalid log page");
        }
    }
}
