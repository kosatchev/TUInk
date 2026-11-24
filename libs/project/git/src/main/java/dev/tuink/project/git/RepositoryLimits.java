package dev.tuink.project.git;

/** Per-query budgets; changing them never mutates an in-flight read. */
public record RepositoryLimits(int entries, int diffBytes, int historyCommits) {
    public static RepositoryLimits defaults() { return new RepositoryLimits(5000, 1024 * 1024, RepositoryHistory.MAX_COMMITS); }
    public RepositoryLimits {
        if (entries < 1 || entries > 10000 || diffBytes < 1 || diffBytes > 1024 * 1024
                || historyCommits < 1 || historyCommits > RepositoryHistory.MAX_COMMITS)
            throw new IllegalArgumentException("Unsupported Git read limits");
    }
}
