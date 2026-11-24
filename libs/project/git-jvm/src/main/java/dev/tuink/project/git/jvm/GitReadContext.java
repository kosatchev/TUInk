package dev.tuink.project.git.jvm;

import dev.tuink.project.git.RepositorySnapshot;
import dev.tuink.project.git.RepositoryService.Problem;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

/** One bounded, pinned read of refs/trees. Ref names and object IDs are never shell input. */
final class GitReadContext {
    private final GitProcess process;
    private final RepositorySnapshot.Location location;
    RepositorySnapshot.Location location(){return location;}
    Path root(){return root;}
    Path gitDirectory(){return gitDirectory;}
    private final Path root, gitDirectory;
    private final long deadline;
    final BooleanSupplier cancelled;
    final dev.tuink.project.git.RepositoryLimits limits;
    GitReadContext(GitProcess process, long timeout, RepositorySnapshot.Location location, BooleanSupplier cancelled) {
        this(process, timeout, location, cancelled, dev.tuink.project.git.RepositoryLimits.defaults());
    }
    GitReadContext(GitProcess process, long timeout, RepositorySnapshot.Location location, BooleanSupplier cancelled,
            dev.tuink.project.git.RepositoryLimits limits) {
        this.limits = limits;
        this.process = process; this.location = location; this.cancelled = cancelled; deadline = System.nanoTime() + timeout;
        root = Path.of(URI.create(location.workTree())); gitDirectory = Path.of(URI.create(location.gitDirectory()));
    }
    void verify(RepositorySnapshot.Head expected) throws IOException, InterruptedException {
        verifyLocation();
        verifyHead(expected);
    }
    void verifyLocation() throws IOException, InterruptedException {
        if (!root.equals(path(query(false, "rev-parse", "--path-format=absolute", "--show-toplevel")))
            || !gitDirectory.equals(path(query(false, "rev-parse", "--absolute-git-dir")))
            || !Path.of(URI.create(location.commonDirectory())).equals(path(query(false, "rev-parse", "--path-format=absolute", "--git-common-dir"))))
            throw changed("Repository identity changed; refresh branches");
    }
    private void verifyHead(RepositorySnapshot.Head expected) throws IOException, InterruptedException {
        var oid = run(true, "rev-parse", "--verify", "HEAD");
        String actual = oid.exitCode() == 0 ? utf8(oid.stdout()).strip() : "";
        if (oid.exitCode() != 0 && expected.kind() != RepositorySnapshot.HeadKind.UNBORN
            || !actual.equals(expected.objectId())) throw changed("HEAD changed; refresh branches");
        var symbolic = run(true, "symbolic-ref", "-q", "HEAD");
        if (symbolic.exitCode() != 0 && symbolic.exitCode() != 1) throw changed("Cannot resolve current branch");
        String name = symbolic.exitCode() == 0 ? utf8(symbolic.stdout()).stripTrailing() : "";
        String wanted = expected.kind() == RepositorySnapshot.HeadKind.DETACHED ? "" : "refs/heads/" + expected.name();
        if (!wanted.equals(name)) throw changed("Current branch changed; refresh branches");
    }
    void verifyRef(String ref, String expected) throws IOException, InterruptedException {
        if (!(ref.startsWith("refs/heads/") || ref.startsWith("refs/remotes/"))
            || run(true, "check-ref-format", ref).exitCode() != 0) throw invalid("Invalid branch reference");
        var value = run(true, "rev-parse", "--verify", "--end-of-options", ref + "^{commit}");
        if (value.exitCode() != 0 || !utf8(value.stdout()).strip().equals(expected)) throw changed("Selected branch changed; refresh branches");
    }
    void verifyTag(String ref, String expected) throws IOException, InterruptedException {
        if (!ref.startsWith("refs/tags/") || run(true, "check-ref-format", ref).exitCode() != 0) throw invalid("Invalid tag reference");
        var value = run(true, "rev-parse", "--verify", "--end-of-options", ref);
        if (value.exitCode() != 0 || !utf8(value.stdout()).strip().equals(expected)) throw changed("Selected tag changed; refresh tags");
    }
    byte[] blob(String oid) throws IOException, InterruptedException {
        if (oid.isEmpty()) return new byte[0];
        return object("blob", oid, limits.diffBytes());
    }
    byte[] object(String type, String oid, int maximum) throws IOException, InterruptedException {
        if (!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw invalid("Invalid Git object identity");
        long size;
        try { size = Long.parseLong(utf8(query(true, "cat-file", "-s", oid)).strip()); }
        catch (NumberFormatException malformed) { throw invalid("Invalid Git object size"); }
        if (size < 0 || size > maximum) throw new GitProcess.Failure(Problem.OUTPUT_LIMIT, "Git " + type + " limit: " + maximum + " bytes per input");
        byte[] bytes = query(true, "cat-file", type, oid);
        if (bytes.length != size) throw invalid("Git object size changed");
        return bytes;
    }
    String historyVersion() throws IOException, InterruptedException {
        final java.security.MessageDigest digest;
        try { digest = java.security.MessageDigest.getInstance("SHA-256"); }
        catch (java.security.NoSuchAlgorithmException unavailable) { throw new AssertionError(unavailable); }
        for (String name : List.of("shallow", "info/grafts")) {
            digest.update(name.getBytes(StandardCharsets.US_ASCII));
            byte[] bytes = historyMetadata(name);
            digest.update(bytes == null ? (byte) 0 : (byte) 1);
            if (bytes != null) digest.update(bytes);
        }
        return java.util.HexFormat.of().formatHex(digest.digest());
    }
    java.util.Set<String> shallowRoots() throws IOException, InterruptedException {
        byte[] bytes = historyMetadata("shallow");
        if (bytes == null) return java.util.Set.of();
        var roots = new java.util.HashSet<String>();
        for (String line : utf8(bytes).split("\n")) {
            if (!line.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw invalid("Invalid shallow boundary");
            roots.add(line);
        }
        return java.util.Set.copyOf(roots);
    }
    private byte[] historyMetadata(String name) throws IOException, InterruptedException {
        check(); byte[] raw = query(true, "rev-parse", "--path-format=absolute", "--git-path", name);
        if (raw.length < 2 || raw[raw.length - 1] != '\n') throw invalid("Invalid history metadata path");
        Path file = Path.of(utf8(java.util.Arrays.copyOf(raw, raw.length - 1)));
        try (var input = java.nio.file.Files.newInputStream(file, java.nio.file.StandardOpenOption.READ, java.nio.file.LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(1024 * 1024 + 1);
            if (bytes.length > 1024 * 1024) throw new GitProcess.Failure(Problem.OUTPUT_LIMIT, "History boundary metadata exceeds 1 MiB");
            return bytes;
        } catch (java.nio.file.NoSuchFileException absent) { return null; }
    }
    byte[] query(boolean pinned, String... arguments) throws IOException, InterruptedException {
        var value = run(pinned, arguments);
        if (value.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Cannot read Git branches or trees");
        return value.stdout();
    }
    void queryTo(java.io.OutputStream destination, long maximumBytes, String... arguments) throws IOException, InterruptedException {
        check();
        var value = process.runTo(root, arguments(true, arguments), deadline, cancelled, destination, maximumBytes);
        if (value.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Cannot read Git branches or trees");
    }
    GitProcess.Output run(boolean pinned, String... arguments) throws IOException, InterruptedException {
        check(); return process.run(root, arguments(pinned, arguments), deadline, cancelled);
    }
    GitProcess.Output runInput(byte[] input,String... arguments)throws IOException,InterruptedException {
        check();return process.readInput(root,arguments(true,arguments),input,deadline,cancelled);
    }
    GitProcess.Output runIndex(Path index, String... arguments) throws IOException, InterruptedException {
        check(); return process.readIndex(root, arguments(true, arguments), index, deadline, cancelled);
    }
    GitProcess.Output indexInput(Path index, byte[] input, String... arguments) throws IOException, InterruptedException {
        check(); return process.readIndexInput(root, arguments(true, arguments), input, index, deadline, cancelled);
    }
    GitProcess.Output snapshotInput(Path index, Path objects, byte[] input, String... arguments) throws IOException, InterruptedException {
        check(); return process.readSnapshotInput(root, arguments(true, arguments), input, index, objects,
            Path.of(URI.create(location.commonDirectory())).resolve("objects"), deadline, cancelled);
    }
    private List<String> arguments(boolean pinned, String... arguments) {
        var args = new ArrayList<String>(); args.addAll(List.of("--literal-pathspecs", "--no-replace-objects"));
        if (pinned) args.addAll(List.of("--git-dir=" + gitDirectory, "--work-tree=" + root));
        args.addAll(List.of(arguments)); return args;
    }
    void check() throws IOException, InterruptedException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (System.nanoTime() - deadline >= 0) throw new GitProcess.Failure(Problem.TIMEOUT, "Git branch query timed out");
    }
    static String utf8(byte[] bytes) throws IOException {
        return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
    }
    private static Path path(byte[] bytes) throws IOException {
        if (bytes.length < 2 || bytes[bytes.length - 1] != '\n') throw invalid("Invalid repository path");
        return Path.of(utf8(java.util.Arrays.copyOf(bytes, bytes.length - 1))).toRealPath();
    }
    static GitProcess.Failure invalid(String text) { return new GitProcess.Failure(Problem.INVALID_RESPONSE, text); }
    static GitProcess.Failure changed(String text) { return new GitProcess.Failure(Problem.CONTEXT_CHANGED, text); }
}
