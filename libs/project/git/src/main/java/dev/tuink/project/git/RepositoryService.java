package dev.tuink.project.git;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Platform-free read contract. Implementations own filesystem discovery and bounded process execution. */
public interface RepositoryService {
    Result status(String workingFolderUri, BooleanSupplier cancelled);

    default RepositoryComparison.Result compare(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        return new RepositoryComparison.Failure(Problem.COMMAND_FAILED, "Repository comparisons are unavailable");
    }
    /** Revalidate saved inputs before navigation; never consult an editor buffer here. */
    default boolean comparisonCurrent(RepositoryComparison.Snapshot snapshot, BooleanSupplier cancelled) { return false; }

    sealed interface Result permits Ready, NotRepository, Failure, Cancelled {}
    record Ready(RepositorySnapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    record NotRepository() implements Result {}
    record Cancelled() implements Result {}
    enum Problem { MISSING_GIT, UNSUPPORTED_GIT, TIMEOUT, OUTPUT_LIMIT, ACCESS, COMMAND_FAILED, INVALID_RESPONSE, CONTEXT_CHANGED }
    record Failure(Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
}
