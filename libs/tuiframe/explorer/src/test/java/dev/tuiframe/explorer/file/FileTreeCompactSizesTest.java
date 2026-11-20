package dev.tuiframe.explorer.file;

import static dev.tuiframe.explorer.file.FileTreeTestSupport.awaitLoaded;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileTreeCompactSizesTest {
    @TempDir Path root;

    @Test void compactSizesReuseCapturedListingAttributesWithoutScanningCollapsedChildrenOrRestattingFiles() throws Exception {
        Path file = Files.write(root.resolve("payload.bin"), new byte[1536]);
        Path folder = Files.createDirectory(root.resolve("folder"));
        Files.writeString(folder.resolve("child.txt"), "child");
        var scans = new AtomicInteger();
        FileTreeModel.DirectoryScanner scanner = (directory, hidden, consumer) -> {
            assertEquals(root, directory, "A collapsed directory must not be inventoried for compact size metadata");
            scans.incrementAndGet(); FileTreeModel.scanDirectory(directory, hidden, consumer);
        };
        try (var model = new FileTreeModel(root, false, false, scanner)) {
            model.setAutoRefresh(false);
            awaitLoaded(model);
            assertEquals(1, scans.get()); assertFalse(model.showCompactSizes()); assertFalse(model.showSizeColumn());
            Files.write(file, new byte[16 * 1024]);
            model.setShowCompactSizes(true);
            var compact = awaitLoaded(model);
            assertTrue(model.showCompactSizes()); assertTrue(model.showSizeColumn());
            assertEquals("1.5K", entry(compact, file).sizeValue(), "The column must use captured BasicFileAttributes, not new file I/O");
            assertEquals("", entry(compact, folder).sizeValue());
            assertTrue(compact.entries().stream().allMatch(value -> value.dateValue().isEmpty()));
            assertEquals(1, scans.get(), "Toggling the column must reuse the bounded directory cache");
            for (int frame = 0; frame < 4; frame++) { model.setShowCompactSizes(true); model.consumeMetadataChanged(); }
            assertSame(compact, model.snapshot()); assertEquals(1, scans.get());
            model.setShowCompactSizes(false);
            assertTrue(awaitLoaded(model).entries().stream().allMatch(value -> value.sizeValue().isEmpty()));
            assertFalse(model.showSizeColumn()); assertEquals(1, scans.get());
            model.refresh(); awaitLoaded(model);
            model.setShowCompactSizes(true);
            assertEquals("16K", entry(awaitLoaded(model), file).sizeValue());
            assertEquals(2, scans.get(), "Only the explicit refresh must rescan changed attributes");
        }
    }

    @Test void compactModeSuppressesDirectoryCountsAndDisablingItRestoresTheLegacyPickerColumn() throws Exception {
        Path folder = Files.createDirectory(root.resolve("folder"));
        Files.createFile(folder.resolve("one")); Files.createFile(folder.resolve("two"));
        Path file = Files.writeString(root.resolve("file.txt"), "five!");
        try (var model = new FileTreeModel(root, true, false)) {
            model.setAutoRefresh(false);
            assertEquals("2 items", entry(awaitLoaded(model), folder).sizeValue());
            model.setShowCompactSizes(true);
            var compact = awaitLoaded(model);
            assertEquals("", entry(compact, folder).sizeValue()); assertEquals("5B", entry(compact, file).sizeValue());
            model.setShowCompactSizes(false);
            assertTrue(model.showSizeColumn(), "Compact mode must not overwrite the separate legacy picker preference");
            assertEquals("2 items", entry(awaitLoaded(model), folder).sizeValue());
        }
    }

    private static FileTreeModel.Entry entry(FileTreeModel.Snapshot snapshot, Path path) {
        return snapshot.entries().stream().filter(value -> value.path().equals(path)).findFirst().orElseThrow();
    }
}
