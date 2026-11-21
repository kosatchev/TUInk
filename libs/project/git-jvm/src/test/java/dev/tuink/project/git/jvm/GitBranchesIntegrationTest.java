package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryBranches.*;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitBranchesIntegrationTest {
    @TempDir Path directory;
    private Path root;
    @Test void localAndRemoteCatalogShowsCommitAndTrackingDataWithoutRemoteHeadAliases() throws Exception {
        diverged(); git("remote", "add", "origin", directory.resolve("unavailable-remote").toString());
        git("update-ref", "refs/remotes/origin/topic", git("rev-parse", "topic").strip());
        git("symbolic-ref", "refs/remotes/origin/HEAD", "refs/remotes/origin/topic");
        git("config", "branch.main.remote", "origin"); git("config", "branch.main.merge", "refs/heads/topic");
        var catalog = catalog();
        assertEquals(Set.of("refs/heads/main", "refs/heads/topic", "refs/remotes/origin/topic"),
            catalog.refs().stream().map(Ref::fullName).collect(java.util.stream.Collectors.toSet()));
        Ref main = ref(catalog, "main"); assertEquals(Tracking.KNOWN, main.tracking());
        assertEquals(1, main.ahead()); assertEquals(1, main.behind()); assertEquals("main commit", main.subject());
        assertFalse(main.committedAt().isBlank()); assertEquals(Scope.REMOTE, ref(catalog, "origin/topic").scope());
        var limited = assertInstanceOf(CatalogReady.class, service(2).branches(catalog.request(), () -> false)).catalog();
        assertEquals(2, limited.refs().size()); assertTrue(limited.truncated());
        git("config", "branch.main.merge", "refs/heads/missing");
        assertEquals(Tracking.GONE, ref(catalog(), "main").tracking());
    }
    @Test void tipsAndMergeBaseHaveDifferentFileSetsAndUseTheExistingUnifiedDiffSurface() throws Exception {
        diverged(); var catalog = catalog(); var target = ref(catalog, "topic");
        Files.writeString(root.resolve("common.txt"), "dirty disk\n");
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); var indexTime = Files.getLastModifiedTime(root.resolve(".git/index"));
        String head = git("symbolic-ref", "HEAD");
        var tips = comparison(catalog, target, Mode.TIPS);
        assertTrue(tips.changes().stream().anyMatch(change -> change.kind() == ChangeKind.DELETED && change.path().label().equals("main-only")));
        var base = comparison(catalog, target, Mode.MERGE_BASE);
        assertFalse(base.changes().stream().anyMatch(change -> change.path().label().equals("main-only")));
        assertNotEquals(tips.baseObject(), base.baseObject()); assertEquals(tips.targetObject(), base.targetObject());
        var changed = base.changes().stream().filter(change -> change.path().label().equals("common.txt")).findFirst().orElseThrow();
        var diff = assertInstanceOf(FileReady.class, service(5000).compareBranchFile(new FileRequest(base, changed), () -> false)).diff();
        RepositoryDiff surface = diff; assertNull(surface.source());
        assertTrue(surface.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("topic")));
        assertTrue(surface.rows().getFirst().text().contains("merge-base"));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(indexTime, Files.getLastModifiedTime(root.resolve(".git/index")));
        assertEquals(head, git("symbolic-ref", "HEAD")); assertEquals("dirty disk\n", Files.readString(root.resolve("common.txt")));
    }
    @Test void unbornDetachedAndLinkedWorktreesKeepTheirActualHeadContext() throws Exception {
        init(false); var empty = catalog(); assertTrue(empty.refs().isEmpty());
        assertEquals(RepositorySnapshot.HeadKind.UNBORN, empty.request().head().kind());
        commitBase(); git("checkout", "--detach"); var detached = catalog();
        assertEquals(RepositorySnapshot.HeadKind.DETACHED, detached.request().head().kind());
        assertTrue(comparison(detached, ref(detached, "main"), Mode.TIPS).changes().isEmpty());
        Path linked = directory.resolve("linked tree"); git("worktree", "add", "-b", "linked", linked.toString());
        root = linked; var worktree = catalog(); assertEquals("linked", worktree.request().head().name());
        assertTrue(Files.isRegularFile(root.resolve(".git")));
        assertTrue(comparison(worktree, ref(worktree, "main"), Mode.TIPS).changes().isEmpty());
    }
    @Test void refMovementDeletionAndSameCommitHeadSwitchRevokeOldRequests() throws Exception {
        diverged(); var catalog = catalog(); var target = ref(catalog, "topic"); var compared = comparison(catalog, target, Mode.TIPS);
        git("update-ref", target.fullName(), catalog.request().head().objectId());
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service(5000).compareBranches(new ComparisonRequest(catalog.request(), target, Mode.TIPS), () -> false)).problem());
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service(5000).compareBranchFile(new FileRequest(compared, compared.changes().getFirst()), () -> false)).problem());
        var fresh = catalog(); git("branch", "other", "main"); git("symbolic-ref", "HEAD", "refs/heads/other");
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service(5000).compareBranches(new ComparisonRequest(fresh.request(), ref(fresh, "topic"), Mode.TIPS), () -> false)).problem());
        git("symbolic-ref", "HEAD", "refs/heads/main"); fresh = catalog(); git("update-ref", "-d", "refs/heads/topic");
        assertInstanceOf(Failure.class, service(5000).compareBranches(new ComparisonRequest(fresh.request(), ref(fresh, "topic"), Mode.TIPS), () -> false));
    }
    @Test void unrelatedAndMultipleMergeBasesAreExplicitAndTipsRemainAvailable() throws Exception {
        init(true); String base = git("rev-parse", "HEAD").strip(), tree = git("rev-parse", "HEAD^{tree}").strip();
        String a = git("commit-tree", tree, "-p", base, "-m", "a").strip(), b = git("commit-tree", tree, "-p", base, "-m", "b").strip();
        String first = git("commit-tree", tree, "-p", a, "-p", b, "-m", "first").strip();
        String second = git("commit-tree", tree, "-p", b, "-p", a, "-m", "second").strip();
        git("update-ref", "refs/heads/main", first); git("update-ref", "refs/heads/topic", second);
        var catalog = catalog();
        assertTrue(assertInstanceOf(Failure.class, service(5000).compareBranches(new ComparisonRequest(catalog.request(), ref(catalog, "topic"), Mode.MERGE_BASE), () -> false)).message().contains("More than one"));
        assertTrue(comparison(catalog, ref(catalog, "topic"), Mode.TIPS).changes().isEmpty());
        String orphan = git("commit-tree", tree, "-m", "unrelated").strip(); git("update-ref", "refs/heads/orphan", orphan);
        catalog = catalog();
        assertTrue(assertInstanceOf(Failure.class, service(5000).compareBranches(new ComparisonRequest(catalog.request(), ref(catalog, "orphan"), Mode.MERGE_BASE), () -> false)).message().contains("No common ancestor"));
    }
    @Test void renameBinaryModesAndUnusualPathsAreReadFromBlobsWithoutFilters() throws Exception {
        init(true); String original = "old: [x]*\tline\n.txt", renamed = "renamed: [x]*\tline\n.txt";
        Files.writeString(root.resolve(original), "keep 1\nkeep 2\nkeep 3\nkeep 4\nold\n"); git("add", "--", original); git("commit", "-m", "rename base");
        git("checkout", "-b", "topic"); git("mv", original, renamed);
        Files.writeString(root.resolve(renamed), "keep 1\nkeep 2\nkeep 3\nkeep 4\nnew\n");
        Files.write(root.resolve("binary"), new byte[]{1,0,2}); git("add", "."); git("commit", "-m", "topic"); git("checkout", "main");
        var catalog = catalog(); var compared = comparison(catalog, ref(catalog, "topic"), Mode.TIPS);
        var rename = compared.changes().stream().filter(change -> change.kind() == ChangeKind.RENAMED).findFirst().orElseThrow();
        assertEquals(original, rename.beforePath().utf8().orElseThrow()); assertEquals(renamed, rename.afterPath().utf8().orElseThrow());
        Path marker = root.resolve("filter-ran"); git("config", "diff.unsafe.command", "touch " + marker); git("config", "diff.unsafe.textconv", "touch " + marker);
        Files.writeString(root.resolve(".gitattributes"), "* diff=unsafe\n");
        var diff = assertInstanceOf(FileReady.class, service(5000).compareBranchFile(new FileRequest(compared, rename), () -> false)).diff();
        assertTrue(diff.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("new"))); assertFalse(Files.exists(marker));
        var binary = compared.changes().stream().filter(change -> change.path().label().equals("binary")).findFirst().orElseThrow();
        assertTrue(assertInstanceOf(FileReady.class, service(5000).compareBranchFile(new FileRequest(compared, binary), () -> false)).diff().notice().contains("Binary"));
    }
    @Test void cancellationAndFileListLimitsDoNotBecomeEmptyResults() throws Exception {
        diverged(); var catalog = catalog(); var request = new ComparisonRequest(catalog.request(), ref(catalog, "topic"), Mode.TIPS);
        var limited = assertInstanceOf(ComparisonReady.class, service(1).compareBranches(request, () -> false)).comparison();
        assertEquals(1, limited.changes().size()); assertTrue(limited.truncated());
        assertInstanceOf(Cancelled.class, service(5000).branches(catalog.request(), () -> true)); assertTrue(Thread.interrupted());
        assertInstanceOf(Cancelled.class, service(5000).compareBranches(request, () -> true)); assertTrue(Thread.interrupted());
        assertInstanceOf(Cancelled.class, service(5000).compareBranchFile(new FileRequest(limited, limited.changes().getFirst()), () -> true)); assertTrue(Thread.interrupted());
    }
    private void diverged() throws Exception {
        init(true); git("branch", "topic"); Files.writeString(root.resolve("main-only"), "main\n"); git("add", "."); git("commit", "-m", "main commit");
        git("checkout", "topic"); Files.writeString(root.resolve("common.txt"), "common\ntopic\n");
        Files.writeString(root.resolve("topic-only"), "topic\n"); git("add", "."); git("commit", "-m", "topic commit"); git("checkout", "main");
    }
    private void init(boolean committed) throws Exception { root = Files.createDirectory(directory.resolve("repo")); git("init", "-b", "main"); if (committed) commitBase(); }
    private void commitBase() throws Exception { Files.writeString(root.resolve("common.txt"), "common\nbase\n"); git("add", "."); git("commit", "-m", "base"); }
    private Catalog catalog() {
        var service = service(5000); var state = assertInstanceOf(RepositoryService.Ready.class, service.status(root.toUri().toString(), () -> false)).snapshot();
        return assertInstanceOf(CatalogReady.class, service.branches(new Request(state.location(), state.head()), () -> false)).catalog();
    }
    private Comparison comparison(Catalog catalog, Ref ref, Mode mode) {
        return assertInstanceOf(ComparisonReady.class, service(5000).compareBranches(new ComparisonRequest(catalog.request(), ref, mode), () -> false)).comparison();
    }
    private static Ref ref(Catalog catalog, String name) { return catalog.refs().stream().filter(ref -> ref.name().equals(name)).findFirst().orElseThrow(); }
    private GitCliRepositoryService service(int limit) {
        var env = new HashMap<>(System.getenv()); env.put("HOME", directory.resolve("home").toString()); env.put("XDG_CONFIG_HOME", directory.resolve("config").toString());
        return new GitCliRepositoryService("git", env, Duration.ofSeconds(15), 4*1024*1024, 65536, limit);
    }
    private String git(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid", "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), text); return text;
    }
}
