package dev.tuink.language;

import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.language.*;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;

/** Bounded peer evidence for one format operation. Literal data never contributes. */
public final class IndentationAlignmentPlan {
    private static final int MAX_GROUPS = 4096, MAX_COLUMNS = 64;
    private record Key(IndentationAlignment.Kind kind, int group, int region, int depth) {}
    private static final class Group {
        final Map<Long, Integer> prefixes = new HashMap<>(), tokens = new HashMap<>();
        int count;
        long minimum = Long.MAX_VALUE;
        void add(Map<Long, Integer> counts, long value) throws IOException {
            if (value < 0) return;
            if (!counts.containsKey(value) && counts.size() >= MAX_COLUMNS) throw new IOException("Too many distinct alignment columns in one peer group");
            counts.merge(value, 1, Integer::sum);
        }
    }
    private final Map<Key, Group> groups = new HashMap<>();
    private static Key key(LanguageModule.LineIndent facts) {
        var hint = facts.alignment(); var relation = facts.relation();
        return hint == null ? null : new Key(hint.kind(), hint.group(), relation.region(), relation.depth());
    }

    public static IndentationAlignmentPlan prepare(LanguageModule module, int count, IndentationAnalyzer.Lines lines,
            int semanticTabs, int displayTabs, TextReadOperation operation) throws IOException {
        var result = new IndentationAlignmentPlan(); var scan = module.indentation();
        for (int row = 0; row < count; row++) {
            operation.checkCancelled(); var text = lines.read(row);
            if (text.length() > IndentationAnalyzer.SAMPLE_UNITS) throw new IOException("Alignment analysis limit on line " + (row + 1));
            int end = 0; long width = 0;
            while (end < text.length() && (text.charAt(end) == ' ' || text.charAt(end) == '\t')) {
                width += text.charAt(end++) == '\t' ? semanticTabs - width % semanticTabs : 1;
            }
            var facts = scan.read(text, end, width, width, row);
            if (facts.preserve() || !facts.hasCode() || !facts.relation().certain() || facts.alignment() == null) continue;
            var key = key(facts);
            if (!result.groups.containsKey(key) && result.groups.size() >= MAX_GROUPS)
                throw new IOException("Alignment peer-group limit on line " + (row + 1));
            var group = result.groups.computeIfAbsent(key, ignored -> new Group());
            group.count++; group.minimum = Math.min(group.minimum, width);
            group.add(group.prefixes, width);
            group.add(group.tokens, tokenColumn(text, facts.alignment().tokenUtf16(), displayTabs));
        }
        scan.finish(); return result;
    }

    public boolean repeatedPrefix(LanguageModule.LineIndent facts, long width) {
        var group = groups.get(key(facts));
        return group != null && group.prefixes.getOrDefault(width, 0) >= 2;
    }

    public boolean offset(LanguageModule.LineIndent facts, CharSequence text, long width, long base, int displayTabs) {
        if (width <= base) return width == base;
        var group = groups.get(key(facts));
        if (group == null || group.minimum > base) return false;
        if (facts.alignment().kind() == IndentationAlignment.Kind.BRANCH && repeatedPrefix(facts, width)) return true;
        return group.prefixes.size() > 1 && group.tokens.getOrDefault(tokenColumn(text, facts.alignment().tokenUtf16(), displayTabs), 0) >= 2;
    }

    public boolean outdentedBranch(LanguageModule.LineIndent facts, long width, long base, int step) {
        if (facts.alignment() == null || facts.alignment().kind() != IndentationAlignment.Kind.BRANCH || width != base - step) return false;
        var group = groups.get(key(facts));
        return group != null && group.count >= 2 && group.prefixes.size() == 1;
    }

    /** Unknown terminal widths cannot prove an alignment. */
    public static long tokenColumn(CharSequence text, int token, int tabs) {
        if (token < 0 || token > text.length()) return -1;
        long column = 0;
        for (int i = 0; i < token; i++) {
            char c = text.charAt(i);
            if (c >= 128 || Character.isISOControl(c) && c != '\t') return -1;
            column += c == '\t' ? tabs - column % tabs : 1;
        }
        return column;
    }
}
