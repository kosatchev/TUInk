package dev.tuink.tui;

import dev.tuiframe.cell.CellText;
import dev.tuiframe.input.KeyStroke;
import dev.tuiframe.text.TerminalText;
import java.util.*;

/** Read-only source-text selection. Diff chrome never enters clipboard text. */
final class GitDiffSelection {
    record Position(int line, int offset) implements Comparable<Position> {
        public int compareTo(Position other) {
            int result = Integer.compare(line, other.line);
            return result == 0 ? Integer.compare(offset, other.offset) : result;
        }
    }
    final GitDiffFiles view;
    final DiffContent diff;
    final int file;
    final boolean parallel, before;
    final int[] lines, fromSource;
    Position anchor, caret;
    boolean dragging;

    GitDiffSelection(GitDiffFiles view, int file, boolean before) {
        this.view = view; this.file = file; this.before = before; parallel = view.parallel(); diff = view.fileDiff(file);
        var indices = new ArrayList<Integer>();
        for (int i = 0; i < diff.rows().size(); i++) {
            char marker = diff.rows().get(i).marker();
            if (marker == ' ' || marker == '+' && (!parallel || !before) || marker == '-' && (!parallel || before)) indices.add(i);
        }
        lines = indices.stream().mapToInt(Integer::intValue).toArray();
        fromSource = new int[diff.rows().size()]; Arrays.fill(fromSource, -1);
        for (int i = 0; i < lines.length; i++) fromSource[lines[i]] = i;
        anchor = caret = new Position(0, 0);
    }
    boolean valid() { return view.fileDiff(file) == diff && view.expanded(file) && view.parallel() == parallel && lines.length > 0; }
    boolean range() { return !anchor.equals(caret); }
    String text(int line) { return diff.rows().get(lines[line]).text(); }
    int sourceLine(int row) {
        var value = view.row(row); if (value == null || value.file() != file) return -1;
        int source = view.textSource(row, before);
        return source < 0 ? -1 : fromSource[source];
    }
    int row(Position position) { return view.index("file:" + file + ":row:" + lines[position.line()], file); }
    void all() { anchor = new Position(0, 0); caret = new Position(lines.length - 1, text(lines.length - 1).length()); }
    void point(int row, int column, int horizontal, boolean extend) {
        int line = sourceLine(row);
        if (line < 0) {
            int direction = row < row(caret) ? -1 : 1;
            for (int i = row; i >= 0 && i < view.size(); i += direction) {
                var value = view.row(i); if (value.file() >= 0 && value.file() != file) break;
                line = sourceLine(i); if (line >= 0) break;
            }
            if (line < 0) line = direction < 0 ? 0 : lines.length - 1;
        }
        int start = parallel ? (before ? 0 : (view.width() - 1) / 2 + 1) + 8 : 14;
        int paneEnd = parallel && before ? (view.width() - 1) / 2 : view.width();
        int cell = horizontal + Math.max(0, Math.min(column, paneEnd) - start);
        Position next = new Position(line, offsetAt(text(line), cell));
        if (!extend) anchor = next;
        caret = next;
    }
    void key(KeyStroke key, int page) {
        boolean extend = key.modifiers().contains(KeyStroke.Modifier.SHIFT);
        boolean control = key.modifiers().contains(KeyStroke.Modifier.CTRL);
        int line = caret.line(), offset = caret.offset();
        switch (key.key()) {
            case ARROW_LEFT -> {
                if (offset > 0) offset = previous(text(line), offset);
                else if (line > 0) offset = text(--line).length();
            }
            case ARROW_RIGHT -> {
                if (offset < text(line).length()) offset = next(text(line), offset);
                else if (line + 1 < lines.length) { line++; offset = 0; }
            }
            case ARROW_UP -> { line = Math.max(0, line - 1); offset = Math.min(offset, text(line).length()); }
            case ARROW_DOWN -> { line = Math.min(lines.length - 1, line + 1); offset = Math.min(offset, text(line).length()); }
            case PAGE_UP -> { line = Math.max(0, line - page); offset = Math.min(offset, text(line).length()); }
            case PAGE_DOWN -> { line = Math.min(lines.length - 1, line + page); offset = Math.min(offset, text(line).length()); }
            case HOME -> { if (control) line = 0; offset = 0; }
            case END -> { if (control) line = lines.length - 1; offset = text(line).length(); }
            default -> { return; }
        }
        for (var cluster : TerminalText.graphemes(text(line)))
            if (cluster.start() < offset && offset < cluster.end()) { offset = cluster.start(); break; }
        caret = new Position(line, offset);
        if (!extend) anchor = caret;
    }
    int[] range(int row) {
        int line = sourceLine(row); if (line < 0) return null;
        Position start = anchor.compareTo(caret) <= 0 ? anchor : caret, end = anchor.compareTo(caret) <= 0 ? caret : anchor;
        if (line < start.line() || line > end.line()) return null;
        return new int[] {line == start.line() ? start.offset() : 0, line == end.line() ? end.offset() : text(line).length()};
    }
    String copied() {
        Position start = anchor.compareTo(caret) <= 0 ? anchor : caret, end = anchor.compareTo(caret) <= 0 ? caret : anchor;
        if (!range()) return text(caret.line());
        var result = new StringBuilder();
        for (int line = start.line(); line <= end.line(); line++) {
            if (line != start.line()) result.append('\n');
            String text = text(line);
            result.append(text, line == start.line() ? start.offset() : 0, line == end.line() ? end.offset() : text.length());
        }
        return result.toString();
    }
    static int offsetAt(String text, int cells) {
        int column = 0;
        for (var cluster : TerminalText.graphemes(text)) {
            int width = CellText.width(GitTextTab.safeText(text.substring(cluster.start(), cluster.end())));
            if (column + width > cells) return cluster.start();
            column += width;
        }
        return text.length();
    }
    static int columnAt(String text, int offset) { return CellText.width(GitTextTab.safeText(text.substring(0, offset))); }
    private static int previous(String text, int offset) {
        int previous = 0;
        for (var cluster : TerminalText.graphemes(text)) { if (cluster.end() >= offset) return cluster.start(); previous = cluster.end(); }
        return previous;
    }
    private static int next(String text, int offset) {
        for (var cluster : TerminalText.graphemes(text)) if (cluster.end() > offset) return cluster.end();
        return text.length();
    }
}
