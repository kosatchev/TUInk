package dev.tuink.markdown;

import dev.tuink.editor.document.DocumentView;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextPosition;
import dev.tuink.editor.document.TextRange;

/** Source extraction preserves editor text and normalizes only inter-line separators to LF. */
public final class MarkdownSource {
    private MarkdownSource() {}
    /** Navigation's body policy; raw Preview rendering may deliberately retain metadata. Positions are unchanged. */
    public static DocumentSnapshot withoutFrontmatter(DocumentSnapshot source) {
        String first = source.lineText(0).toString();
        if (!first.equals("---") && !first.equals("\uFEFF---")) return source;
        int units = 0, end = -1;
        for (int row = 1; row < source.lineCount(); row++) {
            var text = source.lineText(row);
            if (text.length() + 1L > 65_536 - units) break;
            units += text.length() + 1;
            if (text.toString().equals("---") || text.toString().equals("...")) { end = row; break; }
        }
        if (end < 0) return source;
        var lines = new java.util.ArrayList<ImmutableText>(source.immutableLines());
        for (int row = 0; row <= end; row++) lines.set(row, ImmutableText.of(" ".repeat(lines.get(row).length())));
        return DocumentSnapshot.fromImmutableLines(source.documentId(), source.revision(), lines);
    }
    public static String text(DocumentView document, TextRange range) {
        TextPosition start = range.start(), end = range.end();
        if (end.line() >= document.lineCount()
            || start.utf16Offset() > document.lineText(start.line()).length()
            || end.utf16Offset() > document.lineText(end.line()).length())
            throw new IllegalArgumentException("Range outside Markdown source");
        StringBuilder out = new StringBuilder();
        for (int line = start.line(); line <= end.line(); line++) {
            if (line != start.line()) out.append('\n');
            CharSequence text = document.lineText(line);
            out.append(text, line == start.line() ? start.utf16Offset() : 0,
                line == end.line() ? end.utf16Offset() : text.length());
        }
        return out.toString();
    }
}
