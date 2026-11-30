package dev.tuink.tui.flow;

import dev.tuink.project.git.RepositoryLimits;
import java.util.HashSet;
import java.util.Set;

/** Application preferences, independent of repository config and network activity. */
public record GitPreferences(int refreshSeconds, int maximumEntries, int historyCommits, int diffKiB, int logKiB,
                             Set<String> autoStageRepositories) {
    public static GitPreferences defaults() { return new GitPreferences(30, 5000, 5000, 1024, 16); }
    public GitPreferences(int refreshSeconds, int maximumEntries, int historyCommits, int diffKiB, int logKiB) {
        this(refreshSeconds, maximumEntries, historyCommits, diffKiB, logKiB, Set.of());
    }
    public GitPreferences {
        choice(refreshSeconds, 0, 10, 30, 60, 120);
        choice(maximumEntries, 1000, 5000, 10000);
        choice(historyCommits, 1000, 2000, 5000);
        choice(diffKiB, 256, 512, 1024);
        choice(logKiB, 4, 16, 64);
        autoStageRepositories = Set.copyOf(autoStageRepositories);
    }
    private static void choice(int value, int... allowed) {
        for (int candidate : allowed) if (candidate == value) return;
        throw new IllegalArgumentException("Unsupported Git preference value");
    }
    public RepositoryLimits limits() { return new RepositoryLimits(maximumEntries, diffKiB * 1024, historyCommits); }
    public boolean autoStage(String repository) {
        return repository != null && autoStageRepositories.contains(repository);
    }
    public GitPreferences toggleAutoStage(String repository) {
        var repositories = new HashSet<>(autoStageRepositories);
        if (!repositories.remove(repository)) repositories.add(repository);
        return new GitPreferences(refreshSeconds, maximumEntries, historyCommits, diffKiB, logKiB, repositories);
    }
    public GitPreferences with(String key, int value) {
        return switch (key) {
            case "refresh" -> new GitPreferences(value, maximumEntries, historyCommits, diffKiB, logKiB, autoStageRepositories);
            case "entries" -> new GitPreferences(refreshSeconds, value, historyCommits, diffKiB, logKiB, autoStageRepositories);
            case "history" -> new GitPreferences(refreshSeconds, maximumEntries, value, diffKiB, logKiB, autoStageRepositories);
            case "diff" -> new GitPreferences(refreshSeconds, maximumEntries, historyCommits, value, logKiB, autoStageRepositories);
            case "log" -> new GitPreferences(refreshSeconds, maximumEntries, historyCommits, diffKiB, value, autoStageRepositories);
            default -> throw new IllegalArgumentException("Unknown Git preference");
        };
    }
}
