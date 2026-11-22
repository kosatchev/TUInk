package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.editor.diff.TextComparison.Row;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryComparison.*;
import dev.tuink.project.git.RepositoryService.Problem;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Bounded saved-data comparisons and explicit file restoration; Git metadata remains read only. */
final class GitComparison {
    static final long MAX_RESTORE_BYTES = 256L * 1024 * 1024;
    static final int MAX_BYTES = 1024 * 1024, MAX_LINES = 12000, MAX_LINE = 65536;
    private final GitProcess process;
    private final long deadline;
    private final BooleanSupplier cancelled;
    private final Request request;
    private final Path root, gitDirectory;
    private record ObjectEntry(String mode, String oid, String token) {}
    private record Disk(Path path, byte[] bytes, String digest) {}
    GitComparison(GitProcess process, long timeoutNanos, Request request, BooleanSupplier cancelled) {
        this.process = process; this.request = request; this.cancelled = cancelled;
        deadline = System.nanoTime() + timeoutNanos;
        root = Path.of(URI.create(request.location().workTree()));
        gitDirectory = Path.of(URI.create(request.location().gitDirectory()));
    }
    Snapshot read() throws IOException, InterruptedException {
        location(); String head = head();
        var entry = request.entry();
        if (entry.conflict()) throw unsupported("Two-way Diff is unavailable for an unresolved conflict");
        if (entry.submodule().present()) throw unsupported("Submodule changes are shown in Git status; text Diff requires a regular file");
        ObjectEntry index = index();
        boolean indexed = !index.oid().isEmpty();
        if (request.kind() == Kind.STAGED && (entry.index() == dev.tuink.project.git.RepositorySnapshot.Change.DELETED ? indexed : !indexed)
            || request.kind() == Kind.UNSTAGED && (entry.untracked() ? indexed : !indexed))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Index state changed; refresh Git status before opening Diff");
        ObjectEntry base = request.kind() == Kind.STAGED
            ? head.isEmpty() ? new ObjectEntry("", "", "") : tree(head, entry.originalPath() == null ? entry.path() : entry.originalPath())
            : index;
        Disk disk = disk();
        byte[] before = blob(base), after = request.kind() == Kind.STAGED ? blob(index) : disk == null ? new byte[0] : disk.bytes();
        Version version = version(head, index, disk);
        List<String> left = lines(before), right = lines(after), diskLines = disk == null ? List.of() : lines(disk.bytes());
        Snapshot result;
        if (left == null || right == null) {
            String notice = "Binary or non-UTF-8 content: text comparison is unavailable";
            result = new Snapshot(request, version, List.of(new Row('h', -1, -1, -1, notice)), List.of(), null, false, notice);
        } else {
            Source source = disk == null || diskLines == null ? null : new Source(disk.path().toUri().toString(), disk.digest(),
                disk.bytes().length, diskLines.isEmpty() ? List.of("") : diskLines.stream().map(dev.tuink.diff.jgit.UnifiedTextDiff::plain).toList());
            result = UnifiedComparison.build(request, version, left, right, source, diskLines == null ? List.of() : diskLines, cancelled);
        }
        if (!current(version)) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Saved inputs changed while reading Diff; refresh Git status");
        return result;
    }
    dev.tuink.project.git.RepositoryDeletedFile.Content deletedFile() throws IOException, InterruptedException {
        location(); String head = head();
        if (request.entry().conflict() || request.entry().submodule().present())
            throw unsupported("Opening a deleted version requires a resolved ordinary file");
        ObjectEntry indexed = index();
        Disk disk = disk();
        if (disk != null) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "The file exists again; refresh Files and open its working version");
        var source = indexed.oid().isEmpty() ? dev.tuink.project.git.RepositoryDeletedFile.Source.HEAD
            : dev.tuink.project.git.RepositoryDeletedFile.Source.INDEX;
        ObjectEntry object = indexed.oid().isEmpty()
            ? head.isEmpty() ? new ObjectEntry("", "", "") : tree(head, request.entry().path()) : indexed;
        if (object.oid().isEmpty()) throw unsupported("No saved Index or HEAD version is available for this file");
        List<String> lines;
        String notice = "";
        try {
            lines = lines(blob(object));
            if (lines == null) notice = "Binary or non-UTF-8 version: text is unavailable; the original bytes can still be restored";
        } catch (GitProcess.Failure limited) {
            if (limited.problem != Problem.OUTPUT_LIMIT) throw limited;
            lines = List.of(); notice = "Text preview limit reached; the saved file can still be restored";
        }
        var version = version(head, indexed, null);
        if (!current(version)) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Saved file version changed; refresh Git status");
        return new dev.tuink.project.git.RepositoryDeletedFile.Content(request, version, source, object.oid(), object.mode(),
            lines == null ? List.of() : lines, notice);
    }

    dev.tuink.project.git.RepositoryDeletedFile.Restored restoreDeletedFile(dev.tuink.project.git.RepositoryDeletedFile.Content expected)
            throws IOException, InterruptedException {
        var actual = deletedFile();
        if (!actual.version().equals(expected.version()) || actual.source() != expected.source()
            || !actual.objectId().equals(expected.objectId()) || !actual.mode().equals(expected.mode()))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Saved file version changed; reopen it before restoring");
        String name = name(request.entry().path());
        Path destination = root.resolve(name).normalize();
        if (!destination.startsWith(root) || destination.equals(root)) throw unsupported("Git path escapes the repository");
        Path parent = root;
        for (Path part : root.relativize(destination.getParent())) {
            check(); parent = parent.resolve(part);
            if (Files.isSymbolicLink(parent)) throw unsupported("Restore does not follow symbolic-link directories");
            try { Files.createDirectory(parent); } catch (java.nio.file.FileAlreadyExistsException present) {
                if (!Files.isDirectory(parent, LinkOption.NOFOLLOW_LINKS)) throw unsupported("Restore parent is not a directory");
            }
        }
        if (!destination.getParent().toRealPath().equals(destination.getParent())) throw unsupported("Restore parent was retargeted");
        Path staged = destination.getParent().resolve(".tuink-restore-" + java.util.UUID.randomUUID() + ".tmp");
        try {
            try (var output = Files.newOutputStream(staged, java.nio.file.StandardOpenOption.CREATE_NEW,
                java.nio.file.StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                // Stream Git's checkout conversion; .gitattributes, filters and core.autocrlf stay authoritative.
                var converted = process.runTo(root, arguments(true, "cat-file", "--filters", "--path=" + name, expected.objectId()),
                    deadline, cancelled, output, MAX_RESTORE_BYTES);
                if (converted.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Cannot read saved Git content");
            }
            if (expected.mode().equals("100755") && Files.getFileStore(staged).supportsFileAttributeView("posix")) {
                var permissions = Files.getPosixFilePermissions(staged);
                permissions.add(java.nio.file.attribute.PosixFilePermission.OWNER_EXECUTE);
                if (permissions.contains(java.nio.file.attribute.PosixFilePermission.GROUP_READ)) permissions.add(java.nio.file.attribute.PosixFilePermission.GROUP_EXECUTE);
                if (permissions.contains(java.nio.file.attribute.PosixFilePermission.OTHERS_READ)) permissions.add(java.nio.file.attribute.PosixFilePermission.OTHERS_EXECUTE);
                Files.setPosixFilePermissions(staged, permissions);
            }
            if (!current(expected.version()) || !destination.getParent().toRealPath().equals(destination.getParent()))
                throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Restore inputs changed; refresh Files");
            check();
            // A hard link publishes the complete file atomically and fails if the target appeared.
            Files.createLink(destination, staged);
            return new dev.tuink.project.git.RepositoryDeletedFile.Restored(destination.toUri().toString());
        } finally { Files.deleteIfExists(staged); }
    }

    boolean current(Version version) throws IOException, InterruptedException {
        location();
        return version.equals(version(head(), index(), disk()));
    }
    private void location() throws IOException, InterruptedException {
        if (!root.equals(path(query(false, "rev-parse", "--path-format=absolute", "--show-toplevel")))
            || !gitDirectory.equals(path(query(false, "rev-parse", "--absolute-git-dir")))
            || !Path.of(URI.create(request.location().commonDirectory())).equals(path(query(false, "rev-parse", "--path-format=absolute", "--git-common-dir"))))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Repository identity changed; refresh Git status");
    }
    private String head() throws IOException, InterruptedException {
        var output = run(true, "rev-parse", "--verify", "HEAD");
        String oid = output.exitCode() == 0 ? new String(output.stdout(), StandardCharsets.US_ASCII).strip() : "";
        if (!oid.equals(request.head().objectId())) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "HEAD changed; refresh Git status");
        if (!oid.isEmpty() && !oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw unsupported("Invalid Git object identity");
        return oid;
    }
    private ObjectEntry index() throws IOException, InterruptedException {
        var entry = request.entry();
        boolean rename = request.kind() == Kind.STAGED && entry.originalPath() != null
            && entry.index() == dev.tuink.project.git.RepositorySnapshot.Change.RENAMED;
        // Both names are read by one Git process. A rename requires the old name to be absent.
        byte[] bytes = rename
            ? query(true, "ls-files", "--stage", "-z", "--", name(entry.path()), name(entry.originalPath()))
            : query(true, "ls-files", "--stage", "-z", "--", name(entry.path()));
        try { return object(bytes, entry.path(), false); }
        catch (GitProcess.Failure changed) {
            if (rename) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Renamed index paths changed; refresh Git status");
            throw changed;
        }
    }
    private ObjectEntry tree(String oid, GitPath path) throws IOException, InterruptedException {
        return object(query(true, "ls-tree", "-z", "--full-tree", oid, "--", name(path)), path, true);
    }
    private static ObjectEntry object(byte[] bytes, GitPath path, boolean tree) throws IOException {
        if (bytes.length == 0) return new ObjectEntry("", "", "");
        int tab = -1;
        for (int i = 0; i < bytes.length; i++) if (bytes[i] == '\t') { tab = i; break; }
        if (tab < 0 || bytes[bytes.length - 1] != 0 || !Arrays.equals(path.bytes(), Arrays.copyOfRange(bytes, tab + 1, bytes.length - 1)))
            throw unsupported("Git returned an ambiguous path or unresolved index");
        String token = new String(bytes, 0, tab, StandardCharsets.US_ASCII);
        String[] fields = token.split(" ", -1);
        if (fields.length != 3 || !(tree ? fields[1].equals("blob") : fields[2].equals("0")))
            throw unsupported("Text Diff requires an ordinary resolved file");
        String mode = fields[0], oid = tree ? fields[2] : fields[1];
        if (!mode.matches("100[0-7]{3}") || !oid.matches("[0-9a-f]{40}|[0-9a-f]{64}"))
            throw unsupported("Text Diff does not follow symlinks or submodules");
        return new ObjectEntry(mode, oid.matches("0+") ? "" : oid, token);
    }
    private byte[] blob(ObjectEntry object) throws IOException, InterruptedException {
        if (object.oid().isEmpty()) return new byte[0];
        long size;
        try { size = Long.parseLong(new String(query(true, "cat-file", "-s", object.oid()), StandardCharsets.US_ASCII).strip()); }
        catch (NumberFormatException invalid) { throw unsupported("Invalid Git object size"); }
        if (size < 0 || size > MAX_BYTES) throw limit();
        byte[] bytes = query(true, "cat-file", "blob", object.oid());
        if (bytes.length != size) throw unsupported("Git object changed size");
        return bytes;
    }
    private Disk disk() throws IOException, InterruptedException {
        check(); Path candidate = root.resolve(name(request.entry().path())).normalize();
        if (!candidate.startsWith(root)) throw unsupported("Git path escapes the repository");
        Path component = root;
        for (Path part : root.relativize(candidate)) {
            check(); component = component.resolve(part);
            if (Files.isSymbolicLink(component)) throw unsupported("Text Diff does not follow symlinks");
        }
        Path physical;
        try {
            if (!Files.isRegularFile(candidate, LinkOption.NOFOLLOW_LINKS)) {
                if (!Files.exists(candidate, LinkOption.NOFOLLOW_LINKS)) return null;
                throw unsupported("Text Diff requires a regular working file");
            }
            physical = candidate.toRealPath();
            if (!physical.startsWith(root) || Files.isSymbolicLink(candidate)) throw unsupported("Text Diff does not follow paths outside the repository");
            if (Files.size(physical) > MAX_BYTES) throw limit();
        } catch (NoSuchFileException missing) { return null; }
        byte[] bytes;
        try (var input = Files.newInputStream(physical, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readNBytes(MAX_BYTES + 1); }
        check(); if (bytes.length > MAX_BYTES) throw limit();
        if (!candidate.toRealPath().equals(physical)) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Working file was retargeted");
        return new Disk(physical, bytes, digest(bytes));
    }
    private static Version version(String head, ObjectEntry index, Disk disk) {
        return new Version(head, index.token(), disk == null ? "" : disk.digest(), disk == null ? -1 : disk.bytes().length);
    }
    static List<String> lines(byte[] bytes) throws IOException {
        for (byte value : bytes) if (value == 0) return null;
        String text;
        try { text = StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString(); }
        catch (java.nio.charset.CharacterCodingException binary) { return null; }
        if (text.startsWith("\ufeff")) text = text.substring(1);
        if (text.isEmpty()) return List.of();
        var lines = List.of(text.split("(?<=\n)", -1));
        if (lines.getLast().isEmpty()) lines = lines.subList(0, lines.size() - 1);
        if (lines.size() > MAX_LINES || lines.stream().anyMatch(line -> line.length() > MAX_LINE)) throw limit();
        return List.copyOf(lines);
    }
    private byte[] query(boolean pinned, String... arguments) throws IOException, InterruptedException {
        var output = run(pinned, arguments);
        if (output.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Cannot read Git comparison inputs");
        return output.stdout();
    }
    private GitProcess.Output run(boolean pinned, String... arguments) throws IOException, InterruptedException {
        check(); return process.run(root, arguments(pinned, arguments), deadline, cancelled);
    }
    private List<String> arguments(boolean pinned, String... arguments) {
        var args = new ArrayList<String>(); args.add("--literal-pathspecs");
        if (pinned) args.addAll(List.of("--git-dir=" + gitDirectory, "--work-tree=" + root));
        args.addAll(List.of(arguments)); return args;
    }
    private static String name(GitPath path) throws IOException {
        return path.utf8().orElseThrow(() -> unsupported("This platform cannot open a Git path with non-UTF-8 bytes"));
    }
    private static Path path(byte[] bytes) throws IOException {
        if (bytes.length < 2 || bytes[bytes.length - 1] != '\n') throw unsupported("Invalid repository path");
        return Path.of(StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
            .decode(ByteBuffer.wrap(bytes, 0, bytes.length - 1)).toString()).toRealPath();
    }
    private void check() throws IOException, InterruptedException {
        if (cancelled.getAsBoolean() || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (System.nanoTime() - deadline >= 0) throw new GitProcess.Failure(Problem.TIMEOUT, "Git comparison timed out");
    }
    private static String digest(byte[] bytes) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }
    private static GitProcess.Failure limit() { return new GitProcess.Failure(Problem.OUTPUT_LIMIT, "Text Diff limit: 1 MiB per input, 12000 lines, 65536 characters per line"); }
    private static GitProcess.Failure unsupported(String message) { return new GitProcess.Failure(Problem.INVALID_RESPONSE, message); }
}
