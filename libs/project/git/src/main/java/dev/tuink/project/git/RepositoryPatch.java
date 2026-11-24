package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Coordinates in a pinned comparison, never text copied from its rendered projection. */
public final class RepositoryPatch {
    private RepositoryPatch() {}
    public enum Action { STAGE, UNSTAGE, RESTORE }
    public record Validation(boolean applicable,String problem) { public Validation { Objects.requireNonNull(problem); } }
    public record Request(RepositoryComparison.Snapshot snapshot, List<Integer> rows, Action action,
                          boolean hunk) implements RepositoryWrite.Request {
        public Request {
            Objects.requireNonNull(snapshot); Objects.requireNonNull(action);
            rows = List.copyOf(rows);
            if (rows.isEmpty() || rows.size() > snapshot.rows().size()
                    || rows.stream().distinct().count() != rows.size()) throw new IllegalArgumentException("Invalid patch selection");
            for (int row : rows) if (row < 0 || row >= snapshot.rows().size()) throw new IllegalArgumentException("Invalid patch row");
        }
        public RepositorySnapshot.Location location() { return snapshot.request().location(); }
        public RepositorySnapshot.Head head() { return snapshot.request().head(); }
        public String label() { return (action == Action.STAGE ? "Stage " : action == Action.UNSTAGE ? "Unstage " : "Restore ")
            + (hunk ? "current hunk" : "selected lines"); }
        public String target() { return snapshot.request().entry().path().label(); }
        public int changes() { return (int) rows.stream().filter(i -> snapshot.rows().get(i).marker() == '+' || snapshot.rows().get(i).marker() == '-').count(); }
        public RepositoryStage.Request indexRequest() {
            return new RepositoryStage.Request(snapshot.request(), snapshot.version(),
                action == Action.UNSTAGE ? RepositoryStage.Action.UNSTAGE : RepositoryStage.Action.STAGE);
        }
    }
}
