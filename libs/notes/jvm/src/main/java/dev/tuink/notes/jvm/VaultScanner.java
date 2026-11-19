package dev.tuink.notes.jvm;

import dev.tuink.core.DocumentCodec;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.notes.NoteDocument;
import dev.tuink.notes.NoteMetadata;
import dev.tuink.storage.jvm.FileBaseline;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.nio.file.attribute.FileTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;

/** Bounded detached inventory and decoding. It creates no editor, session, cache or watcher. */
public final class VaultScanner {
    private static final Set<String> EXTENSIONS = Set.of("md", "markdown", "mdown", "mkd", "mkdn");
    private static final int MAX_ISSUES = 256;
    @FunctionalInterface interface InputOpener { InputStream open(Path path) throws IOException; }
    private VaultScanner() {}

    public record Limits(int maximumFileBytes, int maximumEntries, int maximumDepth,
                         long maximumMetadataCharacters, long maximumTotalBytes) {
        public Limits {
            if (maximumFileBytes < 1 || maximumFileBytes > DocumentCodec.MAX_LOAD_BYTES || maximumEntries < 1
                || maximumDepth < 1 || maximumDepth > 256 || maximumMetadataCharacters < 1 || maximumTotalBytes < 1)
                throw new IllegalArgumentException("Invalid notes scan limits");
        }
        public static Limits defaults() { return new Limits(32 * 1024 * 1024, 20_000, 64, 4L * 1024 * 1024, 512L * 1024 * 1024); }
    }

    /** bodyStart is a UTF-16 offset in decoded logical text joined with LF; BOM and original separators are format metadata. */
    public record Entry(Path path, NoteMetadata metadata, String effectiveTitle, int bodyStart, FileBaseline version,
                        DocumentOpenMode openMode, FileTime modifiedTime, Object fileKey, List<String> warnings) {
        public Entry {
            path = Objects.requireNonNull(path).toAbsolutePath().normalize();
            Objects.requireNonNull(metadata); Objects.requireNonNull(effectiveTitle); Objects.requireNonNull(version);
            Objects.requireNonNull(openMode); Objects.requireNonNull(modifiedTime); warnings = List.copyOf(warnings);
            if (bodyStart < 0) throw new IllegalArgumentException("Negative body offset");
        }
    }
    public record Issue(Path path, String reason) { public Issue { Objects.requireNonNull(path); Objects.requireNonNull(reason); } }
    public record Catalog(List<Entry> entries, List<Issue> issues, boolean incomplete, long visited, long chargedBytes) {
        public Catalog { entries = List.copyOf(entries); issues = List.copyOf(issues); }
    }
    public record ReadEntry(Entry entry, String raw, DocumentFileMetadata fileMetadata) {
        public ReadEntry { Objects.requireNonNull(entry); Objects.requireNonNull(raw); Objects.requireNonNull(fileMetadata); }
    }

    public static Catalog scan(VaultConfiguration configuration, StorageOperation operation) throws IOException {
        return scan(configuration, Limits.defaults(), operation);
    }

    public static Catalog scan(VaultConfiguration configuration, Limits limits, StorageOperation operation) throws IOException {
        Objects.requireNonNull(configuration); Objects.requireNonNull(limits); Objects.requireNonNull(operation).checkCancelled();
        configuration.validatePaths(false);
        VaultPaths.directory(configuration.root(), configuration.notesRoot(), false);
        var entries = new ArrayList<Entry>(); var issues = new ArrayList<Issue>();
        class Inventory extends SimpleFileVisitor<Path> {
            long visited, bytes, retained; boolean incomplete;
            void issue(Path path, String reason) {
                incomplete = true;
                if (issues.size() < MAX_ISSUES) issues.add(new Issue(path, reason));
            }
            boolean admit(Path path) throws IOException {
                operation.checkCancelled();
                if (++visited > limits.maximumEntries()) { issue(path, "Notes inventory entry limit reached"); return false; }
                return true;
            }
            @Override public FileVisitResult preVisitDirectory(Path path, BasicFileAttributes attributes) throws IOException {
                if (!admit(path)) return FileVisitResult.TERMINATE;
                if (!path.equals(configuration.notesRoot()) && (hidden(path) || path.equals(configuration.attachmentsRoot())))
                    return FileVisitResult.SKIP_SUBTREE;
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFile(Path path, BasicFileAttributes attributes) throws IOException {
                if (!admit(path)) return FileVisitResult.TERMINATE;
                if (attributes.isSymbolicLink() || hidden(path) || path.equals(configuration.attachmentsRoot()))
                    return FileVisitResult.CONTINUE;
                if (attributes.isDirectory()) { issue(path, "Notes inventory depth limit reached"); return FileVisitResult.CONTINUE; }
                if (!attributes.isRegularFile() || !markdown(path)) return FileVisitResult.CONTINUE;
                if (attributes.size() > limits.maximumFileBytes()) {
                    issue(path, "Note exceeds the configured file size limit"); return FileVisitResult.CONTINUE;
                }
                if (attributes.size() > limits.maximumTotalBytes() - bytes) {
                    issue(path, "Notes scan byte limit reached"); return FileVisitResult.TERMINATE;
                }
                // Charge advertised bytes even for an invalid or rejected file. Bad files cannot evade the work bound.
                bytes += attributes.size();
                try {
                    ReadEntry read = read(configuration, path, limits, operation);
                    long weight = weight(read.entry());
                    if (weight > limits.maximumMetadataCharacters() - retained) {
                        issue(path, "Notes catalog metadata limit reached"); return FileVisitResult.TERMINATE;
                    }
                    retained += weight; entries.add(read.entry());
                } catch (InterruptedIOException cancelled) { throw cancelled; }
                catch (IOException failure) { issue(path, failure.getMessage() == null ? "Cannot read note" : failure.getMessage()); }
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult visitFileFailed(Path path, IOException failure) throws IOException {
                if (!admit(path)) return FileVisitResult.TERMINATE;
                issue(path, failure.getMessage() == null ? "Cannot inspect note path" : failure.getMessage());
                return FileVisitResult.CONTINUE;
            }
            @Override public FileVisitResult postVisitDirectory(Path path, IOException failure) throws IOException {
                operation.checkCancelled();
                if (failure != null) issue(path, failure.getMessage() == null ? "Cannot finish notes directory" : failure.getMessage());
                return FileVisitResult.CONTINUE;
            }
        }
        var inventory = new Inventory();
        Files.walkFileTree(configuration.notesRoot(), Set.of(), limits.maximumDepth(), inventory);
        operation.checkCancelled();
        return new Catalog(entries, issues, inventory.incomplete, inventory.visited, inventory.bytes);
    }

    public static ReadEntry read(VaultConfiguration configuration, Path path, Limits limits, StorageOperation operation) throws IOException {
        return read(configuration, path, limits, operation,
            file -> Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
    }

    static ReadEntry read(VaultConfiguration configuration, Path path, Limits limits, StorageOperation operation, InputOpener opener)
        throws IOException {
        return read(configuration, path, limits, operation, opener, () -> {}, null);
    }

    private static ReadEntry read(VaultConfiguration configuration, Path path, Limits limits, StorageOperation operation,
                                  InputOpener opener, Runnable checkpoint, Entry expected) throws IOException {
        Objects.requireNonNull(configuration); Objects.requireNonNull(limits); Objects.requireNonNull(operation).checkCancelled();
        Path checked = VaultPaths.checked(configuration.root(), path, false);
        if (!checked.startsWith(configuration.notesRoot()) || checked.startsWith(configuration.attachmentsRoot()) || !markdown(checked))
            throw new IOException("The file is outside the configured note inventory: " + path);
        for (Path component : configuration.notesRoot().relativize(checked))
            if (component.toString().startsWith(".")) throw new IOException("Hidden note paths are excluded");
        BasicFileAttributes before = Files.readAttributes(checked, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!before.isRegularFile() || before.isSymbolicLink()) throw new IOException("Not a regular note file: " + path);
        // Reject an obsolete catalog capture before decoding its replacement. A failed search read
        // cannot spend the captured small note's budget on an externally grown or replaced file.
        if (expected != null && (before.size() != expected.version().byteSize()
            || !Objects.equals(before.fileKey(), expected.fileKey()) || !before.lastModifiedTime().equals(expected.modifiedTime())))
            throw new IOException("Note changed since it was selected; refresh it: " + checked);
        var memory = DocumentCodec.currentLoadLimits();
        var loadLimits = new DocumentCodec.LoadLimits(Math.min(limits.maximumFileBytes(), memory.maximumBytes()), memory.memoryBudget());
        DocumentCodec.requireLoadSize(before.size(), loadLimits, checked.toString());
        DocumentCodec.DecodedContent decoded;
        try (InputStream raw = opener.open(checked);
             InputStream input = new CheckedInput(raw, operation, before.size(), checkpoint)) {
            decoded = DocumentCodec.read(input, DocumentOpenMode.DETECT, loadLimits, checked.toString());
        }
        operation.checkCancelled();
        BasicFileAttributes after = Files.readAttributes(checked, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        if (!VaultPaths.same(before, after) || decoded.fingerprint().byteSize() != before.size())
            throw new IOException("Note changed while reading; refresh it: " + checked);
        String text = String.join("\n", decoded.lines());
        NoteDocument document;
        try { document = NoteDocument.parse(text, checked.getFileName().toString()); }
        catch (IllegalArgumentException invalid) { throw new IOException("Cannot inspect note metadata: " + checked, invalid); }
        var baseline = new FileBaseline(checked, decoded.fingerprint().sha256(), decoded.fingerprint().byteSize());
        return new ReadEntry(new Entry(checked, document.metadata(), document.effectiveTitle(), document.bodyStart(), baseline,
            DocumentOpenMode.forMetadata(decoded.metadata()), after.lastModifiedTime(), after.fileKey(), document.warnings()),
            text, decoded.metadata());
    }

    public static ReadEntry read(VaultConfiguration configuration, Path path, StorageOperation operation) throws IOException {
        return read(configuration, path, Limits.defaults(), operation);
    }

    /** A dialog or detached search loads only the exact catalog version it captured. */
    public static ReadEntry loadEntry(VaultConfiguration configuration, Entry expected, Limits limits, StorageOperation operation)
        throws IOException {
        return loadEntry(configuration, expected, limits, operation, () -> {});
    }

    public static ReadEntry loadEntry(VaultConfiguration configuration, Entry expected, Limits limits, StorageOperation operation,
                                      Runnable checkpoint) throws IOException {
        return loadEntry(configuration, expected, limits, operation, checkpoint,
            file -> Files.newInputStream(file, StandardOpenOption.READ, LinkOption.NOFOLLOW_LINKS));
    }

    static ReadEntry loadEntry(VaultConfiguration configuration, Entry expected, Limits limits, StorageOperation operation,
                               Runnable checkpoint, InputOpener opener) throws IOException {
        Objects.requireNonNull(checkpoint).run();
        ReadEntry read = read(configuration, expected.path(), limits, operation, opener, checkpoint, expected);
        checkpoint.run();
        Entry current = read.entry();
        if (!current.version().equals(expected.version()) || !Objects.equals(current.fileKey(), expected.fileKey())
            || !current.modifiedTime().equals(expected.modifiedTime()))
            throw new IOException("Note changed since it was selected; refresh it: " + expected.path());
        return read;
    }

    public static ReadEntry loadEntry(VaultConfiguration configuration, Entry expected, StorageOperation operation) throws IOException {
        return loadEntry(configuration, expected, Limits.defaults(), operation);
    }

    public static boolean markdown(Path path) {
        String name = path.getFileName().toString(); int dot = name.lastIndexOf('.');
        return dot >= 0 && EXTENSIONS.contains(name.substring(dot + 1).toLowerCase(Locale.ROOT));
    }
    private static boolean hidden(Path path) throws IOException { return path.getFileName().toString().startsWith(".") || Files.isHidden(path); }
    private static long weight(Entry entry) {
        NoteMetadata metadata = entry.metadata();
        long size = 256L + entry.path().toString().length() + entry.effectiveTitle().length();
        if (metadata.title() != null) size += metadata.title().length();
        for (String value : metadata.tags()) size += 32L + value.length();
        for (String value : metadata.attachments()) size += 32L + value.length();
        for (String value : entry.warnings()) size += 32L + value.length();
        return size;
    }
    private static final class CheckedInput extends FilterInputStream {
        private final StorageOperation operation; private final long total; private final Runnable checkpoint; private long read;
        CheckedInput(InputStream input, StorageOperation operation, long total, Runnable checkpoint) {
            super(input); this.operation = operation; this.total = total; this.checkpoint = checkpoint;
        }
        @Override public int read() throws IOException {
            checkpoint.run(); operation.checkCancelled(); int value = in.read();
            if (value >= 0) {
                if (++read > total) throw new IOException("Note grew while reading it");
                operation.progress(StorageOperation.Phase.INSPECTING, read, total);
            }
            return value;
        }
        @Override public int read(byte[] bytes, int offset, int length) throws IOException {
            checkpoint.run(); operation.checkCancelled(); int count = in.read(bytes, offset, (int) Math.min(Math.min(length, 64 * 1024), total - read + 1));
            if (count > 0) {
                read += count;
                if (read > total) throw new IOException("Note grew while reading it");
                operation.progress(StorageOperation.Phase.INSPECTING, read, total);
            }
            return count;
        }
    }
}
