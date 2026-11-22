package dev.tuiframe.explorer.file;

import static dev.tuiframe.explorer.file.FileTreeTestSupport.awaitLoaded;
import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class FileTreeVirtualFilesTest {
    @TempDir Path root;

    @Test void virtualFilesAndTheirMissingAncestorsCanExpandWithoutCreatingAnything() throws Exception {
        Path deleted = root.resolve("gone/nested/file.txt");
        try (var tree = new FileTreeModel(root, true, true, false)) {
            tree.setVirtualFiles(Set.of(deleted)); tree.reveal(deleted);
            var snapshot = awaitLoaded(tree);
            assertTrue(snapshot.failures().isEmpty(), snapshot.failures().toString());
            assertEquals(3, snapshot.entries().size());
            for (var entry : snapshot.entries()) {
                assertTrue(entry.virtual()); assertNull(entry.target());
                assertEquals("", entry.sizeValue()); assertEquals("", entry.dateValue());
            }
            assertEquals(FileTreeModel.Kind.FILE, snapshot.entries().getLast().kind());
            assertFalse(Files.exists(root.resolve("gone")));
            tree.setVirtualFiles(Set.of());
            assertTrue(awaitLoaded(tree).entries().isEmpty());
        }
    }

    @Test void anExistingOrRecreatedFileWinsOverItsVirtualEntryWithoutDuplicates() throws Exception {
        Path file = root.resolve("file.txt");
        try (var tree = new FileTreeModel(root, false, false, false)) {
            tree.setVirtualFiles(Set.of(file));
            assertTrue(awaitLoaded(tree).entries().getFirst().virtual());
            Files.writeString(file, "restored"); tree.refresh();
            var entries = awaitLoaded(tree).entries();
            assertEquals(1, entries.size()); assertFalse(entries.getFirst().virtual()); assertNotNull(entries.getFirst().target());
            tree.setVirtualFiles(Set.of());
            assertEquals(file, awaitLoaded(tree).entries().getFirst().path());
        }
    }

    @Test void scopeAndHiddenRulesAlsoApplyToVirtualPathsAndChangingRootDropsThem() throws Exception {
        Path hidden = root.resolve(".hidden");
        try (var tree = new FileTreeModel(root, false, false, false)) {
            tree.setVirtualFiles(Set.of(hidden, root.getParent().resolve("outside-virtual.txt")));
            assertTrue(awaitLoaded(tree).entries().isEmpty());
            tree.setShowHiddenFiles(true);
            assertEquals(hidden, awaitLoaded(tree).entries().getFirst().path());
            var other = Files.createDirectory(root.resolve("other")); tree.setRoot(other);
            assertTrue(tree.virtualFiles().isEmpty()); assertTrue(awaitLoaded(tree).entries().isEmpty());
        }
    }
}
