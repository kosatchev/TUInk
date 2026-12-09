package dev.tuink.tui;

import dev.tuink.core.SearchLineIndex;
import dev.tuink.core.SearchOperationContext;
import dev.tuink.core.TabSearch;
import dev.tuink.editor.document.DocumentSnapshot;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.document.ViewSnapshot;
import dev.tuink.editor.search.SearchOptions;
import java.util.ArrayList;
import java.util.List;

/** A single immutable capture for counting, marking tabs and navigating a mixed search. */
final class TabSearchScope {
    private final List<TabContent> contents;
    private final List<DocumentSnapshot> documents;
    private final List<Integer> indexes;
    private final String query;
    private final SearchOptions options;
    private final Coverage coverage;

    private enum Coverage {
        FIXED("fixed"), PARTIAL("partial"),
        WINDOW("partial · window", "window"), OLD_WINDOW("partial · old window", "old window");

        final String label, compact;

        Coverage(String label) { this(label, label); }

        Coverage(String label, String compact) {
            this.label = " · " + label;
            this.compact = " · " + compact;
        }

        static Coverage of(List<TabContent> contents) {
            Coverage result = FIXED;
            for (var content : contents) {
                if (content.window() == TabContent.Window.PREVIOUS) return OLD_WINDOW;
                if (content.window() == TabContent.Window.CURRENT) result = WINDOW;
                else if (result == FIXED && !content.complete()) result = PARTIAL;
            }
            return result;
        }
    }

    static boolean hasLogs(List<TerminalEditorApp.EditorTab> tabs) {
        for (var tab : tabs) if (tab.uiState().log != null) return true;
        return false;
    }

    TabSearchScope(List<TerminalEditorApp.EditorTab> tabs, String query, SearchOptions options) {
        this.query = query;
        this.options = options;
        contents = tabs.stream().map(TabContent::capture).toList();
        coverage = Coverage.of(contents);
        var available = new ArrayList<DocumentSnapshot>();
        var owners = new ArrayList<Integer>();
        for (int i = 0; i < contents.size(); i++) {
            var text = contents.get(i).snapshot();
            if (text == null) continue;
            available.add(text);
            owners.add(i);
        }
        documents = List.copyOf(available);
        indexes = List.copyOf(owners);
    }

    TabContent content(int tab) { return contents.get(tab); }
    List<DocumentSnapshot> snapshots() { return contents.stream().map(TabContent::snapshot).toList(); }
    boolean partial() { return coverage != Coverage.FIXED; }
    // A selected byte window and an unavailable live log can belong to different tabs.
    private boolean unavailable() { return documents.size() < contents.size(); }
    String label() { return unavailable() ? coverage.label + " · log unavailable" : coverage.label; }
    String compactLabel() {
        if (!unavailable()) return coverage.compact;
        return coverage == Coverage.PARTIAL ? " · log unavailable" : coverage.compact + " · error";
    }

    /** Growth preserves a fixed scope. Reopening, rotation and a new decoder retire it. */
    boolean matches(List<TerminalEditorApp.EditorTab> tabs, String query, SearchOptions options) {
        if (!this.query.equals(query) || !this.options.equals(options) || tabs.size() != contents.size()) return false;
        for (int i = 0; i < tabs.size(); i++) {
            var tab = tabs.get(i);
            var prior = contents.get(i);
            var text = prior.snapshot();
            if (tab.uiState().log == null) {
                if (prior.ranges() != null || !tab.documentId().equals(text.documentId())
                    || tab.tabSession().model().revision() != text.revision()) return false;
            } else {
                var current = TabContent.capture(tab);
                if (prior == current) continue;
                if (prior.window() != current.window() || prior.ranges() == null || text == null || current.snapshot() == null
                    || !text.documentId().equals(current.snapshot().documentId())
                    || !prior.ranges().sameDecoding(current.ranges())) return false;
            }
        }
        return true;
    }

    TabSearch.ViewMatch find(TabSearch.Navigator navigator, int active, ViewSnapshot view,
                             boolean next, SearchLineIndex lines, TextReadOperation read, SearchOperationContext work) {
        var match = navigator.findAcrossSnapshots(documents, indexes.indexOf(active), view, query, options, next,
            lines, read, work);
        return match == null ? null : new TabSearch.ViewMatch(indexes.get(match.tabIndex()), match.cursor(), match.anchor());
    }
}
