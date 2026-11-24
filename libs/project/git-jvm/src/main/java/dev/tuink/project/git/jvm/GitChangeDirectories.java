package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Admit complete directory replacements before publication; remove only empty directories afterwards. */
final class GitChangeDirectories {
    private GitChangeDirectories() {}

    static List<Path> inspect(GitReadContext read, GitPreparedChange prepared) throws IOException, InterruptedException {
        return inspect(read, prepared.before.files(), prepared.expected.files());
    }

    static List<Path> inspect(GitReadContext read, Map<GitPath, GitChangeState.FileIdentity> original,
                              Map<GitPath, GitChangeState.FileIdentity> expected) throws IOException, InterruptedException {
        var displaced = new HashMap<Path, GitChangeState.FileIdentity>();
        var roots = new ArrayList<Path>();
        for (var path : GitFilePublication.changedPaths(original, expected)) {
            var before = original.get(path);
            Path target = GitWorkingFiles.path(read, path);
            if (before.kind() == GitChangeState.Kind.DIRECTORY) {
                if (expected.get(path).kind() != GitChangeState.Kind.DIRECTORY) roots.add(target);
            } else if (before.kind() != GitChangeState.Kind.ABSENT) displaced.put(target, before);
        }
        roots.sort(Comparator.comparingInt(Path::getNameCount));
        var directories = new HashSet<Path>();
        int count = 0;
        for (Path root : roots) {
            if (directories.contains(root)) continue;
            try (var walk = Files.walk(root)) {
                var iterator = walk.iterator();
                while (iterator.hasNext()) {
                    read.check();
                    Path path = iterator.next();
                    if (++count > GitChangeState.MAX_PATHS)
                        throw GitReadContext.invalid("Prepared directory replacement exceeds 10000 entries");
                    if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
                        if (!Files.isWritable(path.getParent()))
                            throw GitReadContext.invalid("Directory parent is not writable; publication refused before changing refs");
                        if (!Files.getFileStore(path).equals(Files.getFileStore(path.getParent())))
                            throw GitReadContext.invalid("A mount point cannot be removed safely; use native Git");
                        directories.add(path);
                    } else {
                        var identity = displaced.get(path);
                        if (identity == null || !identity.equals(GitChangeState.identity(path, read, Long.MAX_VALUE)))
                            throw GitReadContext.changed("Unreviewed data obstructs a prepared directory replacement; Review again");
                    }
                }
            }
        }
        var result = new ArrayList<>(directories);
        result.sort(Comparator.comparingInt(Path::getNameCount).reversed());
        return List.copyOf(result);
    }
}
