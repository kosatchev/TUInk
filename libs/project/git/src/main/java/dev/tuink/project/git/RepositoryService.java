package dev.tuink.project.git;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Platform-free repository contract. Implementations own filesystem discovery and bounded process execution. */
public interface RepositoryService {
    Result status(String workingFolderUri, BooleanSupplier cancelled);

    default RepositoryComparison.Result compare(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        return new RepositoryComparison.Failure(Problem.COMMAND_FAILED, "Repository comparisons are unavailable");
    }
    /** Revalidate saved inputs before navigation; never consult an editor buffer here. */
    default boolean comparisonCurrent(RepositoryComparison.Snapshot snapshot, BooleanSupplier cancelled) { return false; }
    default RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, BooleanSupplier cancelled) {
        return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "Branch browsing is unavailable");
    }
    default RepositoryBranches.ComparisonResult compareBranches(RepositoryBranches.ComparisonRequest request, BooleanSupplier cancelled) {
        return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "Branch comparison is unavailable");
    }
    default RepositoryBranches.FileResult compareBranchFile(RepositoryBranches.FileRequest request, BooleanSupplier cancelled) {
        return new RepositoryBranches.Failure(Problem.COMMAND_FAILED, "Branch file comparison is unavailable");
    }
    default RepositoryHistory.PageResult history(RepositoryHistory.PageRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Repository history is unavailable");
    }
    default RepositoryHistory.FilesResult commitFiles(RepositoryHistory.CommitRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Commit files are unavailable");
    }
    default RepositoryHistory.DiffResult commitDiff(RepositoryHistory.FileRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Commit comparisons are unavailable");
    }
    default RepositoryHistory.VersionResult historicalFile(RepositoryHistory.VersionRequest request, BooleanSupplier cancelled) {
        return new RepositoryHistory.Failure(Problem.COMMAND_FAILED, "Historical files are unavailable");
    }
    default RepositoryFileHistory.PageResult fileHistory(RepositoryFileHistory.PageRequest request, BooleanSupplier cancelled) {
        return new RepositoryFileHistory.Failure(Problem.COMMAND_FAILED, "File history is unavailable");
    }
    default RepositoryFileHistory.DiffResult fileHistoryDiff(RepositoryFileHistory.CompareRequest request, BooleanSupplier cancelled) {
        return new RepositoryFileHistory.Failure(Problem.COMMAND_FAILED, "File history comparisons are unavailable");
    }
    default RepositoryFileHistory.ContentResult fileHistoryContent(RepositoryFileHistory.ContentRequest request, BooleanSupplier cancelled) {
        return new RepositoryFileHistory.Failure(Problem.COMMAND_FAILED, "File versions are unavailable");
    }
    default boolean fileHistoryCurrent(RepositoryFileHistory.EntryRequest request, BooleanSupplier cancelled) { return false; }

    default RepositoryDeletedFile.Result deletedFile(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        return new RepositoryDeletedFile.Failure(Problem.COMMAND_FAILED, "Deleted file versions are unavailable");
    }
    default RepositoryDeletedFile.Result restoreDeletedFile(RepositoryDeletedFile.Content content, BooleanSupplier cancelled) {
        return new RepositoryDeletedFile.Failure(Problem.COMMAND_FAILED, "Deleted file restoration is unavailable");
    }

    sealed interface Result permits Ready, NotRepository, Failure, Cancelled {}
    record Ready(RepositorySnapshot snapshot) implements Result { public Ready { Objects.requireNonNull(snapshot); } }
    record NotRepository() implements Result {}
    record Cancelled() implements Result {}
    enum Problem { MISSING_GIT, UNSUPPORTED_GIT, TIMEOUT, OUTPUT_LIMIT, ACCESS, COMMAND_FAILED, INVALID_RESPONSE, CONTEXT_CHANGED }
    record Failure(Problem problem, String message) implements Result {
        public Failure { Objects.requireNonNull(problem); Objects.requireNonNull(message); }
    }
}
