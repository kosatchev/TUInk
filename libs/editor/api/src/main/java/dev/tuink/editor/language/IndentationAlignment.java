package dev.tuink.editor.language;

/** Language-proved peer family or token. TABLE/BRANCH tokens belong to this line;
 * other token coordinates belong to the relation's owner. Negative coordinates mean no token. */
public record IndentationAlignment(Kind kind, int group, int tokenUtf16) {
    public enum Kind { BRANCH, TABLE, TOKEN, HANGING, CLOSING }
}
