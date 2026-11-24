package dev.tuink.project.git.jvm;

import dev.tuink.project.git.GitPath;
import java.io.*;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.*;
import java.util.*;

/** Shared byte-preserving worktree capture. Native Git owns modes, symlink bytes and clean conversions. */
final class GitWorkingFiles {
    record Entry(String mode, String object) {}
    private GitWorkingFiles() {}

    static Path path(GitReadContext read, GitPath name) throws IOException {
        return path(read.root(),name);
    }
    static Path path(Path root, GitPath name) throws IOException {
        byte[] raw = name.bytes(); int start = 0;
        for (int at = 0; at <= raw.length; at++) if (at == raw.length || raw[at] == '/') {
            if (new String(raw, start, at - start, StandardCharsets.US_ASCII).equalsIgnoreCase(".git"))
                throw GitReadContext.invalid("Selection targets Git administration files");
            start = at + 1;
        }
        Path result;
        try { result = GitPaths.resolve(root, name); }
        catch (IllegalArgumentException invalid) { throw GitReadContext.invalid(invalid.getMessage()); }
        for (Path parent = result.getParent(); parent != null && !parent.equals(root); parent = parent.getParent())
            if (Files.isSymbolicLink(parent)) throw GitReadContext.invalid("Path traverses a symbolic link");
        return result;
    }
    /** Regular files share the editor storage's raw SHA-256; non-regular identities stay opaque. */
    static String contentFingerprint(GitReadContext read, GitPath name, int maximum) throws IOException, InterruptedException {
        read.check(); Path file=path(read,name);
        if (Files.isSymbolicLink(file)) return "link:"+version(read,List.of(name),maximum);
        if (!Files.exists(file,LinkOption.NOFOLLOW_LINKS)) return "absent";
        var before=Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile()) return "non-regular";
        if (before.size()>maximum) throw GitReadContext.invalid("Working file verification exceeds its byte limit");
        byte[] hash=regularDigest(read,file,maximum,new byte[32768]);
        unchanged(before,Files.readAttributes(file,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS));
        return HexFormat.of().formatHex(hash);
    }
    static byte[] paths(Collection<GitPath> paths) {
        var out = new ByteArrayOutputStream(); for (var path : paths) { out.writeBytes(path.bytes()); out.write(0); } return out.toByteArray();
    }
    static Map<GitPath, Entry> entries(byte[] bytes, boolean requireResolved) throws IOException {
        return entries(bytes, requireResolved, false);
    }
    static Map<GitPath, Entry> treeEntries(GitReadContext read, String tree) throws IOException, InterruptedException {
        return entries(read.query(true, "ls-tree", "-r", "-z", "--full-tree", tree), true, true);
    }
    private static Map<GitPath, Entry> entries(byte[] bytes, boolean requireResolved, boolean tree) throws IOException {
        var result = new LinkedHashMap<GitPath, Entry>(); int start = 0;
        for (int end = 0; end < bytes.length; end++) if (bytes[end] == 0) {
            int tab = start; while (tab < end && bytes[tab] != '\t') tab++;
            if (tab == end) throw GitReadContext.invalid("Invalid native index entry");
            String[] header = new String(bytes, start, tab - start, StandardCharsets.US_ASCII).split(" ");
            if (header.length != 3) throw GitReadContext.invalid("Invalid native index header");
            if (tree) {
                if (!Set.of("blob", "commit").contains(header[1])) throw GitReadContext.invalid("Unsupported native tree entry");
                result.put(new GitPath(Arrays.copyOfRange(bytes, tab + 1, end)), new Entry(header[0], header[2]));
            } else if (!header[2].equals("0")) { if (requireResolved) throw GitReadContext.invalid("Resolve the index before this operation"); }
            else result.put(new GitPath(Arrays.copyOfRange(bytes, tab + 1, end)), new Entry(header[0], header[1]));
            start = end + 1;
        }
        if (start != bytes.length) throw GitReadContext.invalid("Incomplete native index record");
        return result;
    }
    static String flagsManifest(GitReadContext read) throws IOException, InterruptedException {
        return Base64.getEncoder().encodeToString(read.query(true, "ls-files", "-v", "-z"));
    }
    static Map<GitPath, Byte> flags(String manifest) throws IOException {
        byte[] bytes = Base64.getDecoder().decode(manifest); int start = 0;
        var result = new LinkedHashMap<GitPath, Byte>();
        for (int end = 0; end < bytes.length; end++) if (bytes[end] == 0) {
            if (end <= start + 2 || bytes[start + 1] != ' ') throw GitReadContext.invalid("Invalid native index flags");
            result.put(new GitPath(Arrays.copyOfRange(bytes, start + 2, end)), bytes[start]); start = end + 1;
        }
        if (start != bytes.length) throw GitReadContext.invalid("Incomplete native index flags");
        return result;
    }
    static final class Snapshot implements AutoCloseable {
        private final GitReadContext read;
        private final Path temporary, index;
        private final Path objects;
        Snapshot(GitReadContext read) throws IOException, InterruptedException {
            this(read, false);
        }
        static Snapshot forPublication(GitReadContext read) throws IOException, InterruptedException { return new Snapshot(read, true); }
        private Snapshot(GitReadContext read, boolean publication) throws IOException, InterruptedException {
            this.read = read; temporary = Files.createTempDirectory("tuink-files-"); index = temporary.resolve("index");
            objects = publication ? null : Files.createDirectory(temporary.resolve("objects"));
            try {
                Path original = read.gitDirectory().resolve("index");
                if (Files.exists(original, LinkOption.NOFOLLOW_LINKS)) Files.write(index, GitLocalOperation.fileBytes(original, 32 * 1024 * 1024));
                else command(new byte[0], "read-tree", "--empty");
                command(new byte[0], "update-index", "--no-split-index");
            } catch (IOException | InterruptedException | RuntimeException failure) { close(); throw failure; }
        }
        String tree() throws IOException, InterruptedException {
            String object = GitReadContext.utf8(command(new byte[0], "write-tree").stdout()).strip();
            if (!object.matches("[0-9a-f]{40}|[0-9a-f]{64}")) throw GitReadContext.invalid("Invalid captured index tree");
            return object;
        }
        byte[] indexBytes() throws IOException { return GitLocalOperation.fileBytes(index,32*1024*1024); }
        Map<GitPath, Entry> resetTree(String object) throws IOException, InterruptedException {
            command(new byte[0], "read-tree", object);
            return entries(command(new byte[0], "ls-files", "--stage", "-z").stdout(), true);
        }
        byte[] bytes(Entry entry, int maximum) throws IOException, InterruptedException {
            long size;
            try { size = Long.parseLong(GitReadContext.utf8(command(new byte[0], "cat-file", "-s", entry.object()).stdout()).strip()); }
            catch (NumberFormatException failure) { throw GitReadContext.invalid("Invalid captured object size"); }
            if (size < 0 || size > maximum) throw GitReadContext.invalid("Captured object exceeds its byte limit");
            byte[] result = command(new byte[0], "cat-file", "blob", entry.object()).stdout();
            if (result.length != size) throw GitReadContext.changed("Captured object size changed"); return result;
        }
        byte[] raw(GitPath name, Entry entry, int maximum) throws IOException, InterruptedException {
            Path file = path(read, name);
            // An emulated link is a regular file: its raw bytes may differ from Git's clean blob.
            return Files.isSymbolicLink(file) ? bytes(entry, maximum) : GitLocalOperation.fileBytes(file, maximum);
        }
        Map<GitPath, Entry> capture(Collection<GitPath> selected, int maximumFile, long maximumTotal) throws IOException, InterruptedException {
            var indexed = entries(command(new byte[0], "ls-files", "--stage", "-z").stdout(), false);
            var present = new LinkedHashSet<GitPath>(); var flagged = new ArrayList<GitPath>(); long total = 0;
            for (var name : selected) {
                read.check(); Path file = path(read, name);
                if (Files.exists(file, LinkOption.NOFOLLOW_LINKS)) {
                    BasicFileAttributes attrs = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    if (!attrs.isRegularFile() && !attrs.isSymbolicLink()) throw GitReadContext.invalid("A file capture cannot include directories or special files");
                    if (attrs.size() > maximumFile || (total += attrs.size()) > maximumTotal) throw GitReadContext.invalid("Saved Git inputs exceed their byte limit");
                    present.add(name);
                } else if (indexed.containsKey(name)) present.add(name);
                if (indexed.containsKey(name)) flagged.add(name);
            }
            if (!flagged.isEmpty()) {
                command(paths(flagged), "update-index", "--no-assume-unchanged", "-z", "--stdin");
                command(paths(flagged), "update-index", "--no-skip-worktree", "-z", "--stdin");
            }
            if (!present.isEmpty()) command(paths(present), "add", "--force", "--all", "--pathspec-from-file=-", "--pathspec-file-nul");
            var actual = entries(command(new byte[0], "ls-files", "--stage", "-z").stdout(), false);
            var result = new LinkedHashMap<GitPath, Entry>();
            for (var name : selected) {
                var entry = actual.get(name);
                if (entry != null) {
                    if (!Set.of("100644", "100755", "120000").contains(entry.mode())) throw GitReadContext.invalid("Submodules and special Git entries need a separate operation");
                    result.put(name, entry);
                }
            }
            return Map.copyOf(result);
        }
        private GitProcess.Output command(byte[] input, String... args) throws IOException, InterruptedException {
            var command = new ArrayList<>(List.of("-c", "core.hooksPath=" + temporary.resolve("no-hooks"),
                "-c", "core.sparseCheckout=false", "-c", "index.sparse=false", "-c", "core.splitIndex=false",
                "-c", "gc.auto=0", "-c", "maintenance.auto=false")); command.addAll(List.of(args));
            var result = objects == null ? read.indexInput(index, input, command.toArray(String[]::new))
                : read.snapshotInput(index, objects, input, command.toArray(String[]::new));
            if (result.exitCode() != 0 || result.stdoutTruncated()) throw GitReadContext.invalid("Cannot capture saved Git entries: " + GitReadContext.utf8(result.stderr()));
            return result;
        }
        @Override public void close() throws IOException {
            try (var walk = Files.walk(temporary)) { for (Path file : walk.sorted(Comparator.reverseOrder()).toList()) Files.deleteIfExists(file); }
        }
    }
    /** Raw byte identities include the physical kind and executable bit. Display strings are never identities. */
    static String version(GitReadContext read, Collection<GitPath> paths, int maximum) throws IOException, InterruptedException {
        var hash = digest(); hash.update(GitLocalOperation.config(read).getBytes(StandardCharsets.US_ASCII));
        hash.update(java.nio.ByteBuffer.allocate(4).putInt(paths.size()).array());
        var links = new ArrayList<GitPath>();
        for (var name : paths) if (Files.isSymbolicLink(path(read, name))) links.add(name);
        Map<GitPath, Entry> targets = Map.of();
        if (!links.isEmpty()) try (var snapshot = new Snapshot(read)) { targets = snapshot.capture(links, maximum, 64L * 1024 * 1024); }
        byte[] block = new byte[32768];
        for (var name : paths) {
            read.check(); byte[] nameBytes=name.bytes();hash.update(java.nio.ByteBuffer.allocate(4).putInt(nameBytes.length).array());hash.update(nameBytes);Path file = path(read, name);
            if (!Files.exists(file, LinkOption.NOFOLLOW_LINKS)) hash.update((byte)'A');
            else {
                var before = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                if (before.isSymbolicLink()) {
                    var entry = targets.get(name);
                    if (entry == null || !entry.mode().equals("120000")) throw GitReadContext.changed("Symbolic link changed while capturing its bytes");
                    hash.update((byte)'L'); hash.update(entry.object().getBytes(StandardCharsets.US_ASCII));
                } else if (before.isRegularFile()) {
                    if (before.size() > maximum) throw GitReadContext.invalid("Working file verification exceeds its byte limit");
                    hash.update((byte)'F'); hash.update((byte)(executable(file) ? 1 : 0));
                    hash.update(regularDigest(read,file,maximum,block));
                } else hash.update((byte)(before.isDirectory() ? 'D' : 'O'));
                var after = Files.readAttributes(file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                unchanged(before,after);
            }
            hash.update((byte)0);
        }
        return HexFormat.of().formatHex(hash.digest());
    }
    private static byte[] regularDigest(GitReadContext read,Path file,int maximum,byte[] block) throws IOException,InterruptedException {
        var contents=digest();long total=0;
        try(var input=Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS)) {
            int count;while((count=input.read(block))>=0){read.check();total+=count;
                if(total>maximum)throw GitReadContext.invalid("Working file grew beyond its byte limit");contents.update(block,0,count);}
        }
        return contents.digest();
    }
    private static void unchanged(BasicFileAttributes before,BasicFileAttributes after) throws IOException {
        if(!Objects.equals(before.fileKey(),after.fileKey())||before.size()!=after.size()
            ||!before.lastModifiedTime().equals(after.lastModifiedTime())||before.isSymbolicLink()!=after.isSymbolicLink())
            throw GitReadContext.changed("Working file changed while capturing its bytes");
    }
    static String mode(GitReadContext read, Path file, String indexed) throws IOException, InterruptedException {
        var configured = read.run(true, "config", "--type=bool", "--get", "core.filemode");
        if (configured.exitCode() != 0 && configured.exitCode() != 1) throw GitReadContext.invalid("Cannot read Git file mode configuration");
        if (configured.exitCode() == 0 && GitReadContext.utf8(configured.stdout()).strip().equals("false"))
            return indexed.startsWith("100755 ") ? "100755" : "100644";
        return executable(file) ? "100755" : "100644";
    }
    private static boolean executable(Path file) throws IOException {
        return Files.getFileStore(file).supportsFileAttributeView("posix")
            ? Files.getPosixFilePermissions(file, LinkOption.NOFOLLOW_LINKS).contains(PosixFilePermission.OWNER_EXECUTE) : Files.isExecutable(file);
    }
    private static MessageDigest digest() { try { return MessageDigest.getInstance("SHA-256"); } catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); } }
}
