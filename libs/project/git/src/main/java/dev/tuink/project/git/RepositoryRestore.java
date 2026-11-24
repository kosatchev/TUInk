package dev.tuink.project.git;

import java.util.Objects;

/** Explicit replacement of a working file, preserving the index. */
public final class RepositoryRestore {
    private RepositoryRestore() {}
    public enum Source { INDEX, HEAD, COMMIT }
    public record Request(RepositoryComparison.Request comparison, RepositoryComparison.Version version,
                          Source source, String objectId, String mode) implements RepositoryWrite.Request {
        public Request { Objects.requireNonNull(comparison); Objects.requireNonNull(version); Objects.requireNonNull(source);
            Objects.requireNonNull(objectId); Objects.requireNonNull(mode); }
        public RepositorySnapshot.Location location() { return comparison.location(); }
        public RepositorySnapshot.Head head() { return comparison.head(); }
        public String label() { return "Restore working file"; }
        public String target() { return comparison.entry().path().label(); }
    }
    public sealed interface Preparation permits Ready, Failure {}
    public record Ready(Request request) implements Preparation {}
    public sealed interface ContentResult permits Content, Failure {}
    public record Content(byte[] bytes) implements ContentResult { public Content { bytes=bytes.clone(); } @Override public byte[] bytes(){return bytes.clone();} }
    public record Failure(RepositoryService.Problem problem, String message) implements Preparation, ContentResult {}
}
