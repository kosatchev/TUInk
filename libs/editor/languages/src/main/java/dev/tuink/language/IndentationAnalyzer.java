package dev.tuink.language;

import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.language.*;
import dev.tuink.editor.language.IndentationSummary.*;
import java.io.IOException;
import java.util.*;

/** Shared structural evidence and robust style scoring; retained memory is independent of document size. */
public final class IndentationAnalyzer {
    public static final int SAMPLE_LINES = 256;
    public static final int SAMPLE_UNITS = 65_536;
    private static final int MAX_REGIONS = 256;
    private static final java.util.regex.Pattern GRAPHEME = java.util.regex.Pattern.compile("\\X");
    @FunctionalInterface public interface Lines { CharSequence read(int line) throws IOException; }
    private static final class Votes {
        final long[] scores = new long[33];
        final int[] strong = new int[33];
        int previousDepth = -1, previousWidth;
        void add(int width, IndentationRelation relation, Integer ownerWidth) {
            if (width > 0) for (int step = 1; step <= 32; step++) if (width % step == 0) scores[step]++;
            boolean parent = relation.certain() && ownerWidth != null && relation.ownerDepth() >= 0;
            if (parent) {
                int levels = relation.depth() - relation.ownerDepth(), delta = width - ownerWidth;
                if (levels > 0 && delta > 0 && delta % levels == 0) strong(delta / levels, 30);
                if (relation.depth() > 0 && width > 0 && width % relation.depth() == 0) {
                    int absolute = width / relation.depth();
                    if (absolute <= 32 && ownerWidth == relation.ownerDepth() * absolute) scores[absolute] += 12;
                }
            } else if (relation.certain() && relation.depth() > 0 && width > 0 && width % relation.depth() == 0)
                strong(width / relation.depth(), 12);
            if (!relation.certain()) {
                int delta = Math.abs(width - previousWidth);
                if (delta > 0 && delta <= 32) scores[delta] += 4;
            }
            if (!parent && relation.certain() && previousDepth >= 0 && relation.depth() != previousDepth) {
                int levels = relation.depth() - previousDepth, delta = width - previousWidth;
                if (levels != 0 && delta / levels > 0 && delta % levels == 0) strong(delta / levels, 18);
            }
            previousDepth = relation.certain() ? relation.depth() : -1;
            previousWidth = width;
        }
        void strong(int step, int weight) { if (step > 0 && step <= 32) { scores[step] += weight; strong[step]++; } }
        int best() {
            int best = 0;
            for (int i = 1; i <= 32; i++) if (scores[i] > 0 && (best == 0 || scores[i] > scores[best]
                || scores[i] == scores[best] && strong[i] > strong[best])) best = i;
            return best;
        }
        boolean clear(int best) {
            if (best == 0 || strong[best] == 0) return false;
            long runner = 0;
            for (int i = 1; i <= 32; i++) if (i != best) runner = Math.max(runner, scores[i]);
            return scores[best] >= runner + Math.max(4, scores[best] / 5);
        }
    }

    private record TableObservation(int width, long token) {}
    private static final class TableVotes {
        final IndentationRelation relation;
        final Integer ownerWidth;
        final Map<TableObservation, Integer> rows = new LinkedHashMap<>();
        final Map<Long, Integer> tokens = new HashMap<>();
        int minimum = Integer.MAX_VALUE;
        TableVotes(IndentationRelation relation, Integer ownerWidth) { this.relation = relation; this.ownerWidth = ownerWidth; }
        boolean add(int width, long token) {
            var observation = new TableObservation(width, token);
            if (!rows.containsKey(observation) && rows.size() >= 64) return false;
            rows.merge(observation, 1, Integer::sum); tokens.merge(token, 1, Integer::sum); minimum = Math.min(minimum, width); return true;
        }
        void contribute(Votes votes, TextReadOperation operation) throws IOException {
            votes.previousDepth = -1;
            for (var entry : rows.entrySet()) {
                var row = entry.getKey();
                int width = row.token() >= 0 && tokens.get(row.token()) >= 2 ? minimum : row.width();
                for (int count = entry.getValue(); count > 0; count--) {
                    if ((count & 4095) == 0) operation.checkCancelled();
                    votes.add(width, relation, ownerWidth);
                }
            }
            votes.previousDepth = -1;
        }
    }

    private IndentationAnalyzer() {}
    public static IndentationSummary sample(LanguageModule module, int count, Lines lines, int tabWidth,
                                             TextReadOperation operation) throws IOException {
        return analyze(module, count, lines, tabWidth, operation, SAMPLE_LINES, SAMPLE_UNITS);
    }
    public static IndentationSummary complete(LanguageModule module, int count, Lines lines, int tabWidth,
                                               TextReadOperation operation) throws IOException {
        return analyze(module, count, lines, tabWidth, operation, Integer.MAX_VALUE, Long.MAX_VALUE);
    }
    private static IndentationSummary analyze(LanguageModule module, int count, Lines source, int tabWidth,
                                               TextReadOperation operation, int lineLimit, long unitLimit) throws IOException {
        var layout = module.indentation();
        var global = new Votes();
        var regions = new LinkedHashMap<Integer, Votes>();
        var retained = new ArrayList<Line>();
        var prefixWidths = new LinkedHashMap<Integer, Integer>();
        var tables = new LinkedHashMap<Integer, TableVotes>();
        int tabs = 0, spaces = 0, malformed = 0, visited = 0;
        long consumed = 0;
        boolean limited = false;
        String explanation = "";
        int semanticTabs = Math.max(1, module.tabColumns(Math.max(1, tabWidth)));
        for (int row = 0; row < count && row < lineLimit; row++) {
            operation.checkCancelled();
            CharSequence text = source.read(row);
            if (text.length() > SAMPLE_UNITS || text.length() + 1L > unitLimit - consumed) { limited = true; break; }
            consumed += text.length() + 1L;
            int prefix = 0, width = 0;
            boolean hasTab = false, spaceBeforeTab = false, sawSpace = false;
            while (prefix < text.length()) {
                char c = text.charAt(prefix);
                if (c == '\t') { hasTab = true; spaceBeforeTab |= sawSpace; width += semanticTabs - width % semanticTabs; }
                else if (c == ' ') { sawSpace = true; width++; }
                else break;
                prefix++;
            }
            if (prefix > 0 && prefix < text.length() && text.charAt(prefix - 1) == ' '
                && GRAPHEME.matcher(text.subSequence(prefix - 1, prefix + Character.charCount(Character.codePointAt(text, prefix)))).matches()) {
                prefix--; width--;
            }
            LanguageModule.LineIndent indent;
            try { indent = layout.read(text, prefix, width, width, row); }
            catch (IOException problem) { limited = true; explanation = problem.getMessage(); break; }
            visited++;
            prefixWidths.put(row, width);
            if (prefixWidths.size() > SAMPLE_LINES) prefixWidths.remove(prefixWidths.keySet().iterator().next());
            if (retained.size() < SAMPLE_LINES) retained.add(new Line(row, width, prefix, indent));
            var relation = indent.relation();
            if (indent.preserve() || !indent.hasCode() || relation.role() == IndentationRole.ANCHOR
                || relation.role() == IndentationRole.DATA) continue;
            if (prefix > 0) {
                if (spaceBeforeTab) malformed++;
                else if (hasTab) tabs++;
                else spaces++;
            }
            int region = relation.region();
            if (!regions.containsKey(region) && regions.size() >= MAX_REGIONS) { limited = true; continue; }
            var votes = regions.computeIfAbsent(region, ignored -> new Votes());
            if (relation.role() == IndentationRole.OFFSET) {
                // An aligned label does not prove a step, but separates adjacent code from its outer block.
                votes.previousDepth = -1;
                votes.previousWidth = width;
            } else if (relation.role() == IndentationRole.BLOCK || relation.role() == IndentationRole.PREFIX) {
                Integer ownerWidth = prefixWidths.get(relation.ownerLine());
                if (ownerWidth == null && relation.ownerLine() >= 0 && relation.ownerLine() < row && relation.ownerDepth() >= 0) {
                    ownerWidth = prefixWidth(source.read(relation.ownerLine()), semanticTabs);
                    prefixWidths.put(relation.ownerLine(), ownerWidth);
                    if (prefixWidths.size() > SAMPLE_LINES) prefixWidths.remove(prefixWidths.keySet().iterator().next());
                }
                if (indent.alignment() != null && indent.alignment().kind() == IndentationAlignment.Kind.TABLE) {
                    int group = indent.alignment().group();
                    if (!tables.containsKey(group) && tables.size() >= 4096) { limited = true; continue; }
                    final Integer owner = ownerWidth;
                    var table = tables.computeIfAbsent(group, ignored -> new TableVotes(relation, owner));
                    if (!table.add(width, IndentationAlignmentPlan.tokenColumn(text, indent.alignment().tokenUtf16(), Math.max(1, tabWidth)))) limited = true;
                    votes.previousDepth = -1; votes.previousWidth = width;
                } else votes.add(width, relation, ownerWidth);
            }
        }
        for (var table : tables.values()) table.contribute(regions.get(table.relation.region()), operation);
        var regionSteps = new LinkedHashMap<Integer, Integer>();
        var observed = new TreeSet<Integer>();
        for (var entry : regions.entrySet()) {
            Votes votes = entry.getValue();
            for (int i = 1; i <= 32; i++) { global.scores[i] += votes.scores[i]; global.strong[i] += votes.strong[i]; }
            int step = votes.best();
            if (votes.clear(step)) { regionSteps.put(entry.getKey(), step); observed.add(step); }
        }
        int step = global.best();
        Style style = malformed > 0 || tabs > 0 && spaces > 0 ? Style.MIXED : tabs > 0 ? Style.TABS : spaces > 0 ? Style.SPACES : Style.NONE;
        Confidence confidence = global.clear(step) ? Confidence.HIGH : step > 0 ? Confidence.LOW : Confidence.NONE;
        boolean mixed = observed.size() > 1;
        limited |= visited < count;
        if (limited && visited == 0) style = Style.UNKNOWN;
        if (explanation.isEmpty()) explanation = mixed ? "Different structural steps in document regions: " + observed
            : confidence == Confidence.HIGH ? "Repeated structural indentation evidence"
            : step > 0 ? "Insufficient structural evidence to establish an indentation step" : "No structural indentation evidence";
        return new IndentationSummary(style, tabs > spaces ? Style.TABS : Style.SPACES, step, confidence, limited, mixed, explanation, retained, regionSteps);
    }

    private static int prefixWidth(CharSequence text, int tabs) {
        int prefix = 0, width = 0;
        while (prefix < text.length()) {
            char c = text.charAt(prefix);
            if (c == '\t') width += tabs - width % tabs;
            else if (c == ' ') width++;
            else break;
            prefix++;
        }
        if (prefix > 0 && prefix < text.length() && text.charAt(prefix - 1) == ' '
            && GRAPHEME.matcher(text.subSequence(prefix - 1, prefix + Character.charCount(Character.codePointAt(text, prefix)))).matches()) width--;
        return width;
    }
}
