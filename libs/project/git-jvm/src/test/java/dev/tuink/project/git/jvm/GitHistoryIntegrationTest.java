package dev.tuink.project.git.jvm;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryHistory.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitHistoryIntegrationTest {
    @TempDir Path directory;
    private Path root;
    @Test void pinnedPagesVisitEveryCommitOnceAndRootFilesUseAnEmptyTree() throws Exception {
        init(); for (int i = 0; i < 5; i++) commit("version " + i, "subject " + i);
        var target = target(); var first = page(new PageRequest(target, 0, 2, ""));
        assertTrue(first.hasMore()); assertEquals("subject 4", first.commits().getFirst().subject());
        assertEquals("Fixture", first.commits().getFirst().author()); assertFalse(first.commits().getFirst().authoredAt().isBlank());
        var second = page(new PageRequest(target, 2, 2, first.traversalVersion()));
        var last = page(new PageRequest(target, 4, 2, first.traversalVersion())); assertFalse(last.hasMore());
        var ids = new HashSet<String>(); for (var p : List.of(first, second, last)) for (var c : p.commits()) assertTrue(ids.add(c.objectId()));
        assertEquals(5, ids.size());
        var files = files(last, last.commits().getFirst()); assertTrue(files.baseObject().isEmpty());
        assertEquals(RepositoryBranches.ChangeKind.ADDED, files.changes().getFirst().kind());
        var file = new FileRequest(files, files.changes().getFirst());
        var diff = assertInstanceOf(DiffReady.class, service().commitDiff(file, () -> false)).diff();
        assertNull(diff.source()); assertTrue(diff.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("version 0")));
        var version = assertInstanceOf(VersionReady.class, service().historicalFile(new VersionRequest(file, Side.AFTER), () -> false)).version();
        assertEquals("version 0\n", String.join("", version.lines())); assertEquals(last.commits().getFirst().objectId(), version.commitObject());
        assertInstanceOf(Failure.class, service().historicalFile(new VersionRequest(file, Side.BEFORE), () -> false));
    }
    @Test void mergesUseTheirActualFirstParentAndDeletedFilesOpenTheParentVersion() throws Exception {
        init(); commit("base", "base"); git("checkout", "-b", "topic");
        Files.writeString(root.resolve("topic-only"), "topic\n"); git("add", "."); git("commit", "-m", "topic");
        git("checkout", "main"); commit("main", "main"); git("merge", "--no-ff", "topic", "-m", "merge");
        var page = page(PageRequest.first(target())); var merged = files(page, page.commits().getFirst());
        assertEquals(2, merged.parents().size()); assertEquals(merged.parents().getFirst(), merged.baseObject());
        assertEquals(List.of("topic-only"), merged.changes().stream().map(change -> change.path().label()).toList());
        git("rm", "file.txt"); git("commit", "-m", "delete"); page = page(PageRequest.first(target()));
        var deleted = files(page, page.commits().getFirst()); var file = new FileRequest(deleted, deleted.changes().getFirst());
        var version = assertInstanceOf(VersionReady.class, service().historicalFile(new VersionRequest(file, Side.BEFORE), () -> false)).version();
        assertEquals("main\n", String.join("", version.lines())); assertEquals(deleted.baseObject(), version.commitObject());
        assertInstanceOf(Failure.class, service().historicalFile(new VersionRequest(file, Side.AFTER), () -> false));
    }
    @Test void unbornAndShallowHistoriesAreExplicitAndBoundaryChangesRevokePagination() throws Exception {
        init(); assertTrue(page(PageRequest.first(target())).commits().isEmpty());
        commit("base", "base"); commit("second", "second");
        Path original = root; Path clone = directory.resolve("shallow"); git("clone", "--depth=1", root.toUri().toString(), clone.toString());
        root = clone; var first = page(new PageRequest(target(), 0, 1, "")); assertTrue(first.shallow());
        var failure = assertInstanceOf(Failure.class, service().commitFiles(new CommitRequest(first, first.commits().getFirst()), () -> false));
        assertTrue(failure.message().contains("Parent commit is unavailable"), failure.toString());
        git("fetch", "--unshallow", original.toUri().toString());
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service().history(new PageRequest(first.request().target(), 1, 1, first.traversalVersion()), () -> false)).problem());
    }
    @Test void detachedAndLinkedWorktreesKeepTheirOwnHeadAndAnExternalHeadChangeRevokesOldHistory() throws Exception {
        init(); commit("base", "base"); git("checkout", "--detach");
        var detached = page(PageRequest.first(target())); assertEquals(RepositorySnapshot.HeadKind.DETACHED, detached.request().target().context().head().kind());
        assertEquals(1, files(detached, detached.commits().getFirst()).changes().size());
        Path linked = directory.resolve("linked tree"); git("worktree", "add", "-b", "linked", linked.toString()); root = linked;
        var page = page(PageRequest.first(target())); assertEquals("linked", page.request().target().context().head().name());
        assertTrue(Files.isRegularFile(root.resolve(".git"))); commit("new", "new");
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service().commitFiles(new CommitRequest(page, page.commits().getFirst()), () -> false)).problem());
    }
    @Test void renamedBinarySymlinkAndOversizedHistoricalFilesUsePinnedObjectsAndExplicitLimits() throws Exception {
        init(); commit("base\nkeep\nkeep 2\nkeep 3", "base");
        String renamed = "renamed: [x]*\tline\n.txt"; git("mv", "file.txt", renamed);
        Files.write(root.resolve("binary"), new byte[]{1,0,2}); Files.write(root.resolve("large"), new byte[GitComparison.MAX_BYTES + 1]);
        Path external = directory.resolve("external"); Files.writeString(external, "DO NOT READ THIS CONTENT"); Files.createSymbolicLink(root.resolve("link"), external);
        git("add", "."); git("commit", "-m", "rename and special files");
        var page = page(PageRequest.first(target())); var files = files(page, page.commits().getFirst());
        var rename = files.changes().stream().filter(change -> change.kind() == RepositoryBranches.ChangeKind.RENAMED).findFirst().orElseThrow();
        var version = assertInstanceOf(VersionReady.class, service().historicalFile(new VersionRequest(new FileRequest(files, rename), Side.AFTER), () -> false)).version();
        assertEquals(renamed, version.path().utf8().orElseThrow()); assertEquals("base\nkeep\nkeep 2\nkeep 3\n", String.join("", version.lines()));
        for (var change : files.changes()) {
            var request = new VersionRequest(new FileRequest(files, change), Side.AFTER);
            if (change.path().label().equals("binary")) assertTrue(assertInstanceOf(VersionReady.class, service().historicalFile(request, () -> false)).version().notice().contains("Binary"));
            if (change.path().label().equals("large")) assertEquals(RepositoryService.Problem.OUTPUT_LIMIT, assertInstanceOf(Failure.class, service().historicalFile(request, () -> false)).problem());
            if (change.path().label().equals("link")) {
                var link = assertInstanceOf(VersionReady.class, service().historicalFile(request, () -> false)).version();
                assertTrue(link.notice().contains("Symbolic link")); assertEquals(external.toString(), String.join("", link.lines()));
            }
        }
        assertEquals("DO NOT READ THIS CONTENT", Files.readString(external));
    }
    @Test void cancellationAndLimitedCommitFilesStayDistinctFromEmptyHistory() throws Exception {
        init(); commit("base", "base"); Files.writeString(root.resolve("other"), "other"); commit("new", "new");
        var page = page(PageRequest.first(target())); var commit = new CommitRequest(page, page.commits().getFirst());
        var limited = assertInstanceOf(FilesReady.class, service(1).commitFiles(commit, () -> false)).files();
        assertTrue(limited.truncated()); assertEquals(1, limited.changes().size()); var file = new FileRequest(limited, limited.changes().getFirst());
        assertInstanceOf(Cancelled.class, service().history(page.request(), () -> true)); assertTrue(Thread.interrupted());
        assertInstanceOf(Cancelled.class, service().commitFiles(commit, () -> true)); assertTrue(Thread.interrupted());
        assertInstanceOf(Cancelled.class, service().commitDiff(file, () -> true)); assertTrue(Thread.interrupted());
        assertInstanceOf(Cancelled.class, service().historicalFile(new VersionRequest(file, Side.AFTER), () -> true)); assertTrue(Thread.interrupted());
    }
    private void init() throws Exception { root = Files.createDirectory(directory.resolve("repo")); git("init", "-b", "main"); }
    private void commit(String text, String subject) throws Exception { Files.writeString(root.resolve("file.txt"), text + "\n"); git("add", "."); git("commit", "-m", subject); }
    private Target target() {
        var snapshot = assertInstanceOf(RepositoryService.Ready.class, service().status(root.toUri().toString(), () -> false)).snapshot();
        return new Target(new RepositoryBranches.Request(snapshot.location(), snapshot.head()), null);
    }
    private Page page(PageRequest request) { return assertInstanceOf(PageReady.class, service().history(request, () -> false)).page(); }
    private RepositoryHistory.CommitFiles files(Page page, Commit commit) { return assertInstanceOf(FilesReady.class, service().commitFiles(new CommitRequest(page, commit), () -> false)).files(); }
    private GitCliRepositoryService service() { return service(5000); }
    private GitCliRepositoryService service(int limit) {
        var env = new HashMap<>(System.getenv()); env.put("HOME", directory.resolve("home").toString()); env.put("XDG_CONFIG_HOME", directory.resolve("config").toString());
        return new GitCliRepositoryService("git", env, java.time.Duration.ofSeconds(15), 4*1024*1024, 65536, limit);
    }
    private String git(String... arguments) throws Exception {
        var args = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + directory.resolve("no-hooks")));
        args.addAll(List.of(arguments)); var builder = new ProcessBuilder(args).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(key -> key.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", directory.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); var text = new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), text); return text;
    }
}
