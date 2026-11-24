package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryFileHistory.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GitFileHistoryIntegrationTest {
    @TempDir Path root;
    private final GitCliRepositoryService service = new GitCliRepositoryService();

    @Test void localViewsFollowEachBranchAndLatestSummariesKeepDistinctEvents() throws Exception {
        init(); String common = "shared line\n".repeat(20);
        write("old.txt", common); commit("BASE"); git("branch", "base");
        git("checkout", "-b", "topic"); git("mv", "old.txt", "topic-name.txt");
        write("topic-name.txt", common + "topic\n"); commit("TOPIC_RENAME");
        git("checkout", "main"); git("mv", "old.txt", "active.txt"); commit("MAIN_RENAME");
        git("branch", "alias"); write("other.txt", "unrelated\n"); commit("UNRELATED");
        git("checkout", "-b", "deleted", "base"); git("rm", "old.txt"); commit("DELETE");
        git("checkout", "--orphan", "remote-work"); git("rm", "-rf", "--ignore-unmatch", ".");
        write("active.txt", "remote only\n"); commit("REMOTE_ONLY");
        git("update-ref", "refs/remotes/origin/only", git("rev-parse", "HEAD").strip());
        git("checkout", "main"); git("branch", "-D", "remote-work");
        var current = target("active.txt");
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); String head = git("rev-parse", "HEAD");
        assertEquals(List.of("MAIN_RENAME", "BASE"), subjects(page(PageRequest.first(current))));
        var all = current.withView(View.ALL_LOCAL);
        var first = page(new PageRequest(all, 0, 2, ""));
        var second = page(new PageRequest(all, 2, 2, first.traversalVersion()));
        var entries = new ArrayList<>(first.entries()); entries.addAll(second.entries());
        assertTrue(first.hasMore()); assertFalse(second.hasMore());
        assertEquals(Set.of("MAIN_RENAME", "TOPIC_RENAME", "DELETE", "BASE"), entries.stream().map(e -> e.commit().subject()).collect(java.util.stream.Collectors.toSet()));
        assertEquals(4, entries.stream().map(e -> e.commit().objectId()).distinct().count());
        var latest = page(PageRequest.first(current.withView(View.LATEST_LOCAL)));
        assertEquals(4, latest.entries().size());
        var renamed = latest.entries().stream().filter(e -> e.commit().subject().equals("MAIN_RENAME")).findFirst().orElseThrow();
        assertEquals(List.of("alias", "main"), renamed.branches());
        var topic = latest.entries().stream().filter(e -> e.commit().subject().equals("TOPIC_RENAME")).findFirst().orElseThrow();
        assertEquals(List.of("topic"), topic.branches()); assertEquals("topic-name.txt", topic.change().path().label());
        var raw = assertInstanceOf(ContentReady.class, service.fileHistoryContent(new ContentRequest(new EntryRequest(latest, topic), false), () -> false)).content();
        assertEquals(common + "topic\n", new String(raw.bytes(), StandardCharsets.UTF_8));
        var deleted = latest.entries().stream().filter(e -> e.commit().subject().equals("DELETE")).findFirst().orElseThrow();
        var previous = assertInstanceOf(ContentReady.class, service.fileHistoryContent(new ContentRequest(new EntryRequest(latest, deleted), true), () -> false)).content();
        assertEquals(common, new String(previous.bytes(), StandardCharsets.UTF_8));
        assertEquals(0, assertInstanceOf(ContentReady.class, service.fileHistoryContent(new ContentRequest(new EntryRequest(latest, deleted), false), () -> false)).content().bytes().length);
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git("rev-parse", "HEAD"));
        assertEquals(common, Files.readString(root.resolve("active.txt")));
    }

    @Test void changingAnotherLocalBranchRevokesPagesAndComparisonsWithoutMovingHead() throws Exception {
        init(); write("file.txt", "one\n"); commit("ONE"); git("branch", "other");
        var target = target("file.txt").withView(View.ALL_LOCAL);
        var old = page(new PageRequest(target, 0, 1, ""));
        String head = git("rev-parse", "HEAD").strip();
        String moved = git("commit-tree", git("write-tree").strip(), "-p", head, "-m", "OTHER_TIP").strip();
        git("update-ref", "refs/heads/other", moved);
        var selected = new EntryRequest(old, old.entries().getFirst());
        assertFalse(service.fileHistoryCurrent(selected, () -> false));
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service.fileHistory(new PageRequest(target, 1, 1, old.traversalVersion()), () -> false)).problem());
        assertInstanceOf(Failure.class, service.fileHistoryContent(new ContentRequest(selected, false), () -> false));
        var refreshed = page(PageRequest.first(target.withView(View.LATEST_LOCAL)));
        assertEquals(List.of("main", "other"), refreshed.entries().getFirst().branches());
        git("branch", "-D", "other");
        assertFalse(service.fileHistoryCurrent(new EntryRequest(refreshed, refreshed.entries().getFirst()), () -> false));
        assertEquals(List.of("main"), page(PageRequest.first(target.withView(View.LATEST_LOCAL))).entries().getFirst().branches());
        assertEquals(head, git("rev-parse", "HEAD").strip());
    }

    @Test void latestViewReportsBranchesWithoutTheFileAndDoesNotMergeEqualBytesFromDifferentCommits() throws Exception {
        init(); write("file.txt", "one\n"); commit("ONE"); git("branch", "original");
        git("checkout", "-b", "reverted"); write("file.txt", "two\n"); commit("TWO");
        write("file.txt", "one\n"); commit("BACK_TO_ONE");
        git("checkout", "--orphan", "absent"); git("rm", "-rf", "--ignore-unmatch", "."); write("different", "not this file\n"); commit("ABSENT");
        git("checkout", "main");
        var latest = page(PageRequest.first(target("file.txt").withView(View.LATEST_LOCAL)));
        assertEquals(Set.of("ONE", "BACK_TO_ONE"), Set.copyOf(subjects(latest)));
        assertEquals(List.of("absent"), latest.absentBranches());
        assertEquals(2, latest.entries().size());
        assertEquals(1, latest.entries().stream().map(e -> e.change().afterObject()).distinct().count());
        assertInstanceOf(Cancelled.class, service.fileHistory(PageRequest.first(target("file.txt").withView(View.ALL_LOCAL)), () -> true));
    }

    @Test void pagesFollowRenamesAndCompareCapturedCurrentTextWithoutReadingDiskOrIndex() throws Exception {
        init(); write("old.txt", "one\n"); commit("CREATE");
        write("other.txt", "unrelated\n"); commit("OTHER");
        write("old.txt", "one\ntwo\n"); commit("EDIT_OLD");
        git("mv", "old.txt", "renamed.txt"); commit("RENAME");
        write("renamed.txt", "one\ntwo\nthree\n"); commit("EDIT_NEW");
        var target = target("renamed.txt");
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); String head = git("rev-parse", "HEAD").strip();
        var first = page(new PageRequest(target, 0, 2, "")); assertTrue(first.hasMore());
        var second = page(new PageRequest(target, 2, 2, first.traversalVersion())); assertFalse(second.hasMore());
        assertEquals(List.of("EDIT_NEW", "RENAME"), subjects(first)); assertEquals(List.of("EDIT_OLD", "CREATE"), subjects(second));
        assertEquals("old.txt", second.entries().getFirst().change().path().label());
        assertEquals("old.txt", first.entries().get(1).change().beforePath().label());
        var selected = new EntryRequest(second, second.entries().getFirst());
        var current = diff(new CompareRequest(selected, CompareMode.CURRENT, new Buffer(List.of("UNSAVED BUFFER\n"), "Current buffer"), false));
        assertTrue(current.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("UNSAVED BUFFER")));
        assertTrue(current.rows().stream().noneMatch(row -> row.text().equals("three")));
        var previous = diff(new CompareRequest(selected, CompareMode.PREVIOUS, new Buffer(List.of(), "Current buffer"), false));
        assertEquals(List.of("two"), previous.rows().stream().filter(row -> row.marker() == '+').map(TextComparison.Row::text).toList());
        var created = diff(new CompareRequest(new EntryRequest(second, second.entries().get(1)), CompareMode.PREVIOUS, new Buffer(List.of(), "Current buffer"), false));
        assertTrue(created.rows().stream().anyMatch(row -> row.text().contains("Empty file")));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git("rev-parse", "HEAD").strip());
        assertEquals("one\ntwo\nthree\n", Files.readString(root.resolve("renamed.txt")));
    }
    @Test void literalNamesDeletedFilesAndBinaryInputsHaveExplicitResults() throws Exception {
        init(); String name = "[name]* é\nfile.txt"; write(name, "before\n"); commit("CREATE_LITERAL");
        write("nameX-unrelated.txt", "not this file\n"); commit("OTHER");
        git("rm", "--", name); commit("DELETE_LITERAL");
        var page = page(PageRequest.first(target(name))); assertEquals(List.of("DELETE_LITERAL", "CREATE_LITERAL"), subjects(page));
        var deleted = diff(new CompareRequest(new EntryRequest(page, page.entries().getFirst()), CompareMode.PREVIOUS, new Buffer(List.of(), "Current buffer"), false));
        assertTrue(deleted.rows().stream().anyMatch(row -> row.marker() == '-' && row.text().equals("before")));
        Files.write(root.resolve("binary"), new byte[]{0, 1, 2}); commit("BINARY");
        var binary = page(PageRequest.first(target("binary")));
        assertTrue(diff(new CompareRequest(new EntryRequest(binary, binary.entries().getFirst()), CompareMode.CURRENT, new Buffer(List.of("text\n"), "Current buffer"), false)).notice().contains("Binary"));
    }
    @Test void changedHeadRevokesOldPagesAndDiffAndUnbornOrUntrackedFilesHaveNoCommits() throws Exception {
        init(); assertTrue(page(PageRequest.first(target("new.txt"))).entries().isEmpty());
        write("new.txt", "one\n"); commit("ONE"); var page = page(PageRequest.first(target("new.txt")));
        write("new.txt", "two\n"); commit("TWO");
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service.fileHistory(new PageRequest(page.request().target(), 1, 1, page.traversalVersion()), () -> false)).problem());
        assertEquals(RepositoryService.Problem.CONTEXT_CHANGED, assertInstanceOf(Failure.class,
            service.fileHistoryDiff(new CompareRequest(new EntryRequest(page, page.entries().getFirst()), CompareMode.PREVIOUS, new Buffer(List.of(), "Current buffer"), false), () -> false)).problem());
        write("untracked.txt", "draft\n"); assertTrue(page(PageRequest.first(target("untracked.txt"))).entries().isEmpty());
        assertInstanceOf(Cancelled.class, service.fileHistory(PageRequest.first(target("new.txt")), () -> true));
    }
    @Test void mergeChangesUseTheActualFirstParentAndShallowPreviousIsRefused() throws Exception {
        init(); write("file.txt", "base\n"); commit("BASE");
        git("checkout", "-b", "topic"); write("file.txt", "topic\n"); commit("TOPIC");
        String topic = git("rev-parse", "HEAD").strip();
        git("checkout", "main"); write("file.txt", "main\n"); commit("MAIN");
        String main = git("rev-parse", "HEAD").strip();
        write("file.txt", "resolved\n"); git("add", ".");
        String merge = git("commit-tree", git("write-tree").strip(), "-p", main, "-p", topic, "-m", "MERGE").strip();
        git("update-ref", "refs/heads/main", merge);
        var page = page(PageRequest.first(target("file.txt")));
        assertEquals("MERGE", page.entries().getFirst().commit().subject());
        for (var entry : page.entries()) {
            var diff = diff(new CompareRequest(new EntryRequest(page, entry), CompareMode.PREVIOUS, new Buffer(List.of(), "Current buffer"), false));
            if (entry.commit().subject().equals("MERGE")) {
                assertEquals(2, entry.commit().parents().size());
                assertTrue(diff.rows().stream().anyMatch(row -> row.marker() == '-' && row.text().equals("main")));
            }
        }
        Path clone = root.resolveSibling(root.getFileName() + "-shallow");
        try {
            git("clone", "--depth=1", root.toUri().toString(), clone.toString());
            var snapshot = assertInstanceOf(RepositoryService.Ready.class, service.status(clone.toUri().toString(), () -> false)).snapshot();
            var target = new Target(new RepositoryBranches.Request(snapshot.location(), snapshot.head()), path("file.txt"));
            var shallow = page(PageRequest.first(target)); assertTrue(shallow.entries().getFirst().commit().shallowBoundary());
            assertTrue(assertInstanceOf(Failure.class, service.fileHistoryDiff(new CompareRequest(new EntryRequest(shallow, shallow.entries().getFirst()),
                CompareMode.PREVIOUS, new Buffer(List.of(), "Current buffer"), false), () -> false)).message().contains("shallow"));
        } finally {
            if (Files.exists(clone)) try (var paths = Files.walk(clone)) {
                for (Path item : paths.sorted(Comparator.reverseOrder()).toList()) Files.delete(item);
            }
        }
    }
    @Test void rawVersionsPreserveBytesAndFirstParentWhileMovedHeadRevokesAuthority() throws Exception {
        init(); write("file.txt", "before\r\n"); commit("BASE");
        byte[] bytes = new byte[]{(byte) 0xff, (byte) 0xfe, 0x16, 0x04, 13, 0, 10, 0};
        Files.write(root.resolve("file.txt"), bytes); commit("ENCODING");
        var page = page(PageRequest.first(target("file.txt"))); var selected = new EntryRequest(page, page.entries().getFirst());
        var result = assertInstanceOf(ContentReady.class, service.fileHistoryContent(new ContentRequest(selected, false), () -> false)).content();
        assertArrayEquals(bytes, result.bytes()); byte[] mutated = result.bytes(); mutated[0] = 0; assertArrayEquals(bytes, result.bytes());
        assertEquals("before\r\n", new String(assertInstanceOf(ContentReady.class,
            service.fileHistoryContent(new ContentRequest(selected, true), () -> false)).content().bytes(), StandardCharsets.UTF_8));
        assertTrue(service.fileHistoryCurrent(selected, () -> false));
        var first = new EntryRequest(page, page.entries().getLast());
        assertEquals(0, assertInstanceOf(ContentReady.class, service.fileHistoryContent(new ContentRequest(first, true), () -> false)).content().bytes().length);
        git("commit", "--allow-empty", "-m", "MOVED");
        assertFalse(service.fileHistoryCurrent(selected, () -> false));
        assertInstanceOf(Failure.class, service.fileHistoryContent(new ContentRequest(selected, false), () -> false));
    }
    private void init() throws Exception { git("init", "-b", "main"); }
    @Test void arbitraryGitPairsAndReversedLocalPairsUseCapturedVersionsAndPreserveTheRepository() throws Exception {
        init(); write("file.txt", "one\n"); commit("ONE"); write("file.txt", "two\n"); commit("TWO");
        var page = page(PageRequest.first(target("file.txt")));
        var newest = new EntryRequest(page, page.entries().getFirst());
        var oldest = new EntryRequest(page, page.entries().getLast());
        byte[] index = Files.readAllBytes(root.resolve(".git/index")); String head = git("rev-parse", "HEAD");
        var pair = diff(new CompareRequest(oldest, CompareMode.CURRENT, new Revision(newest), false));
        assertTrue(pair.rows().stream().anyMatch(row -> row.marker() == '-' && row.text().equals("one")));
        assertTrue(pair.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("two")));
        var local = diff(new CompareRequest(newest, CompareMode.CURRENT, new Buffer(List.of("local\n"), "[LOCAL] L1"), true));
        assertTrue(local.rows().stream().anyMatch(row -> row.marker() == '-' && row.text().equals("local")));
        assertTrue(local.rows().stream().anyMatch(row -> row.marker() == '+' && row.text().equals("two")));
        assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index"))); assertEquals(head, git("rev-parse", "HEAD"));
        assertEquals("two\n", Files.readString(root.resolve("file.txt")));
    }
    @Test void allLocalHistoryStreamsUnrelatedCommitsBeyondTheOrdinaryOutputBudget() throws Exception {
        init(); write("file.txt", "base\n"); commit("BASE");
        String base = git("rev-parse", "HEAD").strip();
        var input = new StringBuilder();
        for (int index = 0; index < 2000; index++) {
            input.append("commit refs/heads/main\ncommitter Fixture <fixture@example.invalid> ")
                .append(1700000000 + index).append(" +0000\ndata 9\nUNRELATED\n");
            if (index == 0) input.append("from ").append(base).append('\n');
            input.append('\n');
        }
        input.append("done\n");
        var builder = new ProcessBuilder("git", "fast-import", "--quiet").directory(root.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_"));
        builder.environment().put("GIT_CONFIG_NOSYSTEM", "1"); builder.environment().put("GIT_CONFIG_GLOBAL", root.resolve("no-config").toString());
        var imported = builder.start();
        try (var output = imported.getOutputStream()) { output.write(input.toString().getBytes(StandardCharsets.UTF_8)); }
        String diagnostic = new String(imported.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(imported.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, imported.exitValue(), diagnostic);
        git("reset", "--hard", "HEAD"); write("file.txt", "edited\n"); commit("EDIT");
        var environment = new HashMap<>(builder.environment());
        var bounded = new GitCliRepositoryService("git", environment, java.time.Duration.ofSeconds(20), 16 * 1024, 4096, 5000);
        var target = target("file.txt").withView(View.ALL_LOCAL);
        String head = git("rev-parse", "HEAD"); byte[] index = Files.readAllBytes(root.resolve(".git/index"));
        var page = assertInstanceOf(PageReady.class, bounded.fileHistory(PageRequest.first(target), () -> false)).page();
        assertEquals(List.of("EDIT", "BASE"), subjects(page)); assertFalse(page.hasMore());
        assertEquals(head, git("rev-parse", "HEAD")); assertArrayEquals(index, Files.readAllBytes(root.resolve(".git/index")));
    }

    private void write(String name, String text) throws Exception { Files.writeString(root.resolve(name), text); }
    private void commit(String subject) throws Exception { git("add", "."); git("commit", "-m", subject); }
    private Target target(String name) {
        var snapshot = assertInstanceOf(RepositoryService.Ready.class, service.status(root.toUri().toString(), () -> false)).snapshot();
        return new Target(new RepositoryBranches.Request(snapshot.location(), snapshot.head()), path(name));
    }
    private static GitPath path(String name) { return new GitPath(name.getBytes(StandardCharsets.UTF_8)); }
    private Page page(PageRequest request) { return assertInstanceOf(PageReady.class, service.fileHistory(request, () -> false)).page(); }
    private Diff diff(CompareRequest request) { return assertInstanceOf(DiffReady.class, service.fileHistoryDiff(request, () -> false)).diff(); }
    private static List<String> subjects(Page page) { return page.entries().stream().map(entry -> entry.commit().subject()).toList(); }
    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=Fixture", "-c", "user.email=fixture@example.invalid",
            "-c", "commit.gpgsign=false", "-c", "core.hooksPath=" + root.resolve("no-hooks"))); command.addAll(List.of(args));
        var builder = new ProcessBuilder(command).directory(root.toFile()).redirectErrorStream(true);
        builder.environment().keySet().removeIf(name -> name.startsWith("GIT_")); builder.environment().put("GIT_CONFIG_NOSYSTEM", "1");
        builder.environment().put("GIT_CONFIG_GLOBAL", root.resolve("no-config").toString());
        var process = builder.start(); process.getOutputStream().close(); String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertTrue(process.waitFor(10, java.util.concurrent.TimeUnit.SECONDS)); assertEquals(0, process.exitValue(), output); return output;
    }
}
