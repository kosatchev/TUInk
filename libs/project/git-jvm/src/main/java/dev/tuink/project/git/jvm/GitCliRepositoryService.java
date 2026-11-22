package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryComparison;
import dev.tuink.project.git.RepositoryBranches;
import dev.tuink.project.git.RepositoryHistory;
import dev.tuink.project.git.RepositoryFileHistory;
import dev.tuink.project.git.RepositoryService;
import dev.tuink.project.git.RepositorySnapshot.Location;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;

/** Bounded system Git backend; linked worktree administration is discovered by Git itself. */
public final class GitCliRepositoryService implements RepositoryService {
    private static final Pattern VERSION = Pattern.compile("git version ([0-9]+)\\.([0-9]+).*", Pattern.DOTALL);
    private final GitProcess process;
    private final long timeoutNanos;
    private final int maximumEntries;
    private final GitFileHistoryTraversal.Cache fileHistoryCache = new GitFileHistoryTraversal.Cache();
    public GitCliRepositoryService() { this("git", System.getenv(), Duration.ofSeconds(20), 4 * 1024 * 1024, 64 * 1024, 5000); }
    GitCliRepositoryService(String executable, Map<String, String> environment, Duration timeout,
        int stdoutLimit, int stderrLimit, int maximumEntries) {
        if (timeout.isZero() || timeout.isNegative() || timeout.compareTo(Duration.ofMinutes(5)) > 0 || maximumEntries < 1)
            throw new IllegalArgumentException("Invalid repository query limits");
        process = new GitProcess(executable, environment, stdoutLimit, stderrLimit);
        timeoutNanos = timeout.toNanos(); this.maximumEntries = maximumEntries;
    }
    @Override public Result status(String workingFolderUri, BooleanSupplier cancelled) {
        long deadline = System.nanoTime() + timeoutNanos;
        try {
            Path folder = Path.of(URI.create(workingFolderUri)).toRealPath();
            if (!Files.isDirectory(folder)) return new Failure(Problem.ACCESS, "Working folder is unavailable");
            var version = process.run(folder, List.of("--version"), deadline, cancelled);
            var match = VERSION.matcher(text(version.stdout()).strip());
            if (version.exitCode() != 0 || !match.matches() || Integer.parseInt(match.group(1)) < 2
                || Integer.parseInt(match.group(1)) == 2 && Integer.parseInt(match.group(2)) < 31)
                return new Failure(Problem.UNSUPPORTED_GIT, "Repository browsing requires Git 2.31 or newer");
            var top = process.run(folder, List.of("rev-parse", "--path-format=absolute", "--show-toplevel"), deadline, cancelled);
            if (top.exitCode() != 0) {
                String error = text(top.stderr());
                if (error.contains("not a git repository")) return new NotRepository();
                return failed(error);
            }
            Path workTree = path(top.stdout());
            Path gitDirectory = path(query(folder, List.of("rev-parse", "--absolute-git-dir"), deadline, cancelled));
            Path common = path(query(folder, List.of("rev-parse", "--path-format=absolute", "--git-common-dir"), deadline, cancelled));
            var location = new Location(workTree.toUri().toString(), gitDirectory.toUri().toString(), common.toUri().toString());
            byte[] status = query(workTree, List.of("--git-dir=" + gitDirectory, "--work-tree=" + workTree,
                "status", "--porcelain=v2", "-z", "--branch", "--untracked-files=all", "--ignore-submodules=none"), deadline, cancelled);
            // External changes to a .git indirection must not mix identities from different discoveries.
            if (!workTree.equals(path(query(folder, List.of("rev-parse", "--path-format=absolute", "--show-toplevel"), deadline, cancelled)))
                || !gitDirectory.equals(path(query(folder, List.of("rev-parse", "--absolute-git-dir"), deadline, cancelled)))
                || !common.equals(path(query(folder, List.of("rev-parse", "--path-format=absolute", "--git-common-dir"), deadline, cancelled)))
                || !folder.equals(Path.of(URI.create(workingFolderUri)).toRealPath()))
                return new Failure(Problem.CONTEXT_CHANGED, "Repository changed during refresh; refresh again");
            var parsed = PorcelainStatus.parse(location, status, maximumEntries);
            return new Ready(new dev.tuink.project.git.RepositorySnapshot(location, parsed.head(), parsed.entries(), parsed.truncated(), folder.toUri().toString()));
        } catch (GitProcess.Failure failure) { return new Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException cancelledQuery) { Thread.currentThread().interrupt(); return new Cancelled(); }
        catch (IllegalArgumentException invalid) { return new Failure(Problem.INVALID_RESPONSE, "Git returned an unsupported repository response"); }
        catch (IOException | SecurityException inaccessible) { return new Failure(Problem.ACCESS, "Cannot read the repository: " + safe(inaccessible.getMessage())); }
    }
    private byte[] query(Path folder, List<String> arguments, long deadline, BooleanSupplier cancelled) throws IOException, InterruptedException {
        var output = process.run(folder, arguments, deadline, cancelled);
        if (output.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Git: " + safe(text(output.stderr())));
        return output.stdout();
    }
    @Override public RepositoryComparison.Result compare(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        try { return new RepositoryComparison.Ready(new GitComparison(process, timeoutNanos, request, cancelled).read()); }
        catch (GitProcess.Failure failed) { return new RepositoryComparison.Failure(failed.problem, failed.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new RepositoryComparison.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failed) {
            return new RepositoryComparison.Failure(Problem.ACCESS, "Cannot read Git comparison: " + safe(failed.getMessage()));
        }
    }
    @Override public dev.tuink.project.git.RepositoryDeletedFile.Result deletedFile(RepositoryComparison.Request request, BooleanSupplier cancelled) {
        try { return new dev.tuink.project.git.RepositoryDeletedFile.Ready(new GitComparison(process, timeoutNanos, request, cancelled).deletedFile()); }
        catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryDeletedFile.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryDeletedFile.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new dev.tuink.project.git.RepositoryDeletedFile.Failure(Problem.ACCESS, "Cannot open deleted file: " + safe(failure.getMessage()));
        }
    }
    @Override public dev.tuink.project.git.RepositoryDeletedFile.Result restoreDeletedFile(dev.tuink.project.git.RepositoryDeletedFile.Content content, BooleanSupplier cancelled) {
        try { return new GitComparison(process, timeoutNanos, content.request(), cancelled).restoreDeletedFile(content); }
        catch (GitProcess.Failure failure) { return new dev.tuink.project.git.RepositoryDeletedFile.Failure(failure.problem, failure.getMessage()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return new dev.tuink.project.git.RepositoryDeletedFile.Cancelled(); }
        catch (IOException | IllegalArgumentException | SecurityException failure) {
            return new dev.tuink.project.git.RepositoryDeletedFile.Failure(Problem.ACCESS, "Cannot restore deleted file: " + safe(failure.getMessage()));
        }
    }
    @Override public boolean comparisonCurrent(RepositoryComparison.Snapshot snapshot, BooleanSupplier cancelled) {
        try { return new GitComparison(process, timeoutNanos, snapshot.request(), cancelled).current(snapshot.version()); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return false; }
        catch (IOException | IllegalArgumentException | SecurityException failed) { return false; }
    }
    @Override public RepositoryBranches.CatalogResult branches(RepositoryBranches.Request request, BooleanSupplier cancelled) {
        return branchRead(request.location(), cancelled, reader -> new RepositoryBranches.CatalogReady(reader.catalog(request)), failure -> failure, RepositoryBranches.Cancelled::new);
    }
    @Override public RepositoryBranches.ComparisonResult compareBranches(RepositoryBranches.ComparisonRequest request, BooleanSupplier cancelled) {
        return branchRead(request.context().location(), cancelled, reader -> new RepositoryBranches.ComparisonReady(reader.compare(request)), failure -> failure, RepositoryBranches.Cancelled::new);
    }
    @Override public RepositoryBranches.FileResult compareBranchFile(RepositoryBranches.FileRequest request, BooleanSupplier cancelled) {
        return branchRead(request.comparison().request().context().location(), cancelled, reader -> new RepositoryBranches.FileReady(reader.file(request)), failure -> failure, RepositoryBranches.Cancelled::new);
    }
    @FunctionalInterface private interface BranchRead<R> { R read(GitBranchesReader reader) throws IOException, InterruptedException; }
    @Override public RepositoryHistory.PageResult history(RepositoryHistory.PageRequest request, BooleanSupplier cancelled) {
        return historyRead(request.target(), cancelled, reader -> new RepositoryHistory.PageReady(reader.page(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @Override public RepositoryHistory.FilesResult commitFiles(RepositoryHistory.CommitRequest request, BooleanSupplier cancelled) {
        return historyRead(request.target(), cancelled, reader -> new RepositoryHistory.FilesReady(reader.files(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @Override public RepositoryHistory.DiffResult commitDiff(RepositoryHistory.FileRequest request, BooleanSupplier cancelled) {
        return historyRead(request.files().request().target(), cancelled, reader -> new RepositoryHistory.DiffReady(reader.diff(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @Override public RepositoryHistory.VersionResult historicalFile(RepositoryHistory.VersionRequest request, BooleanSupplier cancelled) {
        return historyRead(request.file().files().request().target(), cancelled, reader -> new RepositoryHistory.VersionReady(reader.version(request)), failure -> failure, RepositoryHistory.Cancelled::new);
    }
    @FunctionalInterface private interface HistoryRead<R> { R read(GitHistoryReader reader) throws IOException, InterruptedException; }
    @Override public RepositoryFileHistory.PageResult fileHistory(RepositoryFileHistory.PageRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.target(), cancelled, reader -> new RepositoryFileHistory.PageReady(reader.page(request)), failure -> failure, RepositoryFileHistory.Cancelled::new);
    }
    @Override public RepositoryFileHistory.DiffResult fileHistoryDiff(RepositoryFileHistory.CompareRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.selected().target(), cancelled, reader -> new RepositoryFileHistory.DiffReady(reader.diff(request)), failure -> failure, RepositoryFileHistory.Cancelled::new);
    }
    @Override public RepositoryFileHistory.ContentResult fileHistoryContent(RepositoryFileHistory.ContentRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.selected().target(), cancelled, reader -> new RepositoryFileHistory.ContentReady(reader.content(request)), failure -> failure, RepositoryFileHistory.Cancelled::new);
    }
    @Override public boolean fileHistoryCurrent(RepositoryFileHistory.EntryRequest request, BooleanSupplier cancelled) {
        return fileHistoryRead(request.target(), cancelled, reader -> reader.current(request), failure -> false, () -> false);
    }
    @FunctionalInterface private interface FileHistoryRead<R> { R read(GitFileHistoryReader reader) throws IOException, InterruptedException; }
    private <R> R fileHistoryRead(RepositoryFileHistory.Target target, BooleanSupplier cancelled, FileHistoryRead<R> work,
        java.util.function.Function<RepositoryFileHistory.Failure, R> failure, java.util.function.Supplier<R> cancellation) {
        try { return work.read(new GitFileHistoryReader(new GitReadContext(process, timeoutNanos, target.context().location(), cancelled), fileHistoryCache)); }
        catch (GitProcess.Failure failed) { return failure.apply(new RepositoryFileHistory.Failure(failed.problem, failed.getMessage())); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return cancellation.get(); }
        catch (IllegalArgumentException malformed) { return failure.apply(new RepositoryFileHistory.Failure(Problem.INVALID_RESPONSE, "Unsupported file history response")); }
        catch (IOException | SecurityException inaccessible) { return failure.apply(new RepositoryFileHistory.Failure(Problem.ACCESS, "Cannot read file history: " + safe(inaccessible.getMessage()))); }
    }
    private <R> R historyRead(RepositoryHistory.Target target, BooleanSupplier cancelled, HistoryRead<R> work,
        java.util.function.Function<RepositoryHistory.Failure, R> failure, java.util.function.Supplier<R> cancellation) {
        try { return work.read(new GitHistoryReader(new GitReadContext(process, timeoutNanos, target.context().location(), cancelled), maximumEntries)); }
        catch (GitProcess.Failure failed) { return failure.apply(new RepositoryHistory.Failure(failed.problem, failed.getMessage())); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return cancellation.get(); }
        catch (IllegalArgumentException malformed) { return failure.apply(new RepositoryHistory.Failure(Problem.INVALID_RESPONSE, "Unsupported Git history response")); }
        catch (IOException | SecurityException inaccessible) { return failure.apply(new RepositoryHistory.Failure(Problem.ACCESS, "Cannot read history: " + safe(inaccessible.getMessage()))); }
    }
    private <R> R branchRead(Location location, BooleanSupplier cancelled, BranchRead<R> work,
        java.util.function.Function<RepositoryBranches.Failure, R> failure, java.util.function.Supplier<R> cancellation) {
        try { return work.read(new GitBranchesReader(new GitReadContext(process, timeoutNanos, location, cancelled), maximumEntries)); }
        catch (GitProcess.Failure failed) { return failure.apply(new RepositoryBranches.Failure(failed.problem, failed.getMessage())); }
        catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return cancellation.get(); }
        catch (IllegalArgumentException malformed) { return failure.apply(new RepositoryBranches.Failure(Problem.INVALID_RESPONSE, "Unsupported Git branch response")); }
        catch (IOException | SecurityException inaccessible) { return failure.apply(new RepositoryBranches.Failure(Problem.ACCESS, "Cannot read branches: " + safe(inaccessible.getMessage()))); }
    }
    private static Path path(byte[] bytes) throws IOException {
        if (bytes.length < 2 || bytes[bytes.length - 1] != '\n') throw new IllegalArgumentException("Missing Git path terminator");
        // Remove exactly Git's terminator: newline and whitespace can be part of the actual directory name.
        String decoded = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes, 0, bytes.length - 1)).toString();
        Path path = Path.of(decoded);
        if (!path.isAbsolute()) throw new IllegalArgumentException("Git did not return an absolute path");
        return path.toRealPath();
    }
    private static String text(byte[] bytes) { return new String(bytes, StandardCharsets.UTF_8); }
    private static String safe(String message) {
        if (message == null) return "unavailable";
        int end = Math.min(message.length(), 1024);
        if (end < message.length() && Character.isHighSurrogate(message.charAt(end - 1)) && Character.isLowSurrogate(message.charAt(end))) end--;
        String bounded = message.substring(0, end);
        return GitPath.display(bounded).strip();
    }
    private static Failure failed(String message) { return new Failure(Problem.COMMAND_FAILED, "Git: " + safe(message)); }
}
