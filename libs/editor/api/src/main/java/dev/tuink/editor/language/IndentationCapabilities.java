package dev.tuink.editor.language;

/** Operations supported by a format and dialect; a particular lexical context can still refuse them. */
public record IndentationCapabilities(boolean columns, boolean levels, boolean autoformat,
                                      boolean tabs, boolean semantic, String restriction) {
    public static IndentationCapabilities protectedData(String reason) {
        return new IndentationCapabilities(false, false, false, false, true, reason);
    }
}
