package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** A pinned last saved version of a missing working file. Restoration never changes the index. */
public final class RepositoryDeletedFile {
    private RepositoryDeletedFile() {}
    public enum Source { INDEX("Index"), HEAD("HEAD");
        private final String label;
        Source(String label) { this.label = label; }
        public String label() { return label; }
    }
    public record Content(RepositoryComparison.Request request, RepositoryComparison.Version version,
                          Source source, String objectId, String mode, List<String> lines, String notice) {
        public Content {
            Objects.requireNonNull(request); Objects.requireNonNull(version); Objects.requireNonNull(source);
            Objects.requireNonNull(objectId); Objects.requireNonNull(mode); Objects.requireNonNull(notice);
            lines = List.copyOf(lines);
        }
    }
    public sealed interface Result permits Ready, Restored, Failure, Cancelled {}
    public record Ready(Content content) implements Result { public Ready { Objects.requireNonNull(content); } }
    public record Restored(String uri) implements Result { public Restored { Objects.requireNonNull(uri); } }
    public record Failure(RepositoryService.Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
    public record Cancelled() implements Result {}
}
