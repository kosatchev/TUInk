package dev.tuink.editor.language;

/** Document-local structural evidence. Negative coordinates mean that no relationship was proved. */
public record IndentationRelation(IndentationRole role, int region, int depth, int ownerLine, int ownerDepth,
                                  int anchorUtf16, long offset, boolean certain) {
    public IndentationRelation(IndentationRole role, int region, int depth, int ownerLine, int anchorUtf16, long offset, boolean certain) {
        this(role, region, depth, ownerLine, -1, anchorUtf16, offset, certain);
    }
    public static IndentationRelation unknown(IndentationRole role) {
        return new IndentationRelation(role, -1, -1, -1, -1, 0, false);
    }
}
