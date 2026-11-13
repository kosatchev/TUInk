package dev.tuink.editor.storage;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class CanonicalTextWriterTest {
    @Test
    void workerSerializationPreservesSurrogatePairsAcrossScratchBoundaries() throws IOException {
        List<String> lines = List.of("x".repeat(8191) + "😀tail", "", "last");
        var source = ImmutableLineSources.fromStrings(lines);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CanonicalTextWriter.write(source, output, StorageOperation.untracked());
        assertArrayEquals(String.join("\n", lines).getBytes(StandardCharsets.UTF_8), output.toByteArray());
    }

    @Test
    void immutablePieceRangesSerializeWithoutReadingTheCompositeRoot() throws IOException {
        var first = ImmutableLineSources.fromStrings(List.of("before", "keep", "unused"));
        var second = ImmutableLineSources.fromStrings(List.of("unused", "changed", "after", ""));
        ImmutableLineSource composed = new ImmutableLineSource() {
            @Override public int lineCount() { return 5; }
            @Override public ImmutableText lineText(int index) { throw new AssertionError("Read the underlying spans"); }
            @Override public List<Span> spans() {
                return List.of(new Span(first, 0, 2), new Span(second, 1, 3));
            }
        };
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        CanonicalTextWriter.write(composed, output, StorageOperation.untracked());
        assertEquals("before\nkeep\nchanged\nafter\n", output.toString(StandardCharsets.UTF_8));
        output.reset();
        CanonicalTextWriter.writeRange(composed, output, 1, 3, true, StorageOperation.untracked());
        assertEquals("keep\nchanged\nafter\n", output.toString(StandardCharsets.UTF_8));
    }
}
