package dev.tuink.language;

import dev.tuink.editor.language.LanguageModule.*;
import dev.tuink.editor.language.IndentationRelation;
import dev.tuink.editor.language.IndentationRole;
import java.util.ArrayDeque;
import java.util.regex.Pattern;

/** Markdown owns list prefixes and protects the literal body of embedded blocks. */
final class MarkdownIndentation implements IndentationScan {
    private static final Pattern LIST = Pattern.compile("(?:[-+*]|[0-9]{1,9}[.)])([ \\t]+).*", Pattern.DOTALL);
    private record Item(long indent, IndentAnchor content) {}
    private final ArrayDeque<Item> items = new ArrayDeque<>();
    private char fence;
    private int fenceLength;
    private boolean frontmatter;
    private IndentAnchor fenceAnchor;
    private int region;

    MarkdownIndentation() {}
    private MarkdownIndentation(MarkdownIndentation source) {
        items.addAll(source.items); fence = source.fence; fenceLength = source.fenceLength;
        frontmatter = source.frontmatter; fenceAnchor = source.fenceAnchor; region = source.region;
    }
    @Override public IndentationScan copy() { return new MarkdownIndentation(this); }

    @Override public LineIndent read(CharSequence text, int indent, long before, long after, int index) throws java.io.IOException {
        if (text.length() > 65_536) throw new java.io.IOException("Markdown indentation analysis limit on line " + (index + 1));
        String line = text.toString(), content = line.substring(indent);
        if (index == 0 && indent==0 && (content.equals("---")||content.equals("\uFEFF---"))) frontmatter = true;
        else if (frontmatter && indent==0 && (content.equals("---") || content.equals("..."))) {
            frontmatter = false;
            return new LineIndent(true, true, false, null);
        }
        if (frontmatter || content.isEmpty()) return new LineIndent(true, true, false, null);
        if (fence != '\0') {
            int run = run(content, fence);
            if (run >= fenceLength && content.substring(run).isBlank()) fence = '\0';
            return fenceAnchor == null ? new LineIndent(true, true, false, null)
                : new LineIndent(false, true, false, fenceAnchor);
        }
        while (!items.isEmpty() && before < items.peek().content().before()) items.pop();
        var parent = items.isEmpty() ? null : items.peek().content();
        if (content.startsWith(">")) return parent == null ? new LineIndent(true, true, false, null)
            : new LineIndent(false, true, false, parent);
        if (content.startsWith("```") || content.startsWith("~~~")) {
            fence = content.charAt(0); fenceLength = run(content, fence); fenceAnchor = parent;
            return parent == null ? new LineIndent(true, true, false, null) : new LineIndent(false, true, false, parent);
        }
        var marker = LIST.matcher(content);
        if (marker.matches() && !thematicBreak(content)) {
            if (parent == null && before >= 4) return new LineIndent(true, true, false, null);
            if (parent == null && after > 3 || parent != null && after < parent.after())
                throw new java.io.IOException("Target indentation changes Markdown list nesting on line " + (index + 1));
            if (marker.group(1).indexOf('\t') >= 0)
                throw new java.io.IOException("Markdown list marker contains a tab on line " + (index + 1));
            int width = marker.start(1) + marker.group(1).length();
            if (items.size() >= 128) return new LineIndent(true, true, false, null);
            if (items.isEmpty()) region = index;
            items.push(new Item(before, new IndentAnchor(before + width, after + width)));
            return new LineIndent(false, false, true, null,
                new IndentationRelation(IndentationRole.PREFIX, region, items.size() - 1, -1, -1, 0, true));
        }
        return parent == null ? new LineIndent(true, true, false, null) : new LineIndent(false, true, false, parent);
    }

    private static int run(String content, char character) {
        int count = 0;
        while (count < content.length() && content.charAt(count) == character) count++;
        return count;
    }

    private static boolean thematicBreak(String content) {
        char marker = content.charAt(0);
        if ("-*_".indexOf(marker) < 0) return false;
        int count = 0;
        for (int index = 0; index < content.length(); index++) {
            char character = content.charAt(index);
            if (character == marker) count++;
            else if (character != ' ' && character != '\t') return false;
        }
        return count >= 3;
    }
}
