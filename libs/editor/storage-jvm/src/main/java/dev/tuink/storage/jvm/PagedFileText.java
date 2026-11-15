package dev.tuink.storage.jvm;

import dev.tuink.core.DocumentCodec;
import dev.tuink.editor.document.ImmutableLineSource;
import dev.tuink.editor.document.ImmutableText;
import dev.tuink.editor.document.PreparedTextRead;
import dev.tuink.editor.document.TextReadPendingException;
import dev.tuink.editor.document.TextReadOperation;
import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.CanonicalTextSource;
import dev.tuink.editor.storage.DocumentFileMetadata;
import dev.tuink.editor.storage.DocumentLoad;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.DocumentResource;
import dev.tuink.editor.storage.ImmutableLineSeparatorSource;
import dev.tuink.editor.storage.LineSeparatorSequence;
import dev.tuink.editor.storage.ResourceMode;
import dev.tuink.editor.storage.SaveDisposition;
import dev.tuink.editor.storage.StorageOperation;
import java.io.BufferedInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.ref.Cleaner;
import java.lang.ref.Reference;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/** Immutable private disk snapshot with a sparse index and bounded decoded-page cache. */
final class PagedFileText implements CanonicalTextSource, ImmutableLineSeparatorSource {
    static final long MAXIMUM_BYTES = JvmDocumentStorage.MAX_DOCUMENT_BYTES;
    private static final long SOURCE_OVERHEAD = 1024;
    private static final Cleaner CLEANER = Cleaner.create();
    private static final Set<Cleanup> LIVE = ConcurrentHashMap.newKeySet();
    private static final Set<Path> CLEANED_DIRECTORIES = ConcurrentHashMap.newKeySet();
    private static final String[] SEPARATORS = {"\n", "\r", "\r\n"};

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            for (Cleanup cleanup : LIVE) cleanup.run();
        }, "tuink-text-snapshot-cleanup"));
    }

    private final PagedTextIndex index;
    private final Charset charset;
    private final Cleanup backing;
    @SuppressWarnings("unused") private final Cleaner.Cleanable cleanable;
    private final LoadResourcePolicy policy;
    private final long cacheLimit;
    private final LinkedHashMap<Integer, Page> pages = new LinkedHashMap<>(16, .75f, true);
    // Sequential detached readers must not evict the editor's viewport cache.
    private final LinkedHashMap<Integer, Page> streamingPages = new LinkedHashMap<>(4, .75f, true);
    private final AtomicLong interactiveHits = new AtomicLong(), interactiveMisses = new AtomicLong();
    private final AtomicLong workerHits = new AtomicLong(), workerMisses = new AtomicLong();
    private final AtomicLong decodedPages = new AtomicLong(), decodedUtf16Units = new AtomicLong();
    private final AtomicLong pageReadBytes = new AtomicLong();
    private final AtomicLong interactiveEvictions = new AtomicLong(), streamingEvictions = new AtomicLong();
    private long cachedBytes;

    private PagedFileText(PagedTextIndex index, Charset charset, Cleanup backing,
                          LoadResourcePolicy policy, long cacheLimit) {
        this.index = index;
        this.charset = charset;
        this.backing = backing;
        this.policy = policy;
        this.cacheLimit = cacheLimit;
        LIVE.add(backing);
        cleanable = CLEANER.register(this, backing);
    }

    static Path cacheDirectory() {
        String configured = System.getenv("XDG_CACHE_HOME");
        Path cache = configured == null || configured.isBlank()
            ? Path.of(System.getProperty("user.home"), ".cache") : Path.of(configured);
        return cache.resolve("tuink").resolve("text-snapshots");
    }

    static DocumentLoad load(DocumentResource resource, Path original, DocumentOpenMode requested,
                             long observedSize, StorageOperation operation, Path cacheDirectory) throws IOException {
        return load(resource, original, requested, observedSize, operation, cacheDirectory, ResourceMode.AUTO);
    }

    static DocumentLoad load(DocumentResource resource, Path original, DocumentOpenMode requested,
                             long observedSize, StorageOperation operation, Path cacheDirectory,
                             ResourceMode resourceMode) throws IOException {
        return load(resource, original, requested, observedSize, operation, cacheDirectory, false,
            LoadResourcePolicy.forMode(resourceMode));
    }

    static DocumentLoad loadCanonical(DocumentResource resource, Path original, long observedSize,
                                       StorageOperation operation, Path cacheDirectory) throws IOException {
        return load(resource, original, DocumentOpenMode.UTF_8, observedSize, operation, cacheDirectory, true,
            LoadResourcePolicy.forMode(ResourceMode.AUTO));
    }

    private static DocumentLoad load(DocumentResource resource, Path original, DocumentOpenMode requested,
                                      long observedSize, StorageOperation operation, Path cacheDirectory,
                                      boolean canonical, LoadResourcePolicy policy) throws IOException {
        return load(resource, original, requested, observedSize, operation, cacheDirectory, canonical, policy, null, null);
    }

    static DocumentLoad adoptFrozen(DocumentResource resource, Path original, DocumentOpenMode requested,
        long bytes, StorageOperation operation, ResourceMode resourceMode, Cleanup frozen, String fingerprint)
        throws IOException {
        return load(resource, original, requested, bytes, operation, null, false,
            LoadResourcePolicy.forMode(resourceMode), frozen, fingerprint);
    }

    private static DocumentLoad load(DocumentResource resource, Path original, DocumentOpenMode requested,
        long observedSize, StorageOperation operation, Path cacheDirectory, boolean canonical,
        LoadResourcePolicy policy, Cleanup frozen, String fingerprint) throws IOException {
        long maximumBytes = canonical ? MAXIMUM_BYTES * 3 : MAXIMUM_BYTES;
        if (observedSize > maximumBytes) throw new IOException("File too large to open: exceeds the supported document size");
        long available = Runtime.getRuntime().maxMemory()
            - (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory());
        long lineLimit = Math.min((Integer.MAX_VALUE - 8L) / 2, Math.max(1, available / 24));
        Cleanup backing = frozen == null ? createBacking(cacheDirectory) : frozen;
        boolean accepted = false;
        try {
            MessageDigest digest = sha256();
            PagedTextIndex indexed;
            DocumentOpenMode mode = requested;
            byte[] prefix;
            long bytes;
            try (InputStream originalInput = Files.newInputStream(frozen == null ? original : backing.path);
                 InputStream copied = new BufferedInputStream(frozen == null
                     ? new CopyingInput(originalInput, backing.channel, digest, operation, observedSize, maximumBytes)
                     : originalInput, 64 * 1024)) {
                copied.mark(8);
                prefix = copied.readNBytes(4);
                copied.reset();
                boolean ambiguousPrefix = prefix.length >= 4
                    && ((prefix[0] == (byte) 0xff && prefix[1] == (byte) 0xfe && prefix[2] == 0 && prefix[3] == 0)
                        || (prefix[0] == 0 && prefix[1] == 0 && prefix[2] == (byte) 0xfe && prefix[3] == (byte) 0xff));
                if (canonical) {
                    // Recovery blobs contain logical UTF-8 text, so a leading U+FEFF is data.
                    indexed = PagedTextIndex.scan(copied, StandardCharsets.UTF_8, 0, observedSize, lineLimit, operation);
                    if (indexed.separatorCounts[1] != 0 || indexed.separatorCounts[2] != 0) {
                        throw new IOException("A canonical text snapshot must use LF separators");
                    }
                } else if (requested == DocumentOpenMode.DETECT && ambiguousPrefix) {
                    copied.transferTo(OutputStream.nullOutputStream());
                    mode = DocumentCodec.detectOpenMode(prefix, new FileEncodingProbe(backing.path, operation));
                    try (InputStream input = Files.newInputStream(backing.path)) {
                        indexed = scan(input, prefix, mode, observedSize, lineLimit, operation);
                    }
                } else {
                    if (mode == DocumentOpenMode.DETECT) {
                        mode = DocumentCodec.detectOpenMode(prefix, new DocumentCodec.EncodingProbe() {
                            public boolean validUtf8() { return true; } // Validate while copying below.
                            public boolean validUtf32(boolean little) { return false; }
                            public boolean validUtf16Le() { return false; }
                        });
                    }
                    try {
                        indexed = scan(copied, prefix, mode, observedSize, lineLimit, operation);
                    } catch (CharacterCodingException malformed) {
                        if (requested != DocumentOpenMode.DETECT || mode != DocumentOpenMode.UTF_8 || utf8Bom(prefix)) {
                            throw new IOException("Invalid " + charset(mode).name() + " input", malformed);
                        }
                        // Detection may fall back only after preserving every original byte.
                        copied.transferTo(OutputStream.nullOutputStream());
                        mode = DocumentOpenMode.WINDOWS_1251;
                        try (InputStream input = Files.newInputStream(backing.path)) {
                            indexed = scan(input, prefix, mode, observedSize, lineLimit, operation);
                        }
                    }
                }
                bytes = backing.channel.size();
            }
            if (indexed.byteSize != bytes) throw new IOException("Document byte index does not match its source");
            long cache = policy.pageCacheBytes(available, indexed.largestPageWeight, indexed.retainedBytes());
            PagedFileText text = new PagedFileText(indexed, charset(mode), backing, policy, cache);
            text.page(0, operation);
            if (indexed.offsets.length > 1) text.page(indexed.offsets.length - 1, operation);
            int common = 0;
            for (int separator = 1; separator < 3; separator++) {
                if (indexed.separatorCounts[separator] > indexed.separatorCounts[common]
                    || indexed.separatorCounts[separator] == indexed.separatorCounts[common]
                        && indexed.separatorFirstLines[separator] < indexed.separatorFirstLines[common]) common = separator;
            }
            BomKind bom = !canonical && mode == DocumentOpenMode.UTF_8 && utf8Bom(prefix) ? BomKind.UTF_8
                : mode == DocumentOpenMode.UTF_16LE ? BomKind.UTF_16_LE
                : mode == DocumentOpenMode.UTF_16BE ? BomKind.UTF_16_BE : BomKind.NONE;
            long separators = indexed.lineCount - 1L;
            var metadata = indexed.separatorCounts[common] == separators
                ? DocumentFileMetadata.canonical(text.charset, bom, SEPARATORS[common], indexed.lineCount)
                : new DocumentFileMetadata(text.charset, bom, SEPARATORS[common], LineSeparatorSequence.fromSource(text));
            var baseline = new FileBaseline(original,
                frozen == null ? HexFormat.of().formatHex(digest.digest()) : fingerprint, bytes);
            DocumentLoad loaded = DocumentLoad.fromSource(resource, text, metadata, baseline, SaveDisposition.REPLACE_EXISTING);
            accepted = true;
            return loaded;
        } catch (OutOfMemoryError exhausted) {
            throw new IOException("Not enough memory to index this document", exhausted);
        } finally {
            if (!accepted) backing.run();
        }
    }

    private static PagedTextIndex scan(InputStream input, byte[] prefix, DocumentOpenMode mode, long size,
                                       long lineLimit, StorageOperation operation) throws IOException {
        int bom = mode == DocumentOpenMode.UTF_8 ? utf8Bom(prefix) ? 3 : 0
            : mode == DocumentOpenMode.UTF_16LE || mode == DocumentOpenMode.UTF_16BE ? 2 : 0;
        if (mode == DocumentOpenMode.UTF_16LE && !starts(prefix, 0xff, 0xfe)
            || mode == DocumentOpenMode.UTF_16BE && !starts(prefix, 0xfe, 0xff)) {
            throw new IOException("Explicit " + charset(mode).name() + " opening requires its BOM");
        }
        return PagedTextIndex.scan(input, charset(mode), bom, size, lineLimit, operation);
    }

    private static Charset charset(DocumentOpenMode mode) {
        return switch (mode) {
            case UTF_8 -> StandardCharsets.UTF_8;
            case UTF_16LE -> StandardCharsets.UTF_16LE;
            case UTF_16BE -> StandardCharsets.UTF_16BE;
            case WINDOWS_1251 -> Charset.forName("windows-1251");
            case CP866 -> Charset.forName("IBM866");
            case KOI8_R -> Charset.forName("KOI8-R");
            case DETECT -> throw new IllegalArgumentException("An indexed source needs an explicit decoder");
        };
    }

    private static boolean utf8Bom(byte[] prefix) { return starts(prefix, 0xef, 0xbb, 0xbf); }
    private static boolean starts(byte[] prefix, int... bytes) {
        if (prefix.length < bytes.length) return false;
        for (int index = 0; index < bytes.length; index++) if ((prefix[index] & 0xff) != bytes[index]) return false;
        return true;
    }

    @Override public int lineCount() { return index.lineCount; }
    @Override public Object contentIdentity() { return this; }
    @Override public long utf16Length() { return index.utf16Length; }
    @Override public long retainedContentBytes() { return SOURCE_OVERHEAD + index.retainedBytes(); }
    @Override public long retainedBytes() {
        long bytes;
        synchronized (pages) { bytes = retainedContentBytes() + cachedBytes; }
        synchronized (streamingPages) { for (Page page : streamingPages.values()) bytes += page.weight; }
        return bytes;
    }

    @Override public void releaseRebuildableCaches() {
        synchronized (pages) {
            interactiveEvictions.addAndGet(pages.size());
            pages.clear();
            cachedBytes = 0;
        }
        synchronized (streamingPages) {
            streamingEvictions.addAndGet(streamingPages.size());
            streamingPages.clear();
        }
    }
    @Override public int size() { return lineCount() - 1; }

    @Override public ImmutableText lineText(int line) {
        int page = index.page(line);
        Page resident = requireResident(page);
        return resident.lines[line - index.firstLines[page]];
    }

    @Override public ImmutableText readLine(int line, TextReadOperation operation) throws IOException {
        int page = index.page(line);
        return streamingPage(page, operation).lines[line - index.firstLines[page]];
    }

    @Override public String get(int separator) {
        java.util.Objects.checkIndex(separator, size());
        int page = index.page(separator);
        Page resident = requireResident(page);
        return SEPARATORS[resident.separators[separator - index.firstLines[page]]];
    }

    @Override public String read(int separator, StorageOperation operation) throws IOException {
        java.util.Objects.checkIndex(separator, size());
        int page = index.page(separator);
        return SEPARATORS[streamingPage(page, operation).separators[separator - index.firstLines[page]]];
    }

    private Page resident(int page) { synchronized (pages) { return pages.get(page); } }

    private Page requireResident(int page) {
        Page resident = resident(page);
        if (resident == null) {
            interactiveMisses.incrementAndGet();
            throw new TextReadPendingException(new ReadPage(this, page));
        }
        interactiveHits.incrementAndGet();
        return resident;
    }

    PagedTextMetrics metrics() {
        long interactive, streaming = 0;
        synchronized (pages) { interactive = cachedBytes; }
        synchronized (streamingPages) { for (Page page : streamingPages.values()) streaming += page.weight; }
        return new PagedTextMetrics(policy.mode(), policy.cacheTarget(), cacheLimit,
            interactive, streaming, index.retainedBytes(), interactiveHits.get(), interactiveMisses.get(),
            workerHits.get(), workerMisses.get(), decodedPages.get(), decodedUtf16Units.get(), pageReadBytes.get(),
            interactiveEvictions.get(), streamingEvictions.get());
    }

    /** The provider alone may abandon a result that has never escaped its load operation. */
    void discardUnpublished() { cleanable.clean(); }

    private Page page(int number, TextReadOperation operation) throws IOException {
        operation.checkCancelled();
        Page resident = resident(number);
        if (resident != null) return resident;
        synchronized (streamingPages) { resident = streamingPages.get(number); }
        Page loaded = resident == null ? decodePage(number, operation) : resident;
        synchronized (pages) {
            Page concurrent = pages.get(number);
            if (concurrent != null) return concurrent;
            while (!pages.isEmpty() && cachedBytes + loaded.weight > cacheLimit) {
                var oldest = pages.entrySet().iterator();
                cachedBytes -= oldest.next().getValue().weight;
                oldest.remove();
                interactiveEvictions.incrementAndGet();
            }
            pages.put(number, loaded);
            cachedBytes += loaded.weight;
        }
        return loaded;
    }

    private Page streamingPage(int number, TextReadOperation operation) throws IOException {
        operation.checkCancelled();
        Page resident = resident(number);
        if (resident != null) {
            workerHits.incrementAndGet();
            return resident;
        }
        synchronized (streamingPages) { resident = streamingPages.get(number); }
        if (resident != null) {
            workerHits.incrementAndGet();
            return resident;
        }
        workerMisses.incrementAndGet();
        Page loaded = decodePage(number, operation);
        synchronized (streamingPages) {
            Page concurrent = streamingPages.get(number);
            if (concurrent != null) return concurrent;
            if (streamingPages.size() == 2) {
                var oldest = streamingPages.keySet().iterator();
                oldest.next(); oldest.remove();
                streamingEvictions.incrementAndGet();
            }
            streamingPages.put(number, loaded);
        }
        return loaded;
    }

    private Page decodePage(int number, TextReadOperation operation) throws IOException {
        long size = index.pageEnd(number) - index.offsets[number];
        if (size > Integer.MAX_VALUE - 8L) throw new IOException("An indexed line exceeds the supported byte range");
        ByteBuffer bytes = ByteBuffer.allocate((int) size);
        long position = index.offsets[number];
        try (FileChannel input = FileChannel.open(backing.path, StandardOpenOption.READ)) {
            while (bytes.hasRemaining()) {
                operation.checkCancelled();
                int count = input.read(bytes, position);
                if (count < 0) throw new IOException("Private document snapshot is truncated");
                pageReadBytes.addAndGet(count);
                position += count;
            }
        } finally {
            Reference.reachabilityFence(this);
        }
        String decoded = new String(bytes.array(), charset);
        int expected = index.pageLines(number);
        ImmutableText[] lines = new ImmutableText[expected];
        byte[] separators = new byte[expected];
        int[] byteStarts = new int[expected], byteEnds = new int[expected];
        int first = 0, count = 0;
        int bytePosition = 0, byteStart = 0;
        long units = 0;
        for (int character = 0; character < decoded.length(); character++) {
            char value = decoded.charAt(character);
            int byteLength = encodedBytes(value);
            bytePosition += byteLength;
            if (value != '\r' && value != '\n') continue;
            byteStarts[count] = byteStart;
            byteEnds[count] = bytePosition - byteLength;
            lines[count] = ImmutableText.of(decoded.substring(first, character));
            units += lines[count].length();
            byte separator = value == '\n' ? (byte) 0 : (byte) 1;
            if (value == '\r' && character + 1 < decoded.length() && decoded.charAt(character + 1) == '\n') {
                character++;
                bytePosition += encodedBytes('\n');
                separator = 2;
            }
            separators[count++] = separator;
            first = character + 1;
            byteStart = bytePosition;
        }
        if (count < expected) {
            byteStarts[count] = byteStart;
            byteEnds[count] = bytePosition;
            lines[count++] = ImmutableText.of(decoded.substring(first));
            units += lines[count - 1].length();
        }
        if (count != expected) throw new IOException("Private document page has an inconsistent line index");
        decodedPages.incrementAndGet();
        decodedUtf16Units.addAndGet(decoded.length());
        return new Page(lines, separators, byteStarts, byteEnds, 4096L + units * 8 + expected * 256L);
    }

    private int encodedBytes(char value) {
        if (charset.equals(StandardCharsets.UTF_16LE) || charset.equals(StandardCharsets.UTF_16BE)) return 2;
        if (!charset.equals(StandardCharsets.UTF_8)) return 1;
        return value < 0x80 ? 1 : value < 0x800 ? 2 : Character.isHighSurrogate(value) ? 4
            : Character.isLowSurrogate(value) ? 0 : 3;
    }

    @Override public boolean writeCanonical(OutputStream output, int firstLine, int lineCount,
                                             boolean trailingSeparator, StorageOperation operation) throws IOException {
        try {
            return copyCanonical(output, firstLine, lineCount, trailingSeparator, operation);
        } finally {
            Reference.reachabilityFence(this);
        }
    }

    private boolean copyCanonical(OutputStream output, int firstLine, int lineCount,
                                   boolean trailingSeparator, StorageOperation operation) throws IOException {
        if (!charset.equals(StandardCharsets.UTF_8)) return false;
        java.util.Objects.checkFromIndexSize(firstLine, lineCount, lineCount());
        if (lineCount == 0) return true;
        int finalLine = firstLine + lineCount - 1;
        int firstPage = index.page(firstLine), lastPage = index.page(finalLine);
        Page first = streamingPage(firstPage, operation), last = streamingPage(lastPage, operation);
        long from = index.offsets[firstPage] + first.byteStarts[firstLine - index.firstLines[firstPage]];
        long end = index.offsets[lastPage] + last.byteEnds[finalLine - index.firstLines[lastPage]];
        byte[] input = new byte[64 * 1024], normalized = new byte[input.length + 1];
        boolean pendingCr = false;
        boolean lfOnly = index.separatorCounts[1] == 0 && index.separatorCounts[2] == 0;
        try (FileChannel channel = FileChannel.open(backing.path, StandardOpenOption.READ)) {
            while (from < end) {
                operation.checkCancelled();
                int requested = (int) Math.min(input.length, end - from);
                int read = channel.read(ByteBuffer.wrap(input, 0, requested), from);
                if (read < 0) throw new IOException("Private document snapshot is truncated");
                if (lfOnly) output.write(input, 0, read);
                else {
                    int written = 0;
                    for (int position = 0; position < read; position++) {
                        byte value = input[position];
                        if (pendingCr) {
                            normalized[written++] = '\n';
                            pendingCr = false;
                            if (value == '\n') continue;
                        }
                        if (value == '\r') pendingCr = true;
                        else normalized[written++] = value;
                    }
                    output.write(normalized, 0, written);
                }
                from += read;
            }
        }
        if (pendingCr) output.write('\n');
        if (trailingSeparator) output.write('\n');
        operation.checkCancelled();
        return true;
    }

    private record Page(ImmutableText[] lines, byte[] separators, int[] byteStarts, int[] byteEnds, long weight) {}

    private record ReadPage(PagedFileText source, int page) implements PreparedTextRead {
        @Override public void read(TextReadOperation operation) throws IOException {
            // Prepare neighboring rows for viewport and lexical context, then keep the requested page hottest.
            if (page > 0) source.page(page - 1, operation);
            if (page + 1 < source.index.offsets.length) source.page(page + 1, operation);
            source.page(page, operation);
        }
    }

    private static MessageDigest sha256() {
        try { return MessageDigest.getInstance("SHA-256"); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }

    static Cleaner.Cleanable registerCleanup(Object owner, Runnable cleanup) { return CLEANER.register(owner, cleanup); }

    static Cleanup createBacking(Path directory) throws IOException {
        try { Files.createDirectories(directory, PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------"))); }
        catch (UnsupportedOperationException unavailable) { Files.createDirectories(directory); }
        if (CLEANED_DIRECTORIES.add(directory)) cleanupStale(directory);
        ProcessHandle process = ProcessHandle.current();
        long started = process.info().startInstant().map(java.time.Instant::toEpochMilli).orElse(0L);
        String prefix = process.pid() + "-" + started + "-";
        Path path;
        try { path = Files.createTempFile(directory, prefix, ".text", PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))); }
        catch (UnsupportedOperationException unavailable) { path = Files.createTempFile(directory, prefix, ".text"); }
        try {
            FileChannel channel = FileChannel.open(path, StandardOpenOption.READ, StandardOpenOption.WRITE);
            try {
                Cleanup cleanup = new Cleanup(path, channel, channel.lock());
                LIVE.add(cleanup);
                return cleanup;
            }
            catch (IOException | RuntimeException | Error failure) { channel.close(); throw failure; }
        } catch (IOException | RuntimeException | Error failure) {
            Files.deleteIfExists(path);
            throw failure;
        }
    }

    private static void cleanupStale(Path directory) throws IOException {
        try (var files = Files.newDirectoryStream(directory, "*.text")) {
            for (Path file : files) {
                if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) continue;
                String[] name = file.getFileName().toString().split("-", 3);
                try {
                    if (name.length != 3) continue;
                    long pid = Long.parseLong(name[0]), start = Long.parseLong(name[1]);
                    if (pid <= 0) continue;
                    var process = ProcessHandle.of(pid);
                    if (process.isPresent() && process.get().isAlive()) {
                        var actual = process.get().info().startInstant();
                        if (actual.isEmpty() || actual.get().toEpochMilli() == start || start == 0) continue;
                    }
                    try (FileChannel channel = FileChannel.open(file, StandardOpenOption.READ, StandardOpenOption.WRITE)) {
                        FileLock lock = channel.tryLock();
                        if (lock == null) continue;
                        lock.release();
                    }
                    Files.deleteIfExists(file);
                } catch (NumberFormatException | OverlappingFileLockException malformedOrOwned) {
                    // Other cache formats and live snapshots are not ours to remove.
                } catch (java.nio.file.NoSuchFileException concurrentlyRemoved) { }
                catch (IOException inaccessibleStaleFile) {
                    // Cache cleanup is best effort; a stale unrelated entry must not prevent a new open.
                }
            }
        }
    }

    static final class Cleanup implements Runnable {
        final Path path;
        final FileChannel channel;
        @SuppressWarnings("unused") final FileLock lock;
        private boolean closed;
        Cleanup(Path path, FileChannel channel, FileLock lock) { this.path = path; this.channel = channel; this.lock = lock; }
        @Override public synchronized void run() {
            if (closed) return;
            closed = true;
            try { channel.close(); } catch (IOException ignored) { }
            try { Files.deleteIfExists(path); } catch (IOException ignored) { }
            LIVE.remove(this);
        }
    }

    private static final class CopyingInput extends FilterInputStream {
        private final FileChannel destination;
        private final MessageDigest digest;
        private final StorageOperation operation;
        private final long advertisedSize;
        private final long maximumBytes;
        private long bytes;
        CopyingInput(InputStream input, FileChannel destination, MessageDigest digest,
                     StorageOperation operation, long advertisedSize, long maximumBytes) {
            super(input);
            this.destination = destination;
            this.digest = digest;
            this.operation = operation;
            this.advertisedSize = advertisedSize;
            this.maximumBytes = maximumBytes;
        }
        @Override public int read(byte[] target, int offset, int length) throws IOException {
            operation.checkCancelled();
            int count = in.read(target, offset, length);
            if (count > 0) {
                if (bytes + count > maximumBytes) throw new IOException("File too large to open: exceeds the supported document size");
                digest.update(target, offset, count);
                ByteBuffer output = ByteBuffer.wrap(target, offset, count);
                while (output.hasRemaining()) destination.write(output);
                bytes += count;
                operation.progress(StorageOperation.Phase.STAGING, bytes, advertisedSize);
            }
            return count;
        }
        @Override public int read() throws IOException {
            byte[] value = new byte[1];
            return read(value, 0, 1) < 0 ? -1 : value[0] & 0xff;
        }
    }

    private record FileEncodingProbe(Path path, StorageOperation operation) implements DocumentCodec.EncodingProbe {
        public boolean validUtf8() { return valid(StandardCharsets.UTF_8, 0); }
        public boolean validUtf16Le() { return valid(StandardCharsets.UTF_16LE, 2); }
        public boolean validUtf32(boolean little) { return valid(Charset.forName(little ? "UTF-32LE" : "UTF-32BE"), 4); }
        private boolean valid(Charset charset, int bom) {
            try (InputStream input = Files.newInputStream(path)) {
                input.skipNBytes(bom);
                var decoder = charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT);
                var reader = new InputStreamReader(input, decoder);
                char[] scratch = new char[8192];
                while (reader.read(scratch) >= 0) { operation.checkCancelled(); }
                return true;
            } catch (IOException malformed) { return false; }
        }
    }
}
