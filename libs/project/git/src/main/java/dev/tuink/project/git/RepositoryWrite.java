package dev.tuink.project.git;

import java.util.List;
import java.util.Objects;

/** Shared, platform-free identity and receipt for repository mutations. */
public final class RepositoryWrite {
    private RepositoryWrite() {}
    /** Owned preparation is opaque to the UI; abandon it when a reviewed draft is discarded. */
    public interface Preparation extends AutoCloseable {
        String id();
        default String notice() { return ""; }
        @Override void close();
    }
    public interface Request extends AutoCloseable {
        RepositorySnapshot.Location location();
        RepositorySnapshot.Head head();
        String label();
        String target();
        default Preparation preparation() { return null; }
        @Override default void close() { if (preparation() != null) preparation().close(); }
    }
    public record Item(String target, RepositoryStage.Outcome outcome, String message) {
        public Item { Objects.requireNonNull(target); Objects.requireNonNull(outcome); Objects.requireNonNull(message); }
    }
    public record Result(RepositoryStage.Outcome outcome, RepositorySnapshot snapshot, String token,
            String message, String objectId, boolean stopped, boolean succeeded, List<Item> items) {
        public Result {
            Objects.requireNonNull(outcome); Objects.requireNonNull(token); Objects.requireNonNull(message);
            Objects.requireNonNull(objectId); items = List.copyOf(items);
        }
        public static Result unknown(String message) {
            return new Result(RepositoryStage.Outcome.UNKNOWN, null, "", message, "", false, false, List.of());
        }
    }
}
