package dev.tuink.editor.storage;

import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import java.util.List;
import java.util.Objects;

/** Immutable captured save input. A worker never reads the live document. */
public record DocumentSave(DocumentResource resource, List<ImmutableText> lines, DocumentFileMetadata metadata,
                           ResourceVersion baseline, SaveDisposition disposition) {
    public DocumentSave {
        Objects.requireNonNull(resource, "resource");
        boolean imported = ImmutableLineSources.sourceOfImmutableLines(lines) == null;
        if (imported) lines = List.copyOf(lines);
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(disposition, "disposition");
        if (lines.isEmpty() || !metadata.isCompatibleWithLineCount(lines.size())) {
            throw new IllegalArgumentException("Save content and format must describe one document");
        }
        if (imported) {
            for (ImmutableText line : lines) {
                if (!line.isWellFormedUtf16() || line.containsLineSeparator()) {
                    throw new IllegalArgumentException("Saved lines must contain well-formed logical text");
                }
            }
        }
    }

    /** Captures an already validated immutable revision without copying line references. */
    public static DocumentSave fromSource(DocumentResource resource, ImmutableLineSource source,
        DocumentFileMetadata metadata, ResourceVersion baseline, SaveDisposition disposition) {
        return new DocumentSave(resource, ImmutableLineSources.immutableLines(source), metadata, baseline, disposition);
    }

    public ImmutableLineSource source() { return ImmutableLineSources.fromImmutableLines(lines); }

    @Override public boolean equals(Object other) {
        return other instanceof DocumentSave saved && resource.equals(saved.resource)
            && Objects.equals(baseline, saved.baseline) && disposition == saved.disposition
            && metadata.equals(saved.metadata) && ImmutableLineSources.equalImmutableLines(lines, saved.lines);
    }

    @Override public int hashCode() { return Objects.hash(resource, metadata, baseline, disposition); }

    @Override public String toString() {
        return "DocumentSave[lineCount=" + lines.size() + ", disposition=" + disposition + "]";
    }
}
