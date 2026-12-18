package dev.tuink.project.git.jvm;

import dev.tuink.editor.diff.TextComparison;

import dev.tuink.editor.diff.TextComparison.Row;

import dev.tuink.project.git.GitPath;
import dev.tuink.project.git.RepositoryComparison.*;
import dev.tuink.project.git.RepositoryRestore;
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
import java.nio.file.attribute.PosixFileAttributeView;
import java.nio.file.attribute.PosixFilePermission;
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
    private final int maximumBytes;
    private final BooleanSupplier cancelled;
    private final Request request;
    private final Path root, gitDirectory;
    private record ObjectEntry(String mode, String oid, String token) {}
    private record Disk(Path path, byte[] bytes, String digest) {}
    GitComparison(GitProcess process, long timeoutNanos, Request request, BooleanSupplier cancelled) {
        this(process, timeoutNanos, request, cancelled, MAX_BYTES);
    }
    GitComparison(GitProcess process, long timeoutNanos, Request request, BooleanSupplier cancelled, int maximumBytes) {
        this.maximumBytes = maximumBytes;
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
    /** The exact saved bytes whose version the user selected, without a second file read by Git. */
    byte[] savedBytes(Version expected) throws IOException, InterruptedException {
        location();
        String head = head();
        ObjectEntry index = index();
        Disk disk = disk();
        if (!version(head, index, disk).equals(expected))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Saved inputs changed; refresh and reopen Actions");
        return disk == null ? new byte[0] : disk.bytes();
    }
    record Exact(byte[] before, byte[] after, String beforeMode, String afterMode, boolean beforeExists, boolean afterExists,
                 String conversions) {}
    Exact exact(Snapshot expected) throws IOException, InterruptedException {
        if (expected.detailLimited()) throw unsupported("Limited Diff cannot be used for partial changes; open a complete comparison");
        if (request.entry().originalPath() != null || request.entry().conflict() || request.entry().submodule().present())
            throw unsupported("Partial changes require a resolved ordinary file without a rename; use the whole-file action");
        String conversions = conversions();
        Snapshot actual = read();
        if (!actual.version().equals(expected.version()) || !actual.rows().equals(expected.rows()) || actual.detailLimited())
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Diff changed; refresh it before applying partial changes");
        var indexed = index();
        var base = request.kind() == Kind.STAGED
            ? request.head().objectId().isEmpty() ? new ObjectEntry("", "", "") : tree(request.head().objectId(), request.entry().path()) : indexed;
        var disk = request.kind() == Kind.UNSTAGED ? disk() : null;
        byte[] before = blob(base), after = request.kind() == Kind.STAGED ? blob(indexed) : disk == null ? new byte[0] : disk.bytes();
        if (lines(before) == null || lines(after) == null) throw unsupported("Partial changes require UTF-8 text; use the whole-file action");
        if (!current(expected.version()) || !conversions.equals(conversions()))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Patch inputs changed; refresh Diff");
        // Selecting text lines keeps an existing index mode; whole-file Stage owns mode changes.
        String workingMode = disk == null || !indexed.oid().isEmpty() ? indexed.mode() : GitWorkingFiles.mode(
            new GitReadContext(process, deadline - System.nanoTime(), request.location(), cancelled), disk.path(), indexed.token());
        return new Exact(before, after, base.mode(), request.kind() == Kind.STAGED ? indexed.mode() : workingMode,
            !base.oid().isEmpty(), request.kind() == Kind.STAGED ? !indexed.oid().isEmpty() : disk != null, conversions);
    }
    void validateExact(Snapshot expected, String conversions) throws IOException, InterruptedException {
        if (!current(expected.version()) || !conversions.equals(conversions()))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Patch inputs changed; refresh Diff");
    }
    private RepositoryRestore.ExecuteBits workingExecuteBits(Version version) throws IOException {
        if (version.diskSize() < 0) return RepositoryRestore.ExecuteBits.NONE;
        Path file = GitWorkingFiles.path(root, request.entry().path());
        var view = Files.getFileAttributeView(file, PosixFileAttributeView.class, LinkOption.NOFOLLOW_LINKS);
        if (view == null) return RepositoryRestore.ExecuteBits.NONE;
        var permissions = view.readAttributes().permissions();
        return new RepositoryRestore.ExecuteBits(permissions.contains(PosixFilePermission.OWNER_EXECUTE),
            permissions.contains(PosixFilePermission.GROUP_EXECUTE), permissions.contains(PosixFilePermission.OTHERS_EXECUTE));
    }

    boolean current(RepositoryRestore.Request expected) throws IOException, InterruptedException {
        return current(expected.version()) && expected.workingExecuteBits().equals(workingExecuteBits(expected.version()));
    }

    RepositoryRestore.Request prepareRestore(RepositoryRestore.Source source,
            String oid, String mode) throws IOException, InterruptedException {
        if (request.entry().conflict() || request.entry().submodule().present()) throw unsupported("Restore requires a resolved ordinary file");
        Version version = capture(dev.tuink.project.git.RepositoryStage.Action.STAGE);
        var executeBits = workingExecuteBits(version);
        ObjectEntry object = source == RepositoryRestore.Source.INDEX ? index()
            : source == RepositoryRestore.Source.HEAD
                ? version.head().isEmpty() ? new ObjectEntry("", "", "") : tree(version.head(), request.entry().path())
                : new ObjectEntry(mode, oid, "");
        if (!object.mode().matches("100(?:644|755)") || !object.oid().matches("[0-9a-f]{40}|[0-9a-f]{64}"))
            throw unsupported("No ordinary file version is available at this source");
        var prepared = new RepositoryRestore.Request(request, version, source, object.oid(), object.mode(), executeBits);
        if (!current(prepared)) throw GitReadContext.changed("Restore inputs changed; refresh Git status");
        return prepared;
    }
    record WorkingResult(String token,String recovery) {}
    WorkingResult restoreWorking(RepositoryRestore.Request expected, dev.tuink.project.git.RepositoryOperation.Monitor monitor)
            throws IOException, InterruptedException {
        var actual = prepareRestore(expected.source(), expected.objectId(), expected.mode());
        if (!actual.workingExecuteBits().equals(expected.workingExecuteBits()))
            throw GitReadContext.changed("Execute permissions changed; review the working file again");
        if (!actual.equals(expected)) throw GitReadContext.changed("Restore inputs changed; review the working file again");
        return publishWorking(expected.version(), expected.mode(), monitor, (sandbox,output) -> {
            var converted = sandbox.process.runTo(sandbox.root,List.of("--git-dir="+sandbox.git,"--work-tree="+sandbox.root,"cat-file", "--filters", "--path=" + name(request.entry().path()), expected.objectId()),
                deadline, cancelled, output, Math.min(MAX_RESTORE_BYTES,maximumBytes));
            if (converted.exitCode() != 0) throw new GitProcess.Failure(Problem.COMMAND_FAILED, "Cannot read the selected Git version");
        }, () -> {
            if (!expected.workingExecuteBits().equals(workingExecuteBits(expected.version())))
                throw GitReadContext.changed("Execute permissions changed; review the working file again");
        });
    }
    byte[] restoreContent(RepositoryRestore.Request expected) throws IOException, InterruptedException {
        if (!prepareRestore(expected.source(), expected.objectId(), expected.mode()).equals(expected))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED,"Version inputs changed; choose it again");
        byte[] bytes=blob(new ObjectEntry(expected.mode(),expected.objectId(),""));
        if (!current(expected)) throw GitReadContext.changed("Version inputs changed; choose it again");
        return bytes;
    }
    WorkingResult restorePatch(dev.tuink.project.git.RepositoryPatch.Request patch, GitPatch.Content content,
            dev.tuink.project.git.RepositoryOperation.Monitor monitor) throws IOException, InterruptedException {
        // Restoring an addition leaves an empty working file; removal is always a separate file operation.
        return publishWorking(patch.snapshot().version(), patch.snapshot().version().diskSize() < 0 ? content.mode() : "", monitor,
            (sandbox,output) -> output.write(content.bytes()), content.validate());
    }
    @FunctionalInterface private interface Stager { void write(GitChangeSandbox sandbox,java.io.OutputStream output) throws IOException, InterruptedException; }
    private WorkingResult publishWorking(Version expected, String mode, dev.tuink.project.git.RepositoryOperation.Monitor monitor,
            Stager writer, GitStage.Validator validate) throws IOException, InterruptedException {
        if (!current(expected)) throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Working file changed; refresh Diff");
        var read=new GitReadContext(process,deadline-System.nanoTime(),request.location(),cancelled);
        var path=request.entry().path();
        try(var prepared=GitPreparedChange.prepare(process,read,List.of(path),List.of(path),deadline-System.nanoTime(),sandbox->{
            Path target=GitWorkingFiles.path(sandbox.read,path);Files.createDirectories(target.getParent());
            var permissions=Files.exists(target,LinkOption.NOFOLLOW_LINKS)&&Files.getFileStore(target).supportsFileAttributeView("posix")?Files.getPosixFilePermissions(target,LinkOption.NOFOLLOW_LINKS):null;
            if(Files.isSymbolicLink(target))throw unsupported("Restore requires an ordinary working file");
            try(var output=Files.newOutputStream(target,java.nio.file.StandardOpenOption.CREATE,java.nio.file.StandardOpenOption.TRUNCATE_EXISTING,java.nio.file.StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)){writer.write(sandbox,output);}
            if(Files.getFileStore(target).supportsFileAttributeView("posix")){
                if(permissions==null)permissions=Files.getPosixFilePermissions(target);
                if(mode.equals("100755")){
                    permissions.add(PosixFilePermission.OWNER_EXECUTE);
                    if (permissions.contains(PosixFilePermission.GROUP_READ)) permissions.add(PosixFilePermission.GROUP_EXECUTE);
                    if (permissions.contains(PosixFilePermission.OTHERS_READ)) permissions.add(PosixFilePermission.OTHERS_EXECUTE);
                } else if (mode.equals("100644")) {
                    permissions.removeAll(java.util.Set.of(PosixFilePermission.OWNER_EXECUTE,
                        PosixFilePermission.GROUP_EXECUTE, PosixFilePermission.OTHERS_EXECUTE));
                }
                Files.setPosixFilePermissions(target,permissions);
            }
            validate.check();if(!current(expected))throw GitReadContext.changed("Restore inputs changed during preparation");
            return new GitPreparedChange.Candidate("",false,true);
        })){
            try {
                var execution=new GitChangeExecutor(process,read,deadline,cancelled,monitor).publish(prepared,"Restore working file","",()->{validate.check();if(!current(expected))throw GitReadContext.changed("Restore inputs changed before publication");},()->{});
                if(execution.verified()==null)throw GitReadContext.changed(execution.message());
                return new WorkingResult(prepared.workingReceipt(),prepared.recovery);
            }catch(IOException failure){throw new GitProcess.Failure(failure instanceof GitProcess.Failure f?f.problem:Problem.COMMAND_FAILED,failure.getMessage()+(prepared.recovery.isEmpty()?"":" · Recovery: "+prepared.recovery));}
            catch(InterruptedException stopped){throw new InterruptedException("Restore interrupted"+(prepared.recovery.isEmpty()?"":" · Recovery: "+prepared.recovery));}
        }
    }
    String diskDigest() throws IOException, InterruptedException { location(); head(); var saved = disk(); return saved == null ? "" : saved.digest(); }
    private String conversions() throws IOException, InterruptedException {
        byte[] attributes = query(true, "check-attr", "-z", "filter", "working-tree-encoding", "text", "eol", "ident", "--", name(request.entry().path()));
        String[] fields = new String(attributes, StandardCharsets.UTF_8).split("\u0000", -1);
        for (int i = 2; i + 1 < fields.length; i += 3) if (!fields[i].equals("unspecified") && !fields[i].equals("unset"))
            throw unsupported("Partial changes are unavailable with Git text/encoding/checkout conversions; use the whole-file action");
        var config = run(true, "config", "--type=bool", "--get", "core.autocrlf");
        String value = new String(config.stdout(), StandardCharsets.UTF_8).strip();
        if (config.exitCode() != 1 && (config.exitCode() != 0 || !value.equals("false")))
            throw unsupported("Partial changes require core.autocrlf=false; use the whole-file action");
        return new String(attributes, StandardCharsets.UTF_8) + "\n" + value + "\n" + fileModes();
    }
    private boolean fileModes() throws IOException,InterruptedException {
        var configured=run(true,"config","--type=bool","--get","core.filemode");
        if(configured.exitCode()!=0&&configured.exitCode()!=1)throw unsupported("Cannot read Git file mode configuration");
        return configured.exitCode()==1||!new String(configured.stdout(),StandardCharsets.UTF_8).strip().equals("false");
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
        publishWorking(expected.version(),expected.mode(),dev.tuink.project.git.RepositoryOperation.Monitor.NONE,(sandbox,output)->{
            var converted=sandbox.process.runTo(sandbox.root,List.of("--git-dir="+sandbox.git,"--work-tree="+sandbox.root,"cat-file","--filters","--path="+name(request.entry().path()),expected.objectId()),
                deadline,cancelled,output,MAX_RESTORE_BYTES);
            if(converted.exitCode()!=0)throw new GitProcess.Failure(Problem.COMMAND_FAILED,"Cannot read saved Git content");
        },()->{});
        return new dev.tuink.project.git.RepositoryDeletedFile.Restored(root.resolve(name(request.entry().path())).normalize().toUri().toString());
    }

    Version capture(dev.tuink.project.git.RepositoryStage.Action action) throws IOException, InterruptedException {
        location(); String head = head(); var index = index();
        return action == dev.tuink.project.git.RepositoryStage.Action.UNSTAGE
            ? new Version(head, index.token(), "", -2) : version(head, index, disk());
    }
    boolean autoStageAllowed(Version expected, byte[] previousBytes, boolean previousExecutable)
            throws IOException, InterruptedException {
        var indexed = index();
        if (indexed.oid().isEmpty() || !indexed.token().equals(expected.index())) return false;
        if (!expected.head().isEmpty()) {
            var committed = tree(expected.head(), request.entry().path());
            if (indexed.mode().equals(committed.mode()) && indexed.oid().equals(committed.oid())) return true;
        }
        if (previousBytes == null || fileModes() && previousExecutable != indexed.mode().equals("100755")) return false;
        // Use the same Git clean conversion as the actual index write, including attributes and CRLF.
        var output = process.readInput(root, arguments(true, "hash-object", "--stdin", "--path=" + name(request.entry().path())),
            previousBytes, deadline, cancelled);
        if (output.exitCode() != 0) throw unsupported("Cannot compare the previous saved version with the Git index");
        return indexed.oid().equals(new String(output.stdout(), StandardCharsets.US_ASCII).strip());
    }
    boolean current(Version version) throws IOException, InterruptedException {
        location();
        return version.diskSize() == -2 ? version.head().equals(head()) && version.index().equals(index().token())
            : version.equals(version(head(), index(), disk()));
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
        var symbolic = run(true, "symbolic-ref", "-q", "HEAD");
        if (symbolic.exitCode() != 0 && symbolic.exitCode() != 1)
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Cannot resolve current branch; refresh Git status");
        String actual = symbolic.exitCode() == 0 ? new String(symbolic.stdout(), StandardCharsets.UTF_8).stripTrailing() : "";
        String expected = request.head().kind() == dev.tuink.project.git.RepositorySnapshot.HeadKind.DETACHED
            ? "" : "refs/heads/" + request.head().name();
        if (!expected.equals(actual))
            throw new GitProcess.Failure(Problem.CONTEXT_CHANGED, "Current branch changed; refresh Git status");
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
        if (size < 0 || size > maximumBytes) throw limit();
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
            if (Files.size(physical) > maximumBytes) throw limit();
        } catch (NoSuchFileException missing) { return null; }
        byte[] bytes;
        try (var input = Files.newInputStream(physical, LinkOption.NOFOLLOW_LINKS)) { bytes = input.readNBytes(maximumBytes + 1); }
        check(); if (bytes.length > maximumBytes) throw limit();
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
        if (lines.size() > MAX_LINES || lines.stream().anyMatch(line -> line.length() > MAX_LINE))
            throw new GitProcess.Failure(Problem.OUTPUT_LIMIT, "Text Diff limit: 12000 lines, 65536 characters per line");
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
    private GitProcess.Failure limit() { return new GitProcess.Failure(Problem.OUTPUT_LIMIT, "Text Diff limit: " + maximumBytes / 1024 + " KiB per input, 12000 lines, 65536 characters per line"); }
    private static GitProcess.Failure unsupported(String message) { return new GitProcess.Failure(Problem.INVALID_RESPONSE, message); }
}
