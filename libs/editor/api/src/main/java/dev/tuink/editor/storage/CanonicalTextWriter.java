package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import java.io.IOException;
import java.io.OutputStream;
import java.io.OutputStreamWriter;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;

/** Bounded detached serialization, preserving unchanged source ranges when a provider can copy them. */
public final class CanonicalTextWriter {
    private CanonicalTextWriter() {}

    public static void write(ImmutableLineSource source, OutputStream output, StorageOperation operation)
        throws IOException {
        writeRange(source, output, 0, source.lineCount(), false, operation);
    }

    public static void writeRange(ImmutableLineSource source, OutputStream output, int firstLine, int lineCount,
                                  boolean trailingSeparator, StorageOperation operation) throws IOException {
        Objects.requireNonNull(source, "source");
        Objects.requireNonNull(output, "output");
        Objects.requireNonNull(operation, "operation").checkCancelled();
        Objects.checkFromIndexSize(firstLine, lineCount, source.lineCount());
        if (lineCount == 0) return;
        if (source instanceof CanonicalTextSource canonical
            && canonical.writeCanonical(output, firstLine, lineCount, trailingSeparator, operation)) return;
        var spans = source.spans();
        if (spans.size() != 1 || spans.get(0).source() != source) {
            int logical = 0;
            int end = firstLine + lineCount;
            for (var span : spans) {
                int from = Math.max(firstLine, logical);
                int to = Math.min(end, logical + span.lineCount());
                if (from < to) {
                    writeRange(span.source(), output, span.firstLine() + from - logical, to - from,
                        to < end || trailingSeparator, operation);
                }
                logical += span.lineCount();
                if (logical >= end) break;
            }
            return;
        }
        var encoder = StandardCharsets.UTF_8.newEncoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT);
        var writer = new OutputStreamWriter(output, encoder);
        char[] scratch = new char[8192];
        for (int line = firstLine; line < firstLine + lineCount; line++) {
            operation.checkCancelled();
            var text = ImmutableLineSources.readLine(source, line, operation);
            for (int from = 0; from < text.length();) {
                int count = Math.min(scratch.length, text.length() - from);
                text.getChars(from, from + count, scratch, 0);
                writer.write(scratch, 0, count);
                from += count;
                operation.checkCancelled();
            }
            if (line + 1 < firstLine + lineCount || trailingSeparator) writer.write('\n');
        }
        // The output belongs to the caller, including when this is one piece of a larger document.
        writer.flush();
    }
}
