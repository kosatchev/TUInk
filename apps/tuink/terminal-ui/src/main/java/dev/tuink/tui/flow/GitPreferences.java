package dev.tuink.tui.flow;

import dev.tuink.project.git.RepositoryLimits;

/** Application preferences, independent of repository config and network activity. */
public record GitPreferences(int refreshSeconds, int maximumEntries, int historyCommits, int diffKiB, int logKiB) {
    public static GitPreferences defaults() { return new GitPreferences(30, 5000, 5000, 1024, 16); }
    public GitPreferences {
        choice(refreshSeconds, 0, 10, 30, 60, 120);
        choice(maximumEntries, 1000, 5000, 10000);
        choice(historyCommits, 1000, 2000, 5000);
        choice(diffKiB, 256, 512, 1024);
        choice(logKiB, 4, 16, 64);
    }
    private static void choice(int value, int... allowed) {
        for (int candidate : allowed) if (candidate == value) return;
        throw new IllegalArgumentException("Unsupported Git preference value");
    }
    public RepositoryLimits limits() { return new RepositoryLimits(maximumEntries, diffKiB * 1024, historyCommits); }
    public GitPreferences with(String key, int value) {
        return switch (key) {
            case "refresh" -> new GitPreferences(value, maximumEntries, historyCommits, diffKiB, logKiB);
            case "entries" -> new GitPreferences(refreshSeconds, value, historyCommits, diffKiB, logKiB);
            case "history" -> new GitPreferences(refreshSeconds, maximumEntries, value, diffKiB, logKiB);
            case "diff" -> new GitPreferences(refreshSeconds, maximumEntries, historyCommits, value, logKiB);
            case "log" -> new GitPreferences(refreshSeconds, maximumEntries, historyCommits, diffKiB, value);
            default -> throw new IllegalArgumentException("Unknown Git preference");
        };
    }
}
