package dev.tuink.tui;

import dev.tuiframe.geometry.Rect;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Shared readonly blob projection for historical and missing working files. */
abstract class GitFileTab extends GitTextTab {
    private final List<String> rows, textLines, separators, original;
    private final int headerSize;
    private GitTextContent content;

    GitFileTab(List<String> header, List<String> lines, String notice, long generation, Consumer<String> copy) {
        super(generation, copy); original = List.copyOf(lines);
        var labels = new ArrayList<>(header);
        if (!notice.isEmpty()) labels.add(notice);
        headerSize = labels.size();
        var raw = new ArrayList<String>(); var endings = new ArrayList<String>();
        for (String value : lines) {
            String plain = value;
            if (plain.endsWith("\n")) plain = plain.substring(0, plain.length() - 1);
            if (plain.endsWith("\r")) plain = plain.substring(0, plain.length() - 1);
            raw.add(plain);
            endings.add(value.endsWith("\r\n") ? "\r\n" : value.endsWith("\n") ? "\n" : value.endsWith("\r") ? "\r" : "");
        }
        if (!endings.isEmpty() && !endings.getLast().isEmpty()) { raw.add(""); endings.add(""); }
        textLines = List.copyOf(raw); separators = List.copyOf(endings);
        for (int i = 0; i < textLines.size(); i++) labels.add(String.format("%5d  ", i + 1));
        if (lines.isEmpty() && notice.isEmpty()) labels.add("(Empty file)");
        rows = List.copyOf(labels); resetRows(headerSize < rows.size() ? headerSize : 0);
    }
    @Override boolean initialTextCaret() { return true; }
    @Override int rowCount() { return rows.size(); }
    @Override String rowLabel(int index) {
        return index >= headerSize && index < headerSize + textLines.size() && !textOptions().lineNumbers() ? "" : rows.get(index);
    }
    @Override GitTextContent textContent(int row, boolean before) {
        if (closed() || row < headerSize || row >= headerSize + textLines.size()) return null;
        if (content == null) content = new GitTextContent(textLines, separators, renderBudget);
        content.surface.tabWidth(tabWidth()); return content;
    }
    @Override int textLine(GitTextContent content, int row) {
        int line = row - headerSize;
        return content == this.content && line >= 0 && line < textLines.size() ? line : -1;
    }
    @Override int textRow(GitTextContent content, int line) { return headerSize + line; }
    @Override boolean valid(GitTextContent content) { return !closed() && content == this.content && content.open(); }
    @Override boolean sameFile(GitTextContent content, int row) { return textLine(content, row) >= 0; }
    @Override Rect textPane(GitTextContent content) {
        int gutter = textOptions().lineNumbers() ? 7 : 0;
        return new Rect(gutter, 0, Math.max(0, contentWidth() - gutter), 1);
    }
    @Override String copyRow(int index) {
        int line = index - headerSize;
        return line >= 0 && line < textLines.size() ? textLines.get(line) : rowLabel(index);
    }
    @Override String copyAll() { return String.join("", original); }
    @Override public void close() { super.close(); if (content != null) content.close(); content = null; }
}
