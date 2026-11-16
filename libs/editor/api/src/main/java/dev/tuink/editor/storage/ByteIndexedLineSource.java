package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextReadOperation;
import java.io.IOException;

/** Optional immutable-source byte anchors. Both methods belong to detached workers and may prepare pages. */
public interface ByteIndexedLineSource extends ImmutableLineSource {
    /**
     * Maps a physical snapshot byte offset to its logical UTF-16 position. Bytes inside an
     * encoded scalar map to its start; separator bytes map to the preceding line's end.
     * BOM bytes and offsets outside this source return null. A complete source accepts EOF;
     * an unfinished prefix excludes its boundary, which starts the next unprepared line.
     */
    TextPosition positionAtByteOffset(long byteOffset, TextReadOperation operation) throws IOException;

    /** Physical coordinate of a line's first character; any preceding BOM counts toward the coordinate. */
    long lineStartByteOffset(int line, TextReadOperation operation) throws IOException;
}
