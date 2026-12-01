package dev.tuink.tui;

import dev.tuink.core.Position;
import dev.tuink.render.text.ReadOnlyBracketMatcher;
import dev.tuink.tui.flow.TextViewPreferences.Options;
import java.util.ArrayList;
import java.util.Arrays;

/** Active file/side decoration state. Hunk gaps and the other version are never joined. */
final class GitTextHighlights implements AutoCloseable {
    final SelectionMatches selection = new SelectionMatches();
    private final ReadOnlyBracketMatcher brackets = new ReadOnlyBracketMatcher();
    private GitTextContent source;
    private int first = -1, end = -1;
    private boolean before;
    private int[] sourceRows;
    private Position partner;
    private int caretLine = -1, caretOffset = -1;

    void prepare(GitTextSelection selected, Options options, boolean searching) {
        String query = null;
        if (selected != null && selected.valid() && options.selectionMatches() && !searching
            && selected.anchor.line() == selected.caret.line()) {
            int start = Math.min(selected.anchor.offset(), selected.caret.offset());
            int stop = Math.max(selected.anchor.offset(), selected.caret.offset());
            if (stop - start <= 128) query = selected.text(selected.caret.line()).substring(start, stop);
        }
        selection.query(query);
        if (selected == null || !selected.valid() || !options.bracketPair()) { clearBrackets(); return; }
        var content = selected.content;
        if (source == content && caretLine == selected.caret.line() && caretOffset == selected.caret.offset()) return;
        partner = null; caretLine = selected.caret.line(); caretOffset = selected.caret.offset();
        if (content.diff == null) {
            source = content; sourceRows = null; first = end = -1;
            brackets.bindFile(content, 0, content.size(), content::text, fileName(selected));
            partner = brackets.partner(selected.caret.line(), selected.caret.offset());
            return;
        }
        int row = content.sources[selected.caret.line()];
        var rows = content.diff.rows();
        boolean side = content.parallel ? content.before : rows.get(row).marker() == '-';
        int from = first, to = end;
        if (source != content || before != side || row < first || row >= end) {
            from = row; to = row + 1;
            while (from > 0 && textRow(rows.get(from - 1).marker())) from--;
            while (to < rows.size() && textRow(rows.get(to).marker())) to++;
        }
        if (source != content || first != from || end != to || before != side) {
            var indexes = new ArrayList<Integer>(); var lines = new ArrayList<String>();
            for (int i = from; i < to; i++) {
                char marker = rows.get(i).marker();
                if (marker == ' ' || marker == (side ? '-' : '+')) { indexes.add(i); lines.add(rows.get(i).text()); }
            }
            source = content; first = from; end = to; before = side;
            sourceRows = indexes.stream().mapToInt(Integer::intValue).toArray();
            brackets.bindFile(new Object(), 0, lines.size(), lines::get, fileName(selected));
        }
        int line = Arrays.binarySearch(sourceRows, row);
        var match = brackets.partner(line, selected.caret.offset());
        if (match != null) partner = new Position(content.fromSource[sourceRows[match.line()]], match.col());
    }
    boolean partner(GitTextContent content, int line, int start, int end) {
        return content == source && partner != null && line == partner.line() && start <= partner.col() && end > partner.col();
    }
    private static boolean textRow(char marker) { return marker == ' ' || marker == '-' || marker == '+'; }
    private static String fileName(GitTextSelection selection) {
        var path = selection.owner.captionPath();
        return path == null ? null : path.getFileName().toString();
    }
    private void clearBrackets() { partner = null; caretLine = caretOffset = -1; brackets.close(); source = null; sourceRows = null; first = end = -1; }
    @Override public void close() { clearBrackets(); selection.clear(); }
}
