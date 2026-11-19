package dev.tuink.notes.jvm;

import static org.junit.jupiter.api.Assertions.*;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import dev.tuink.editor.storage.BomKind;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.editor.storage.StorageOperation;
import java.io.IOException;
import java.io.FilterInputStream;
import java.io.InterruptedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.FileTime;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class VaultScannerTest {
    @TempDir Path root;

    @Test void inventoriesSupportedFilesWithoutLinksHiddenPathsAttachmentsOrEditingSessions() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Files.createDirectory(configuration.attachmentsRoot());
        Path nested = Files.createDirectory(root.resolve("nested"));
        Path note = Files.writeString(nested.resolve("README.MD"), "\uFEFF---\r\ntitle: Named\r\ntags: [Java, Tools]\r\n---\r\n# Body\r\n");
        Path plain = Files.writeString(root.resolve("plain.mdown"), "# Plain\nbody");
        Path bad = Files.writeString(root.resolve("broken.markdown"), "---\ntitle: [broken\n---\n# Repair me\n");
        Files.writeString(root.resolve("other.txt"), "not a note");
        Files.writeString(root.resolve(".hidden.md"), "hidden");
        Files.writeString(Files.createDirectory(root.resolve(".cache")).resolve("hidden.md"), "hidden");
        Files.writeString(configuration.attachmentsRoot().resolve("asset.md"), "attachment");
        if (Files.getFileStore(root).supportsFileAttributeView("posix")) Files.createSymbolicLink(root.resolve("alias.md"), note);
        FileTime before = Files.getLastModifiedTime(note);

        var catalog = VaultScanner.scan(configuration, StorageOperation.untracked());

        assertFalse(catalog.incomplete(), catalog.issues().toString());
        assertEquals(Set.of(note, plain, bad), catalog.entries().stream().map(VaultScanner.Entry::path).collect(Collectors.toSet()));
        var entry = catalog.entries().stream().filter(value -> value.path().equals(note)).findFirst().orElseThrow();
        assertEquals("Named", entry.effectiveTitle());
        assertEquals(java.util.List.of("Java", "Tools"), entry.metadata().tags());
        var read = VaultScanner.loadEntry(configuration, entry, StorageOperation.untracked());
        assertEquals(read.raw().indexOf("# Body"), entry.bodyStart());
        assertFalse(read.raw().contains("\r"));
        assertEquals(BomKind.UTF_8, read.fileMetadata().bomKind());
        assertEquals("\r\n", read.fileMetadata().defaultLineSeparator());
        assertEquals(Files.size(note), entry.version().byteSize());
        assertEquals(before, Files.getLastModifiedTime(note));
        assertFalse(catalog.entries().stream().filter(value -> value.path().equals(bad)).findFirst().orElseThrow().warnings().isEmpty());
        assertFalse(Files.exists(root.resolve(".tuink")), "Inventory must not create application storage or editor drafts");
    }

    @Test void usesTheExistingBomAndLegacyEncodingPolicy() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        byte[] text = "# Русский\r\nтекст".getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[text.length + 2]; bytes[0] = (byte) 255; bytes[1] = (byte) 254;
        System.arraycopy(text, 0, bytes, 2, text.length);
        Path path = Files.write(root.resolve("unicode.mkdn"), bytes);
        var read = VaultScanner.read(configuration, path, StorageOperation.untracked());
        assertEquals(DocumentOpenMode.UTF_16LE, read.entry().openMode());
        assertEquals("Русский", read.entry().effectiveTitle());
        assertEquals("# Русский\nтекст", read.raw());
        assertEquals(BomKind.UTF_16_LE, read.fileMetadata().bomKind());
    }

    @Test void changedBytesCannotReuseTheOldCatalogVersionEvenWithRestoredMtimeAndSize() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("note.md"), "# Before");
        var original = VaultScanner.read(configuration, path, StorageOperation.untracked()).entry();
        Files.writeString(path, "# Changed");
        // Keep equal size as well as mtime so the digest, rather than cheap metadata, must reject reuse.
        Files.writeString(path, "# Edited");
        Files.setLastModifiedTime(path, original.modifiedTime());
        assertEquals(original.version().byteSize(), Files.size(path));
        var opens = new AtomicInteger();
        assertThrows(IOException.class, () -> VaultScanner.loadEntry(configuration, original, VaultScanner.Limits.defaults(),
            StorageOperation.untracked(), () -> {}, file -> { opens.incrementAndGet(); return Files.newInputStream(file); }));
        assertEquals(1, opens.get(), "Equal cheap attributes still require the full byte fingerprint guard");
        assertEquals("Edited", VaultScanner.read(configuration, path, StorageOperation.untracked()).entry().effectiveTitle());
    }

    @Test void anExternallyGrownCatalogEntryIsRejectedBeforeItsInputIsOpened() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("small.md"), "small");
        var original = VaultScanner.read(configuration, path, StorageOperation.untracked()).entry();
        Files.writeString(path, "x".repeat(1024 * 1024));
        Files.setLastModifiedTime(path, original.modifiedTime());
        assertTrue(Files.size(path) > original.version().byteSize());

        assertRejectedBeforeOpen(configuration, original);
    }

    @Test void aChangedTimestampIsRejectedBeforeOpeningEvenWhenTheFileBytesAreUnchanged() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("touched.md"), "unchanged");
        var original = VaultScanner.read(configuration, path, StorageOperation.untracked()).entry();
        Files.setLastModifiedTime(path, FileTime.from(original.modifiedTime().toInstant().plusSeconds(60)));
        assertNotEquals(original.modifiedTime(), Files.getLastModifiedTime(path));
        assertEquals(original.version().byteSize(), Files.size(path));

        assertRejectedBeforeOpen(configuration, original);
    }

    @Test void aReplacedIdentityIsRejectedBeforeOpeningDespiteEqualBytesSizeAndMtime() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("replaced.md"), "unchanged");
        var original = VaultScanner.read(configuration, path, StorageOperation.untracked()).entry();
        assumeTrue(original.fileKey() != null, "The filesystem must expose file identity for this case");
        // Keep the original inode alive so replacement cannot accidentally reuse it.
        Files.move(path, root.resolve("original-inode"));
        Files.writeString(path, "unchanged");
        Files.setLastModifiedTime(path, original.modifiedTime());
        var current = Files.readAttributes(path, BasicFileAttributes.class);
        assumeTrue(current.fileKey() != null);
        assertNotEquals(original.fileKey(), current.fileKey());
        assertEquals(original.modifiedTime(), current.lastModifiedTime());
        assertEquals(original.version().byteSize(), current.size());

        assertRejectedBeforeOpen(configuration, original);
    }

    private static void assertRejectedBeforeOpen(VaultConfiguration configuration, VaultScanner.Entry original) {
        var opens = new AtomicInteger();
        var failure = assertThrows(IOException.class, () -> VaultScanner.loadEntry(configuration, original, VaultScanner.Limits.defaults(),
            StorageOperation.untracked(), () -> {}, file -> { opens.incrementAndGet(); return Files.newInputStream(file); }));
        assertTrue(failure.getMessage().contains("changed since it was selected"), failure.getMessage());
        assertEquals(0, opens.get(), "A known-stale catalog entry must not consume decode I/O before rejection");
    }

    @Test void fileDepthEntryAndRetainedMetadataBoundsAreVisibleInsteadOfEmptySuccess() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Files.writeString(root.resolve("large.md"), "x".repeat(1024));
        Files.writeString(Files.createDirectory(root.resolve("nested")).resolve("note.md"), "# Nested");
        var fileLimited = VaultScanner.scan(configuration, new VaultScanner.Limits(128, 100, 5, 10000, 10000), StorageOperation.untracked());
        assertTrue(fileLimited.incomplete()); assertFalse(fileLimited.issues().isEmpty());
        assertTrue(fileLimited.entries().stream().anyMatch(entry -> entry.path().getFileName().toString().equals("note.md")),
            "One oversized note must not prevent the remaining files from being catalogued");
        var depthLimited = VaultScanner.scan(configuration, new VaultScanner.Limits(4096, 100, 1, 10000, 10000), StorageOperation.untracked());
        assertTrue(depthLimited.incomplete());
        var entriesLimited = VaultScanner.scan(configuration, new VaultScanner.Limits(4096, 1, 5, 10000, 10000), StorageOperation.untracked());
        assertTrue(entriesLimited.incomplete());
        var metadataLimited = VaultScanner.scan(configuration, new VaultScanner.Limits(4096, 100, 5, 1, 10000), StorageOperation.untracked());
        assertTrue(metadataLimited.incomplete()); assertTrue(metadataLimited.entries().isEmpty());
        var bytesLimited = VaultScanner.scan(configuration, new VaultScanner.Limits(4096, 100, 5, 10000, 1), StorageOperation.untracked());
        assertTrue(bytesLimited.incomplete());
        assertTrue(bytesLimited.chargedBytes() <= 1);
    }

    @Test void cancelledScansDoNotReturnACompleteCatalogAndSymlinkedStorageIsRejected() throws Exception {
        var configuration = new VaultConfiguration(root, "notes", "attachments", true);
        Files.createDirectory(configuration.notesRoot());
        var operation = StorageOperation.untracked(); operation.requestCancellation();
        assertThrows(InterruptedIOException.class, () -> VaultScanner.scan(configuration, operation));
        assumeTrue(Files.getFileStore(root).supportsFileAttributeView("posix"));
        Files.delete(configuration.notesRoot());
        Files.createSymbolicLink(configuration.notesRoot(), Files.createDirectory(root.resolve("outside")));
        assertThrows(IOException.class, () -> VaultScanner.scan(configuration, StorageOperation.untracked()));
    }

    @Test void cancellationDuringDecodeStopsAfterTheCurrentBoundedInputChunk() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("large.md"), "x".repeat(256 * 1024));
        var operation = StorageOperation.untracked(); long[] read = {0};
        assertThrows(InterruptedIOException.class, () -> VaultScanner.read(configuration, path, VaultScanner.Limits.defaults(), operation,
            file -> new FilterInputStream(Files.newInputStream(file)) {
                @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                    int count = in.read(bytes, offset, length);
                    if (count > 0) { read[0] += count; operation.requestCancellation(); }
                    return count;
                }
            }));
        assertTrue(read[0] > 0 && read[0] <= 64 * 1024, "Cancellation must not finish reading the remaining note");
    }

    @Test void growingInputCannotExtendTheCapturedReadBeyondOneSentinelByte() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("growing.md"), "initial");
        long size = Files.size(path); long[] read = {0};
        assertThrows(IOException.class, () -> VaultScanner.read(configuration, path, VaultScanner.Limits.defaults(), StorageOperation.untracked(),
            file -> {
                Files.writeString(file, "x".repeat(256 * 1024), StandardOpenOption.APPEND);
                return new FilterInputStream(Files.newInputStream(file)) {
                    @Override public int read(byte[] bytes, int offset, int length) throws IOException {
                        int count = in.read(bytes, offset, length); if (count > 0) read[0] += count; return count;
                    }
                };
            }));
        assertTrue(read[0] <= size + 1);
    }

    @Test void anExternalSearchCheckpointStopsLoadingTheCapturedEntryBeforeTheWholeFileWasRead() throws Exception {
        var configuration = new VaultConfiguration(root, ".", "attachments", true);
        Path path = Files.writeString(root.resolve("search.md"), "x".repeat(256 * 1024));
        var entry = VaultScanner.read(configuration, path, StorageOperation.untracked()).entry();
        var operation = StorageOperation.untracked();
        var stopped = new CancellationException("Search lifetime revoked");

        var failure = assertThrows(CancellationException.class, () -> VaultScanner.loadEntry(configuration, entry,
            VaultScanner.Limits.defaults(), operation, () -> {
                var progress = operation.snapshot();
                if (progress.phase() == StorageOperation.Phase.INSPECTING && progress.completedBytes() > 0) throw stopped;
            }));

        assertSame(stopped, failure, "The caller's Stop must propagate through the decoder instead of becoming a file error");
        assertTrue(operation.snapshot().completedBytes() > 0);
        assertTrue(operation.snapshot().completedBytes() < Files.size(path), "Stop must run between input chunks, rather than only after loadEntry");
    }
}
