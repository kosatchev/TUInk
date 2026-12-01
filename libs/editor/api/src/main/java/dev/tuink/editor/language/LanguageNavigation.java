package dev.tuink.editor.language;

import dev.tuink.editor.document.*;
import java.util.List;

/** Bounded document-local navigation. All positions belong to the captured document revision. */
public record LanguageNavigation(DocumentId document, long revision, List<Symbol> symbols,
                                 List<Reference> references, boolean limited) {
    public LanguageNavigation { symbols = List.copyOf(symbols); references = List.copyOf(references); }
    public record Symbol(String name, String kind, TextPosition position, int indent, String anchor) {
        public Symbol(String name, String kind, TextPosition position, int indent) { this(name, kind, position, indent, ""); }
    }
    public record Reference(String path, String anchor, TextRange range, boolean documentRelative) {}
    /** Canonical slug of a heading's visible inline text, shared with Markdown Preview. */
    public static String headingAnchor(String heading) {
        return HeadingAnchors.slug(heading);
    }
}
