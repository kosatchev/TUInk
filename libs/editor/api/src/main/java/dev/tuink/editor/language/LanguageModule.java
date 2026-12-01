package dev.tuink.editor.language;

import dev.tuink.editor.highlight.SyntaxHighlighter;
import dev.tuink.editor.format.IndentationPolicy;
import java.io.IOException;
import dev.tuink.editor.document.DocumentView;
import dev.tuink.editor.document.TextReadOperation;

/** Stateless language policy. Each caller owns its highlighter and analysis continuation. */
public interface LanguageModule {
    LanguageId language();
    SyntaxHighlighter highlighter(boolean embeddedCode);
    boolean supportsIndentation(IndentationPolicy policy);
    IndentationCapabilities indentationCapabilities();
    int tabColumns(int sourceStep);
    boolean requiresWholeLevels(int sourceStep, int targetStep);
    IndentationScan indentation();
    IndentationAssessment assessIndentation(dev.tuink.editor.document.ImmutableLineSource source,
                                           TextReadOperation operation) throws IOException;
    LanguageNavigation navigation(DocumentView document, TextReadOperation operation) throws IOException;

    interface IndentationScan {
        LineIndent read(CharSequence line, int indent, long before, long after, int lineNumber) throws IOException;
        /** Independent bounded continuation, or null when this scanner cannot checkpoint its state. */
        default IndentationScan copy() { return null; }
        default void finish() throws IOException {}
        default void finishFormatting() throws IOException { finish(); }
        /** Bounded opener rows still active after the last read. */
        default java.util.Set<Integer> activeOwners() { return java.util.Set.of(); }
    }

    record IndentAnchor(long before, long after) {}
    record LineIndent(boolean preserve, boolean literalIndent, boolean hasCode, IndentAnchor anchor,
                      IndentationRelation relation, IndentationAlignment alignment) {
        public LineIndent(boolean preserve, boolean literalIndent, boolean hasCode, IndentAnchor anchor, IndentationRelation relation) {
            this(preserve, literalIndent, hasCode, anchor, relation, null);
        }
        public LineIndent(boolean preserve, boolean literalIndent, boolean hasCode, IndentAnchor anchor) {
            this(preserve, literalIndent, hasCode, anchor, IndentationRelation.unknown(preserve ? IndentationRole.DATA
                : anchor != null ? IndentationRole.ANCHOR : hasCode ? IndentationRole.BLOCK : IndentationRole.COMMENT));
        }
    }
}
