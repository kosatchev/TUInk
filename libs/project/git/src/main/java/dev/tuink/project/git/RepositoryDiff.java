package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** A read-only comparison surface, independent of whether its inputs are saved files or Git trees. */
public interface RepositoryDiff {
    RepositorySnapshot.Location location();
    GitPath path();
    String label();
    List<RepositoryComparison.Row> rows();
    List<Integer> hunks();
    boolean detailLimited();
    String notice();
    default RepositoryComparison.Source source() { return null; }

    record Text(List<RepositoryComparison.Row> rows, List<Integer> hunks, boolean detailLimited, String notice) {
        public Text { rows = List.copyOf(rows); hunks = List.copyOf(hunks); Objects.requireNonNull(notice); }
    }
}
