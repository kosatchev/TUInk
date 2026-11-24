package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Bounded local capability probe; never fetches, changes config or starts authentication. */
public final class RepositoryCapabilities {
    private RepositoryCapabilities() {}
    public record Snapshot(String version, boolean supported, List<String> extensions, List<String> operations, List<String> limitations) {
        public Snapshot {
            Objects.requireNonNull(version);
            extensions = List.copyOf(extensions); operations = List.copyOf(operations); limitations = List.copyOf(limitations);
        }
    }
    public sealed interface Result permits Ready, Failure, Cancelled {}
    public record Ready(Snapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    public record Failure(RepositoryService.Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements Result {}
}
