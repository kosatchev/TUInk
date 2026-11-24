package dev.tuink.project.git.jvm;

import dev.tuink.project.git.*;
import dev.tuink.project.git.RepositoryStash.Plan;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.function.BooleanSupplier;

/** Scoped stash tree construction and cleanup, confined to an owned preparation repository. */
final class GitStashCreate {
    static final class NoChanges extends IOException {}
    private record Entry(String mode, String object) {}
    private final GitProcess process;
    private final GitReadContext read;
    private final GitMerge merge;
    private final Plan plan;
    private final long deadline;
    private final BooleanSupplier cancelled;
    private final RepositoryOperation.Monitor monitor;
    private final String zero;

    GitStashCreate(GitChangeSandbox sandbox, GitMerge merge, Plan plan, long deadline,
                   BooleanSupplier cancelled) {
        this.process = sandbox.process; this.read = sandbox.read; this.merge = merge; this.plan = plan; this.deadline = deadline;
        this.cancelled = cancelled; this.monitor = RepositoryOperation.Monitor.NONE; zero = "0".repeat(plan.head().objectId().length());
    }
    GitProcess.Output run() throws IOException, InterruptedException {
        Path index = read.gitDirectory().resolve("index"), lock = index.resolveSibling("index.lock");
        if (Files.isSymbolicLink(index)) throw GitReadContext.invalid("Stash needs an ordinary Git index");
        Path temporary = null; boolean acquired = false, publishedIndex = false;
        try (var channel = FileChannel.open(lock, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
            acquired = true;
            byte[] original = GitLocalOperation.fileBytes(index, 32 * 1024 * 1024);
            temporary = Files.createTempDirectory(read.gitDirectory(), "tuink-stash-");
            var base = tree(plan.head().objectId()); var indexed = index();
            var untracked = new HashSet<GitPath>();
            for (var entry : plan.selection().catalog().snapshot().entries()) if (entry.untracked()) untracked.add(entry.path());
            var tracked = plan.paths().stream().filter(path -> !untracked.contains(path)).toList();
            var selectedIndex = new LinkedHashMap<GitPath, Entry>();
            var selectedWorking = new LinkedHashMap<GitPath, Entry>();
            var selectedUntracked = new LinkedHashMap<GitPath, Entry>();
            var untrackedVersions = new HashMap<GitPath, String>();
            Map<GitPath, GitWorkingFiles.Entry> saved;
            try (var capture = GitWorkingFiles.Snapshot.forPublication(read)) {
                var staged = tree(capture.tree());
                for (var path : tracked) if (indexed.containsKey(path) && !staged.containsKey(path))
                    throw GitReadContext.invalid("Stash cannot preserve intent-to-add index flags; stage the file or use external Git");
                saved = capture.capture(plan.paths(), RepositoryStage.MAX_SAVED_BYTES, 64L * 1024 * 1024);
            }
            for (var path : plan.paths()) {
                read.check();
                var nativeEntry = saved.get(path);
                Entry disk = nativeEntry == null ? null : new Entry(nativeEntry.mode(), nativeEntry.object());
                if (untracked.contains(path)) {
                    untrackedVersions.put(path, merge.workingVersion(read, List.of(path)));
                    if (disk == null) throw GitReadContext.changed("Untracked file disappeared before Stash");
                    selectedUntracked.put(path, disk);
                } else {
                    Entry entry = indexed.get(path);
                    if (entry != null) selectedIndex.put(path, entry);
                    if (disk != null) selectedWorking.put(path, disk);
                }
            }
            Path stagedIndex = temporary.resolve("staged"), workingIndex = temporary.resolve("working"), untrackedIndex = temporary.resolve("untracked");
            String stagedTree = candidate(stagedIndex, plan.head().objectId(), tracked, selectedIndex);
            String workingTree = candidate(workingIndex, stagedTree, tracked, selectedWorking);
            String untrackedTree = candidate(untrackedIndex, "", plan.paths().stream().filter(untracked::contains).toList(), selectedUntracked);
            String baseTree = GitReadContext.utf8(read.query(true, "rev-parse", plan.head().objectId() + "^{tree}")).strip();
            if (stagedTree.equals(baseTree) && workingTree.equals(baseTree) && selectedUntracked.isEmpty())
                throw new NoChanges();
            verifyScope(plan.head().objectId(), stagedTree, tracked); verifyScope(plan.head().objectId(), workingTree, tracked);
            var intendedIndex = new HashMap<>(base); for (var path : tracked) intendedIndex.remove(path); intendedIndex.putAll(selectedIndex);
            var intendedWorking = new HashMap<>(base); for (var path : tracked) intendedWorking.remove(path); intendedWorking.putAll(selectedWorking);
            if (!tree(stagedTree).equals(intendedIndex) || !tree(workingTree).equals(intendedWorking)
                || !tree(untrackedTree).equals(selectedUntracked)) throw GitReadContext.invalid("Prepared stash trees differ from the saved scope");
            String branch = plan.head().kind() == RepositorySnapshot.HeadKind.BRANCH ? plan.head().name() : "(no branch)";
            String message = plan.selection().message().isBlank() ? "WIP on " + branch : "On " + branch + ": " + plan.selection().message();
            String indexCommit = commit(stagedTree, List.of(plan.head().objectId()), "index on " + branch);
            var parents = new ArrayList<>(List.of(plan.head().objectId(), indexCommit));
            if (!selectedUntracked.isEmpty()) parents.add(commit(untrackedTree, List.of(), "untracked files on " + branch));
            String object = commit(workingTree, parents, message);
            Path candidateIndex = temporary.resolve("publish-index"); Files.write(candidateIndex, original);
            if (!plan.selection().keepIndex()) update(candidateIndex, tracked, base);
            byte[] replacement = GitLocalOperation.fileBytes(candidateIndex, 32 * 1024 * 1024);
            if (!Arrays.equals(original, GitLocalOperation.fileBytes(index, 32 * 1024 * 1024))) throw GitReadContext.changed("Index changed before stash publication");
            String old = plan.selection().catalog().entries().isEmpty() ? zero : plan.selection().catalog().entries().get(0).objectId();
            command(null, new byte[0], "update-ref", "--create-reflog", "-m", message, "refs/stash", object, old);
            // A recoverable object exists before cleanup. Later failures retain it and report actual partial state.
            read.verify(plan.head());
            if (!merge.workingVersion(read, plan.verificationPaths()).equals(plan.workingVersion()))
                throw GitReadContext.changed("Saved files changed after stash publication; stash retained and cleanup refused");
            var cleanup = plan.selection().keepIndex() ? selectedIndex : base;
            var restore = tracked.stream().filter(path -> cleanup.containsKey(path) || selectedWorking.containsKey(path)).toList();
            if (!restore.isEmpty()) command(workingIndex, paths(restore), "restore", "--source=" + (plan.selection().keepIndex() ? stagedTree : plan.head().objectId()),
                "--worktree", "--pathspec-from-file=-", "--pathspec-file-nul");
            for (var path : plan.paths()) if (untracked.contains(path)) {
                read.check();
                if (!merge.workingVersion(read, List.of(path)).equals(untrackedVersions.get(path)))
                    throw GitReadContext.changed("Untracked file changed after stash publication; file and stash retained");
                Files.delete(GitLocalOperation.path(read, path));
            }
            if (!plan.selection().keepIndex() && !tracked.isEmpty()) {
                ByteBuffer buffer = ByteBuffer.wrap(replacement); while (buffer.hasRemaining()) { read.check(); channel.write(buffer); }
                if (Files.getFileStore(index).supportsFileAttributeView("posix"))
                    Files.setPosixFilePermissions(lock, Files.getPosixFilePermissions(index, LinkOption.NOFOLLOW_LINKS));
                channel.force(true); channel.close(); monitor.phase(RepositoryOperation.Phase.PUBLISHING);
                Files.move(lock, index, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING); publishedIndex = true;
                Path hook = GitStage.postIndexHook(read);
                if (hook != null) {
                    var output = process.hook(read.root(), hook, List.of("0", "0"), Map.of("GIT_DIR", read.gitDirectory().toString(),
                        "GIT_WORK_TREE", read.root().toString(), "GIT_INDEX_FILE", index.toString()), deadline, cancelled, monitor);
                    if (output.exitCode() != 0) throw GitReadContext.invalid("Stash created; post-index-change hook failed: " + GitReadContext.utf8(output.stderr()));
                }
            }
            return new GitProcess.Output(0, object.getBytes(StandardCharsets.US_ASCII), new byte[0]);
        } finally {
            if (acquired && !publishedIndex) Files.deleteIfExists(lock);
            if (temporary != null) try (var walk = Files.walk(temporary)) {
                for (Path file : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file);
            }
        }
    }
    private String candidate(Path index, String base, List<GitPath> selected, Map<GitPath, Entry> entries) throws IOException, InterruptedException {
        command(index, new byte[0], "read-tree", base.isEmpty() ? "--empty" : base);
        update(index, selected, entries); return id(command(index, new byte[0], "write-tree"));
    }
    private void update(Path index, List<GitPath> selected, Map<GitPath, Entry> entries) throws IOException, InterruptedException {
        if (selected.isEmpty()) return;
        var input = new ByteArrayOutputStream();
        for (var path : selected) entry(input, path, null);
        for (var path : selected) if (entries.get(path) != null) entry(input, path, entries.get(path));
        command(index, input.toByteArray(), "update-index", "-z", "--index-info");
    }
    private void entry(ByteArrayOutputStream out, GitPath path, Entry entry) {
        out.writeBytes(((entry == null ? "0 " + zero : entry.mode() + " " + entry.object()) + "\t").getBytes(StandardCharsets.US_ASCII));
        out.writeBytes(path.bytes()); out.write(0);
    }
    private Map<GitPath, Entry> index() throws IOException, InterruptedException {
        return indexEntries(read.query(true, "ls-files", "--stage", "-z"));
    }
    private static Map<GitPath, Entry> indexEntries(byte[] raw) throws IOException {
        var result = new HashMap<GitPath, Entry>();
        records(raw, (header, path) -> {
            var fields = header.split(" "); if (fields.length != 3 || !fields[2].equals("0")) throw GitReadContext.invalid("Resolve the index before creating a stash");
            result.put(path, new Entry(fields[0], fields[1]));
        }); return result;
    }
    private Map<GitPath, Entry> tree(String tree) throws IOException, InterruptedException {
        return treeEntries(read, tree);
    }
    private static Map<GitPath, Entry> treeEntries(GitReadContext read, String tree) throws IOException, InterruptedException {
        var result = new HashMap<GitPath, Entry>(); byte[] raw = read.query(true, "ls-tree", "-r", "-z", tree);
        records(raw, (header, path) -> { var fields = header.split(" "); result.put(path, new Entry(fields[0], fields[2])); }); return result;
    }
    @FunctionalInterface private interface Record { void accept(String header, GitPath path) throws IOException; }
    private static void records(byte[] raw, Record accept) throws IOException {
        int start = 0;
        for (int end = 0; end < raw.length; end++) if (raw[end] == 0) {
            int tab = start; while (tab < end && raw[tab] != '\t') tab++;
            if (tab == end) throw GitReadContext.invalid("Invalid native tree/index record");
            accept.accept(new String(raw, start, tab - start, StandardCharsets.US_ASCII), new GitPath(Arrays.copyOfRange(raw, tab + 1, end))); start = end + 1;
        }
        if (start != raw.length) throw GitReadContext.invalid("Incomplete native tree/index record");
    }
    private void verifyScope(String before, String after, List<GitPath> selected) throws IOException, InterruptedException {
        byte[] raw = read.query(true, "diff-tree", "--no-renames", "--no-commit-id", "--name-only", "-r", "-z", before, after);
        var allowed = new HashSet<>(selected); int start = 0;
        for (int end = 0; end < raw.length; end++) if (raw[end] == 0) {
            if (!allowed.contains(new GitPath(Arrays.copyOfRange(raw, start, end)))) throw GitReadContext.invalid("Stash candidate contains changes outside Review");
            start = end + 1;
        }
        if (start != raw.length) throw GitReadContext.invalid("Incomplete stash scope verification");
    }
    private String commit(String tree, List<String> parents, String message) throws IOException, InterruptedException {
        var args = new ArrayList<>(List.of("commit-tree", tree)); for (var parent : parents) args.addAll(List.of("-p", parent));
        return id(command(null, (message + "\n").getBytes(StandardCharsets.UTF_8), args.toArray(String[]::new)));
    }
    private static byte[] paths(List<GitPath> paths) {
        var out = new ByteArrayOutputStream(); for (var path : paths) { out.writeBytes(path.bytes()); out.write(0); } return out.toByteArray();
    }
    private String id(GitProcess.Output output) throws IOException {
        String id = GitReadContext.utf8(output.stdout()).strip();
        if (!id.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Invalid stash object identity"); return id;
    }
    private GitProcess.Output command(Path index, byte[] input, String... arguments) throws IOException, InterruptedException {
        var args = new ArrayList<>(List.of("--literal-pathspecs", "--no-replace-objects", "--git-dir=" + read.gitDirectory(), "--work-tree=" + read.root(), "-c", "commit.gpgsign=false"));
        if (index != null) args.addAll(List.of("-c", "core.hooksPath=" + index.getParent().resolve("no-hooks")));
        args.addAll(List.of(arguments)); var output = process.write(read.root(), args, input, index, deadline, cancelled, monitor);
        if (output.exitCode() != 0 || output.stdoutTruncated()) throw GitReadContext.invalid("Cannot prepare or publish stash: " + GitReadContext.utf8(output.stderr()));
        return output;
    }
}
