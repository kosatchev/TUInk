package dev.tuink.core;

import dev.tuink.editor.language.IndentationSummary;
import dev.tuink.editor.language.LanguageModule;
import dev.tuink.language.LanguageModules;
import java.io.IOException;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.IntFunction;

/** Viewport facts and sparse scan checkpoints; neither cache retains document text. */
final class IndentationGuides {
    static final int MAX_SCAN_UNITS = 65_536, MAX_SCAN_LINES = 1024;
    private static final int MAX_FACTS = 1024, MAX_CHECKPOINTS = 64, CHECKPOINT_LINES = 256;
    private final TreeMap<Integer, IndentationSummary.Line> facts = new TreeMap<>();
    private final TreeMap<Integer, LanguageModule.IndentationScan> checkpoints = new TreeMap<>();
    private LanguageModule module;
    private LanguageModule.IndentationScan scan;
    private String name;
    private int tabs, next, blockedAt = Integer.MAX_VALUE;
    private long epoch = Long.MIN_VALUE, revision = -1;

    long revision() { return revision; }

    /** True means another bounded frame can continue towards this viewport. */
    boolean prepare(long epoch, long revision, int changed, String name, int tabs, int first, int end,
                    IntFunction<? extends CharSequence> lines) {
        if (module == null || this.epoch != epoch || this.tabs != tabs || !Objects.equals(this.name, name)
            || this.revision != revision && changed == 0) {
            module = LanguageModules.detect(name, lines.apply(0));
            scan = module.indentation(); next = 0; blockedAt = Integer.MAX_VALUE;
            facts.clear(); checkpoints.clear();
            this.epoch = epoch; this.tabs = tabs; this.name = name;
        } else if (this.revision != revision) {
            facts.tailMap(changed, true).clear();
            checkpoints.tailMap(changed, false).clear();
            if (blockedAt >= changed) blockedAt = Integer.MAX_VALUE;
            if (next > changed) restore(changed);
        }
        this.revision = revision;
        if (!module.indentationCapabilities().columns() || first >= end) return false;
        int last = end - 1;
        if (facts.containsKey(first) && facts.containsKey(last)) return false;
        if (first < next && !facts.containsKey(first)) restore(first);
        int units = MAX_SCAN_UNITS, count = MAX_SCAN_LINES;
        int semanticTabs = Math.max(1, module.tabColumns(tabs));
        while (next <= last && next < blockedAt && count-- > 0) {
            CharSequence line = lines.apply(next);
            if (line.length() > MAX_SCAN_UNITS) { blockedAt = next; break; }
            int cost = Math.max(1, line.length());
            if (cost > units) break;
            units -= cost;
            int prefix = 0, width = 0;
            while (prefix < line.length()) {
                char c = line.charAt(prefix);
                if (c == ' ') width++;
                else if (c == '\t') width += semanticTabs - width % semanticTabs;
                else break;
                prefix++;
            }
            try {
                var indent = scan.read(line, prefix, width, width, next);
                facts.put(next, new IndentationSummary.Line(next, width, prefix, indent));
            } catch (IOException unavailable) { blockedAt = next; break; }
            next++;
            if (next % CHECKPOINT_LINES == 0) {
                var copy = scan.copy();
                if (copy != null) checkpoints.put(next, copy);
                while (checkpoints.size() > MAX_CHECKPOINTS) checkpoints.pollFirstEntry();
            }
            while (facts.size() > MAX_FACTS) facts.pollFirstEntry();
        }
        return next <= last && next < blockedAt;
    }

    IndentationSummary.Line line(int row) { return facts.get(row); }

    private void restore(int row) {
        facts.clear();
        var checkpoint = checkpoints.floorEntry(row);
        scan = checkpoint == null ? module.indentation() : checkpoint.getValue().copy();
        next = checkpoint == null ? 0 : checkpoint.getKey();
        if (scan == null) { scan = module.indentation(); next = 0; }
    }
}
