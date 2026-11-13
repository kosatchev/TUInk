package dev.tuink.editor.storage;

import dev.tuink.editor.document.Utf16Text;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import java.util.List;
import java.util.Objects;

/** Independent read result prepared on a worker, ready for owner publication. */
public record DocumentLoad(DocumentResource resource, List<String> lines, DocumentFileMetadata metadata,
                           ResourceVersion baseline, SaveDisposition disposition) {
    public DocumentLoad {
        Objects.requireNonNull(resource, "resource");
        boolean imported = ImmutableLineSources.sourceOfStrings(lines) == null;
        if (imported) lines = List.copyOf(lines);
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(disposition, "disposition");
        if (lines.isEmpty() || !metadata.isCompatibleWithLineCount(lines.size())) {
            throw new IllegalArgumentException("Loaded content and format must describe one document");
        }
        if (imported) {
            for (String line : lines) {
                Utf16Text.requireWellFormed(line, "Loaded line");
                if (line.indexOf('\r') >= 0 || line.indexOf('\n') >= 0) {
                    throw new IllegalArgumentException("Loaded lines must contain well-formed logical text");
                }
            }
        }
        new ResourceBinding(resource, disposition, baseline);
        if (disposition == SaveDisposition.REPLACE_EXISTING && baseline == null) {
            throw new IllegalArgumentException("An existing resource read must include its observed version");
        }
    }

    /** Worker-validated immutable text; owner publication never traverses its lines. */
    public static DocumentLoad fromSource(DocumentResource resource, ImmutableLineSource source,
        DocumentFileMetadata metadata, ResourceVersion baseline, SaveDisposition disposition) {
        return new DocumentLoad(resource, ImmutableLineSources.strings(source), metadata, baseline, disposition);
    }

    public ImmutableLineSource source() { return ImmutableLineSources.fromStrings(lines); }

    @Override public boolean equals(Object other) {
        return other instanceof DocumentLoad loaded && resource.equals(loaded.resource)
            && Objects.equals(baseline, loaded.baseline) && disposition == loaded.disposition
            && metadata.equals(loaded.metadata) && ImmutableLineSources.equalStringLines(lines, loaded.lines);
    }

    @Override public int hashCode() { return Objects.hash(resource, metadata, baseline, disposition); }

    @Override public String toString() {
        return "DocumentLoad[lineCount=" + lines.size() + ", disposition=" + disposition + "]";
    }
}
