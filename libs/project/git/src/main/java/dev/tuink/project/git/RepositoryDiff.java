package dev.tuink.project.git;

import dev.tuink.editor.diff.TextComparison;

import java.util.List;

/** A read-only comparison surface, independent of whether its inputs are saved files or Git trees. */
public interface RepositoryDiff {
    RepositorySnapshot.Location location();
    GitPath path();
    String label();
    List<TextComparison.Row> rows();
    List<Integer> hunks();
    boolean detailLimited();
    String notice();
    default RepositoryComparison.Source source() { return null; }

}
