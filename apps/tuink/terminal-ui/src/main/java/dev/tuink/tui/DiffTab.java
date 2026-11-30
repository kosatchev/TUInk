package dev.tuink.tui;

import dev.tuink.project.git.jvm.GitPaths;

import dev.tuiframe.text.UiSymbols;
import dev.tuink.editor.diff.TextComparison;

import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryDiff;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuiframe.geometry.Rect;
import dev.tuiframe.input.PointerEvent;
import dev.tuiframe.input.TuiInputEvent;
import dev.tuiframe.widget.WidgetStyleRole;
import java.net.URI;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Immutable comparison using the common read-only Git surface. */
final class DiffTab extends GitTextTab {
    final RepositoryComparison.Snapshot snapshot;
    final RepositoryDiff subject;
    dev.tuink.editor.document.ViewId historySource;
    private final Consumer<DiffTab> reveal;
    private final GitDiffFiles files;
    DiffTab(RepositoryDiff subject, long repositoryGeneration, Consumer<String> copy, Consumer<DiffTab> reveal) {
        super(repositoryGeneration, copy); this.subject = subject;
        this.snapshot = subject instanceof RepositoryComparison.Snapshot saved ? saved : null; this.reveal = reveal;
        files = subject instanceof RepositoryBranches.FileDiff branch ? GitDiffFiles.branches(branch.request().comparison())
            : subject instanceof RepositoryHistory.FileDiff commit ? GitDiffFiles.commit(commit.request().files()) : GitDiffFiles.single(subject);
        int first = files.initial(subject);
        files.onChanged(previous -> adoptDiffRows(files, previous)); resetRows(first);
    }
    @Override public String qualifier() { return UiSymbols.label("Diff · ") + GitDiffFiles.displayLabel(subject); }
    @Override public Path captionPath() {
        var input = files.input(selectedIndex());
        return input == null && subject.source() != null ? Path.of(URI.create(subject.source().uri()))
            : GitPaths.resolveIfSupported(Path.of(URI.create(subject.location().workTree())), input == null ? subject.path() : input.path()).orElse(null);
    }
    @Override GitDiffFiles diffFiles() { return files; }
    @Override int rowCount() { return files.size(); }
    @Override String rowLabel(int index) { return files.text(index); }
    @Override WidgetStyleRole rowStyle(int index) { return files.row(index).style(); }
    @Override boolean selectableRow(int index) { return files.selectable(index); }
    @Override java.util.List<DecorationCell> rowDecorations(int index) { return files.decorations(index); }
    @Override void prepareWidth(int width) { files.width(width); }
    @Override String copyAll() { return files.copyAll(); }
    TextComparison.Row selected() {
        var row = files.selectedContent(selectedIndex()); return row == null ? new TextComparison.Row('h', -1, -1, -1, "") : row;
    }
    @Override boolean canActivate() { return true; }
    @Override boolean doubleClickActivates() { return true; }
    @Override boolean singleClickActivates(int index, PointerEvent event, Rect content) {
        return files.row(index).kind() == GitDiffFiles.Kind.FILE && event.column() >= content.x() && event.column() < content.x() + 2;
    }
    @Override void activate(int index) {
        if (files.row(index).kind() == GitDiffFiles.Kind.FILE) files.toggle(index, contextCurrent);
        else if (subject.source() != null && files.content(index) != null) reveal.accept(this);
    }
    @Override PresentationCommands.RevealSource sourcePort() { return subject.source() != null ? () -> reveal.accept(this) : null; }
    @Override boolean extraInput(TuiInputEvent event) { return diffInput(event); }
    @Override boolean escape() { return clearTextSelection() || files.collapse(selectedIndex()); }
    @Override void nextHunk(boolean reverse) { diffHunk(reverse); }
    private boolean bufferComparison() { return subject instanceof dev.tuink.project.git.RepositoryFileHistory.Diff history
        && history.request().mode() == dev.tuink.project.git.RepositoryFileHistory.CompareMode.CURRENT; }
    @Override String status() { return GitDiffFiles.displayLabel(subject) + (contextCurrent ? bufferComparison() ? UiSymbols.label(" · captured buffer · ") : UiSymbols.label(" · saved data · ") : UiSymbols.label(" · repository context changed · "))
        + positionStatus() + (subject.source() == null ? bufferComparison() ? UiSymbols.label(" · captured text") : UiSymbols.label(" · saved revisions") : UiSymbols.label(" · Enter Source"))
        + UiSymbols.label(" · ") + files.status(selectedIndex()) + UiSymbols.label(" · Shift+arrows select · Ctrl+C copy · Ctrl+F Find") + (subject.detailLimited() ? UiSymbols.label(" · detail limited") : ""); }
}
