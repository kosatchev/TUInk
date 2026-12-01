package dev.tuink.editor.language;

/** Meaning of the leading prefix, independent of its spelling with tabs and spaces. */
public enum IndentationRole {
    BLOCK, OFFSET, ANCHOR, PREFIX, COMMENT, DATA, UNKNOWN
}
