package dev.tuink.workbench.jvm.git;

import dev.tuink.project.git.*;
import dev.tuink.project.git.jvm.GitPaths;
import java.net.URI;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Saved working files affected by an operation; display labels never identify a document. */
public record GitDocumentImpact(boolean changesFiles, Path root, Scope scope) {
    public sealed interface Scope {
        boolean contains(Path path);
    }
    private record Worktree() implements Scope {
        public boolean contains(Path path) { return true; }
    }
    private record Files(Set<Path> paths) implements Scope {
        public boolean contains(Path path) { return paths.contains(path); }
    }
    private record Directory(Path root) implements Scope {
        public boolean contains(Path path) { return path.startsWith(root); }
    }

    public static GitDocumentImpact of(RepositoryWrite.Request request) {
        Path root = Path.of(URI.create(request.location().workTree()));
        return new GitDocumentImpact(changesFiles(request), root, scope(request, root));
    }

    public boolean affects(Path path) {
        Path normalized = path.normalize();
        return normalized.startsWith(root) && scope.contains(normalized);
    }

    public static Path stagePath(RepositoryStage.Request request) {
        return GitPaths.resolve(Path.of(URI.create(request.location().workTree())), request.comparison().entry().path());
    }

    public static boolean changesFiles(RepositoryWrite.Request request) {
        return request instanceof RepositoryLocal.Request local && local.changesFiles()
            || request instanceof RepositoryRecovery.Plan recovery && recovery.changesFiles()
            || request instanceof RepositoryRewrite.Plan
            || request instanceof RepositoryRefs.Change refs && refs.changesFiles()
            || request instanceof RepositoryRestore.Request
            || request instanceof RepositoryPatch.Request patch && patch.action() == RepositoryPatch.Action.RESTORE
            || request instanceof RepositoryNetwork.Plan plan && plan.changesFiles()
            || request instanceof RepositoryMerge.Plan merge && merge.changesFiles()
            || request instanceof RepositoryStash.Plan stash && stash.changesFiles();
    }

    private static Scope scope(RepositoryWrite.Request request, Path root) {
        if (request instanceof RepositorySubmodules.Plan plan)
            return new Directory(GitPaths.resolve(root, plan.spec().entry().path()));
        if (request instanceof RepositoryLfs.Plan plan) return paths(root, plan.lease().paths());
        if (request instanceof RepositoryPatchTransfer.Plan plan) return paths(root, plan.lease().paths());
        if (request instanceof RepositoryStash.Plan plan)
            return plan.action() == RepositoryStash.Action.BRANCH ? new Worktree() : paths(root, plan.paths());
        if (request instanceof RepositoryMerge.Plan plan)
            return plan.action() == RepositoryMerge.Action.RESOLVE ? paths(root, plan.paths()) : new Worktree();
        if (request instanceof RepositoryNetwork.Plan plan) return paths(root, plan.paths());
        var comparison = request instanceof RepositoryRestore.Request restore ? restore.comparison()
            : request instanceof RepositoryPatch.Request patch ? patch.snapshot().request() : null;
        if (comparison == null) return new Worktree();
        return paths(root, List.of(comparison.entry().path()));
    }

    private static Scope paths(Path root, List<GitPath> paths) {
        var resolved = new HashSet<Path>();
        for (var path : paths) {
            var nativePath = GitPaths.resolveIfSupported(root, path);
            if (nativePath.isEmpty()) return new Worktree();
            resolved.add(nativePath.get());
        }
        return new Files(Set.copyOf(resolved));
    }
}
