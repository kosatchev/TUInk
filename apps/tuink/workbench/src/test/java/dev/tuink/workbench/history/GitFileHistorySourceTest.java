package dev.tuink.workbench.history;

import static org.junit.jupiter.api.Assertions.*;
import dev.tuink.editor.storage.DocumentOpenMode;
import dev.tuink.project.git.*;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.jupiter.api.Test;

class GitFileHistorySourceTest {
    private static RepositoryFileHistory.EntryRequest entry() {
        String before = "a".repeat(40), after = "b".repeat(40);
        var path = new GitPath("file.txt".getBytes(StandardCharsets.UTF_8));
        var location = new RepositorySnapshot.Location("file:///repo/", "file:///repo/.git/", "file:///repo/.git/");
        var head = new RepositorySnapshot.Head(RepositorySnapshot.HeadKind.BRANCH, "main", after, "", 0, 0);
        var target = new RepositoryFileHistory.Target(new RepositoryBranches.Request(location, head), path);
        var commit = new RepositoryHistory.Commit(after, List.of(before), "Author", "2026-11-19T10:00:00Z", "Saved");
        var change = new RepositoryBranches.Change(RepositoryBranches.ChangeKind.MODIFIED, path, path, "100644", "100644", before, after);
        var value = new RepositoryFileHistory.Entry(commit, change);
        var page = new RepositoryFileHistory.Page(RepositoryFileHistory.PageRequest.first(target), List.of(value), false, "c".repeat(64));
        return new RepositoryFileHistory.EntryRequest(page, value);
    }
    private static GitFileHistorySource source(byte[] bytes, AtomicBoolean current) {
        return new GitFileHistorySource(new RepositoryService() {
            public Result status(String folder, java.util.function.BooleanSupplier token) { throw new AssertionError("Content reads do not discover repositories"); }
            public RepositoryFileHistory.ContentResult fileHistoryContent(RepositoryFileHistory.ContentRequest request, java.util.function.BooleanSupplier token) {
                return new RepositoryFileHistory.ContentReady(new RepositoryFileHistory.Content(bytes, "d".repeat(40), "fixture"));
            }
            public boolean fileHistoryCurrent(RepositoryFileHistory.EntryRequest request, java.util.function.BooleanSupplier token) { return current.get(); }
        }, HistoryTestProviders::decode);
    }
    @Test void gitBytesUseTheDocumentDecoderAndKeepEncodingBomAndMixedSeparators() throws Exception {
        String text = "Привет\r\nмир\r"; byte[] content = text.getBytes(StandardCharsets.UTF_16LE);
        byte[] bytes = new byte[content.length + 2]; bytes[0] = (byte) 0xff; bytes[1] = (byte) 0xfe;
        System.arraycopy(content, 0, bytes, 2, content.length);
        var versions = source(bytes, new AtomicBoolean(true));
        var version = versions.version(entry(), DocumentOpenMode.UTF_8);
        var read = version.content().read(() -> false);
        assertEquals("Привет", read.text().lineText(0).toString());
        assertEquals(List.of("\r\n", "\r"), read.metadata().lineSeparators());
        assertEquals(dev.tuink.editor.storage.BomKind.UTF_16_LE, read.metadata().bomKind());
        assertEquals(bytes.length, read.fingerprint().byteSize());
        assertEquals(java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes)), read.fingerprint().sha256());
        assertFalse(version.key().value().equals(read.fingerprint().sha256()));
    }
    @Test void explicitLegacyDecoderIsAFallbackAndUtf8RemainsDetectedAcrossEncodingChanges() throws Exception {
        byte[] legacy = "Привет\n".getBytes(java.nio.charset.Charset.forName("windows-1251"));
        var version = source(legacy, new AtomicBoolean(true)).version(entry(), DocumentOpenMode.WINDOWS_1251);
        assertEquals("Привет", version.content().read(() -> false).text().lineText(0).toString());
        var utf8 = source("Привет\n".getBytes(StandardCharsets.UTF_8), new AtomicBoolean(true)).version(entry(), DocumentOpenMode.WINDOWS_1251);
        assertEquals("Привет", utf8.content().read(() -> false).text().lineText(0).toString());
    }
    @Test void movedHeadRevokesACapturedVersionAndBinaryInputIsExplicit() throws Exception {
        var current = new AtomicBoolean(true); var versions = source("text".getBytes(StandardCharsets.UTF_8), current);
        var version = versions.version(entry(), DocumentOpenMode.DETECT);
        version.content().read(() -> false); current.set(false);
        assertThrows(java.io.IOException.class, () -> HistoryTestProviders.comparison().compare(version, version, () -> false));
        var binary = source(new byte[]{0, 1}, new AtomicBoolean(true)).version(entry(), DocumentOpenMode.DETECT);
        assertTrue(assertThrows(java.io.IOException.class, () -> binary.content().read(() -> false)).getMessage().contains("Binary"));
    }
}
