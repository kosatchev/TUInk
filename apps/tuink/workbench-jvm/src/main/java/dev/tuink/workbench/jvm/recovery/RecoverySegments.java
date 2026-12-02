package dev.tuink.workbench.jvm.recovery;

import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableLineSources;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.CanonicalTextWriter;
import dev.tuink.editor.storage.ImmutableLineSeparatorSource;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.StorageOperation;
import dev.tuink.storage.jvm.FileBaseline;
import dev.tuink.storage.jvm.JvmDocumentStorage;
import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.BufferedReader;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.StringReader;
import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.lang.ref.ReferenceQueue;
import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Durable per-document immutable blobs and small revision manifests. Every method runs on a worker. */
final class RecoverySegments {
    static final String SEPARATOR_PREFIX = "segments1:";
    private static final String TEXT_HEADER = "TUINK-RECOVERY-SEGMENTS-1";
    private static final long MAX_BLOB_BYTES = 30L * 1024 * 1024 * 1024;
    private static final Cleaner CLEANER = Cleaner.create();
    private static final String[] SEPARATORS = {"\n", "\r\n", "\r"};
    private final Path directory;
    private final ReferenceQueue<Object> stale = new ReferenceQueue<>();
    private final ConcurrentHashMap<Key, Blob> cached = new ConcurrentHashMap<>();

    RecoverySegments(Path directory) { this.directory = directory; }

    record Capture(String text, String separators, Set<String> blobs) {}
    record Restored(ImmutableLineSource text, LineSeparatorSequence separators) {}
    private record Blob(String id, char kind, int count, long bytes, String sha256, long modified) {
        String descriptor() { return id + ':' + count + ':' + bytes + ':' + sha256; }
        String fileName() { return id + (kind == 't' ? ".text" : ".eol"); }
    }

    Capture capture(ImmutableLineSource text, List<String> separators, StorageOperation operation) throws IOException {
        ensureDirectory();
        operation.checkCancelled();
        if (text.lineCount() < 1 || separators.size() != text.lineCount() - 1) throw invalid();
        Set<String> used = new HashSet<>();
        StringBuilder lines = new StringBuilder(TEXT_HEADER).append('\n').append(text.lineCount()).append('\n');
        appendText(lines, text, 0, text.lineCount(), operation, used, 0);
        StringBuilder endings = new StringBuilder(SEPARATOR_PREFIX).append(separators.size()).append(';');
        LineSeparatorSequence sequence = LineSeparatorSequence.copyOf(separators);
        for (var span : sequence.spans()) {
            operation.checkCancelled();
            if (span.source() == null) {
                endings.append('r').append(':').append(code(span.separator())).append(':').append(span.count()).append(';');
            } else {
                Blob blob = separatorBlob(span.source(), operation);
                used.add(blob.fileName());
                endings.append('b').append(':').append(blob.descriptor()).append(':')
                    .append(span.firstIndex()).append(':').append(span.count()).append(';');
            }
            requireManifestSize(endings.length());
        }
        return new Capture(lines.toString(), endings.toString(), Set.copyOf(used));
    }

    private void appendText(StringBuilder manifest, ImmutableLineSource source, int first, int count,
        StorageOperation operation, Set<String> used, int depth) throws IOException {
        operation.checkCancelled();
        if (depth > 128) throw new IOException("Recovery source ranges are nested too deeply");
        List<ImmutableLineSource.Span> spans = source.spans();
        if (spans.size() == 1 && spans.get(0).source() == source && spans.get(0).firstLine() == 0
            && spans.get(0).lineCount() == source.lineCount()) {
            Blob blob = textBlob(source, operation);
            used.add(blob.fileName());
            manifest.append('t').append(':').append(blob.descriptor()).append(':').append(first).append(':').append(count).append('\n');
            requireManifestSize(manifest.length());
            return;
        }
        int end = Math.addExact(first, count), logical = 0, written = 0;
        for (var span : spans) {
            int next = Math.addExact(logical, span.lineCount());
            int from = Math.max(first, logical), to = Math.min(end, next);
            if (from < to) {
                appendText(manifest, span.source(), span.firstLine() + from - logical, to - from,
                    operation, used, depth + 1);
                written += to - from;
            }
            logical = next;
        }
        if (written != count || logical != source.lineCount()) throw new IOException("Invalid immutable recovery source ranges");
    }

    private Blob textBlob(ImmutableLineSource source, StorageOperation operation) throws IOException {
        return blob(source.contentIdentity(), 't', source.lineCount(), operation,
            output -> CanonicalTextWriter.write(source, output, operation));
    }

    private Blob separatorBlob(ImmutableLineSeparatorSource source, StorageOperation operation) throws IOException {
        return blob(source.contentIdentity(), 'b', source.size(), operation, output -> {
            int packed = 0;
            for (int index = 0; index < source.size(); index++) {
                operation.checkCancelled();
                packed |= code(source.read(index, operation)) << ((index & 3) * 2);
                if ((index & 3) == 3) { output.write(packed); packed = 0; }
            }
            if ((source.size() & 3) != 0) output.write(packed);
        });
    }

    private Blob blob(Object identity, char kind, int count, StorageOperation operation, BlobWriter writer)
        throws IOException {
        expunge();
        Key lookup = new Key(identity, kind, null);
        Blob hit = cached.get(lookup);
        if (hit != null && intact(hit)) return hit;
        Path temporary = privateTemporary(directory, ".blob-");
        String id = UUID.randomUUID().toString().replace("-", "");
        Path target = directory.resolve(id + (kind == 't' ? ".text" : ".eol"));
        boolean published = false;
        try {
            MessageDigest digest = digest();
            CountingOutput counter;
            try (OutputStream output = new BufferedOutputStream(Files.newOutputStream(temporary), 64 * 1024)) {
                counter = new CountingOutput(output, digest);
                writer.write(counter);
            }
            operation.checkCancelled();
            try { Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE); }
            catch (AtomicMoveNotSupportedException unsupported) { Files.move(temporary, target); }
            try { Files.setPosixFilePermissions(target, PosixFilePermissions.fromString("r--------")); }
            catch (UnsupportedOperationException ignored) { }
            Blob blob = new Blob(id, kind, count, counter.count, HexFormat.of().formatHex(digest.digest()),
                Files.getLastModifiedTime(target, LinkOption.NOFOLLOW_LINKS).toMillis());
            operation.checkCancelled();
            cached.put(new Key(identity, kind, stale), blob);
            published = true;
            return blob;
        } finally {
            Files.deleteIfExists(temporary);
            if (!published) Files.deleteIfExists(target);
            Reference.reachabilityFence(identity);
        }
    }

    private boolean intact(Blob blob) throws IOException {
        Path path = directory.resolve(blob.fileName());
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) && Files.size(path) == blob.bytes
            && Files.getLastModifiedTime(path, LinkOption.NOFOLLOW_LINKS).toMillis() == blob.modified;
    }

    Restored restore(String manifest, String encodedSeparators, StorageOperation operation) throws IOException {
        TextManifest parsed = parseText(manifest);
        Map<String, ImmutableLineSource> loadedText = new HashMap<>();
        ArrayList<ImmutableLineSource.Span> spans = new ArrayList<>(parsed.spans.size());
        for (TextSpan span : parsed.spans) {
            operation.checkCancelled();
            ImmutableLineSource source = loadedText.get(span.blob.id);
            if (source == null) {
                source = loadText(span.blob, operation);
                loadedText.put(span.blob.id, source);
            }
            checkRange(span.first, span.count, source.lineCount());
            spans.add(new ImmutableLineSource.Span(source, span.first, span.count));
        }
        SeparatorManifest endings = parseSeparators(encodedSeparators);
        if (endings.count != parsed.count - 1) throw invalid();
        Map<String, ImmutableLineSeparatorSource> loadedEndings = new HashMap<>();
        LineSeparatorSequence separators = LineSeparatorSequence.repeated("\n", 0);
        for (SeparatorSpan span : endings.spans) {
            operation.checkCancelled();
            LineSeparatorSequence part;
            if (span.blob == null) part = LineSeparatorSequence.repeated(SEPARATORS[span.code], span.count);
            else {
                ImmutableLineSeparatorSource source = loadedEndings.get(span.blob.id);
                if (source == null) {
                    source = loadSeparators(span.blob, operation);
                    loadedEndings.put(span.blob.id, source);
                }
                checkRange(span.first, span.count, source.size());
                part = LineSeparatorSequence.fromSource(source).subList(span.first, span.first + span.count);
            }
            separators = separators.replace(separators.size(), 0, part);
        }
        return new Restored(new Composite(spans, parsed.count), separators);
    }

    private ImmutableLineSource loadText(Blob blob, StorageOperation operation) throws IOException {
        Path path = requireBlob(blob);
        var loaded = JvmDocumentStorage.loadCanonicalSnapshot(path, operation);
        if (!(loaded.baseline() instanceof FileBaseline observed) || !blob.sha256.equals(observed.sha256())
            || observed.byteSize() != blob.bytes || loaded.source().lineCount() != blob.count) throw invalid();
        ImmutableLineSource source = loaded.source();
        cached.put(new Key(source.contentIdentity(), 't', stale), withModified(blob));
        return source;
    }

    private ImmutableLineSeparatorSource loadSeparators(Blob blob, StorageOperation operation) throws IOException {
        requireBlob(blob);
        if (blob.bytes != (blob.count + 3L) / 4L) throw invalid();
        PrivateSeparators source = PrivateSeparators.copy(directory.resolve(blob.fileName()),
            directory.getParent(), blob, operation);
        cached.put(new Key(source.contentIdentity(), 'b', stale), withModified(blob));
        return source;
    }

    private Blob withModified(Blob blob) throws IOException {
        return new Blob(blob.id, blob.kind, blob.count, blob.bytes, blob.sha256,
            Files.getLastModifiedTime(directory.resolve(blob.fileName()), LinkOption.NOFOLLOW_LINKS).toMillis());
    }

    private Path requireBlob(Blob blob) throws IOException {
        Path path = directory.resolve(blob.fileName());
        if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS) || Files.size(path) != blob.bytes) throw invalid();
        return path;
    }

    Set<String> validate(String manifest, String encodedSeparators) throws IOException {
        TextManifest text = parseText(manifest);
        SeparatorManifest separators = parseSeparators(encodedSeparators);
        if (separators.count != text.count - 1) throw invalid();
        HashSet<String> used = new HashSet<>();
        for (TextSpan span : text.spans) { requireBlob(span.blob); used.add(span.blob.fileName()); }
        for (SeparatorSpan span : separators.spans) if (span.blob != null) {
            requireBlob(span.blob); used.add(span.blob.fileName());
        }
        return Set.copyOf(used);
    }

    void prune(Set<String> used) throws IOException {
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
        try (var files = Files.list(directory)) {
            for (var iterator = files.iterator(); iterator.hasNext();) {
                Path file = iterator.next();
                String name = file.getFileName().toString();
                if ((name.matches("[0-9a-f]{32}\\.(text|eol)") && !used.contains(name))
                    || name.startsWith(".blob-") && name.endsWith(".tmp")) Files.deleteIfExists(file);
            }
        }
        cached.entrySet().removeIf(entry -> !used.contains(entry.getValue().fileName()));
    }

    void delete() throws IOException {
        if (Files.isSymbolicLink(directory)) { Files.deleteIfExists(directory); return; }
        prune(Set.of());
        Files.deleteIfExists(directory);
    }

    private void ensureDirectory() throws IOException {
        if (Files.isSymbolicLink(directory)) throw new IOException("Recovery blob directory must not be a symbolic link");
        try { Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); }
        catch (UnsupportedOperationException unsupported) { Files.createDirectories(directory); }
        if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) throw new IOException("Recovery blob path is not a directory");
    }

    private static Path privateTemporary(Path parent, String prefix) throws IOException {
        try { return Files.createTempFile(parent, prefix, ".tmp", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); }
        catch (UnsupportedOperationException unsupported) { return Files.createTempFile(parent, prefix, ".tmp"); }
    }

    private void expunge() { Key key; while ((key = (Key) stale.poll()) != null) cached.remove(key); }
    private static final class Key extends WeakReference<Object> {
        private final int hash;
        private final char kind;
        private Key(Object value, char kind, ReferenceQueue<Object> queue) {
            super(Objects.requireNonNull(value, "content identity"), queue);
            this.kind = kind;
            hash = 31 * System.identityHashCode(value) + kind;
        }
        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof Key key && kind == key.kind && get() != null && get() == key.get();
        }
    }

    @FunctionalInterface private interface BlobWriter { void write(OutputStream output) throws IOException; }
    private static final class CountingOutput extends FilterOutputStream {
        private final MessageDigest digest;
        private long count;
        private CountingOutput(OutputStream output, MessageDigest digest) { super(output); this.digest = digest; }
        @Override public void write(int value) throws IOException {
            RecoveryLimits.requireSize(count + 1, MAX_BLOB_BYTES, "Recovery source blob exceeds its storage limit");
            out.write(value); digest.update((byte) value); count++;
        }
        @Override public void write(byte[] bytes, int offset, int length) throws IOException {
            RecoveryLimits.requireSize(count + length, MAX_BLOB_BYTES, "Recovery source blob exceeds its storage limit");
            out.write(bytes, offset, length); digest.update(bytes, offset, length); count += length;
        }
    }

    private record TextSpan(Blob blob, int first, int count) {}
    private record TextManifest(int count, List<TextSpan> spans) {}
    private record SeparatorSpan(Blob blob, int first, int count, int code) {}
    private record SeparatorManifest(int count, List<SeparatorSpan> spans) {}

    private static TextManifest parseText(String manifest) throws IOException {
        requireManifestSize(manifest.length());
        try (BufferedReader lines = new BufferedReader(new StringReader(manifest))) {
            if (!TEXT_HEADER.equals(lines.readLine())) throw invalid();
            int count = integer(lines.readLine(), 1);
            int sum = 0;
            ArrayList<TextSpan> spans = new ArrayList<>();
            Map<String, Blob> declared = new HashMap<>();
            String line;
            while ((line = lines.readLine()) != null) {
                if (line.length() > 512) throw invalid();
                String[] fields = line.split(":", -1);
                if (fields.length != 7 || !fields[0].equals("t")) throw invalid();
                Blob blob = parseBlob(fields, 1, 't');
                Blob previous = declared.putIfAbsent(blob.id, blob);
                if (previous != null && !previous.equals(blob)) throw invalid();
                int first = integer(fields[5], 0), size = integer(fields[6], 1);
                checkRange(first, size, blob.count);
                sum = sum(sum, size);
                spans.add(new TextSpan(blob, first, size));
            }
            if (sum != count) throw invalid();
            return new TextManifest(count, List.copyOf(spans));
        }
    }

    static int separatorCount(String encoded) throws IOException { return parseSeparators(encoded).count; }

    private static SeparatorManifest parseSeparators(String encoded) throws IOException {
        requireManifestSize(encoded.length());
        if (!encoded.startsWith(SEPARATOR_PREFIX)) throw invalid();
        int split = encoded.indexOf(';', SEPARATOR_PREFIX.length());
        if (split < 0 || !encoded.endsWith(";")) throw invalid();
        int count = integer(encoded.substring(SEPARATOR_PREFIX.length(), split), 0), sum = 0;
        if (count == Integer.MAX_VALUE) throw invalid();
        ArrayList<SeparatorSpan> spans = new ArrayList<>();
        Map<String, Blob> declared = new HashMap<>();
        for (int first = split + 1; first < encoded.length();) {
            int end = encoded.indexOf(';', first);
            if (end < 0) throw invalid();
            if (end - first > 512) throw invalid();
            String[] fields = encoded.substring(first, end).split(":", -1);
            SeparatorSpan span;
            if (fields.length == 3 && fields[0].equals("r")) {
                int code = integer(fields[1], 0);
                if (code > 2) throw invalid();
                span = new SeparatorSpan(null, 0, integer(fields[2], 1), code);
            } else if (fields.length == 7 && fields[0].equals("b")) {
                Blob blob = parseBlob(fields, 1, 'b');
                Blob previous = declared.putIfAbsent(blob.id, blob);
                if (previous != null && !previous.equals(blob)) throw invalid();
                int index = integer(fields[5], 0), size = integer(fields[6], 1);
                checkRange(index, size, blob.count);
                span = new SeparatorSpan(blob, index, size, -1);
            } else throw invalid();
            sum = sum(sum, span.count);
            spans.add(span);
            first = end + 1;
        }
        if (sum != count) throw invalid();
        return new SeparatorManifest(count, List.copyOf(spans));
    }

    private static Blob parseBlob(String[] fields, int offset, char kind) throws IOException {
        if (!fields[offset].matches("[0-9a-f]{32}") || !fields[offset + 3].matches("[0-9a-f]{64}")) throw invalid();
        int count = integer(fields[offset + 1], kind == 't' ? 1 : 0);
        long bytes;
        try { bytes = Long.parseLong(fields[offset + 2]); }
        catch (RuntimeException failure) { throw invalid(); }
        if (bytes < 0 || bytes > MAX_BLOB_BYTES || !Long.toString(bytes).equals(fields[offset + 2])) throw invalid();
        return new Blob(fields[offset], kind, count, bytes, fields[offset + 3], -1);
    }

    private static int integer(String value, int minimum) throws IOException {
        try {
            if (value == null || value.length() > 10) throw invalid();
            int parsed = Integer.parseInt(value);
            if (parsed < minimum || !Integer.toString(parsed).equals(value)) throw invalid();
            return parsed;
        } catch (RuntimeException malformed) { throw invalid(); }
    }

    private static int sum(int first, int second) throws IOException {
        try { return Math.addExact(first, second); }
        catch (ArithmeticException overflow) { throw invalid(); }
    }
    private static void checkRange(int first, int count, int total) throws IOException {
        if (first < 0 || count < 1 || first + (long) count > total) throw invalid();
    }
    private static int code(String separator) throws IOException {
        return switch (separator) { case "\n" -> 0; case "\r\n" -> 1; case "\r" -> 2; default -> throw invalid(); };
    }
    private static void requireManifestSize(long length) throws IOException {
        RecoveryLimits.requireSize(length, RecoveryLimits.MAX_METADATA_BYTES, "Recovery revision manifest exceeds its storage limit");
    }
    private static IOException invalid() { return new IOException("Invalid or changed segmented recovery data"); }
    private static MessageDigest digest() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static final class Composite implements ImmutableLineSource {
        private final List<Span> spans;
        private final int[] ends;
        private final int count;
        private Composite(List<Span> spans, int count) {
            this.spans = List.copyOf(spans); this.count = count; ends = new int[spans.size()];
            int end = 0;
            for (int index = 0; index < spans.size(); index++) ends[index] = end = Math.addExact(end, spans.get(index).lineCount());
            if (end != count) throw new IllegalArgumentException("Invalid recovery source ranges");
        }
        @Override public int lineCount() { return count; }
        private int find(int line) {
            Objects.checkIndex(line, count);
            int index = java.util.Arrays.binarySearch(ends, line + 1);
            return index >= 0 ? index : -index - 1;
        }
        @Override public ImmutableText lineText(int line) {
            int index = find(line); Span span = spans.get(index);
            return span.source().lineText(span.firstLine() + line - (index == 0 ? 0 : ends[index - 1]));
        }
        @Override public ImmutableText readLine(int line, dev.tuink.editor.document.TextReadOperation operation) throws IOException {
            int index = find(line); Span span = spans.get(index);
            return span.source().readLine(span.firstLine() + line - (index == 0 ? 0 : ends[index - 1]), operation);
        }
        @Override public List<Span> spans() { return spans; }
        @Override public long retainedBytes() {
            return retained(false);
        }
        @Override public long retainedContentBytes() { return retained(true); }
        @Override public void releaseRebuildableCaches() {
            Set<Object> identities = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            for (Span span : spans) if (identities.add(span.source().contentIdentity()))
                span.source().releaseRebuildableCaches();
        }
        private long retained(boolean contentOnly) {
            Set<Object> identities = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
            long bytes = 128L + 64L * spans.size();
            for (Span span : spans) if (identities.add(span.source().contentIdentity())) {
                long retained = contentOnly ? span.source().retainedContentBytes() : span.source().retainedBytes();
                if (retained < 0 || Long.MAX_VALUE - bytes < retained) return -1;
                bytes += retained;
            }
            return bytes;
        }
    }

    private static final class PrivateSeparators implements ImmutableLineSeparatorSource {
        private final int count;
        private final Cleanup backing;
        @SuppressWarnings("unused") private final Cleaner.Cleanable cleanable;
        private final LinkedHashMap<Integer, byte[]> pages = new LinkedHashMap<>(8, .75f, true);
        private PrivateSeparators(int count, RandomAccessFile file, Path path) {
            this.count = count; backing = new Cleanup(file, path); cleanable = CLEANER.register(this, backing);
        }
        static PrivateSeparators copy(Path input, Path temporaryDirectory, Blob blob, StorageOperation operation) throws IOException {
            Path temporary = privateTemporary(temporaryDirectory, "tuink-recovery-eol-");
            RandomAccessFile file;
            try { file = new RandomAccessFile(temporary.toFile(), "rw"); }
            catch (IOException failure) { Files.deleteIfExists(temporary); throw failure; }
            FileChannel channel = file.getChannel();
            boolean retained = false;
            try {
                MessageDigest digest = digest();
                long copied = 0;
                byte[] bytes = new byte[64 * 1024];
                try (var stream = new BufferedInputStream(Files.newInputStream(input, LinkOption.NOFOLLOW_LINKS), bytes.length)) {
                    int size;
                    while ((size = stream.read(bytes)) >= 0) {
                        operation.checkCancelled();
                        if (copied + size > blob.bytes) throw invalid();
                        for (int index = 0; index < size; index++) {
                            int value = bytes[index] & 0xff;
                            if ((value & (value >>> 1) & 0x55) != 0) throw invalid();
                        }
                        digest.update(bytes, 0, size);
                        ByteBuffer buffer = ByteBuffer.wrap(bytes, 0, size);
                        while (buffer.hasRemaining()) channel.write(buffer);
                        copied += size;
                    }
                }
                if (copied != blob.bytes || !HexFormat.of().formatHex(digest.digest()).equals(blob.sha256)) throw invalid();
                if ((blob.count & 3) != 0 && copied > 0) {
                    ByteBuffer last = ByteBuffer.allocate(1);
                    if (channel.read(last, copied - 1) != 1 || ((last.array()[0] & 0xff) >>> ((blob.count & 3) * 2)) != 0) throw invalid();
                }
                PrivateSeparators source = new PrivateSeparators(blob.count, file, temporary);
                retained = true;
                // Open file descriptors retain the private bytes after unlink on POSIX systems.
                try { Files.deleteIfExists(temporary); } catch (IOException ignored) { }
                return source;
            } finally {
                if (!retained) { file.close(); Files.deleteIfExists(temporary); }
            }
        }
        @Override public int size() { return count; }
        @Override public String get(int index) {
            Objects.checkIndex(index, count);
            int page = (index / 4) / (64 * 1024);
            byte[] bytes;
            synchronized (pages) { bytes = pages.get(page); }
            if (bytes == null) throw new TextReadPendingException(operation -> loadPage(page, operation));
            return SEPARATORS[((bytes[(index / 4) % (64 * 1024)] & 0xff) >>> ((index & 3) * 2)) & 3];
        }
        @Override public String read(int index, StorageOperation operation) throws IOException {
            Objects.checkIndex(index, count);
            int page = (index / 4) / (64 * 1024);
            byte[] bytes = loadPage(page, operation);
            return SEPARATORS[((bytes[(index / 4) % (64 * 1024)] & 0xff) >>> ((index & 3) * 2)) & 3];
        }
        private byte[] loadPage(int page, TextReadOperation operation) throws IOException {
            operation.checkCancelled();
            synchronized (pages) { byte[] existing = pages.get(page); if (existing != null) return existing; }
            try {
                long offset = page * (64L * 1024);
                int size = (int) Math.min(64 * 1024, (count + 3L) / 4L - offset);
                byte[] bytes = new byte[size];
                // The private file may already be unlinked. RandomAccessFile reads are
                // cooperatively cancelled, so interrupting one worker cannot close the
                // shared descriptor and poison immutable metadata for later readers.
                synchronized (backing.file) {
                    backing.file.seek(offset);
                    backing.file.readFully(bytes);
                }
                operation.checkCancelled();
                synchronized (pages) {
                    pages.put(page, bytes);
                    while (pages.size() > 4) pages.remove(pages.keySet().iterator().next());
                }
                return bytes;
            } finally { Reference.reachabilityFence(this); }
        }
    }

    private static final class Cleanup implements Runnable {
        private final RandomAccessFile file;
        private final Path path;
        private Cleanup(RandomAccessFile file, Path path) { this.file = file; this.path = path; }
        @Override public void run() {
            try { file.close(); } catch (IOException ignored) { }
            try { Files.deleteIfExists(path); } catch (IOException ignored) { }
        }
    }
}
