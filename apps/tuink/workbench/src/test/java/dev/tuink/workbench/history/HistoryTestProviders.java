package dev.tuink.workbench.history;

import dev.tuink.core.DocumentCodec;
import dev.tuink.diff.jgit.JgitLineDiff;
import dev.tuink.diff.jgit.UnifiedTextDiff;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.storage.ContentFingerprint;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.workbench.history.FileVersion;
import dev.tuink.workbench.history.FileVersionComparison;
import java.io.ByteArrayInputStream;
import java.io.IOException;

/** Composition of JVM history providers; application decisions live in workbench. */
final class HistoryTestProviders {
    private HistoryTestProviders() {}
    static FileVersionComparison comparison() {
        return new FileVersionComparison(new JgitLineDiff(), UnifiedTextDiff::renderEdits);
    }
    static FileVersion.Content decode(byte[] bytes, DocumentOpenMode mode, String label) throws IOException {
        var limits = new DocumentCodec.LoadLimits(FileVersionComparison.MAX_TEXT, 32L * 1024 * 1024);
        var decoded = DocumentCodec.read(new ByteArrayInputStream(bytes), mode, limits, label);
        return new FileVersion.Content(ImmutableLineSources.fromStringBacked(decoded.lines()), decoded.metadata(),
            new ContentFingerprint(decoded.fingerprint().sha256(), decoded.fingerprint().byteSize()));
    }
}
