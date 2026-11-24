package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** The only publisher of checkout files: preserve displaced bytes and never replace a late arrival. */
final class GitFilePublication {
    private GitFilePublication() {}

    static ArrayList<GitPath> changedPaths(Map<GitPath, GitChangeState.FileIdentity> before,
                                           Map<GitPath, GitChangeState.FileIdentity> after) {
        var paths = new HashSet<>(before.keySet()); paths.addAll(after.keySet());
        var changed = new ArrayList<GitPath>();
        for (var path : paths) if (!Objects.equals(before.get(path), after.get(path))) changed.add(path);
        changed.sort(Comparator.comparingInt(GitFilePublication::depth).reversed().thenComparing(GitPath::label));
        return changed;
    }

    static void publish(GitReadContext read, Map<GitPath, GitChangeState.FileIdentity> before,
                        GitChangeState.FilesState result, Path displaced, Runnable attempted) throws IOException, InterruptedException {
        var after = result.identities();
        var changed = changedPaths(before, after);
        var directories = GitChangeDirectories.inspect(read, before, after);
        // Validate every destination before displacing anything, including paths absent at Review.
        for (var path : changed) if (!before.get(path).equals(GitChangeState.identity(GitWorkingFiles.path(read, path), read, Long.MAX_VALUE)))
            throw GitReadContext.changed("Working path changed before publication; files and recovery retained");
        int number = 0;
        for (var path : changed) {
            read.check(); Path target = GitWorkingFiles.path(read, path); var original = before.get(path);
            if (original.kind() != GitChangeState.Kind.ABSENT && original.kind() != GitChangeState.Kind.DIRECTORY) {
                if (!original.equals(GitChangeState.identity(target, read, Long.MAX_VALUE)))
                    throw GitReadContext.changed("Working path changed before displacement; recovery retained");
                Path saved = displaced.resolve(Integer.toString(number)); attempted.run();
                Files.move(target, saved, StandardCopyOption.ATOMIC_MOVE);
                if (Files.isRegularFile(saved, LinkOption.NOFOLLOW_LINKS)) GitChangeJournal.forceFile(saved);
                GitChangeJournal.forceDirectory(displaced); forceParents(read, target.getParent());
                if (!original.equals(GitChangeState.identity(saved, read, Long.MAX_VALUE)))
                    throw GitReadContext.changed("Concurrent file replacement preserved in the recovery journal");
            }
            number++;
        }
        for (Path directory : directories) { read.check(); attempted.run(); Files.delete(directory); forceParents(read, directory.getParent()); }
        changed.sort(Comparator.comparingInt(GitFilePublication::depth));
        for (var path : changed) {
            read.check(); var file = result.entries().get(path);
            if (file.identity().kind() == GitChangeState.Kind.ABSENT) continue;
            Path target = GitWorkingFiles.path(read, path);
            Files.createDirectories(target.getParent()); attempted.run();
            if (file.identity().kind() == GitChangeState.Kind.DIRECTORY) Files.createDirectories(target);
            else {
                Files.copy(file.artifact(), target, LinkOption.NOFOLLOW_LINKS, StandardCopyOption.COPY_ATTRIBUTES);
                if (file.identity().kind() == GitChangeState.Kind.FILE) GitChangeJournal.forceFile(target);
            }
            forceParents(read, target.getParent());
        }
    }

    private static int depth(GitPath path) { int depth = 0; for (byte b : path.bytes()) if (b == '/') depth++; return depth; }
    private static void forceParents(GitReadContext read, Path directory) throws IOException {
        for (Path path = directory; path != null && path.startsWith(read.root()); path = path.getParent()) GitChangeJournal.forceDirectory(path);
    }
}
