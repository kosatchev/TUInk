package dev.tuink.core;

import static org.junit.jupiter.api.Assertions.assertEquals;

import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.ImmutableLineSeparatorSource;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.StorageOperation;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.junit.jupiter.api.Test;

class DocumentCodecProviderSaveTest {
    @Test
    void streamingNormalizationNeverUsesOwnerAccessToColdSeparatorPages() throws Exception {
        var provider = new ImmutableLineSeparatorSource() {
            @Override public int size() { return 2; }
            @Override public String get(int index) {
                throw new TextReadPendingException(operation -> {
                    throw new AssertionError("Save must use explicit worker reads");
                });
            }
            @Override public String read(int index, StorageOperation operation) {
                return index == 0 ? "\r" : "\n";
            }
        };
        var metadata = new DocumentFileMetadata(StandardCharsets.UTF_8, BomKind.NONE, "\n",
            LineSeparatorSequence.fromSource(provider));
        var output = new ByteArrayOutputStream();
        var encoded = DocumentCodec.write(output, List.of("", "", ""), metadata, StorageOperation.untracked());
        assertEquals("\r\r\n", output.toString(StandardCharsets.UTF_8));
        assertEquals("\r\n", encoded.metadata().lineSeparators().get(1));
    }
}
