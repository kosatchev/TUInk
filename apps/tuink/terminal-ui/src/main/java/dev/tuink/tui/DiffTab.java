package dev.tuink.tui;

import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryDiff;
import java.net.URI;
import java.nio.file.Path;
import java.util.function.Consumer;

/** Immutable comparison using the common read-only Git surface. */
final class DiffTab extends GitTextTab {
    final RepositoryComparison.Snapshot snapshot;
    final RepositoryDiff subject;
    private final Consumer<DiffTab> reveal;
    DiffTab(RepositoryDiff subject, long repositoryGeneration, Consumer<String> copy, Consumer<DiffTab> reveal) {
        super(repositoryGeneration, copy); this.subject = subject;
        this.snapshot = subject instanceof RepositoryComparison.Snapshot saved ? saved : null; this.reveal = reveal;
        resetRows(subject.hunks().isEmpty() ? 0 : subject.hunks().getFirst() + 1);
    }
    @Override public String qualifier() { return "Diff · " + subject.label(); }
    @Override public Path captionPath() {
        return subject.source() != null ? Path.of(URI.create(subject.source().uri()))
            : subject.path().utf8().map(Path.of(URI.create(subject.location().workTree()))::resolve).orElse(null);
    }
    @Override int rowCount() { return subject.rows().size(); }
    @Override String rowLabel(int index) { return subject.rows().get(index).label(); }
    RepositoryComparison.Row selected() { return subject.rows().get(Math.max(0, Math.min(selectedIndex(), rowCount() - 1))); }
    @Override boolean canActivate() { return subject.source() != null; }
    @Override void activate(int index) { if (canActivate()) reveal.accept(this); }
    @Override PresentationCommands.RevealSource sourcePort() { return canActivate() ? () -> reveal.accept(this) : null; }
    @Override void nextHunk(boolean reverse) {
        var hunks = subject.hunks(); if (hunks.isEmpty()) return;
        int target = reverse ? hunks.getLast() : hunks.getFirst();
        if (reverse) { for (int i = hunks.size() - 1; i >= 0; i--) if (hunks.get(i) + 1 < selectedIndex()) { target = hunks.get(i); break; } }
        else for (int hunk : hunks) if (hunk + 1 > selectedIndex()) { target = hunk; break; }
        select(Math.min(rowCount() - 1, target + 1));
    }
    @Override String status() { return subject.label() + (contextCurrent ? " · saved data · " : " · repository context changed · ")
        + positionStatus() + (subject.source() == null ? " · saved revisions" : " · Enter Source")
        + " · Alt+↑/↓ change · Ctrl+F Find" + (subject.detailLimited() ? " · detail limited" : ""); }
}
