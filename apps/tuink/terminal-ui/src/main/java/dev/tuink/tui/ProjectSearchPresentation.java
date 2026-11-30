package dev.tuink.tui;

import dev.tuiframe.text.UiSymbols;
import dev.tuiframe.explorer.file.PathLabels;
import dev.tuiframe.text.TerminalPlainText;
import dev.tuiframe.widget.WidgetStyleRole;
import dev.tuiframe.widget.WidgetThemeKeys;
import dev.tuink.editor.search.SearchOptions;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.search.ProjectSearch;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.nio.file.Path;

/** Search-specific wording and states; independent of terminal geometry and worker execution. */
final class ProjectSearchPresentation {
    private ProjectSearchPresentation() {}
    enum State { EMPTY, READY, PENDING, RUNNING, COMPLETE, NO_MATCHES, STALE, STOPPED, LIMITED, PARTIAL, ERROR }
    record Status(State state, String title, String detail, WidgetStyleRole role) {}

    static String count(ProjectSearchPanel panel) {
        int matches = panel.matches(), files = panel.groups.size();
        return matches + (matches == 1 ? " match in " : " matches in ") + files + " " + panel.subject(files);
    }
    static Status status(ProjectSearchPanel p) {
        String error = p.inputError != null ? p.inputError : p.error;
        if (error != null) {
            boolean regex = error.startsWith("Invalid regular expression");
            return new Status(State.ERROR, regex ? "Invalid regular expression" : "Search failed", error, WidgetThemeKeys.NOTICE_ERROR);
        }
        if (p.running) return new Status(State.RUNNING, UiSymbols.label("Searching… ") + p.scanned + " " + p.subject(p.scanned), count(p), WidgetThemeKeys.NOTICE_INFO);
        if (p.pending) return new Status(State.PENDING, UiSymbols.label("Search pending…"), p.stale ? "Results need refreshing" : "", WidgetThemeKeys.NOTICE_INFO);
        if (p.finished != null && p.finished.outcome() == ProjectSearch.Outcome.CANCELLED)
            return new Status(State.STOPPED, "Search stopped", (p.stale ? UiSymbols.label("Outdated · ") : "") + count(p), WidgetThemeKeys.NOTICE_WARNING);
        if (p.stale) return new Status(State.STALE, UiSymbols.label("Outdated results · refresh"), count(p), WidgetThemeKeys.NOTICE_WARNING);
        if (p.query.isEmpty()) return new Status(State.EMPTY, p.notes() ? "Search titles and note bodies" : "Search this folder", "", WidgetThemeKeys.NOTICE_INFO);
        if (p.dirty || p.finished == null) return new Status(State.READY, "Press Enter or Search", "", WidgetThemeKeys.NOTICE_INFO);
        return switch (p.finished.outcome()) {
            case CANCELLED -> new Status(State.STOPPED, "Search stopped", count(p), WidgetThemeKeys.NOTICE_WARNING);
            case LIMIT -> new Status(State.LIMITED, "Result limit reached", count(p), WidgetThemeKeys.NOTICE_WARNING);
            case PARTIAL -> new Status(State.PARTIAL, "Some " + p.subject(2) + " were skipped", count(p), WidgetThemeKeys.NOTICE_WARNING);
            case FAILED -> new Status(State.ERROR, "Search failed", p.finished.reason(), WidgetThemeKeys.NOTICE_ERROR);
            case COMPLETE -> p.matches() == 0
                ? new Status(State.NO_MATCHES, "No matches", p.notes() ? "Try another query or scope" : "Try another query or filters", WidgetThemeKeys.NOTICE_INFO)
                : new Status(State.COMPLETE, count(p), "", WidgetThemeKeys.NOTICE_SUCCESS);
        };
    }
    static int activeFilters(ProjectSearchPanel p, Path root) {
        return (p.includes.isEmpty() ? 0 : 1) + (p.excludes.isEmpty() ? 0 : 1) + (p.respectIgnore ? 1 : 0)
            + (p.hidden ? 0 : 1) + (p.encoding == DocumentOpenMode.DETECT ? 0 : 1)
            + (p.scope != null && !p.scope.equals(root) ? 1 : 0);
    }
    static String modeHelp(SearchOptions.MatchMode mode) {
        return switch (mode) {
            case SUBSTRING -> "Strict: literal text";
            case WILDCARD -> "Wildcard: * any, ? one";
            case REGEX -> "Regex: Java expressions";
        };
    }
    static String hint(ProjectSearchPanel p, Path root) {
        var target = p.hoveredTarget != null ? p.hoveredTarget : p.focus.focused().orElse(null);
        if (target == null) return UiSymbols.label("Enter: search · Esc: editor");
        return switch (target) {
            case MODE -> modeHelp(p.mode);
            case MODE_STRICT, MODE_WILDCARD, MODE_REGEX -> modeHelp(ProjectSearchPanel.targetMode(target));
            case CASE -> "Aa: match letter case";
            case WORD -> "Word: match complete words";
            case FILTERS -> activeFilters(p, root) + (activeFilters(p, root) == 1 ? " active file filter" : " active file filters");
            case INCLUDES -> "Include: *.java, *.md";
            case EXCLUDES -> "Exclude: build/**, *.log";
            case IGNORE -> "Add files excluded by .gitignore";
            case HIDDEN -> "Add hidden files and folders";
            case ENCODING -> "Encoding used to read files";
            case FIND -> p.running || p.pending ? "Stop the current search" : p.stale ? "Refresh outdated results" : p.notes() ? "Search selected note areas" : "Search the working folder";
            case RESULTS -> UiSymbols.label("Enter: open · ←/→: fold");
            case ISSUES -> "Inspect skipped files";
            case ALL_FOLDER -> root == null ? "Choose a working folder" : "Search the entire folder";
            case QUERY -> modeHelp(p.mode);
            case SCOPE -> UiSymbols.label("Select note areas · Enter/Space: toggle · Esc: close");
        };
    }
    static String selectionStatus(ProjectSearchPanel p) {
        int index = p.listState.selectedIndex();
        if (index < 0 || index >= p.rows.size()) return "";
        var row = p.rows.get(index);
        var group = p.groups.get(row.group());
        if (group == null) return TerminalPlainText.singleLine(row.text());
        Path path = JvmDocumentStorage.pathOf(group.target.resource());
        String label = path == null ? group.target.label() : PathLabels.full(path);
        var match = row.match();
        return (match == null ? (p.notes() ? UiSymbols.label("Note · ") : UiSymbols.label("File · "))
            : match.range() instanceof ProjectSearch.LineRange line ? "Ln " + (line.line() + 1) + ", Col " + (match.start() + 1) + UiSymbols.label(" · ")
            : ((ProjectSearch.ProjectionRange) match.range()).kind() == ProjectSearch.ProjectionKind.TITLE ? UiSymbols.label("Title · ") : UiSymbols.label("Body · "))
            + TerminalPlainText.singleLine(label);
    }
    static String collapsedTitle(ProjectSearchPanel p) {
        if (p.error != null || p.inputError != null) return UiSymbols.label("Search · error");
        if (p.running || p.pending) return UiSymbols.label("Search · searching");
        if (p.finished != null && p.finished.outcome() == ProjectSearch.Outcome.CANCELLED) return UiSymbols.label("Search · stopped");
        if (p.stale) return UiSymbols.label("Search · outdated");
        if (p.finished != null) {
            if (p.finished.outcome() == ProjectSearch.Outcome.LIMIT) return UiSymbols.label("Search · limited");
            if (p.finished.outcome() == ProjectSearch.Outcome.PARTIAL) return UiSymbols.label("Search · incomplete");
            if (p.finished.outcome() == ProjectSearch.Outcome.FAILED) return UiSymbols.label("Search · error");
            if (!p.query.isEmpty() && p.matches() == 0) return UiSymbols.label("Search · no matches");
        }
        return "Search" + (p.matches() > 0 ? UiSymbols.label(" · ") + p.matches() + (p.matches() == 1 ? " match" : " matches") : "");
    }
}
