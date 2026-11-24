package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryService.Problem;
import dev.tuink.project.git.RepositoryStage;
import dev.tuink.project.git.RepositoryOperation;
import dev.tuink.project.git.RepositoryService;
import java.io.IOException;
import java.net.URI;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermission;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

/** Build a candidate index with Git, then publish it under Git's ordinary index.lock protocol. */
final class GitStage {
    private static final int MAX_INDEX_BYTES = 32 * 1024 * 1024;
    private final GitProcess process;
    private final RepositoryStage.Request request;
    private final BooleanSupplier cancelled;
    private final long deadline;
    private final Path root, gitDirectory;
    private final GitReadContext read;
    private final RepositoryOperation.Monitor monitor;
    private String desiredIndex = "";
    @FunctionalInterface interface Validator { void check() throws IOException, InterruptedException; }
    private GitPatch.Content fragment;
    GitStage content(GitPatch.Content content) { fragment = content; return this; }

    GitStage(GitProcess process, RepositoryStage.Request request, long timeout, BooleanSupplier cancelled, RepositoryOperation.Monitor monitor) {
        this.process = process; this.request = request; this.cancelled = cancelled;
        this.monitor = monitor;
        deadline = System.nanoTime() + timeout;
        root = Path.of(URI.create(request.comparison().location().workTree()));
        gitDirectory = Path.of(URI.create(request.comparison().location().gitDirectory()));
        read = new GitReadContext(process, timeout, request.comparison().location(), cancelled);
    }

    RepositoryStage.Execution run(Supplier<RepositoryService.Result> refresh, long verificationTimeout) {
        monitor.phase(RepositoryOperation.Phase.QUEUED);
        try {
            return GitWriteCoordinator.run(Path.of(URI.create(request.comparison().location().commonDirectory())),
                deadline, cancelled, () -> finish(attempt(), refresh, verificationTimeout));
        } catch (IOException | InterruptedException | IllegalArgumentException | SecurityException failure) {
            return finish(failed(failure), refresh, verificationTimeout);
        }
    }
    private RepositoryStage.Result attempt() {
        try {
            if (!request.applicable()) throw new GitProcess.Failure(Problem.COMMAND_FAILED,
                "Select a resolved ordinary file for " + request.label());
            return stage();
        } catch (IOException | InterruptedException | IllegalArgumentException | SecurityException failure) { return failed(failure); }
    }
    private RepositoryStage.Failure failed(Exception failure) {
        if (failure instanceof InterruptedException) {
            Thread.currentThread().interrupt();
            return new RepositoryStage.Failure(Problem.COMMAND_FAILED, request.label() + " interrupted; actual index state must be checked");
        }
        if (failure instanceof GitProcess.Failure git) return new RepositoryStage.Failure(git.problem, git.getMessage());
        return new RepositoryStage.Failure(Problem.ACCESS, "Cannot complete " + request.label());
    }
    private RepositoryStage.Execution finish(RepositoryStage.Result result, Supplier<RepositoryService.Result> refresh, long timeout) {
        boolean interrupted = Thread.interrupted();
        try {
            monitor.phase(RepositoryOperation.Phase.RECONCILING);
            var state = GitStageState.read(process, timeout, request, desiredIndex, refresh);
            return new RepositoryStage.Execution(result, state, interrupted || cancelled.getAsBoolean(), desiredIndex);
        } finally {
            monitor.phase(RepositoryOperation.Phase.FINISHED);
            if (interrupted) Thread.currentThread().interrupt();
        }
    }

    private RepositoryStage.Staged stage() throws IOException, InterruptedException {
        GitNativeCheckout.requireSettled(gitDirectory);
        monitor.phase(RepositoryOperation.Phase.PREPARING);
        read.verify(request.comparison().head());
        Path postIndex = postIndexHook();
        Path index = Path.of(GitReadContext.utf8(read.query(true,
            "rev-parse", "--path-format=absolute", "--git-path", "index")).replaceFirst("\n$", ""));
        if (!index.isAbsolute() || !index.getParent().toRealPath().equals(gitDirectory)
                || Files.isSymbolicLink(index)) throw GitReadContext.invalid("Unsupported Git index location");
        Path lock = index.resolveSibling(index.getFileName() + ".lock");
        FileChannel channel;
        try {
            channel = FileChannel.open(lock, StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS);
        } catch (FileAlreadyExistsException busy) {
            throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Git index is locked; finish the other Git operation and retry");
        }
        Path temporary = null;
        boolean published = false;
        try (channel) {
            if (fragment != null) fragment.validate().check();
            boolean unstage = fragment == null && request.action() == RepositoryStage.Action.UNSTAGE;
            byte[] saved = fragment != null ? fragment.bytes() : unstage ? null : comparison().savedBytes(request.version());
            if (unstage && !comparison().current(request.version())) throw GitReadContext.changed("Index changed; refresh Git status");
            String name = request.comparison().entry().path().utf8()
                .orElseThrow(() -> GitReadContext.invalid("This platform cannot stage a non-UTF-8 Git path"));
            validateFlags(name);
            boolean deleted = fragment != null ? !fragment.exists() : !unstage && request.version().diskSize() < 0;
            String mode = unstage || deleted ? "" : fragment != null ? fragment.mode() : mode(name);
            if (!request.mode().isEmpty() && !mode.equals(request.mode())) throw GitReadContext.changed("Saved file mode changed; refresh Actions");
            byte[] original = indexBytes(index);
            temporary = Files.createTempDirectory(gitDirectory, "tuink-stage-");
            Path candidate = temporary.resolve("index");
            if (original != null) Files.write(candidate, original);
            monitor.phase(RepositoryOperation.Phase.RUNNING);
            var input = new java.io.ByteArrayOutputStream();
            String oid = "";
            if (unstage) {
                String entry = headEntry(request.comparison().entry().path());
                add(input, request.comparison().entry().path(), entry);
                desiredIndex = entry.isEmpty() ? "-" : entry;
                if (request.comparison().entry().index() == dev.tuink.project.git.RepositorySnapshot.Change.RENAMED
                        && request.comparison().entry().originalPath() != null) {
                    var originalPath = request.comparison().entry().originalPath();
                    if (!GitStageState.entry(read, originalPath).isEmpty()) throw GitReadContext.changed("Renamed source index entry changed; refresh Git Changes");
                    add(input, originalPath, headEntry(originalPath));
                }
            } else if (deleted) {
                desiredIndex = "-"; add(input, request.comparison().entry().path(), "");
            } else {
                oid = GitReadContext.utf8(write(null, saved, "hash-object", "-w", "--stdin", fragment != null ? "--no-filters" : "--path=" + name).stdout()).strip();
                if (!oid.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Invalid staged object identity");
                desiredIndex = mode + " " + oid + " 0";
                add(input, request.comparison().entry().path(), desiredIndex);
            }
            write(candidate, input.toByteArray(), "update-index", "-z", "--index-info");
            byte[] result = indexBytes(candidate);
            if (result == null) throw GitReadContext.invalid("Git did not produce a candidate index");
            ByteBuffer buffer = ByteBuffer.wrap(result);
            while (buffer.hasRemaining()) { check(); channel.write(buffer); }
            channel.force(true);
            // Git never rereads the working file: hash-object consumed the validated saved bytes.
            // Other writers respecting index.lock cannot change the index during this transaction.
            if (fragment != null) fragment.validate().check();
            if (!comparison().current(request.version()) || fragment == null && !unstage && !deleted && !mode.equals(mode(name))
                    || !Arrays.equals(original, indexBytes(index)))
                throw GitReadContext.changed("Saved inputs changed; refresh and reopen Actions");
            read.verify(request.comparison().head());
            if (original != null && Files.getFileStore(index).supportsFileAttributeView("posix"))
                Files.setPosixFilePermissions(lock, Files.getPosixFilePermissions(index, LinkOption.NOFOLLOW_LINKS));
            check();
            channel.close();
            monitor.phase(RepositoryOperation.Phase.PUBLISHING);
            Files.move(lock, index, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            published = true;
            if (postIndex != null) {
                monitor.phase(RepositoryOperation.Phase.RUNNING);
                // update-index writes ordinary entries without changing working-tree or skip-worktree flags.
                var hook = process.hook(root, postIndex, List.of("0", "0"), java.util.Map.of(
                    "GIT_DIR", gitDirectory.toString(), "GIT_WORK_TREE", root.toString(), "GIT_INDEX_FILE", index.toString()), deadline, cancelled, monitor);
                if (hook.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Index updated; post-index-change hook failed: "
                    + GitPath.display(new String(hook.stderr(), StandardCharsets.UTF_8)));
            }
            return new RepositoryStage.Staged(request, oid);
        } finally {
            // Never remove a pre-existing lock. Cleanup cannot turn an already published write into failure.
            if (!published) remove(lock);
            if (temporary != null) {
                remove(temporary.resolve("index.lock")); remove(temporary.resolve("index")); remove(temporary);
            }
        }
    }

    private void validateFlags(String name) throws IOException, InterruptedException {
        byte[] flags = read.query(true, "ls-files", "-v", "-z", "--", name);
        if (flags.length != 0 && flags[0] != 'H') throw new GitProcess.Failure(Problem.COMMAND_FAILED,
            "Stage saved version does not change skip-worktree or assume-unchanged entries");
        if (request.comparison().entry().untracked()) {
            // check-ignore rejects --literal-pathspecs; its NUL-delimited stdin already names exact files.
            byte[] path = Arrays.copyOf(request.comparison().entry().path().bytes(), request.comparison().entry().path().bytes().length + 1);
            var ignored = process.readInput(root, List.of("--git-dir=" + gitDirectory, "--work-tree=" + root,
                "check-ignore", "--stdin", "-z"), path, deadline, cancelled);
            if (ignored.exitCode() == 0) throw GitReadContext.changed("The file is now ignored; refresh Git status");
            if (ignored.exitCode() != 1) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Cannot check Git ignore rules");
        }
    }

    private Path postIndexHook() throws IOException, InterruptedException {
        return postIndexHook(read);
    }
    static Path postIndexHook(GitReadContext read) throws IOException, InterruptedException {
        Path root = read.root();
        var configured = read.run(true, "config", "--path", "--get", "core.hooksPath");
        Path hook;
        if (configured.exitCode() == 0) {
            String path = GitReadContext.utf8(configured.stdout()).replaceFirst("\n$", "");
            hook = root.resolve(path).resolve("post-index-change");
        } else if (configured.exitCode() == 1) {
            hook = Path.of(GitReadContext.utf8(read.query(true, "rev-parse", "--git-path", "hooks/post-index-change")).replaceFirst("\n$", ""));
            if (!hook.isAbsolute()) hook = root.resolve(hook);
        } else throw GitReadContext.invalid("Cannot read Git hooks configuration");
        return Files.isRegularFile(hook) && Files.isExecutable(hook) ? hook.toAbsolutePath() : null;
    }
    private String headEntry(GitPath path) throws IOException, InterruptedException { return headEntry(read, request.head().objectId(), path); }
    static String headEntry(GitReadContext read, String head, GitPath path) throws IOException, InterruptedException {
        if (head.isEmpty()) return "";
        byte[] bytes = read.query(true, "ls-tree", "-z", "--full-tree", head, "--", path.utf8().orElseThrow());
        if (bytes.length == 0) return "";
        int tab = 0; while (tab < bytes.length && bytes[tab] != '\t') tab++;
        if (tab == bytes.length || bytes[bytes.length - 1] != 0 || !Arrays.equals(path.bytes(), Arrays.copyOfRange(bytes, tab + 1, bytes.length - 1)))
            throw GitReadContext.invalid("Ambiguous HEAD path");
        String[] fields = new String(bytes, 0, tab, StandardCharsets.US_ASCII).split(" ");
        if (fields.length != 3 || !fields[0].matches("100(?:644|755)") || !fields[1].equals("blob")
                || !fields[2].matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Unstage requires ordinary resolved files");
        return fields[0] + " " + fields[2] + " 0";
    }
    private void add(java.io.ByteArrayOutputStream output, GitPath path, String entry) throws IOException, InterruptedException {
        String header = entry.isEmpty() ? "0 " + "0".repeat(GitReadContext.utf8(read.query(true, "rev-parse", "--show-object-format")).strip().equals("sha256") ? 64 : 40)
            : entry.substring(0, entry.lastIndexOf(' '));
        output.writeBytes((header + "\t").getBytes(StandardCharsets.US_ASCII)); output.writeBytes(path.bytes()); output.write(0);
    }

    private String mode(String name) throws IOException, InterruptedException {
        return mode(read, root.resolve(name), request.version().index());
    }
    static String mode(GitReadContext read, Path file, String indexed) throws IOException, InterruptedException {
        return GitWorkingFiles.mode(read, file, indexed);
    }

    private byte[] indexBytes(Path path) throws IOException, InterruptedException {
        check();
        try (var input = Files.newInputStream(path, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_INDEX_BYTES + 1);
            if (bytes.length > MAX_INDEX_BYTES) throw new GitProcess.Failure(Problem.OUTPUT_LIMIT, "Git index exceeds the 32 MiB staging limit");
            return bytes;
        } catch (NoSuchFileException absent) { return null; }
    }
    private GitComparison comparison() throws IOException, InterruptedException {
        check(); return new GitComparison(process, deadline - System.nanoTime(), request.comparison(), cancelled, RepositoryStage.MAX_SAVED_BYTES);
    }
    private GitProcess.Output write(Path index, byte[] input, String... arguments) throws IOException, InterruptedException {
        check();
        var args = new ArrayList<String>(List.of("--literal-pathspecs", "--no-replace-objects",
            "--git-dir=" + gitDirectory, "--work-tree=" + root));
        if (index != null) args.addAll(List.of("-c", "core.hooksPath=" + index.getParent().resolve("no-hooks")));
        args.addAll(List.of(arguments));
        var output = process.write(root, args, input, index, deadline, cancelled, monitor);
        if (output.stdoutTruncated()) throw new GitProcess.Failure(Problem.OUTPUT_LIMIT, "Git protocol output exceeded its limit; see Operation details");
        if (output.exitCode() != 0) {
            String error = GitPath.display(new String(output.stderr(), StandardCharsets.UTF_8));
            throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Git Stage failed: " + error.substring(0, Math.min(512, error.length())).strip());
        }
        return output;
    }
    private void check() throws IOException, InterruptedException { GitWriteCoordinator.check(deadline, cancelled); }
    private static void remove(Path file) { try { Files.deleteIfExists(file); } catch (IOException | SecurityException ignored) {} }
}
