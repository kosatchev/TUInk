package dev.tuink.editor.format;

import dev.tuink.editor.storage.DocumentFileMetadata;
import java.util.Objects;

/** Output conversion; null encoding retains the current charset and BOM. */
public record DocumentFormatSpec(DocumentEncoding encoding, LineEndingPolicy lineEndings, IndentationPolicy indentation,
                                 int sourceIndentStep, int targetIndentStep, IndentationAction indentationAction, int tabColumns) {
    public static final int MAX_INDENT_STEP = 32;

    public DocumentFormatSpec(DocumentEncoding encoding, LineEndingPolicy lineEndings) {
        this(encoding, lineEndings, IndentationPolicy.KEEP);
    }

    public DocumentFormatSpec(DocumentEncoding encoding, LineEndingPolicy lineEndings, IndentationPolicy indentation) {
        this(encoding, lineEndings, indentation, -1, 0, IndentationAction.KEEP_COLUMNS, 0);
    }

    public DocumentFormatSpec(DocumentEncoding encoding, LineEndingPolicy lineEndings, IndentationPolicy indentation,
                              int sourceIndentStep, int targetIndentStep) {
        this(encoding, lineEndings, indentation, sourceIndentStep, targetIndentStep, IndentationAction.CHANGE_LEVELS, 0);
    }

    public static DocumentFormatSpec autoIndentation() {
        return new DocumentFormatSpec(null, LineEndingPolicy.KEEP, IndentationPolicy.SPACES, 0, 0, IndentationAction.AUTOFORMAT, 0);
    }

    public DocumentFormatSpec {
        Objects.requireNonNull(lineEndings, "lineEndings");
        Objects.requireNonNull(indentation, "indentation");
        Objects.requireNonNull(indentationAction, "indentationAction");
        if (sourceIndentStep < -1 || sourceIndentStep > MAX_INDENT_STEP
            || targetIndentStep < 0 || targetIndentStep > MAX_INDENT_STEP || tabColumns < 0 || tabColumns > MAX_INDENT_STEP) {
            throw new IllegalArgumentException("Invalid indentation step");
        }
    }

    public DocumentFileMetadata metadata(DocumentFileMetadata original, int lineCount) {
        Objects.requireNonNull(original, "original");
        if (!original.isCompatibleWithLineCount(lineCount)) throw new IllegalArgumentException("Incompatible metadata");
        var charset = encoding == null ? original.charset() : encoding.charset();
        var bom = encoding == null ? original.bomKind() : encoding.bomKind();
        return lineEndings == LineEndingPolicy.KEEP
            ? new DocumentFileMetadata(charset, bom,
                original.defaultLineSeparator(), original.lineSeparators())
            : DocumentFileMetadata.canonical(charset, bom, lineEndings.separator(), lineCount);
    }
}
