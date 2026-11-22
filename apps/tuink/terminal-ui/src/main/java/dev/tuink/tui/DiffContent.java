package dev.tuink.tui;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.project.git.RepositoryDiff;
import java.util.List;
import java.util.Objects;

/** Comparison presentation without repository identity: shared by Git and session checkpoints. */
record DiffContent(String label, List<TextComparison.Row> rows, List<Integer> hunks,
                   boolean detailLimited, String notice) {
    DiffContent {
        Objects.requireNonNull(label); rows = List.copyOf(rows); hunks = List.copyOf(hunks); Objects.requireNonNull(notice);
    }
    static DiffContent of(RepositoryDiff diff) {
        return new DiffContent(diff.label(), diff.rows(), diff.hunks(), diff.detailLimited(), diff.notice());
    }
    static DiffContent of(String label, TextComparison text) {
        return new DiffContent(label, text.rows(), text.hunks(), text.detailLimited(), text.notice());
    }
}
