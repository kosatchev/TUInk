package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.core.SearchException;
import dev.tuink.core.SearchMatcher;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.editor.search.SearchOptions;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

/** Raw file/side Find and file-name navigation. Gutters and auxiliary chrome are excluded. */
final class GitTextSearch {
    static final int MAX_MATCHES = 10_000;
    record Hit(GitTextContent content, int line, int start, int end, int row) {}
    private final GitTextTab owner;
    private final long workLimit;
    private String query = "", failure = "";
    private SearchOptions options;
    private long epoch = -1;
    private List<Hit> hits = List.of();
    private final Map<GitTextContent, Map<Integer, List<Hit>>> byLine = new IdentityHashMap<>();
    private int active = -1;
    private boolean limited;
    GitTextSearch(GitTextTab owner) { this(owner, SearchPresentation.INTERACTIVE_SEARCH_WORK_LIMIT); }
    GitTextSearch(GitTextTab owner, long workLimit) { this.owner = owner; this.workLimit = workLimit; }
    List<Hit> hits() { return hits; }
    Hit active() { return active < 0 ? null : hits.get(active); }
    void clearActive() { active = -1; }
    void invalidate() { epoch = -1; hits = List.of(); byLine.clear(); active = -1; }
    void update(SearchOptions next) {
        String value = owner.query.text();
        if (epoch == owner.epoch() && value.equals(query) && next.equals(options)) return;
        epoch = owner.epoch(); query = value; options = next;
        hits = List.of(); byLine.clear(); active = -1; limited = false; failure = "";
        if (value.isEmpty()) return;
        try {
            var context = SearchOperationContext.bounded(workLimit);
            var matcher = SearchMatcher.compile(value, next, context);
            var found = new ArrayList<Hit>();
            scan: for (int row = 0; row < owner.rowCount(); row++) {
                if (owner.listSearchRow(row)) {
                    for (var match : matcher.findAll(owner.searchRow(row), MAX_MATCHES + 1 - found.size(), context)) {
                        if (found.size() == MAX_MATCHES) { limited = true; break scan; }
                        found.add(new Hit(null, -1, match.startUtf16(), match.endUtf16(), row));
                    }
                    continue;
                }
                GitTextContent previous = null;
                for (int side = 0; side < 2; side++) {
                    var content = owner.textContent(row, side == 0);
                    if (content == null || content == previous) continue;
                    previous = content;
                    int line = owner.textLine(content, row);
                    for (var match : matcher.findAll(content.text(line), MAX_MATCHES + 1 - found.size(), context)) {
                        if (found.size() == MAX_MATCHES) { limited = true; break scan; }
                        found.add(new Hit(content, line, match.startUtf16(), match.endUtf16(), row));
                    }
                }
            }
            hits = List.copyOf(found);
            for (var hit : hits) if (hit.content() != null) byLine.computeIfAbsent(hit.content(), ignored -> new HashMap<>())
                .computeIfAbsent(hit.line(), ignored -> new ArrayList<>()).add(hit);
        } catch (SearchException error) { hits = List.of(); byLine.clear(); failure = error.summary() + ": " + error.getMessage(); }
    }
    Hit next(boolean backward, int row, GitTextSelection selection) {
        if (hits.isEmpty()) return null;
        if (active >= 0) active = Math.floorMod(active + (backward ? -1 : 1), hits.size());
        else {
            active = backward ? hits.size() - 1 : 0;
            for (int n = 0; n < hits.size(); n++) {
                int index = backward ? hits.size() - 1 - n : n;
                var hit = hits.get(index);
                int compare = Integer.compare(hit.row(), row);
                if (compare == 0 && selection != null && selection.valid()) {
                    if (hit.content() == selection.content) compare = Integer.compare(hit.start(), selection.caret.offset());
                    else if (hit.content() != null && hit.content().parallel && selection.content.parallel)
                        compare = Boolean.compare(!hit.content().before, !selection.content.before);
                }
                if (backward ? compare < 0 : compare >= 0) { active = index; break; }
            }
        }
        return active();
    }
    Hit intersecting(GitTextContent content, int line, int start, int end) {
        var lines = byLine.get(content); if (lines == null) return null;
        var values = lines.get(line); if (values == null) return null;
        int low = 0, high = values.size();
        while (low < high) {
            int middle = (low + high) >>> 1;
            if (values.get(middle).end() <= start && values.get(middle).start() != values.get(middle).end()) low = middle + 1;
            else high = middle;
        }
        if (low == values.size()) return null;
        var hit = values.get(low);
        return hit.start() < end && (hit.end() > start || hit.start() == start) ? hit : null;
    }
    String status() {
        if (query.isEmpty()) return "";
        if (!failure.isEmpty()) return failure;
        return (active < 0 ? "" : active + 1 + "/") + hits.size() + (limited ? "+" : "")
            + " matches" + (owner.diffFiles() == null ? "" : UiSymbols.label(" · file names + expanded Diff text"));
    }
}
